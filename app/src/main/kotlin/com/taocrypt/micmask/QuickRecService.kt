package com.taocrypt.micmask

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.PixelFormat
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.MediaRecorder
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.Toast
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.taocrypt.micmask.ui2.MicMaskTheme
import kotlinx.coroutines.flow.MutableStateFlow
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.abs

/**
 * Quick recording (feat/meanvc2 P3): a draggable system floating window (start / stop / timer / done / close); hands the finished WAV back to the caller.
 * Reusable: voice extraction, sound-pack "add effect", and local-audio "import" all use it; [QuickRec.target] distinguishes callers, results go to MainViewModel via [QuickRec.result].
 *
 * Recording sources:
 *  - Microphone: app-process AudioRecord (MIC), 48 kHz mono 16-bit;
 *  - Other apps' currently playing audio (Android 10+): MediaProjection + AudioPlaybackCaptureConfiguration (media / game / unknown usages),
 *    requires user consent to the "screen recording" authorization (audio only, no screen capture). For capture-forbidden apps (allowAudioPlaybackCapture=false / setAllowedCapturePolicy,
 *    call usages other than MEDIA/GAME/UNKNOWN; measured Douyin is such a case) what is recorded is all zeros: 3 seconds of continuous silence shows an error-colored prompt on the floating window with a "switch to microphone" button,
 *    and when the whole recording is silence it is not handed back ("done" hidden, only "re-record" and "switch to microphone" remain). Tapping "switch to microphone" [switchToMic]: discards this segment, releases MediaProjection,
 *    switches the recording source to the microphone, returns to the ready-to-record state (does not auto-start).
 *    Start / stop logs the currently playing audio (usage / contentType / capture policy). Records stereo and writes mono to disk. Android 9 and below: microphone only.
 * Foreground service types: microphone = microphone, system audio = mediaProjection (since Android 14 MediaProjection requires already being such a foreground service).
 * Floating-window permission reuses [FloatingPlayService.canDraw] (OverlayPerm three-way judgement).
 *
 * UI: ComposeView + the same Miuix theme as the app ([MicMaskTheme]: light/dark / dynamic color / primary color / pure black following the "appearance" setting),
 * Miuix Card / Text / Button + Material Icons Outlined; a Service has no Activity, so [OverlayOwner] provides lifecycle and state saving for the view tree.
 * Dragging is handled by the outer [DragFrame]: movement past touch slop after pressing intercepts into a drag, so tapping buttons never mistriggers.
 */
class QuickRecService : Service() {
    companion object {
        private const val EXTRA_SRC = "src"
        private const val EXTRA_TARGET = "target"
        private const val EXTRA_CODE = "code"
        private const val EXTRA_DATA = "data"
        private const val ACTION_CLOSE = "com.taocrypt.micmask.action.QUICKREC_CLOSE"
        private const val CH_ID = "micmask_quickrec"
        private const val CH_NAME = "Quick recording"
        private const val NOTI_ID = 0xA772
        const val SR = 48000
        /** At most 5 minutes */
        const val MAX_MS = 5 * 60_000L
        /** At least 1 second to finish */
        const val MIN_MS = 1000L

        @Volatile var running = false; private set

        /** Start the floating window. [src] 0 microphone / 1 other apps' audio (requires [code]/[data] = screen-recording authorization result) */
        fun start(ctx: Context, target: String, src: Int, code: Int = 0, data: Intent? = null) {
            val i = Intent(ctx, QuickRecService::class.java).putExtra(EXTRA_TARGET, target).putExtra(EXTRA_SRC, src)
            if (data != null) i.putExtra(EXTRA_CODE, code).putExtra(EXTRA_DATA, data)
            runCatching { ctx.startForegroundService(i) }.onFailure { L.w("Quick record: start failed ${it.message}"); Toast.makeText(ctx, tr("Could not start quick recording: {0}", it.message ?: ""), Toast.LENGTH_LONG).show() }
        }
    }

    private val h = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var root: View? = null
    private var owner: OverlayOwner? = null

