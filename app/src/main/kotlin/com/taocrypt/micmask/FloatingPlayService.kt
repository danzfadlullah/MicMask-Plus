package com.taocrypt.micmask

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs

/**
 * **Floating mini-window** for "QQ voice send-on-behalf" (foreground service).
 *
 * ## Why a floating window instead of making the user switch screens back and forth
 *
 * The speaker playback path has an unavoidable prerequisite: **QQ must stay in the foreground**
 * (see the VoiceSender class header). If the user switches back to this App to tap Play, QQ moving
 * to the background pauses capture and the recording is just silence.
 *
 * So the correct posture is: QQ in the foreground -> this App floats above it as a **small floating ball** ->
 * the user taps once to play, **without switching screens at all**.
 *
 * This interaction form was learned from a similar product (a voice-box app) -- only the interaction,
 * not the principle: its interaction is fine (floating window + one-tap play), but its claim of
 * "gets into the microphone without speaker playback" is false
 * (reverse-engineering findings: no RECORD_AUDIO, no DSP library, 0 audio files in the APK, holds no
 * microphone at runtime; it only plays pre-recorded voice packs downloaded over the network).
 * We borrow its **form** and use our own measured-working **path**.
 *
 * ## Permissions
 *
 * - `SYSTEM_ALERT_WINDOW` (floating window): `Settings.ACTION_MANAGE_OVERLAY_PERMISSION`
 *   guides the user to grant it manually; the App cannot grant it silently.
 * - Foreground service type: since Android 14, `mediaPlayback` must be declared and
 *   `FOREGROUND_SERVICE_MEDIA_PLAYBACK` requested, and the type must be passed at `startForeground`.
 *
 * ## Relationship with QQ
 *
 * The floating window **does not monitor QQ** (that would need accessibility); it is just a manual button.
 * The two complement each other: accessibility can trigger automatically but has version limits,
 * while the floating window is an always-available fallback.
 *
 * ## Two pitfalls in window parameters
 *
 * 1. Must use `TYPE_APPLICATION_OVERLAY` (API 26+). The old `TYPE_PHONE`
 *    is rejected by the system after Android 8, and some ROMs block it outright.
 * 2. `FLAG_NOT_FOCUSABLE` is required: otherwise the floating window steals focus,
 *    QQ's input box / record button never receives touches, and "hold to talk" breaks.
 */
class FloatingPlayService : Service() {

