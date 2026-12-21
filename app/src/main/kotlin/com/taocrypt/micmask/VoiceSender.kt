package com.taocrypt.micmask

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.AudioEffect
import android.media.audiofx.AutomaticGainControl
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import java.io.File

/**
 * Playback core of "QQ voice send-on-behalf".
 *
 * ## Approach: **speaker playback -> the phone's built-in mic** (no root, works on any model)
 *
 * ```
 * phone speaker -- air (about 10 cm) --> built-in mic --> QQ
 * ```
 *
 * Without root there is **no** virtual-mic API (verified on device: `dumpsys media.audio_policy` shows
 * only 5 physical input devices and no virtual device at all):
 * - `CAPTURE_AUDIO_OUTPUT` is `signature|privileged`; only system-signed apps can hold it
 * - `AudioPlaybackCapture` explicitly excludes `USAGE_VOICE_COMMUNICATION` (calls/voice are exactly this category)
 * - injecting "press/release" gestures into another App needs `INJECT_EVENTS`, also a signature permission
 *
 * So the only option is the **acoustic loop**, whose success hinges solely on "how close the source is to the mic":
 *
 * - OK **phone speaker -> phone mic**: a few cm away, unobstructed -> **feasible** (this class's default)
 * - NO **Bluetooth-headset speaker -> headset mic**: speaker faces the ear canal, mic faces outward, separated by the earcup ->
 *   **disproven by measurement** (`HeadsetLoopTest` groups 1/2: loop gain -1.8 / -16.8 dB,
 *   quieter than silence during playback). A2DP and HFP/SCO are independent links; the headset does not interconnect them internally.
 *
 * So `Route.SPEAKER` (`USAGE_MEDIA` + `STREAM_MUSIC` raised to 60%) is **the only working route**;
 * `Route.HEADSET` stays only as "play for yourself to hear" -- **in this mode QQ records silence**.
 *
 * Speaker mode does **no** AEC/NS/AGC processing: that is QQ's recording-side business, and we cannot disable someone else's session.
 *
 * ## Usage posture (more important than the implementation)
 *
 * **QQ must stay in the foreground via the system small window / split screen.** If you switch to this App with Back,
 * QQ goes to the background and pauses mic capture, recording nothing but silence --
 * this is exactly why "the QQ recording has no sound at all" (official tutorials for similar no-root voice changers
 * also mandate small window / split screen, and work only on devices with small-window support such as Xiaomi).
 *
 * ## Interaction shape: **one tap, one play** (no looping)
 *
 * Early versions loop-played for 20 seconds to cover "how long the user holds to talk", an unknown quantity.
 * Measured, that was the wrong design:
 * - looping **cannot align with the user's action** -- QQ only keeps press-to-release,
 *   so the looped extra is pure waste, and it keeps sounding after release;
 * - audio still playing after the user releases gets captured by QQ's next recording (bleed-through);
 * - a white-noise source, very loud.
 *
 * Now: **one tap -> one play -> stop at the end** (this class's [playNow]),
 * timed by the user: press play, hold QQ's talk button, and the audio finishes just before release.
 *
 * This is exactly what comparable products do -- a floating mini-window button, one tap plays it once
 * (see [FloatingPlayService]; the interaction shape is copied, the principle is entirely different).
 *
 * ## Why state is persisted to disk
 *
 * `pendingFile` / `armed` started as plain memory variables. But the accessibility service is launched by the system:
 * user swipes the App away from recents -> process dies -> system rebinds the service -> in the new process both values are
 * initial, producing "switch on but nothing plays". So state lives in `qq_pending.txt`,
 * restored on every service connection via `restore()`.
 */
object VoiceSender {

    /** Audio pending send (the latest successful synthesis result) */
    @Volatile
    var pendingFile: File? = null
        private set

    /** Whether auto send-on-behalf is enabled (master switch) */
    @Volatile
    var armed: Boolean = false

    /** Playback-state callback (UI shows "sending...") */
    @Volatile
    var onState: ((State) -> Unit)? = null

    enum class State { IDLE, PLAYING, DONE, ERROR }