    // Floating-window UI state (main thread only, Compose recomposes automatically)
    /** 0 not started / 1 recording / 2 stopped */
    private var phase by mutableIntStateOf(0)
    private var timeText by mutableStateOf("00:00")
    private var hintText by mutableStateOf("")
    /** Hint row in warning color (silence / too short / start failure) */
    private var hintWarn by mutableStateOf(false)
    private var doneOk by mutableStateOf(false)
    /** Recorded silence from other apps (3 continuous seconds while recording / whole-segment peak 0 after stopping): show the "switch to microphone" button */
    private var canSwitch by mutableStateOf(false)

    private var target = ""
    /** 0 microphone / 1 other apps' audio; Compose state (the title row follows), main thread only */
    private var src by mutableIntStateOf(0)
    private var projection: MediaProjection? = null
    @Volatile private var recording = false
    @Volatile private var recMs = 0L
    @Volatile private var peak = 0
    @Volatile private var silentMs = 0L
    /** Channel count of this recording (system audio recorded stereo then mixed to mono on disk; microphone mono) */
    private var recCh = 1
    /** Audio playing at recording start (usage / contentType / capture policy), logged with the peak at stop time, to locate "all-zero recording" */
    private var playingAtStart = ""
    /** Continuous-silence prompt already logged (once per recording) */
    private var silentLogged = false
    private var th: Thread? = null
    private var out: File? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() { super.onCreate(); L.init(applicationContext); I18n.init(applicationContext); running = true }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_CLOSE) { close(false); return START_NOT_STICKY }
        if (root != null) { Toast.makeText(this, tr("The quick recording window is already open"), Toast.LENGTH_SHORT).show(); return START_NOT_STICKY }
        target = intent?.getStringExtra(EXTRA_TARGET) ?: ""
        src = intent?.getIntExtra(EXTRA_SRC, 0) ?: 0
        if (src == 1 && Build.VERSION.SDK_INT < 29) src = 0
        try { startFg() } catch (t: Throwable) {
            L.e("Quick record: foreground service start failed", t); Toast.makeText(this, tr("Could not start quick recording: {0}", t.message ?: ""), Toast.LENGTH_LONG).show(); stopSelf(); return START_NOT_STICKY
        }
        if (src == 1) {
            val code = intent?.getIntExtra(EXTRA_CODE, 0) ?: 0
            @Suppress("DEPRECATION") val data: Intent? = intent?.getParcelableExtra(EXTRA_DATA)
            projection = runCatching {
                (getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).getMediaProjection(code, data!!)
            }.onFailure { L.e("Quick record: cannot get MediaProjection", it) }.getOrNull()
            if (projection == null) { Toast.makeText(this, tr("Recording permission was not granted; can't record other apps' audio"), Toast.LENGTH_LONG).show(); close(false); return START_NOT_STICKY }
            projection?.registerCallback(object : MediaProjection.Callback() {
                override fun onStop() { L.i("Quick record: MediaProjection stopped by the system"); h.post { if (recording) stopRec() } }
            }, h)
        }
        if (!FloatingPlayService.canDraw(this, "Quick recording")) {
            Toast.makeText(this, tr("Please grant the \"Display over other apps\" permission first"), Toast.LENGTH_LONG).show(); close(false); return START_NOT_STICKY
        }
        addWindow()
        L.i("Quick record: floating window shown (caller $target, recording source ${if (src == 1) "other apps' audio" else "microphone"})")
        return START_NOT_STICKY
    }

    private fun startFg() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.createNotificationChannel(NotificationChannel(CH_ID, tr(CH_NAME), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val close = PendingIntent.getService(this, 2, Intent(this, QuickRecService::class.java).setAction(ACTION_CLOSE), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CH_ID).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tr("Quick recording window is open"))
            .setContentText(if (src == 1) tr("Recording audio other apps are playing; tap \"Done\" to return to MicMask") else tr("Recording the microphone; tap \"Done\" to return to MicMask"))
            .addAction(Notification.Action.Builder(null, tr("Close"), close).build())
            .setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) {
            // Recording system audio also needs RECORD_AUDIO; declare microphone together
            val type = if (src == 1) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
            startForeground(NOTI_ID, n, type)
        } else startForeground(NOTI_ID, n)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun addWindow() {
        val w = getSystemService(Context.WINDOW_SERVICE) as WindowManager; wm = w
        phase = 0; timeText = "00:00"; hintText = tr("Tap \"Start\" to record"); hintWarn = false; doneOk = false; canSwitch = false
        val p = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL, PixelFormat.TRANSLUCENT).apply {
            gravity = Gravity.TOP or Gravity.START
            val sp = Prefs.main(applicationContext); x = sp.getInt("qrec_x", dp(24)); y = sp.getInt("qrec_y", dp(200))
        }
        val o = OverlayOwner().also { it.create() }; owner = o
        val frame = DragFrame(this, w, p)
        frame.setViewTreeLifecycleOwner(o); frame.setViewTreeSavedStateRegistryOwner(o); frame.setViewTreeViewModelStoreOwner(o)
        frame.addView(ComposeView(this).apply { setContent { MicMaskTheme(this@QuickRecService) { Panel() } } },
            FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        runCatching { w.addView(frame, p) }.onFailure {
            L.e("Quick record: failed to add the floating window", it); Toast.makeText(this, tr("Failed to add floating window: {0}", it.message), Toast.LENGTH_LONG).show(); close(false); return
        }
        root = frame
    }

    /** Outer container: movement past touch slop intercepts as a drag (child buttons receive CANCEL, no mistaps), release remembers position */
    @SuppressLint("ViewConstructor")
    private inner class DragFrame(ctx: Context, val w: WindowManager, val p: WindowManager.LayoutParams) : FrameLayout(ctx) {
        private val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        private var dx = 0f; private var dy = 0f; private var sx = 0; private var sy = 0; private var dragging = false
        override fun onInterceptTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = p.x; sy = p.y; dragging = false }
                MotionEvent.ACTION_MOVE -> if (!dragging && (abs(e.rawX - dx) > slop || abs(e.rawY - dy) > slop)) dragging = true
            }
            return dragging
        }
        @SuppressLint("ClickableViewAccessibility")
        override fun onTouchEvent(e: MotionEvent): Boolean {
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { dx = e.rawX; dy = e.rawY; sx = p.x; sy = p.y }
                MotionEvent.ACTION_MOVE -> { dragging = true; p.x = sx + (e.rawX - dx).toInt(); p.y = sy + (e.rawY - dy).toInt(); runCatching { w.updateViewLayout(this, p) } }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (dragging) Prefs.main(applicationContext).edit().putInt("qrec_x", p.x).putInt("qrec_y", p.y).apply()
                    dragging = false
                }
            }
            return true
        }
    }

    /** Floating-window content: Miuix card consistent with the app */
    @Composable
    private fun Panel() {
        val cs = MiuixTheme.colorScheme
        val shape = RoundedCornerShape(16.dp)
        val summary = cs.onSurfaceVariantSummary
        val recRed = Color(0xFFE5484D)
        // Leave 8dp margin outside for the shadow
        Box(Modifier.padding(8.dp)) {
            Card(Modifier.width(232.dp).shadow(6.dp, shape).border(0.5.dp, cs.dividerLine, shape), cornerRadius = 16.dp,
                insideMargin = PaddingValues(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 12.dp)) {
                // Title row: recording dot + source + close
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    if (phase == 1) {
                        val t = rememberInfiniteTransition(label = "dot")
                        val a by t.animateFloat(1f, 0.25f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "dotA")
                        Box(Modifier.size(8.dp).alpha(a).clip(CircleShape).background(recRed))
                        Spacer(Modifier.width(6.dp))
                    }
                    Text(if (src == 1) tr("Other apps' audio") else tr("Record microphone"), Modifier.weight(1f), fontSize = 13.sp, color = summary, maxLines = 1)
                    IconButton(onClick = { close(false) }, minWidth = 36.dp, minHeight = 36.dp) {
                        Icon(Icons.Outlined.Close, tr("Close"), Modifier.size(18.dp), tint = summary)
                    }
                }
                PanelBody {
                    Text(timeText, Modifier.fillMaxWidth(), fontSize = 30.sp, fontWeight = FontWeight.Medium, textAlign = TextAlign.Center,
                        color = if (phase == 1) cs.primary else cs.onSurface,
                        style = MiuixTheme.textStyles.main.copy(fontFeatureSettings = "tnum"))
                    Text(hintText, Modifier.fillMaxWidth().padding(top = 2.dp), fontSize = 12.sp, lineHeight = 16.sp, textAlign = TextAlign.Center,
                        color = if (hintWarn) cs.error else summary)
                    // Recorded silence from other apps: secondary button under the hint row, "switch to microphone"
                    if (canSwitch && src == 1) {
                        PanelBtn(Icons.Outlined.Mic, tr("Switch to microphone"), false, true, Modifier.fillMaxWidth().padding(top = 8.dp)) { switchToMic() }
                    }
                    Row(Modifier.fillMaxWidth().padding(top = if (canSwitch && src == 1) 8.dp else 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val recPrimary = phase != 2 || !doneOk
                        when (phase) {
                            1 -> PanelBtn(Icons.Outlined.Stop, tr("Stop"), true, true, Modifier.weight(1f)) { stopRec() }
                            2 -> PanelBtn(Icons.Outlined.Refresh, tr("Re-record"), recPrimary, true, Modifier.weight(1f)) { startRec() }
                            else -> PanelBtn(Icons.Outlined.Mic, tr("Start"), true, true, Modifier.weight(1f)) { startRec() }
                        }
                        // Other-app recording stopped and all silence: no "done", only "re-record" and the "switch to microphone" above
                        if (!(phase == 2 && canSwitch && src == 1))
                            PanelBtn(Icons.Outlined.Check, tr("Done"), phase == 2 && doneOk, doneOk && phase != 1, Modifier.weight(1f)) { finish() }
                    }
                }
            }
        }
    }

    /** Margin on the right aligning with the title-row close button (card end padding is only 6dp, content area topped up to 14dp) */
    @Composable
    private fun PanelBody(content: @Composable () -> Unit) {
        androidx.compose.foundation.layout.Column(Modifier.fillMaxWidth().padding(end = 8.dp)) { content() }
    }

    @Composable
    private fun PanelBtn(icon: ImageVector, text: String, primary: Boolean, enabled: Boolean, modifier: Modifier, onClick: () -> Unit) {
        val colors = if (primary) ButtonDefaults.buttonColorsPrimary() else ButtonDefaults.buttonColors()
        Button(onClick = onClick, modifier = modifier, enabled = enabled, colors = colors, minWidth = 0.dp, minHeight = 38.dp,
            insideMargin = PaddingValues(horizontal = 10.dp, vertical = 8.dp)) {
            val fg = when {
                !enabled -> if (primary) MiuixTheme.colorScheme.disabledOnPrimaryButton else MiuixTheme.colorScheme.disabledOnSecondaryVariant
                primary -> MiuixTheme.colorScheme.onPrimary
                else -> MiuixTheme.colorScheme.onSecondaryVariant
            }
            Icon(icon, null, Modifier.size(18.dp), tint = fg)
            Spacer(Modifier.width(4.dp))
            Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = fg, maxLines = 1)
        }
    }

    /**
     * Record system audio (MediaProjection): only USAGE_MEDIA / GAME / UNKNOWN can match -- the system allows AudioPlaybackCapture only these three usages,
     * other usages (calls, alarms, notifications, navigation, assistants, etc.) are never captured even with addMatchingUsage (and some system versions throw IllegalArgumentException directly), so do not expand.
     * Channels: system audio is recorded stereo (consistent with mainstream implementations like scrcpy, avoiding submix mono compatibility issues on individual ROMs), mixed to mono on disk after reading; on failure fall back to mono.
     */
    @SuppressLint("MissingPermission")
    private fun buildRecord(ch: Int): AudioRecord {
        val mask = if (ch == 2) AudioFormat.CHANNEL_IN_STEREO else AudioFormat.CHANNEL_IN_MONO
        val fmt = AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(SR).setChannelMask(mask).build()
        val min = AudioRecord.getMinBufferSize(SR, mask, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(SR / 5 * ch)
        val b = AudioRecord.Builder().setAudioFormat(fmt).setBufferSizeInBytes(min * 2)
        val pj = projection
        if (src == 1 && pj != null && Build.VERSION.SDK_INT >= 29) {
            b.setAudioPlaybackCaptureConfig(AudioPlaybackCaptureConfiguration.Builder(pj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA).addMatchingUsage(AudioAttributes.USAGE_GAME).addMatchingUsage(AudioAttributes.USAGE_UNKNOWN).build())
        } else b.setAudioSource(MediaRecorder.AudioSource.MIC)
        return b.build()
    }

    /** System audio: try stereo first, fall back to mono when it cannot be created / uninitialized; microphone directly mono */
    private fun openRecord(): AudioRecord {
        if (src == 1) {
            val st = runCatching { buildRecord(2) }.onFailure { L.w("Quick record: stereo AudioRecord creation failed (${it.message}), falling back to mono") }.getOrNull()
            if (st != null && st.state == AudioRecord.STATE_INITIALIZED) { recCh = 2; return st }
            st?.release()
        }
        recCh = 1
        return buildRecord(1)
    }

    /** Currently playing audio: usage / contentType / capture policy (non-system apps get an anonymized copy, no package name, but attributes remain) */
    private fun playingDesc(): String = runCatching {
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val l = am.activePlaybackConfigurations
        if (l.isEmpty()) "None" else l.joinToString("; ") { c ->
            val a = c.audioAttributes
            val cap = if (Build.VERSION.SDK_INT >= 29) when (a.allowedCapturePolicy) {
                AudioAttributes.ALLOW_CAPTURE_BY_ALL -> "Capture allowed"
                AudioAttributes.ALLOW_CAPTURE_BY_SYSTEM -> "Capturable by system only"
                AudioAttributes.ALLOW_CAPTURE_BY_NONE -> "Capture prohibited"
                else -> "Capture policy ${a.allowedCapturePolicy}"
            } else "-"
            "usage=${usageName(a.usage)} content=${a.contentType} $cap"
        }
    }.getOrElse { "Read failed: ${it.message}" }

    private fun usageName(u: Int): String = when (u) {
        AudioAttributes.USAGE_UNKNOWN -> "UNKNOWN"; AudioAttributes.USAGE_MEDIA -> "MEDIA"; AudioAttributes.USAGE_GAME -> "GAME"
        AudioAttributes.USAGE_VOICE_COMMUNICATION -> "VOICE_COMMUNICATION"; AudioAttributes.USAGE_VOICE_COMMUNICATION_SIGNALLING -> "VOICE_COMM_SIGNALLING"
        AudioAttributes.USAGE_ALARM -> "ALARM"; AudioAttributes.USAGE_NOTIFICATION -> "NOTIFICATION"; AudioAttributes.USAGE_NOTIFICATION_RINGTONE -> "RINGTONE"
        AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY -> "ACCESSIBILITY"; AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE -> "NAVIGATION"
        AudioAttributes.USAGE_ASSISTANCE_SONIFICATION -> "SONIFICATION"; AudioAttributes.USAGE_ASSISTANT -> "ASSISTANT"
        else -> u.toString()
    }

    private fun startRec() {
        if (recording) return
        val rec = runCatching { openRecord() }.getOrElse { L.e("Quick record: AudioRecord creation failed", it); hintText = tr("Recording failed to start: {0}", it.message ?: ""); hintWarn = true; return }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); hintText = tr("Recording failed to start: the microphone may be in use"); hintWarn = true; return }
        val dir = File(cacheDir, "quickrec").apply { mkdirs(); listFiles()?.forEach { if (System.currentTimeMillis() - it.lastModified() > 86_400_000L) it.delete() } }
        val f = File(dir, tr("Quick recording") + " " + java.text.SimpleDateFormat("MMdd-HHmmss", java.util.Locale.ROOT).format(java.util.Date()) + ".wav")
        out = f; recMs = 0; peak = 0; silentMs = 0; silentLogged = false; recording = true
        val ch = recCh
        playingAtStart = if (src == 1) playingDesc() else ""
        phase = 1; doneOk = false; canSwitch = false; timeText = "00:00"; hintWarn = false
        hintText = if (src == 1) tr("Recording other apps' audio…") else tr("Recording microphone…")
        th = Thread({
            var bytes = 0L
            try {
                RandomAccessFile(f, "rw").use { raf ->
                    raf.setLength(0); raf.write(ByteArray(44))
                    // Read 20 ms each time; stereo buf is frame-interleaved (L R L R...), mixed to mono before writing to disk
                    val buf = ShortArray(SR / 50 * ch); val bb = ByteArray(SR / 50 * 2)
                    rec.startRecording()
                    while (recording && recMs < MAX_MS) {
                        val got = rec.read(buf, 0, buf.size)
                        if (got <= 0) { if (got < 0) { L.w("Quick record: read=$got"); break }; continue }
                        val n = got / ch
                        if (n == 0) continue
                        var pk = 0
                        for (i in 0 until n) {
                            val s = if (ch == 2) {
                                val l = buf[2 * i].toInt(); val r = buf[2 * i + 1].toInt()
                                val al = abs(l); val ar = abs(r); if (al > pk) pk = al; if (ar > pk) pk = ar
                                (l + r) shr 1
                            } else buf[i].toInt().also { val a = abs(it); if (a > pk) pk = a }
                            bb[2 * i] = (s and 0xff).toByte(); bb[2 * i + 1] = ((s shr 8) and 0xff).toByte()
                        }
                        raf.write(bb, 0, n * 2); bytes += n * 2
                        if (pk > peak) peak = pk
                        silentMs = if (pk < 4) silentMs + n * 1000L / SR else 0
                        recMs = bytes / 2 * 1000 / SR
                    }
                    wavHeader(raf, bytes)
                }
            } catch (t: Throwable) { L.e("Quick record: recording thread error", t) }
            finally { runCatching { rec.stop() }; rec.release() }
            if (recMs >= MAX_MS) h.post { if (recording) stopRec() }
        }, "quickrec").apply { start() }
        tick()
        L.i("Quick record: start recording → ${f.name} (${if (src == 1) "other apps' audio" else "microphone"}, ${SR / 1000}k ${if (ch == 2) "stereo→mono" else "mono"})")
        if (src == 1) L.i("Quick record: playing at start: $playingAtStart")
    }

    /** Backfill the 44-byte WAV header (PCM 16-bit mono [SR]) */
    private fun wavHeader(raf: RandomAccessFile, pcm: Long) {
        val b = java.nio.ByteBuffer.allocate(44).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()); b.putInt((36 + pcm).toInt()); b.put("WAVEfmt ".toByteArray()); b.putInt(16)
        b.putShort(1); b.putShort(1); b.putInt(SR); b.putInt(SR * 2); b.putShort(2); b.putShort(16)
        b.put("data".toByteArray()); b.putInt(pcm.toInt())
        raf.seek(0); raf.write(b.array())
    }

    private fun tick() {
        if (!recording) return
        val s = recMs / 1000
        timeText = "%02d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
        // 3 continuous seconds of full silence (20 ms per block, peaks all < 4) -> hint row in error color
        if (src == 1 && silentMs >= 3000) {
            hintText = tr("No sound captured: apps like Douyin/TikTok block recording. Switch to the microphone instead"); hintWarn = true; canSwitch = true
            if (!silentLogged) { silentLogged = true; L.w("Quick record: ${silentMs}ms of consecutive silence, currently playing: ${playingDesc()}") }
        }
        else if (src == 1) { hintText = tr("Recording other apps' audio…"); hintWarn = false; canSwitch = false }
        h.postDelayed({ tick() }, 200)
    }

    private fun stopRec() {
        if (!recording) return
        recording = false
        runCatching { th?.join(1500) }; th = null
        val ok = recMs >= MIN_MS
        // Other-app recording entirely silent (peak < 4, measured 0 when capture is forbidden): cannot finish, offer "switch to microphone"
        val silentAll = src == 1 && peak < 4
        phase = 2; doneOk = ok && !silentAll; canSwitch = silentAll
        val s = recMs / 1000
        timeText = "%02d:%02d".format(java.util.Locale.ROOT, s / 60, s % 60)
        hintWarn = !ok || peak < 4
        hintText = when {
            !ok -> tr("Too short; record at least 1 second")
            silentAll -> tr("No sound captured: apps like Douyin/TikTok block recording. Switch to the microphone instead")
            peak < 4 -> tr("The recording is all silence: the playing app may block audio capture. Record again or use the microphone")
            else -> tr("Recorded {0} s; tap \"Done\" to return to MicMask", s)
        }
        if (src == 1) L.i("Quick record: stopped ${recMs}ms peak $peak (${recCh} channels); playing at start: $playingAtStart; playing at stop: ${playingDesc()}")
        else L.i("Quick record: stopped ${recMs}ms peak $peak")
    }

    /**
     * "Switch to microphone": stop and discard the current segment (delete the temp WAV, do not hand back), release MediaProjection, switch recording source to the microphone, foreground service type becomes microphone only,
     * floating window returns to the "start" ready state. Does not auto-start recording. (Callers have no "preferred recording source" pref; selection happens in a dialog each time, so only this service's source changes here.)
     */
    private fun switchToMic() {
        if (src != 1) return
        val reasonMs = if (recording) silentMs else recMs
        if (recording) { recording = false; runCatching { th?.join(1500) }; th = null }
        out?.delete(); out = null
        L.i("Quick record: user switched to microphone (reason: silence ${reasonMs}ms)")
        // Clear projection before stop: in onStop recording is already false, stopRec will not run again
        val pj = projection; projection = null
        runCatching { pj?.stop() }.onFailure { L.w("Quick record: failed to release MediaProjection ${it.message}") }
        src = 0
        // Re-run startForeground: type microphone only, notification text replaced with microphone wording
        runCatching { startFg() }.onFailure { L.w("Quick record: failed to update the foreground service after switching to microphone ${it.message}") }
        recMs = 0; peak = 0; silentMs = 0; silentLogged = false; playingAtStart = ""
        phase = 0; timeText = "00:00"; doneOk = false; canSwitch = false
        hintText = tr("Switched to microphone. Tap Start to record"); hintWarn = false
    }

    private fun finish() {
        if (recording) stopRec()
        val f = out
        if (f == null || !f.isFile || recMs < MIN_MS) return
        if (peak < 4) { Toast.makeText(this, tr("The recording is all silence and was not used: the playing app may block audio capture"), Toast.LENGTH_LONG).show(); return }
        QuickRec.result.value = QuickRec.Result(target, f, src, recMs)
        L.i("Quick record: done, handing back to $target (${f.name} ${recMs}ms)")
        // Back to the caller: bring MicMask back to the foreground (with floating-window permission, background Activity starts are unrestricted)
        runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or Intent.FLAG_ACTIVITY_SINGLE_TOP)) }
            .onFailure { L.w("Quick record: failed to return to MicMask ${it.message}") }
        close(true)
    }

    private fun close(delivered: Boolean) {
        recording = false
        runCatching { th?.join(1500) }; th = null
        if (!delivered) out?.delete()
        root?.let { r -> runCatching { wm?.removeView(r) } }; root = null
        owner?.destroy(); owner = null
        runCatching { projection?.stop() }; projection = null
        h.removeCallbacksAndMessages(null)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() { running = false; if (root != null) close(false); super.onDestroy() }
}