    companion object {
        const val ACTION_SHOW = "com.taocrypt.micmask.action.FLOATING_SHOW"
        const val ACTION_HIDE = "com.taocrypt.micmask.action.FLOATING_HIDE"

        private const val CH_ID = "micmask_floating"
        private const val CH_NAME = "Voice changer floating window"
        private const val NOTI_ID = 0xA771

        /** Floating ball diameter (dp) */
        private const val BALL_DP = 58
        private const val KEY_X = "float_x"
        private const val KEY_Y = "float_y"

        @Volatile
        var running = false
            private set

        /** One-tap toggle: used by the Settings page's "Show floating window" switch */
        fun toggle(ctx: Context, on: Boolean) {
            val i = Intent(ctx, FloatingPlayService::class.java)
                .setAction(if (on) ACTION_SHOW else ACTION_HIDE)
            runCatching {
                if (on) ctx.startForegroundService(i) else ctx.startService(i)
            }.onFailure { L.w("FloatingPlayService start failed: ${it.message}") }
        }

        /** Whether the floating-window permission has been granted (startForegroundService is silently rejected by the system if not) */
        // round8: canDrawOverlays + appops fallback + addView probe on the main thread, log every check (HyperOS still prompts for permission even when allowed)
        fun canDraw(ctx: Context, why: String = "Floating window"): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) com.taocrypt.micmask.link.OverlayPerm.granted(ctx, why)
            else true
    }

    private val handler = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var ball: View? = null
    private var label: TextView? = null
    private var lp: WindowManager.LayoutParams? = null

    /** Animation task while playing (a breathing feel on the button) */
    private var pulse: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // round5: on system rebuild (intent == null) do not pop up the mini-window ourselves, log one line and exit; do not open a new session log
        if (intent == null) {
            L.note(applicationContext, "Floating mini-window service rebuilt by the system, ignored (flags=$flags startId=$startId)")
            stopSelf(); return START_NOT_STICKY
        }
        L.init(applicationContext)
        when (intent.action) {
            ACTION_HIDE -> {
                removeBall()
                stopSelf()
                return START_NOT_STICKY
            }
            else -> {
                startAsForeground()
                if (ball == null) {
                    if (!canDraw(this)) {
                        L.w("FloatingPlayService has no overlay permission, cannot show")
                        Toast.makeText(this, tr("Please grant the \"Display over other apps\" permission first"), Toast.LENGTH_LONG).show()
                        stopSelf()
                        return START_NOT_STICKY
                    }
                    addBall()
                }
            }
        }
        return START_NOT_STICKY
    }

    // ------------------------------------------------------------ Foreground notification

    /**
     * Start the foreground service.
     *
     * Note: since Android 14 (API 34) `startForeground()` must pass the service type explicitly,
     * otherwise it throws `MissingForegroundServiceTypeException`.
     * mediaPlayback is used here (we do play audio).
     */
    private fun startAsForeground() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            nm.createNotificationChannel(
                NotificationChannel(CH_ID, tr(CH_NAME), NotificationManager.IMPORTANCE_LOW).apply {
                    setShowBadge(false)
                    enableLights(false)
                    enableVibration(false)
                }
            )
        }
        val open = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val stop = PendingIntent.getService(
            this, 1,
            Intent(this, FloatingPlayService::class.java).setAction(ACTION_HIDE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val n = Notification.Builder(this, CH_ID)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tr("Voice changer floating window is on"))
            .setContentText(tr("Tap the floating ball to play the pending voice; tap here to close when done"))
            .setContentIntent(open)
            .addAction(
                Notification.Action.Builder(null, tr("Close floating window"), stop).build()
            )
            .setOngoing(true)
            .build()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTI_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        } else {
            startForeground(NOTI_ID, n)
        }
    }

    // ------------------------------------------------------------ Floating ball

    private fun addBall() {
        val w = wm ?: (getSystemService(Context.WINDOW_SERVICE) as WindowManager).also { wm = it }

        val size = (BALL_DP * resources.displayMetrics.density).toInt()

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(0xE61B2430.toInt())
                setStroke((2 * resources.displayMetrics.density).toInt(), 0xFF5CE1E6.toInt())
            }
            elevation = 8f
        }

        label = TextView(this).apply {
            text = "▶"
            setTextColor(0xFF5CE1E6.toInt())
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
        }
        container.addView(
            label,
            LinearLayout.LayoutParams(size, size, 1f)
        )

        val params = WindowManager.LayoutParams(
            size, size,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
            else
                @Suppress("DEPRECATION") WindowManager.LayoutParams.TYPE_PHONE,
            // Do not steal focus (otherwise QQ's "hold to talk" never receives touches)
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.START
            val p = Prefs.main(applicationContext)
            x = p.getInt(KEY_X, 24)
            y = p.getInt(KEY_Y, 320)
        }

        container.setOnTouchListener(DragTapListener(params, w))
        container.setOnClickListener { onBallTapped() }

        // Playback state -> button text follows
        val stateCb: (VoiceSender.State) -> Unit = { st ->
            handler.post {
                val l = label ?: return@post
                when (st) {
                    VoiceSender.State.PLAYING -> {
                        l.text = "■"
                        startPulse()
                    }
                    else -> {
                        stopPulse()
                        l.text = "▶"
                    }
                }
            }
        }
        val finishCb: () -> Unit = {
            handler.post {
                stopPulse()
                label?.text = "▶"
            }
        }
        VoiceSender.onState = stateCb
        VoiceSender.onFinished = finishCb
        myStateCb = stateCb
        myFinishCb = finishCb
        VoiceSender.bind(this)

        runCatching { w.addView(container, params) }
            .onFailure {
                L.e("FloatingPlayService failed to add the floating ball", it)
                Toast.makeText(this, tr("Failed to add floating window: {0}", it.message), Toast.LENGTH_LONG).show()
                stopSelf()
                return
            }
        ball = container
        lp = params
        L.i("FloatingPlayService floating ball shown at (${params.x}, ${params.y})")
    }

    /**
     * Tap the floating ball. **Tapping again while playing = stop**, otherwise play once.
     *
     * Note: sync our own state once before playing: `pendingFile` may have just been updated by
     * another process/page, while the floating window is resident and easily shows a stale value.
     */
    private fun onBallTapped() {
        if (VoiceSender.isPlaying) {
            VoiceSender.stop()
            stopPulse()
            label?.text = "▶"
            return
        }
        if (VoiceSender.pendingFile == null) {
            Toast.makeText(this, tr("No pending voice yet. Create one on the Synthesis or Voice Changing page first"), Toast.LENGTH_SHORT).show()
            return
        }
        val ok = VoiceSender.playNow(this)
        if (!ok) {
            Toast.makeText(this, tr("Playback failed, check the logs for the cause"), Toast.LENGTH_SHORT).show()
            return
        }
        val msg = when (VoiceSender.route) {
            VoiceSender.Route.INJECT -> tr("Inject mode: hold the QQ voice button now")
            VoiceSender.Route.HEADSET -> tr("Headset mode playback")
            else -> tr("Speaker playback (inject is off)")
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
        label?.text = "■"
        startPulse()
    }

    /** While playing, let the button breathe slightly for a "sounding" visual cue */
    private fun startPulse() {
        stopPulse()
        var up = true
        var i = 0
        lateinit var task: Runnable
        task = Runnable {
            val l = label ?: return@Runnable
            l.alpha = if (up) 0.45f else 1f
            up = !up
            i++
            if (i > 200) return@Runnable
            pulse = task
            handler.postDelayed(task, 420)
        }
        pulse = task
        handler.postDelayed(task, 420)
    }

    private fun stopPulse() {
        pulse?.let { handler.removeCallbacks(it) }
        pulse = null
        label?.alpha = 1f
    }

    /**
     * A combined "drag + tap" gesture listener.
     *
     * Why not use `setOnClickListener` alone for taps: once an event is consumed in `onTouch`
     * (needed for dragging), `OnClickListener` will no longer fire. So judge it ourselves --
     * a movement under the threshold (8dp) over a short time counts as a tap.
     */
    private inner class DragTapListener(
        private val params: WindowManager.LayoutParams,
        private val w: WindowManager,
    ) : View.OnTouchListener {
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var downAt = 0L
        private var moved = false

        private val slopPx = (8 * resources.displayMetrics.density)

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            when (e.action) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    downAt = System.currentTimeMillis()
                    moved = false
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (abs(dx) > slopPx || abs(dy) > slopPx) moved = true
                    if (moved) {
                        params.x = startX + dx.toInt()
                        params.y = startY + dy.toInt()
                        runCatching { w.updateViewLayout(v, params) }
                    }
                    return true
                }
                MotionEvent.ACTION_UP -> {
                    val quick = System.currentTimeMillis() - downAt < 400
                    if (!moved && quick) {
                        onBallTapped()
                    } else {
                        // Persist the position so it is back in place next time
                        Prefs.main(this@FloatingPlayService).edit()
                            .putInt(KEY_X, params.x).putInt(KEY_Y, params.y).apply()
                    }
                    return true
                }
            }
            return false
        }
    }

    private var myStateCb: ((VoiceSender.State) -> Unit)? = null
    private var myFinishCb: (() -> Unit)? = null

    private fun removeBall() {
        stopPulse()
        // Only clear the two callbacks we installed ourselves.
        // Note: do not write `VoiceSender.onState = null` directly: that is a **global single slot**,
        // MainViewModel subscribes to the same field too; bluntly clearing it leaves the Settings page's "playing..." display forever stale.
        if (myStateCb != null) { VoiceSender.onState = null; myStateCb = null }
        if (myFinishCb != null) { VoiceSender.onFinished = null; myFinishCb = null }
        ball?.let { b -> runCatching { wm?.removeView(b) } }
        ball = null
        label = null
        L.i("FloatingPlayService floating ball removed")
    }

    override fun onDestroy() {
        running = false
        removeBall()
        handler.removeCallbacksAndMessages(null)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION") stopForeground(true)
        }
        super.onDestroy()
    }

    override fun onCreate() {
        super.onCreate()
        // round5: L.init moved to the normal onStartCommand path (no new session log on system rebuild)
        I18n.init(applicationContext)
        running = true
    }
}
