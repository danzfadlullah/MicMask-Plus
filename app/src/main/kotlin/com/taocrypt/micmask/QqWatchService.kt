package com.taocrypt.micmask

import android.accessibilityservice.AccessibilityService
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/**
 * Watch QQ and auto-play the pending voice out loud when it enters its recording state.
 *
 * ## Why accessibility is required
 *
 * Without root there is no API to query "who currently occupies the microphone", nor other apps' internal state.
 * The accessibility service is the **only** legitimate way to perceive "QQ is recording" without extra user action
 * (`CAPTURE_AUDIO_OUTPUT` is a signature permission, `AudioPlaybackCapture` excludes voice).
 *
 * ## ⚠️ Why polling instead of events only (measured lesson)
 *
 * The first version subscribed only to `TYPE_WINDOW_STATE_CHANGED / TYPE_WINDOW_CONTENT_CHANGED`.
 * Measured: entering a chat session delivers events, but **after pressing the record key not a single event arrives** --
 * QQ's recording panel is a self-drawn View that neither changes the accessibility node tree nor emits events.
 * So switch to **active polling** of `rootInActiveWindow`: every 400ms while QQ is in the foreground,
 * down to 3s to save power when not in the foreground. Event callbacks are kept (they can wake earlier), but judgement relies only on polling results.
 *
 * ## ⚠️ "Press and hold to talk" cannot be the criterion
 *
 * Measured: after QQ switches to voice-input mode, the UI **always** shows "press and hold to talk" (present before pressing).
 * Using it as the criterion would play out as soon as the user switches to voice mode before recording starts, and by the real press the audio has long finished.
 * So only text that "appears only after pressing" is used (see `RECORD_HINTS`), `IDLE_HINTS` is for logs only.
 *
 * ## Diagnostic switch
 *
 * Place `qq_dump.txt` (containing `1`) in the external directory and this service logs to logcat the texts read from QQ's UI,
 * to confirm what the current QQ version exposes and which criterion to use:
 *
 * ```
 * adb shell "echo -n 1 > /sdcard/Android/data/com.taocrypt.micmask/files/qq_dump.txt"
 * adb logcat -s MicMask:* | grep "QqWatch"
 * ```
 *
 * ## Permission
 *
 * This service must be enabled manually under system "Settings -> Accessibility"; it cannot be granted silently inside the app.
 */
class QqWatchService : AccessibilityService() {

    companion object {
        private const val TAG = "QqWatch"
        private const val QQ = "com.tencent.mobileqq"

        /** Polling interval while QQ is in the foreground; the recording panel emits no events, only polling can catch it */
        private const val POLL_FAST_MS = 400L
        /** Polling interval while QQ is not in the foreground (power saving) */
        private const val POLL_SLOW_MS = 3000L
        /** Never trigger twice within one recording */
        private const val COOLDOWN_MS = 4000L
        /** Dump throttling */
        private const val DUMP_THROTTLE_MS = 1200L

        /**
         * Texts that "appear only after pressing" = truly recording. Matching any one triggers loudspeaker playback.
         *
         * These are wordings seen across versions/skins; leaving a few extra is fine (prefer false-positive matches).
         */
        private val RECORD_HINTS = listOf(
            "松开 发送", "松开,发送", "松开发送", "松手发送", "松开结束",
            "手指上滑", "上滑取消", "取消发送", "正在录音", "录音中",
        )

        /**
         * Texts present merely by "switching to voice-input mode" -- **must not trigger**,
         * used only in logs to distinguish "pressed / not pressed".
         */
        private val IDLE_HINTS = listOf(
            "按住说话", "按住 说话", "点击录音", "开始录音", "按住变声",
        )

        @Volatile
        var running = false
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var lastTrigger = 0L
    private var lastHint = ""
    private var lastDump = 0L
    private var dumpCheckedAt = 0L
    private var dumpOn = false

    private val poll = object : Runnable {
        override fun run() {
            val delay = try {
                tick()
            } catch (t: Throwable) {
                L.w("$TAG poll error: ${t.message}")
                POLL_SLOW_MS
            }
            handler.postDelayed(this, delay)
        }
    }

    override fun onServiceConnected() {
        L.init(applicationContext)
        I18n.init(applicationContext)
        super.onServiceConnected()
        running = true
        // The service may have been started separately by the system (app process reclaimed),
        // in which case pendingFile is empty -> persisted state must be read back here.
        VoiceSender.bind(this)
        L.i("$TAG accessibility service connected armed=${VoiceSender.armed} pending=${VoiceSender.pendingFile?.name}")
        handler.post(poll)
    }

    override fun onDestroy() {
        running = false
        handler.removeCallbacks(poll)
        super.onDestroy()
    }

    override fun onInterrupt() {}

    /** Event callbacks are used only to "check once opportunistically", never as the sole criterion (QQ emits no events while recording) */
    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        val pkg = event?.packageName?.toString() ?: return
        if (pkg == QQ) handler.post { runCatching { tick() } }
    }

    /** Check the current UI once; returns the next polling interval */
    private fun tick(): Long {
        val root = rootInActiveWindow
        if (root == null) return POLL_SLOW_MS
        val isQq = root.packageName?.toString() == QQ
        if (!isQq) return POLL_SLOW_MS

        val texts = ArrayList<String>()
        collectTexts(root, texts, 0)

        if (dumpWanted()) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastDump > DUMP_THROTTLE_MS) {
                lastDump = now
                L.i("$TAG DUMP n=${texts.size} :: ${texts.take(40).joinToString(" | ")}")
                L.i(
                    "$TAG DUMP hit=${matchHint(texts)} idle=${IDLE_HINTS.any { h -> texts.any { it.contains(h) } }} " +
                        "armed=${VoiceSender.armed} pending=${VoiceSender.pendingFile?.name}"
                )
            }
        }

        if (VoiceSender.armed && VoiceSender.pendingFile != null) {
            val hit = matchHint(texts)
            if (hit != null) {
                val now = SystemClock.elapsedRealtime()
                if (!(hit == lastHint && now - lastTrigger < COOLDOWN_MS)) {
                    lastHint = hit
                    lastTrigger = now
                    L.i("$TAG detected QQ recording state (hit \"$hit\") → automatic speaker output")
                    VoiceSender.playNow(this)
                }
            }
        }
        return POLL_FAST_MS
    }

    private fun matchHint(texts: List<String>): String? {
        for (t in texts) for (h in RECORD_HINTS) if (t.contains(h)) return h
        return null
    }

    /** Whether `qq_dump.txt` in the external directory contains 1 (disk re-read at most every 2 seconds) */
    private fun dumpWanted(): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (now - dumpCheckedAt > 2000L) {
            dumpCheckedAt = now
            dumpOn = runCatching {
                File(getExternalFilesDir(null), "qq_dump.txt").let { it.exists() && it.readText().trim() == "1" }
            }.getOrDefault(false)
        }
        return dumpOn
    }

    private fun collectTexts(node: AccessibilityNodeInfo?, out: ArrayList<String>, depth: Int) {
        if (node == null || depth > 12 || out.size > 400) return
        node.text?.toString()?.let { if (it.isNotBlank()) out.add(it) }
        node.contentDescription?.toString()?.let { if (it.isNotBlank()) out.add(it) }
        for (i in 0 until node.childCount) {
            collectTexts(node.getChild(i), out, depth + 1)
        }
    }
}