/** Quick-recording caller conventions and results (app-process singleton) */
object QuickRec {
    const val TARGET_MV2 = "mv2"
    const val TARGET_SFX = "sfx"
    const val TARGET_LOCAL = "local"
    /** round5: file voice-conversion page "floating-window recording", handed back as the pending-conversion file when done */
    const val TARGET_FILE = "file"
    class Result(val target: String, val file: File, val src: Int, val ms: Long)
    val result = MutableStateFlow<Result?>(null)
    /** Screen-recording authorization intent (MediaProjection used only to record audio) */
    fun captureIntent(ctx: Context): Intent = (ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE) as MediaProjectionManager).createScreenCaptureIntent()
    val playbackSupported get() = Build.VERSION.SDK_INT >= 29
}

/** Lifecycle / state-saving / ViewModelStore host for ComposeView inside a Service: driven by floating-window creation and destruction */
private class OverlayOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val reg = LifecycleRegistry(this)
    private val ssc = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()
    override val lifecycle: Lifecycle get() = reg
    override val savedStateRegistry: SavedStateRegistry get() = ssc.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store
    fun create() {
        ssc.performAttach(); ssc.performRestore(null)
        reg.handleLifecycleEvent(Lifecycle.Event.ON_CREATE); reg.handleLifecycleEvent(Lifecycle.Event.ON_START); reg.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }
    fun destroy() {
        if (reg.currentState == Lifecycle.State.DESTROYED || reg.currentState == Lifecycle.State.INITIALIZED) return
        reg.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE); reg.handleLifecycleEvent(Lifecycle.Event.ON_STOP); reg.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        store.clear()
    }
}