    /** Audio routing mode */
    enum class Route {
        /** Via Bluetooth/wired headset -- measured disproven: the headset mic hears no speaker sound, QQ records silence */
        HEADSET,
        /** Phone-speaker playback -- the only feasible path without Shizuku */
        SPEAKER,
        /** Shizuku + AudioPolicy injection: takes over the target App's mic directly, no speaker playback (added in the test build) */
        INJECT,
    }

    /** Target App package name for injection mode */
    @Volatile
    var injectTarget: String = com.taocrypt.micmask.inject.MicInjector.DEFAULT_TARGET

    /** Current routing mode, speaker playback by default (the only feasible one) */
    @Volatile
    var route: Route = Route.SPEAKER

    /** Output device name actually used by the latest playback (shown in UI; verifies the headset route really was taken) */
    @Volatile
    var lastOutputName: String = ""
        private set

    /** Mic device name the system reported at the latest playback (verifies whether recording switched to the headset mic) */
    @Volatile
    var lastInputName: String = ""
        private set

    /**
     * Whether the latest playback "made no sound at all through the speaker" because a headset was connected.
     *
     * The UI uses this for a prominent warning -- the most likely trap, and the hardest for users to think of themselves.
     */
    @Volatile
    var lastBlockedByHeadset: Boolean = false
        private set

    private const val FILE = "qq_pending.txt"

    /**
     * Target volume ratio for speaker playback.
     *
     * Why not full volume: a wide-open speaker "startles" (users measured 70% still loud),
     * and up close it more easily trips mic/front-end limiting, recording muddy audio.
     * 60% balances "QQ can hear it clearly" against "not blasting ears".
     */
    private const val TARGET_VOLUME_RATIO = 0.60f

    /** Fade-in duration (ms). Avoids full volume on the very first frame. */
    private const val FADE_IN_MS = 350L

    /** Fade-in step interval */
    private const val FADE_STEP_MS = 25L

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mp: MediaPlayer? = null
    private var appCtx: Context? = null

    /** Auto-stop task for loop playback */
    private val stopTask = Runnable { stop() }

    /** Expected stop timestamp in loop mode (UI countdown), 0 = not playing */
    @Volatile
    var loopEndsAt: Long = 0L
        private set

    /** System volume before we raised it; -1 = untouched, nothing to restore */
    private var restoreVolumeTo = -1

    /** Fade-in task */
    private var fadeTask: Runnable? = null

    /**
     * Playback-finished callback (fires once, success or failure).
     *
     * The floating window uses this to switch its button back from "Stop" to "Play", otherwise it stays stuck on "Stop".
     */
    @Volatile
    var onFinished: (() -> Unit)? = null

    /**
     * Bind the Application context and restore persisted state.
     * Entry points: MainViewModel init, QqWatchService.onServiceConnected.
     */
    @Synchronized
    fun bind(ctx: Context) {
        appCtx = ctx.applicationContext
        if (pendingFile == null) restore()
        syncRouteFromPrefs(ctx)
        L.i("VoiceSender bind: armed=$armed pending=${pendingFile?.name} route=$route")
    }

    /** Arm one voice clip for sending (called after successful synthesis) */
    @Synchronized
    fun arm(file: File?) {
        pendingFile = file
        persist()
        L.i("VoiceSender loaded pending voice: ${file?.absolutePath}")
    }

    @Synchronized
    fun clear() {
        pendingFile = null
        persist()
    }

    @Synchronized
    fun setArmedState(v: Boolean) {
        armed = v
        persist()
    }

    @Synchronized
    fun applyRoute(r: Route) {
        route = r
        persist()
        L.i("VoiceSender routing = $r")
    }

    /**
     * Re-derive the route from the settings-page switches.
     * The floating window / accessibility service may be launched by the system while the App UI was never opened;
     * then the in-memory route is still the default SPEAKER -- exactly why "injection on, yet playing out loud" happened.
     */
    fun syncRouteFromPrefs(ctx: Context) {
        val sp = Prefs.main(ctx.applicationContext)
        route = when {
            sp.getBoolean("qqInjectMode", false) -> Route.INJECT
            sp.getBoolean("qqHeadsetMode", false) -> Route.HEADSET
            else -> Route.SPEAKER
        }
        sp.getString("qqInjectTarget", null)?.takeIf { it.isNotBlank() }?.let { injectTarget = it }
        com.taocrypt.micmask.inject.MicInjector.loadScope(sp)
    }

    val ready: Boolean get() = armed && pendingFile != null

    // ------------------------------------------------------------ device probing

    /** Whether an output device counts as a "headset" (Bluetooth/wired/USB, keeps sound at the ear) */
    private fun isHeadsetOut(d: AudioDeviceInfo): Boolean =
        d.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            d.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            d.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            d.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            d.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
            (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                d.type == AudioDeviceInfo.TYPE_BLE_HEADSET)

    /**
     * Whether a usable headset output exists right now (Bluetooth A2DP/SCO, wired, USB).
     *
     * Without a headset the headset route "degrades" to speaker playback (the system falls back to the speaker when no SCO is found),
     * and then AEC comes in to cut the sound -- so the UI must prompt the user to wear the headset first.
     */
    fun hasHeadset(ctx: Context): Boolean = runCatching {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { isHeadsetOut(it) }
    }.getOrDefault(false)

    /** Current headset name (empty string when none), for UI display */
    fun headsetName(ctx: Context): String = runCatching {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return ""
        am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { isHeadsetOut(it) }
            ?.productName?.toString().orEmpty()
    }.getOrDefault("")

    /** Current input (mic) device name -- verifies which mic the recording side actually used */
    fun inputName(ctx: Context): String = runCatching {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return ""
        val bt = am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
                it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                    it.type == AudioDeviceInfo.TYPE_BLE_HEADSET)
        }
        bt?.productName?.toString() ?: tr("Phone mic")
    }.getOrDefault("")

    // ------------------------------------------------------------ persistence

    private fun stateFile(): File? = appCtx?.getExternalFilesDir(null)?.let { File(it, FILE) }

    private fun persist() {
        val f = stateFile() ?: return
        runCatching {
            f.writeText(
                (if (armed) "1" else "0") + "\n" + (pendingFile?.absolutePath ?: "") +
                    "\n" + route.name
            )
        }.onFailure { L.w("VoiceSender failed to write state: ${it.message}") }
    }

    private fun restore() {
        val f = stateFile() ?: return
        val txt = runCatching { f.readText() }.getOrNull() ?: return
        val lines = txt.split("\n")
        armed = lines.getOrNull(0)?.trim() == "1"
        val p = lines.getOrNull(1)?.trim().orEmpty()
        pendingFile = if (p.isNotEmpty()) File(p).takeIf { it.exists() } else null
        lines.getOrNull(2)?.trim()?.let { r ->
            Route.entries.firstOrNull { it.name == r }?.let { route = it }
        }
    }

    // ------------------------------------------------------------ playback

    /**
     * **Play once and stop** (main entry).
     *
     * Usage: tap once -> immediately hold QQ's talk button -> it gets recorded -> release to send.
     * [onFinished] fires when the audio ends; the floating window switches its button back to "Play".
     */
    @Synchronized
    fun playNow(ctx: Context): Boolean = start(ctx, loop = false, seconds = 0)

    /**
     * Loop-play out of the speaker for `seconds` seconds, then auto-stop.
     *
     * The main interaction **no longer uses this** (looping was explicitly removed at the user's request; see class KDoc).
     * Kept for one scenario only: when the accessibility service auto-triggers, the user may not have switched to QQ yet
     * and needs a few more seconds of sound to press-and-talk in time. Manual operation always goes through [playNow].
     */
    @Synchronized
    fun playLoop(ctx: Context, seconds: Int): Boolean = start(ctx, loop = true, seconds = seconds)

    private fun start(ctx: Context, loop: Boolean, seconds: Int): Boolean {
        appCtx = ctx.applicationContext
        val f = pendingFile
        if (f == null) {
            L.w("VoiceSender no pending voice to send")
            onState?.invoke(State.ERROR)
            return false
        }
        if (!f.exists()) {
            L.w("VoiceSender pending voice no longer exists: ${f.absolutePath}")
            onState?.invoke(State.ERROR)
            return false
        }

        stopInternal()

        syncRouteFromPrefs(ctx)
        L.i("VoiceSender start route=$route target=$injectTarget")
        if (route == Route.INJECT) return startInject(ctx, f)

        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
        val hasHs = hasHeadset(ctx)
        val useHeadset = route == Route.HEADSET

        // Volume policy: speaker playback is not maxed, only raised to 60%, restored after playback.
        // The headset route never touches volume (headsets are already loud enough; maxing them blasts ears).
        var savedVolume = -1
        if (!useHeadset && am != null) {
            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
            val before = am.getStreamVolume(AudioManager.STREAM_MUSIC)
            val target = (maxVol * TARGET_VOLUME_RATIO).toInt().coerceIn(1, maxVol)
            // Raise volume only when "current is below target"; if the user already turned it up, respect that
            if (before < target) {
                savedVolume = before
                runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0) }
                L.i("VoiceSender[loudspeaker] volume $before -> $target / $maxVol (${(TARGET_VOLUME_RATIO * 100).toInt()}%, restored after playback)")
            } else {
                L.i("VoiceSender[loudspeaker] volume $before / $maxVol already >= target $target, keeping as is")
            }
        }
        restoreVolumeTo = savedVolume

        val usage = if (useHeadset) {
            AudioAttributes.USAGE_VOICE_COMMUNICATION
        } else {
            AudioAttributes.USAGE_MEDIA
        }
        L.i(
            "VoiceSender started: route=$route usage=$usage headset=${if (hasHs) "present(" + headsetName(ctx) + ")" else "none!"} " +
                "input=${inputName(ctx)}"
        )
        if (useHeadset && !hasHs) {
            L.w("VoiceSender ⚠️ headset route selected but no headset present → sound will play from the loudspeaker and be suppressed by QQ's AEC")
        }
        // Most common "it does nothing" cause in speaker mode: a Bluetooth headset is still connected.
        // STREAM_MUSIC then routes to bt_a2dp: sound goes into the headset, not the air -> the phone mic hears nothing.
        // What the user sees is "it played, but QQ has no sound", and almost never connects it to the still-on Bluetooth.
        var btBlocking = false
        if (!useHeadset && hasHs) {
            // Only "the headset stole the MUSIC stream" counts as blocking; wired/USB steal it too
            btBlocking = true
            L.w(
                "VoiceSender ⚠️⚠️ headset currently connected (" + headsetName(ctx) + "), " +
                    "loudspeaker playback will be routed to the headset instead of the speaker — the phone mic hears nothing and QQ records silence. " +
                    "Disconnect Bluetooth or unplug the headset and retry."
            )
        }

        return try {
            val p = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(usage)
                        .setContentType(
                            if (useHeadset) AudioAttributes.CONTENT_TYPE_SPEECH
                            else AudioAttributes.CONTENT_TYPE_MUSIC
                        )
                        .build()
                )
                setDataSource(f.absolutePath)
                isLooping = loop
                setOnCompletionListener {
                    L.i("VoiceSender playback finished")
                    if (!loop) {
                        loopEndsAt = 0L
                        restoreVolume()
                        onState?.invoke(State.DONE)
                        onFinished?.invoke()
                    }
                }
                setOnErrorListener { _, what, extra ->
                    L.e("VoiceSender playback failed what=$what extra=$extra")
                    loopEndsAt = 0L
                    restoreVolume()
                    onState?.invoke(State.ERROR)
                    onFinished?.invoke()
                    true
                }
                setVolume(0f, 0f)
                prepare()
                start()
            }
            mp = p
            fadeIn(p)

            // Record the actual output device (verify the headset route really was taken, not the speaker).
            // Calling getRoutedDevice() right after start() often returns null --
            // the audio path is not built yet. So poll briefly and stop once known.
            lastInputName = inputName(ctx)
            lastOutputName = tr("Unknown")
            lastBlockedByHeadset = btBlocking
            mainHandler.post(object : Runnable {
                var tries = 0
                override fun run() {
                    val n = if (android.os.Build.VERSION.SDK_INT >= 28) runCatching { p.getRoutedDevice()?.productName?.toString() }.getOrNull() else null
                    if (!n.isNullOrEmpty()) {
                        lastOutputName = n
                        L.i("VoiceSender resolved actual output device: $n")
                        return
                    }
                    if (tries++ < 12) mainHandler.postDelayed(this, 150)
                    else L.w("VoiceSender getRoutedDevice() always empty, cannot confirm output device")
                }
            })

            // Explicitly disable system effects (AEC / denoise / auto gain),
            // otherwise the system may cut our own played sound a second time, making the headset route pointless
            val fxInfo = if (useHeadset) disableEffects(p.audioSessionId) else tr("Not handled in speaker mode")

            L.i("VoiceSender actual output=${lastOutputName} input=${lastInputName} effects=$fxInfo")

            if (loop && seconds > 0) {
                loopEndsAt = System.currentTimeMillis() + seconds * 1000L
                mainHandler.removeCallbacks(stopTask)
                mainHandler.postDelayed(stopTask, seconds * 1000L)
                L.i("VoiceSender started looping loudspeaker playback: ${f.name}, auto-stops after ${seconds} seconds")
            } else {
                loopEndsAt = 0L
                L.i("VoiceSender started loudspeaker playback: ${f.name}")
            }
            onState?.invoke(State.PLAYING)
            true
        } catch (t: Throwable) {
            L.e("VoiceSender playback exception", t)
            loopEndsAt = 0L
            restoreVolume()
            onState?.invoke(State.ERROR)
            onFinished?.invoke()
            false
        }
    }

    /**
     * Disable AEC / NS / AGC on **this App's own playback path**.
     *
     * ## Why not "iterate session effects"
     *
     * In `android.jar`, `AudioEffect` is a public stub trimmed of @hide parts:
     * `queryEffects()/getDescriptor()/setEnabled()` exist,
     * but `AudioEffect.create(...)`, `AudioEffect.EFFECT_TYPE_NULL`,
     * `Equalizer.numberOfEffects/getEffect` are all @hide and fail compilation with
     * `Unresolved reference` -- so that route is dead.
     *
     * ## The public equivalent
     *
     * Android provides three public factory classes; what `create(sessionId)` returns can be `setEnabled(false)` directly:
     * ```
     * AcousticEchoCanceler.create(id)
     * NoiseSuppressor.create(id)
     * AutomaticGainControl.create(id)
     * ```
     *
     * **Semantic boundary (important, do not misunderstand)**: `create(sessionId)` works only on
     * sessions *we own* -- passing someone else's session returns `null`.
     * Here we pass our own `MediaPlayer`'s `audioSessionId`, which is legitimate.
     * In other words this only guarantees **our playback path is clean**;
     * it cannot disable the AEC QQ itself attaches on QQ's recording path -- that belongs to QQ's session.
     *
     * On the headset route AEC should not be active anyway (AEC is designed for "speaker -> mic",
     * and a headset has no such acoustic loop); this step guards against OEM ROMs attaching effects purely by usage.
     *
     * Returns something like `"AEC=off/none NS=none AGC=none"`, logged for diagnosis.
     */
    private fun disableEffects(sessionId: Int): String {
        if (sessionId == AudioManager.ERROR) return tr("Invalid session")
        val parts = ArrayList<String>(3)

        fun off(name: String, created: AudioEffect?) {
            if (created == null) {
                parts.add(tr("{0}=none", name))
                return
            }
            val r = runCatching {
                created.setEnabled(false)
                created.release()
                true
            }.getOrDefault(false)
            parts.add(if (r) tr("{0}=off", name) else tr("{0}=failed", name))
        }

        off("AEC", runCatching { AcousticEchoCanceler.create(sessionId) }.getOrNull())
        off("NS", runCatching { NoiseSuppressor.create(sessionId) }.getOrNull())
        off("AGC", runCatching { AutomaticGainControl.create(sessionId) }.getOrNull())

        val s = parts.joinToString(" ")
        L.i("VoiceSender effects processing: $s (session=$sessionId)")
        return s
    }

    /** Whether this device supports these three effect types (varies widely by ROM; used for UI hints) */
    fun effectSupport(): String {
        val aec = runCatching { AcousticEchoCanceler.isAvailable() }.getOrDefault(false)
        val ns = runCatching { NoiseSuppressor.isAvailable() }.getOrDefault(false)
        val agc = runCatching { AutomaticGainControl.isAvailable() }.getOrDefault(false)
        return "AEC=${if (aec) tr("supported") else tr("unsupported")} NS=${if (ns) tr("supported") else tr("unsupported")} " +
            "AGC=${if (agc) tr("supported") else tr("unsupported")}"
    }

    /** Injection mode: hand off to MicInjector, mapping its states back to onState / onFinished */
    private fun startInject(ctx: Context, f: File): Boolean {
        val inj = com.taocrypt.micmask.inject.MicInjector
        lastOutputName = if (com.taocrypt.micmask.inject.MicInjector.scopeAuto) tr("Inject → Auto-detect") else tr("Inject → {0}", injectTarget)
        lastBlockedByHeadset = false
        inj.onPhase = { p, msg ->
            injectMessage = msg
            when (p) {
                com.taocrypt.micmask.inject.MicInjector.Phase.CONNECTING, com.taocrypt.micmask.inject.MicInjector.Phase.WAITING, com.taocrypt.micmask.inject.MicInjector.Phase.PLAYING -> onState?.invoke(State.PLAYING)
                com.taocrypt.micmask.inject.MicInjector.Phase.IDLE, com.taocrypt.micmask.inject.MicInjector.Phase.TAIL, com.taocrypt.micmask.inject.MicInjector.Phase.LIVE -> { onState?.invoke(State.DONE); onFinished?.invoke() }
                com.taocrypt.micmask.inject.MicInjector.Phase.ERROR -> { onState?.invoke(State.ERROR); onFinished?.invoke() }
            }
        }
        inj.inject(ctx, f, injectTarget)
        onState?.invoke(State.PLAYING)
        return true
    }

    /** Latest injection-mode status text (shown in UI) */
    @Volatile
    var injectMessage: String = ""

    @Synchronized
    fun stop() {
        if (route == Route.INJECT) com.taocrypt.micmask.inject.MicInjector.stop()
        stopInternal()
        L.i("VoiceSender stopped")
    }

    private fun stopInternal() {
        mainHandler.removeCallbacks(stopTask)
        loopEndsAt = 0L
        fadeTask?.let { mainHandler.removeCallbacks(it) }
        fadeTask = null
        try { mp?.stop() } catch (_: Exception) {}
        try { mp?.release() } catch (_: Exception) {}
        mp = null
        restoreVolume()
        onState?.invoke(State.IDLE)
    }

    /**
     * Ramp volume smoothly from 0 to 1 (about [FADE_IN_MS] ms).
     *
     * setVolume(1f,1f) directly hits full amplitude on the first sample -- heard as a sudden "pop",
     * in the user's words "very startling". Ramping in 25 ms steps sounds natural.
     *
     * Steps = FADE_IN_MS / FADE_STEP_MS (14 steps total, about 1/14 volume each).
     */
    private fun fadeIn(p: MediaPlayer) {
        val steps = (FADE_IN_MS / FADE_STEP_MS).toInt().coerceAtLeast(1)
        var i = 0
        lateinit var task: Runnable
        task = Runnable {
            if (mp !== p) return@Runnable          // already replaced/stopped
            i++
            val v = (i.toFloat() / steps).coerceIn(0f, 1f)
            runCatching { p.setVolume(v, v) }
            if (i < steps) mainHandler.postDelayed(task, FADE_STEP_MS)
            else fadeTask = null
        }
        fadeTask = task
        mainHandler.postDelayed(task, FADE_STEP_MS)
    }

    /** Restore the system volume raised before playback (no-op if never raised) */
    private fun restoreVolume() {
        val v = restoreVolumeTo
        restoreVolumeTo = -1
        if (v < 0) return
        val am = appCtx?.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
        runCatching { am.setStreamVolume(AudioManager.STREAM_MUSIC, v, 0) }
        L.i("VoiceSender[loudspeaker] volume restored to $v")
    }

    val isPlaying: Boolean
        get() = if (route == Route.INJECT) com.taocrypt.micmask.inject.MicInjector.active
        else runCatching { mp?.isPlaying == true }.getOrDefault(false)

    /** Remaining loop seconds (0 when not playing) */
    val loopLeftSec: Int
        get() {
            val e = loopEndsAt
            if (e == 0L) return 0
            return ((e - System.currentTimeMillis()) / 1000L).toInt().coerceAtLeast(0)
        }
}
