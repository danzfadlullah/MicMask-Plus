package com.taocrypt.micmask

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.taocrypt.micmask.inject.MicInjector
import com.taocrypt.micmask.ui2.cardPresets
import com.taocrypt.micmask.ui2.pitchPresets
import kotlin.math.abs

/**
 * Realtime voice-conversion floating window: collapsed it is a small ball (color = running state, text = current mode);
 * expanded it is a panel: performance (CPU/temperature/memory/process/stream-breaks) - three-mode switch -
 * preset of the current mode - start/stop - monitor; single-tap the ball expands/collapses, double-tap opens the
 * App, long-press closes the floating window. Operations go through MainViewModel.current (usable while the App
 * process lives; prompts to open the App when the Activity was recycled).
 */
class LiveFloatService : Service() {
    companion object {
        private const val CH = "micmask_live_float"; private const val NID = 0xA772
        @Volatile var running = false; private set
        fun toggle(ctx: Context, on: Boolean) {
            val i = Intent(ctx, LiveFloatService::class.java).setAction(if (on) "show" else "hide")
            runCatching { ctx.startService(i) }.onFailure { L.w("LiveFloatService：${it.message}") }
        }
        private val MODES get() = listOf("AI", tr("Basic"), tr("Card"))
        private const val ACCENT = 0xFF3482FF.toInt()
        private const val RING_OFF = 0x66FFFFFF
        val LOOK_KEYS = setOf("lf_ball_dp", "lf_ball_alpha", "lf_panel_scale", "lf_panel_alpha", "lf_autohide", "lf_panel_w", "lf_panel_h")
        private const val RING_BUSY = 0xFFFF9F0A.toInt()
        /** round5: microphone temporarily muted (ring + badge + button share the color) */
        private const val MUTE_RED = 0xFFE5484D.toInt()
    }

    private val h = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private lateinit var lp: WindowManager.LayoutParams
    private var expanded = false
    private lateinit var ball: android.widget.FrameLayout
    private lateinit var ring: GradientDrawable
    private var muteBadge: TextView? = null
    private var dockRight = false
    private var homeY = 0
    /** Appearance (adjustable on the Settings page): floating-ball diameter in dp, floating-ball opacity, control-window scale, control-window opacity */
    private var ballDp = 45; private var ballAlpha = 0.9f; private var ps = 0.85f; private var panelAlpha = 1f
    private fun sdp(v: Int) = (v * ps * resources.displayMetrics.density).toInt()
    private val prefL = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k != null && k in LOOK_KEYS) h.post { if (root != null) { val ex = expanded; remove(); add(); running = true; if (ex) setExpanded(true) } }
    }
    private lateinit var panel: LinearLayout
    private lateinit var stat: TextView
    private lateinit var modeRow: LinearLayout
    private lateinit var presetRow: LinearLayout
    /** after-211: when post-processing is enabled in AI mode, list the matching normal-conversion / sound-card presets under the voice */
    private lateinit var postRow: LinearLayout
    private lateinit var postWrap: LinearLayout
    private var lastPostKey = ""
    /** Normal-mode (no Shizuku) record-play button: hold to record, release to convert and play out, swipe up to cancel */
    private lateinit var recBtn: TextView
    private lateinit var playBtn: TextView
    private lateinit var recRow: LinearLayout
    private lateinit var sfxRow: LinearLayout
    /** "Sound-pack" subtitle and vertical spacing: hide together with sfxRow when all sound packs are off (and none is playing), leaving no blank space (2.1.1-alpha.27) */
    private val sfxHead = ArrayList<View>()
    private var lastSfxKey = ""
    private var lastPresetKey = ""
    private var lastStatT = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // round5: intent == null = the system rebuilt the service (sticky) after the process was killed. The user has not opened the App, so do not pop the floating ball ourselves; leave lf_on untouched, restoreLiveFloat restores it as usual when the App opens
        if (intent == null) {
            L.note(applicationContext, "Overlay service rebuilt by the system, ignored (flags=$flags startId=$startId)")
            stopSelf(); return START_NOT_STICKY
        }
        I18n.init(applicationContext)
        if (intent.action == "hide") { Prefs.main(applicationContext).edit().putBoolean("lf_on", false).apply(); remove(); stopSelf(); return START_NOT_STICKY }
        // No separate notification: while the floating window is visible the process itself counts as foreground-visible; during conversion LiveService's persistent notification provides "Enable floating window"
        runCatching { getSystemService(NotificationManager::class.java).deleteNotificationChannel(CH) }
        if (root == null) {
            if (!FloatingPlayService.canDraw(this)) { stopSelf(); return START_NOT_STICKY }
            add()
        }
        running = true
        LiveService.refresh(applicationContext)
        return START_NOT_STICKY
    }

    override fun onDestroy() { Prefs.main(applicationContext).unregisterOnSharedPreferenceChangeListener(prefL); remove(); running = false; super.onDestroy() }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, tr("Voice changer floating window"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val hide = PendingIntent.getService(this, 2, Intent(this, LiveFloatService::class.java).setAction("hide"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tr("Voice changer floating window")).setContentText(tr("Tap the ball to expand: switch mode, presets, performance"))
            .addAction(Notification.Action.Builder(null, tr("Close floating window"), hide).build()).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) else startForeground(NID, n)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val R1 = 6
    private val R2 = 16
    private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun add() {
        wm = getSystemService(WindowManager::class.java)
        val p = Prefs.main(applicationContext)
        lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // SPLIT_TOUCH: while another App holds a button down (e.g. long-press WeChat recording), a second finger can still tap the floating window
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = p.getInt("lf_x", dp(8)); y = p.getInt("lf_y", dp(200)) }

        dockRight = p.getBoolean("lf_right", false); homeY = lp.y
        ballDp = p.getInt("lf_ball_dp", 45).coerceIn(32, 80); ballAlpha = p.getFloat("lf_ball_alpha", 0.9f).coerceIn(0.2f, 1f)
        ps = p.getFloat("lf_panel_scale", 0.85f).coerceIn(0.7f, 1.5f); panelAlpha = p.getFloat("lf_panel_alpha", 1f).coerceIn(0.3f, 1f)
        lastSfxKey = ""; lastPresetKey = ""; 
        p.unregisterOnSharedPreferenceChangeListener(prefL); p.registerOnSharedPreferenceChangeListener(prefL)
        // Floating ball = App icon + status color ring (grey = not started, blue = converting, orange = AI still outputting)
        ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x00000000); setStroke(dp(3), RING_OFF) }
        ball = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ballDp), dp(ballDp)); alpha = ballAlpha
            background = ring; setPadding(dp(3), dp(3), dp(3), dp(3)); elevation = dp(6).toFloat()
            addView(android.widget.ImageView(this@LiveFloatService).apply {
                setImageResource(R.drawable.float_logo); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // round5: temporary microphone-mute badge (still visible when collapsed to a ball)
            val badge = TextView(this@LiveFloatService).apply {
                text = tr("Mute"); setTextColor(Color.WHITE); textSize = 8f; typeface = Typeface.DEFAULT_BOLD; includeFontPadding = false
                gravity = Gravity.CENTER; background = round(MUTE_RED, 6); setPadding(dp(3), dp(1), dp(3), dp(1)); visibility = View.GONE
            }
            muteBadge = badge
            addView(badge, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
        stat = TextView(this).apply { setTextColor(0xFFAAAAAA.toInt()); textSize = 10f * ps; typeface = Typeface.MONOSPACE; text = tr("Loading…") }
        modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        postRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lastPostKey = ""
        postWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(space(6))
            addView(HorizontalScrollView(this@LiveFloatService).apply { isHorizontalScrollBarEnabled = false; addView(postRow) })
        }
        recBtn = recButton()
        playBtn = playButton()
        recRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE
            addView(recBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = sdp(8) })
            addView(playBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = sdp(8); marginStart = sdp(6) })
        }
        sfxRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // Bottom bar: bottom-left performance info (wraps, fills the remaining width), bottom-right zoom tools A- / A+ / resize
        // Start/stop button removed: tapping the running mode button stops it; "Open App" / "Close" are now double-tap / long-press on the ball
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; gravity = Gravity.END or Gravity.BOTTOM
            addView(scaleBtn("A−", -0.05f)); addView(scaleBtn("A+", 0.05f)); addView(resizeHandle())
        }
        val bottomWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; gravity = Gravity.CENTER_VERTICAL
            addView(stat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(tools, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        relayBottom = null
        val pw = panelW(); val ph = panelH()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // after-211: the mode row scrolls horizontally (buttons are no longer squashed when the window is dragged narrow); default width / double-tap restore still use the full row of buttons (fitDefaultWidth)
            addView(HorizontalScrollView(this@LiveFloatService).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true
                (modeRow.parent as? ViewGroup)?.removeView(modeRow); addView(modeRow) })
            addView(recRow)
            addView(space(8)); addView(HorizontalScrollView(this@LiveFloatService).apply { isHorizontalScrollBarEnabled = false; addView(presetRow) })
            addView(postWrap)
            sfxHead.clear()
            listOf(space(8), TextView(this@LiveFloatService).apply { text = tr("Sound Pack"); setTextColor(0xFF999999.toInt()); textSize = 11f * ps }, space(2))
                .forEach { v -> sfxHead += v; addView(v) }
            addView(sfxRow)
        }
        bodyScroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = false; addView(body) }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = round(0xE61C1C1E.toInt(), 10); setPadding(sdp(12), sdp(10), sdp(12), sdp(10)); alpha = panelAlpha
            layoutParams = LinearLayout.LayoutParams(pw, ph).apply { topMargin = dp(6) }
            addView(bodyScroll, scrollLp(ph))
            addView(space(8)); addView(bottomWrap)
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = if (dockRight) Gravity.END else Gravity.START; addView(ball); addView(panel)
        }
        attachDrag(ball)
        wm.addView(root, lp)
        peeked = false
        root?.post { place(false) }
        tick(); scheduleHide()
    }

    /** after-211: default width (never dragged manually / after double-tap restore) fits at least the whole mode-button row (268dp no longer fit after adding "post", the last button was squashed) */
    private fun fitDefaultWidth() {
        if (resizing || Prefs.main(applicationContext).getInt("lf_panel_w", 0) > 0) return
        val p = panel.layoutParams as? LinearLayout.LayoutParams ?: return
        modeRow.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val want = minOf(maxOf(dp(268), modeRow.measuredWidth + panel.paddingLeft + panel.paddingRight), screen().first - dp(8))
        val base = minOf(dp(268), screen().first - dp(8))
        val target = maxOf(base, want)
        if (p.width != target) { p.width = target; panel.layoutParams = p; root?.post { place(true) } }
    }

    private fun space(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, sdp(h)) }

    /** Currently dragging the resize handle: do not re-layout the bottom bar meanwhile; relayBottom re-runs once on release */
    private var resizing = false
    private var relayBottom: (() -> Unit)? = null
    /** Bottom-right resize handle: long-press then drag to resize the control window, saved on release */
    private var bodyScroll: android.widget.ScrollView? = null
    /** Control-window width/height (px): width defaults to 268dp, height 0 = follows content */
    private fun panelW() = Prefs.main(applicationContext).getInt("lf_panel_w", 268).let { minOf(dp(it), screen().first - dp(8)) }
    private fun panelH() = Prefs.main(applicationContext).getInt("lf_panel_h", 0).let { if (it <= 0) ViewGroup.LayoutParams.WRAP_CONTENT else minOf(dp(it), screen().second - dp(80)) }
    private fun scrollLp(ph: Int) = if (ph == ViewGroup.LayoutParams.WRAP_CONTENT) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-1, 0, 1f)

    private var scaleToast: android.widget.Toast? = null
    /** Content scale: text/buttons grow or shrink as a whole (0.7-1.5); rebuilt automatically after writing config, staying expanded */
    private fun scaleBtn(t: String, step: Float) = TextView(this).apply {
        // Text-only icon, no button background: saves space, on the same bottom row as "start/stop", stuck to the bottom-right corner
        text = t; setTextColor(0xCCFFFFFF.toInt()); textSize = 13f * ps; gravity = Gravity.CENTER; includeFontPadding = false
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(sdp(5), sdp(6), sdp(5), sdp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener {
            // 5% per step; briefly show the current ratio on tap
            val n = (Math.round((ps + step) * 20) / 20f).coerceIn(0.7f, 1.5f)
            if (n != ps) Prefs.main(applicationContext).edit().putFloat("lf_panel_scale", n).apply()
            scaleToast?.cancel()
            scaleToast = android.widget.Toast.makeText(applicationContext,
                tr("Content scale {0}%", Math.round(n * 100)) + (if (n == ps) (if (step > 0) tr(" (max)") else tr(" (min)")) else ""), android.widget.Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    /** Drag after long-pressing the resize handle: horizontal changes width, vertical changes height, aspect free; double-tap restores the default */
    private fun resizeHandle() = object : View(this) {
        // Self-drawn diagonal double arrow: the font's resize glyph has a mismatched baseline/size vs A-/A+ and never aligns; drawn centered on A's cap height here
        val tp = android.graphics.Paint().apply { textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f * ps, resources.displayMetrics) }
        val fm = tp.fontMetrics
        val capH = android.graphics.Rect().also { tp.getTextBounds("A", 0, 1, it) }.height().toFloat()
        val padV = sdp(6); val padH = sdp(5)
        val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFFFFF.toInt(); style = android.graphics.Paint.Style.STROKE
            strokeWidth = capH * 0.13f; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
        }
        override fun onMeasure(wms: Int, hms: Int) {
            setMeasuredDimension((capH + padH * 2).toInt(), (fm.descent - fm.ascent + padV * 2).toInt())
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val cy = padV - fm.ascent - capH / 2; val cx = width / 2f; val r = capH / 2
            val a = r * 0.55f
            c.drawLine(cx - r, cy - r, cx + r, cy + r, pen)
            c.drawLine(cx - r, cy - r, cx - r + a, cy - r, pen); c.drawLine(cx - r, cy - r, cx - r, cy - r + a, pen)
            c.drawLine(cx + r, cy + r, cx + r - a, cy + r, pen); c.drawLine(cx + r, cy + r, cx + r, cy + r - a, pen)
        }
    }.apply {
        contentDescription = tr("Resize window")
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = sdp(2) }
        var armed = false; var sx = 0f; var sy = 0f; var w0 = 0; var h0 = 0; var lastTap = 0L
        setOnClickListener {
            val now = SystemClock.uptimeMillis()
            if (now - lastTap < 350) {
                Prefs.main(applicationContext).edit().remove("lf_panel_w").remove("lf_panel_h").apply()
                // after-211: on restore-default, recompute width from the full mode-button row (including "post")
                h.post { fitDefaultWidth() }
            }
            lastTap = now
        }
        setOnLongClickListener { armed = true; resizing = true; w0 = panel.width; h0 = panel.height
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); true }
        setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; false }
                MotionEvent.ACTION_MOVE -> if (armed) {
                    val (sw, sh) = screen()
                    val dx = (e.rawX - sx).toInt() * (if (dockRight) -1 else 1)
                    val nw = (w0 + dx).coerceIn(dp(180), sw - dp(8))
                    val nh = (h0 + (e.rawY - sy).toInt()).coerceIn(dp(120), sh - dp(80))
                    val l = panel.layoutParams as LinearLayout.LayoutParams
                    if (l.width != nw || l.height != nh) {
                        l.width = nw; l.height = nh; panel.layoutParams = l
                        bodyScroll?.layoutParams = scrollLp(nh)
                    }
                    true } else false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (armed) {
                    armed = false; resizing = false; relayBottom?.invoke()
                    val d = resources.displayMetrics.density
                    Prefs.main(applicationContext).edit().putInt("lf_panel_w", (panel.layoutParams.width / d).toInt())
                        .putInt("lf_panel_h", (panel.layoutParams.height / d).toInt()).apply()
                    root?.post { place(true) }
                    true } else false
                else -> false
            }
        }
    }

    /** Level-1 buttons (mode/start-stop/monitor) use small radius R1; level-2 buttons (presets/sound effects etc.) use capsule R2 */
    private fun chip(text: String, bg: Int, r: Int = R2, onLong: (() -> Unit)? = null, onClick: () -> Unit) = TextView(this).apply {
        if (onLong != null) setOnLongClickListener { onLong(); h.postDelayed({ refresh(true) }, 150); true }
        this.text = text; setTextColor(Color.WHITE); textSize = 13f * ps; gravity = Gravity.CENTER
        background = round(bg, r); setPadding(sdp(12), sdp(6), sdp(12), sdp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = sdp(6) }
        setOnClickListener { onClick(); h.postDelayed({ refresh(true) }, 150) }
    }

    private fun attachDrag(v: View) {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        // Single tap expands/collapses (executes only after the double-tap timeout); double-tap opens the App; long-press closes the floating window
        var longFired = false; var lastUp = 0L
        val dbl = android.view.ViewConfiguration.getDoubleTapTimeout().toLong()
        val singleRun = Runnable { setExpanded(!expanded) }
        val longRun = Runnable {
            longFired = true
            runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
            h.post { vm()?.setLiveFloat(false) ?: toggle(applicationContext, false) }
        }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { cancelHide(); if (peeked) unpeek(); dockAnim?.cancel(); sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                    longFired = false; h.postDelayed(longRun, android.view.ViewConfiguration.getLongPressTimeout().toLong()); true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && abs(dx) + abs(dy) > dp(6)) { moved = true; h.removeCallbacks(longRun) }
                    if (moved) {
                        // When expanded, move the whole window together without collapsing; clamp inside the screen by the whole window size
                        val (w, hh) = screen(); val r = root
                        val rw = r?.width?.takeIf { it > 0 } ?: ball.width; val rh = r?.height?.takeIf { it > 0 } ?: ball.height
                        // Only the floating ball must stay on screen; the panel may temporarily extend off-screen, and is pulled back inside as a whole on release near an edge
                        val bw = ball.width
                        val minX = if (dockRight) -(rw - bw) else 0; val maxX = if (dockRight) w - rw else w - bw
                        val nx = (ox + dx.toInt()).coerceIn(minX, maxOf(minX, maxX)); val ny = (oy + dy.toInt()).coerceIn(0, maxOf(0, hh - rh))
                        if (nx != lp.x || ny != lp.y) { lp.x = nx; lp.y = ny; r?.let { runCatching { wm.updateViewLayout(it, lp) } } }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    h.removeCallbacks(longRun)
                    if (longFired) { /* Long-press has closed the floating window */ }
                    else if (!moved) {
                        if (e.action == MotionEvent.ACTION_UP) {
                            val t = e.eventTime
                            if (t - lastUp <= dbl) { h.removeCallbacks(singleRun); lastUp = 0L; openApp() }
                            else { lastUp = t; h.postDelayed(singleRun, dbl) }
                        }
                    }
                    else {
                        // Snap to edge: snap by the ball's center to the nearest left/right edge
                        val (w, _) = screen()
                        val rw = root?.width?.takeIf { it > 0 } ?: ball.width
                        val cx = lp.x + if (dockRight) rw - ball.width / 2 else ball.width / 2
                        dockRight = cx > w / 2
                        homeY = lp.y
                        root?.gravity = if (dockRight) Gravity.END else Gravity.START
                        Prefs.main(applicationContext).edit().putBoolean("lf_right", dockRight).putInt("lf_y", homeY).apply()
                        root?.post { place(true) }
                    }
                    scheduleHide()
                    true
                }
                else -> false
            }
        }
    }

    // Half-hide at the screen edge a few seconds after collapsing; a touch restores it
    private var peeked = false
    private val hideRun = Runnable { peek() }
    private fun autoHide() = Prefs.main(applicationContext).getBoolean("lf_autohide", true)
    private fun cancelHide() = h.removeCallbacks(hideRun)
    private fun scheduleHide() { cancelHide(); if (!expanded && autoHide()) h.postDelayed(hideRun, 3000) }
    private fun peek() {
        val r = root ?: return
        if (expanded || peeked) return
        peeked = true
        val (w, _) = screen()
        val bw = ball.width
        val tx = if (dockRight) w - bw / 2 else -bw / 2
        dockAnim?.cancel()
        val x0 = lp.x
        dockAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a -> lp.x = (x0 + (tx - x0) * (a.animatedValue as Float)).toInt(); if (root != null) runCatching { wm.updateViewLayout(r, lp) } }
            start()
        }
        ball.animate().alpha(ballAlpha * 0.55f).setDuration(240).start()
    }
    private fun unpeek() {
        peeked = false
        ball.animate().alpha(ballAlpha).setDuration(150).start()
        place(true)
    }

    private fun setExpanded(on: Boolean) {
        expanded = on
        cancelHide(); if (peeked) { peeked = false; ball.alpha = ballAlpha }
        panel.visibility = if (on) View.VISIBLE else View.GONE
        panel.alpha = 0f; if (on) panel.animate().alpha(1f).setDuration(160).start()
        refresh(true)
        root?.post { place(false) }
        scheduleHide()
    }

    /** Usable screen size (px) */
    private fun screen(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    private var dockAnim: android.animation.ValueAnimator? = null
    /** Snap to edge + clamp on screen: when docked right the whole window right-aligns (panel expands leftward); if the expanded panel does not fit, shift up; collapse returns to place */
    private fun place(animate: Boolean) {
        val r = root ?: return
        val (w, hh) = screen()
        val rw = if (r.width > 0) r.width else ball.width
        val rh = if (r.height > 0) r.height else ball.height
        val tx = if (dockRight) maxOf(0, w - rw) else 0
        val ty = (if (expanded) homeY else homeY).coerceIn(0, maxOf(0, hh - rh))
        dockAnim?.cancel()
        if (!animate) { lp.x = tx; lp.y = ty; runCatching { wm.updateViewLayout(r, lp) }; return }
        val x0 = lp.x; val y0 = lp.y
        dockAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a -> val f = a.animatedValue as Float
                lp.x = (x0 + (tx - x0) * f).toInt(); lp.y = (y0 + (ty - y0) * f).toInt()
                if (root != null) runCatching { wm.updateViewLayout(r, lp) } }
            start()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig); root?.post { place(false) }
    }

    // Poll output state quickly during AI voice conversion to color the ring
    private var outVoiced = false
    private var lastClip = false
    private val fast = object : Runnable { override fun run() {
        val st = vm()?.state?.value
        val ai = (st?.liveOn == true) && st.liveMode == 0
        outVoiced = ai && (MicInjector.outState()?.let { it.first in 0..250 } ?: false)
        paintRing(st?.liveOn == true)
        val clip = expanded && (st?.recording == true || st?.clipBusy == true || st?.qqPlaying == true)
        if (clip || clip != lastClip) paintRec(st)
        lastClip = clip
        h.postDelayed(this, if (ai) 120 else if (clip) 200 else 600)
    } }
    private fun paintRing(on: Boolean) {
        val muted = on && MicInjector.liveOn && MicInjector.micMuted
        ring.setStroke(dp(3), when { muted -> MUTE_RED; outVoiced -> RING_BUSY; on -> ACCENT; else -> RING_OFF })
        muteBadge?.visibility = if (muted) View.VISIBLE else View.GONE
    }

    private fun vm(): MainViewModel? = MainViewModel.current

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    private val loop = object : Runnable { override fun run() { refresh(false); h.postDelayed(this, 1000) } }
    private fun tick() { h.post(loop); h.post(fast) }

    private fun refresh(force: Boolean) {
        if (root == null) return
        val vm = vm()
        val st = vm?.state?.value
        val on = st?.liveOn == true
        // Normal mode (no Shizuku, not converting): swap the floating window to record-play UI -- modes are only AI/normal, hold to record, release to convert and play out
        val speaker = false // fork: normal mode removed, floating record-play UI no longer enabled
        val mode = (st?.liveMode ?: 0).let { if (speaker) minOf(it, 1) else it }
        paintRing(on)
        if (!expanded) return
        // Performance: once per second
        val now = System.currentTimeMillis()
        if (force || now - lastStatT >= 900) { lastStatT = now; stat.text = statText() }
        // Mode buttons
        modeRow.removeAllViews()
        recRow.visibility = if (speaker) View.VISIBLE else View.GONE
        if (speaker) {
            MODES.take(2).forEachIndexed { i, n ->
                modeRow.addView(chip(n, if (mode == i) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.pickMode(i) })
            }
            paintRec(st)
        } else MODES.forEachIndexed { i, n ->
            // Sound card depends on Shizuku injection: hidden when unauthorized (speaker mode)
            if (i == 2 && !runCatching { com.taocrypt.micmask.inject.MicInjector.shizukuGranted() }.getOrDefault(false)) return@forEachIndexed
            val sel = st != null && mode == i
            modeRow.addView(chip(if (on && sel) "■ $n" else n, if (on && sel) ACCENT else if (sel) 0x553482FF else 0x33FFFFFF, R1) {
                if (vm == null) openApp() else vm.startMode(i)
            })
        }
        if (!speaker) {
            // Monitor (placed after the sound card): only the label "monitor", color shows the switch; for headphone use, feeding back through the speaker howls
            val mon = st?.liveMonitor == true
            modeRow.addView(chip(tr("Monitor"), if (mon) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.requestLiveMonitor(!mon, fromFloat = true) })
            // Noise reduction (call recording source, with echo cancellation/noise suppression): switching mid-conversion auto-restarts once
            val aec = st?.liveAec == true
            modeRow.addView(chip(tr("Noise Reduction"), if (aec) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.toggleLiveAecAnywhere() })
            // round5: temporary microphone mute (shown only while injection conversion runs): voice zeroed, sound packs / local audio still sent; auto-resets when conversion stops
            if (on && MicInjector.liveOn) {
                val muted = MicInjector.micMuted
                modeRow.addView(chip(if (muted) tr("Muted") else tr("Mute"), if (muted) MUTE_RED else 0x33FFFFFF, R1) { toggleMute() })
            }
            // after-211: "post" button in AI mode cycles post (none) -> normal -> sound card on each tap, effective immediately mid-conversion
            if (mode == 0) {
                val pf = st?.aiPostFx ?: 0
                val name = if (pf == com.taocrypt.micmask.AiPostFx.CARD) tr("Card") else if (pf == com.taocrypt.micmask.AiPostFx.NORMAL) tr("Basic") else tr("Post")
                modeRow.addView(chip(name, if (pf != 0) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.toggleAiPostFx() })
            }
        }
        fitDefaultWidth()
        // Voice packs. round5: play/stop only changes button text and color, no longer rebuilding the whole row -- previously every playback start/end did removeAllViews and rebuild,
        // resetting each group's horizontal scroll and the panel's vertical scroll back to the top (the "floating window position resets after playback" users saw). When a rebuild is needed for asset/group changes, save scroll positions first and restore them.
        val sk = "${st?.sounds?.joinToString(",") { it.id }}|${st?.packsOff}|${vm != null}"
        if (force || sk != lastSfxKey) {
            if (sk != lastSfxKey || sfxChips.isEmpty()) {
                lastSfxKey = sk
                rebuildSfx(vm, st)
            }
        }
        paintSfx(st)
        // after-211: in AI mode + post (normal / sound card), list a row of the matching mode's presets under the voice; tapping applies it to the AI output immediately
        val pf = if (mode == 0 && st?.speakerMode != true) st?.aiPostFx ?: 0 else 0
        val pm = when (pf) { com.taocrypt.micmask.AiPostFx.NORMAL -> 1; com.taocrypt.micmask.AiPostFx.CARD -> 2; else -> 0 }
        val psel = when (pm) { 2 -> st?.fxCardPreset; 1 -> st?.fxPreset; else -> null }.orEmpty()
        val pkey = "$pm|$psel|${st?.userPresets?.get(pm)?.size}"
        if (force || pkey != lastPostKey) {
            lastPostKey = pkey
            postRow.removeAllViews()
            postWrap.visibility = if (pm == 0 || vm == null || st == null) View.GONE else View.VISIBLE
            if (pm != 0 && vm != null && st != null) {
                postRow.addView(TextView(this).apply { text = if (pm == 2) tr("Card") else tr("Basic"); setTextColor(0xFFBBBBBB.toInt()); textSize = 10.5f * ps
                    setPadding(0, 0, sdp(6), 0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_VERTICAL } })
                if (pm == 1) {
                    pitchPresets.forEach { p -> postRow.addView(chip(tr(p.name), if (p.name == psel) ACCENT else 0x33FFFFFF) { vm.setPitchSemis(p.semis); vm.applyFxPreset(1, p.name, p.fx) }) }
                    st.userPresets[1].orEmpty().forEach { p -> postRow.addView(chip("★" + p.name, if (p.name == psel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                } else {
                    cardPresets.forEach { (n, fx) -> postRow.addView(chip(tr(n), if (n == psel) ACCENT else 0x33FFFFFF) { vm.applyFxPreset(2, n, fx) }) }
                    st.userPresets[2].orEmpty().forEach { p -> postRow.addView(chip("★" + p.name, if (p.name == psel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                }
            }
        }
        // Presets: rebuild only when mode/selection changes
        val sel = when (mode) { 2 -> st?.fxCardPreset; 1 -> st?.fxPreset; else -> st?.liveVoice }.orEmpty()
        val key = "$mode|$sel|${st?.userPresets?.get(mode)?.size}|${st?.liveVoices?.size}"
        if (force || key != lastPresetKey) {
            // Normal mode: after switching voice/preset, reconvert with the kept raw audio under the new parameters, no re-recording needed
            if (lastPresetKey.isNotEmpty() && key != lastPresetKey && st?.speakerMode == true && mode <= 1) vm?.clipReconvertIfStale(mode)
            lastPresetKey = key
            presetRow.removeAllViews()
            if (vm == null || st == null) { presetRow.addView(chip(tr("Open the app first"), 0x33FFFFFF) { openApp() }); return }
            when (mode) {
                0 -> st.liveVoices.forEach { v -> presetRow.addView(chip(vm.voiceLabel(v) + if (vm.isCompatVoice(v)) tr(" · compat") else "", if (v == sel) ACCENT else 0x33FFFFFF) { vm.setLiveVoice(v) }) }
                1 -> {
                    pitchPresets.forEach { p -> presetRow.addView(chip(tr(p.name), if (p.name == sel) ACCENT else 0x33FFFFFF) { vm.setPitchSemis(p.semis); vm.applyFxPreset(1, p.name, p.fx) }) }
                    st.userPresets[1].orEmpty().forEach { p -> presetRow.addView(chip("★" + p.name, if (p.name == sel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                }
                else -> {
                    cardPresets.forEach { (n, fx) -> presetRow.addView(chip(tr(n), if (n == sel) ACCENT else 0x33FFFFFF) { vm.applyFxPreset(2, n, fx) }) }
                    st.userPresets[2].orEmpty().forEach { p -> presetRow.addView(chip("★" + p.name, if (p.name == sel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                }
            }
        }
    }

    private fun toggleMute() {
        val want = !MicInjector.micMuted
        Thread {
            val err = MicInjector.setMicMute(want)
            h.post {
                if (err != null) android.widget.Toast.makeText(applicationContext, tr("Couldn't mute: {0}", err), android.widget.Toast.LENGTH_SHORT).show()
                else android.widget.Toast.makeText(applicationContext, if (want) tr("Mic muted: others can't hear you; sound effects and local audio still play") else tr("Unmuted"), android.widget.Toast.LENGTH_SHORT).show()
                paintRing(vm()?.state?.value?.liveOn == true); refresh(true)
            }
        }.start()
    }

    /** Sound-pack button: id -> button (update text/color in place when playback state changes) */
    private val sfxChips = LinkedHashMap<String, Pair<TextView, String>>()
    private var sfxStop: View? = null
    /** Horizontal scroll position per group (keyed by group name, restored after rebuild / re-attaching the window) */
    private val sfxScrollX = HashMap<String, Int>()
    private val sfxScrolls = HashMap<String, HorizontalScrollView>()

    private fun rebuildSfx(vm: MainViewModel?, st: UiState?) {
        sfxScrolls.forEach { (k, v) -> sfxScrollX[k] = v.scrollX }
        val y = bodyScroll?.scrollY ?: 0
        sfxRow.removeAllViews(); sfxChips.clear(); sfxScrolls.clear(); sfxStop = null
        sfxHead.forEach { it.visibility = View.VISIBLE }; sfxRow.visibility = View.VISIBLE
        if (vm == null || st == null) return
        if (st.sounds.isEmpty()) sfxRow.addView(chip(tr("Import sounds in the app"), 0x33FFFFFF) { openApp() })
        val stopWrap = LinearLayout(this).apply { setPadding(0, sdp(2), 0, sdp(2)); visibility = View.GONE
            addView(chip(tr("■ Stop sound"), 0xFFE5484D.toInt()) { vm()?.stopSound() }) }
        sfxStop = stopWrap; sfxRow.addView(stopWrap)
        // Grouped display: one small title + one horizontal scrolling row per group
        st.sounds.filter { it.pack !in st.packsOff }.groupBy { it.pack }.forEach { (pack, list) ->
            val title = when (pack) { SoundBoard.PACK_FX -> tr("Preset SFX"); SoundBoard.PACK_LOCAL -> tr("Local Audio"); else -> PresetSfxNames.displayName(pack, I18n.indonesian) }
            sfxRow.addView(TextView(this).apply { text = "▍$title"; setTextColor(0xFFBBBBBB.toInt()); textSize = 10.5f * ps; setPadding(0, sdp(4), 0, sdp(3)) })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            list.forEach { so ->
                val c = chip(PresetSfxNames.displayName(so.name, I18n.indonesian), 0x33FFFFFF, onLong = { vm()?.playSoundSpeaker(so.id) }) { vm()?.playSound(so.id) }
                sfxChips[so.id] = c to PresetSfxNames.displayName(so.name, I18n.indonesian); row.addView(c)
            }
            val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
            sfxScrolls[pack] = hs
            sfxRow.addView(hs)
            sfxScrollX[pack]?.let { x -> hs.post { hs.scrollTo(x, 0) } }
        }
        bodyScroll?.let { b -> b.post { b.scrollTo(0, y) } }
    }

    private fun paintSfx(st: UiState?) {
        val playing = st?.sfxPlaying
        sfxChips.forEach { (id, p) ->
            val (c, name) = p; val on = id == playing
            val t = (if (on) "▶ " else "") + name
            if (c.text.toString() != t) { c.text = t; c.background = round(if (on) ACCENT else 0x33FFFFFF, R2) }
        }
        sfxStop?.visibility = if (playing != null) View.VISIBLE else View.GONE
        if (st != null) {
            // All sound packs off: hide the whole column (title + spacing + content); show again when any pack is on or a pack is playing
            val hide = st.sounds.isNotEmpty() && st.sounds.none { it.pack !in st.packsOff } && playing == null
            sfxHead.forEach { it.visibility = if (hide) View.GONE else View.VISIBLE }
            sfxRow.visibility = if (hide) View.GONE else View.VISIBLE
        }
    }

    private fun paintRec(st: UiState?) {
        if (!::recBtn.isInitialized) return
        val rec = st?.recording == true; val busy = st?.clipBusy == true; val playing = st?.qqPlaying == true
        recBtn.text = when {
            st == null -> tr("Open the app first")
            busy -> "${st.clipStage} ${Math.round(st.clipProgress * 100)}%"
            recCancel -> tr("Release to cancel")
            rec -> tr("Recording %d:%02d · release to convert, slide up to cancel").format(st.recElapsedMs / 60000, st.recElapsedMs / 1000 % 60)
            else -> tr("Hold to record a line")
        }
        recBtn.background = round(when { recCancel -> 0xFFE5484D.toInt(); rec -> ACCENT; busy -> 0x22FFFFFF; else -> 0x33FFFFFF }, R2)
        if (::playBtn.isInitialized) {
            val has = st?.qqPendingName != null && !busy && !rec
            playBtn.text = if (playing) "■" else "▶"
            playBtn.alpha = if (has || playing) 1f else 0.35f
            playBtn.background = round(if (playing) ACCENT else 0x33FFFFFF, R2)
        }
    }

    private var recCancel = false
    /** Normal-mode floating window: manually play/stop the most recent conversion result */
    private fun playButton() = TextView(this).apply {
        setTextColor(Color.WHITE); textSize = 14f * ps; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setPadding(sdp(16), sdp(12), sdp(16), sdp(12)); text = "▶"
        setOnClickListener {
            cancelHide()
            val vm = vm(); val st = vm?.state?.value
            when {
                vm == null || st == null -> openApp()
                st.qqPlaying -> vm.stopQqLoop()
                st.clipBusy || st.recording -> {}
                st.qqPendingName == null -> android.widget.Toast.makeText(applicationContext, tr("No recording yet, hold to record first"), android.widget.Toast.LENGTH_SHORT).show()
                else -> vm.clipPlay(st.liveMode.coerceAtMost(1))
            }
            h.postDelayed({ paintRec(vm()?.state?.value) }, 80); scheduleHide()
        }
    }
    private fun recButton() = TextView(this).apply {
        setTextColor(Color.WHITE); textSize = 14f * ps; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setPadding(sdp(12), sdp(12), sdp(12), sdp(12))
        var y0 = 0f; var active = false
        setOnTouchListener { v, e ->
            val vm = vm(); val st = vm?.state?.value
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelHide(); active = false; recCancel = false
                    when {
                        vm == null || st == null -> openApp()
                        st.clipBusy -> {}
                        !vm.hasMicPermission() -> { android.widget.Toast.makeText(applicationContext, tr("Microphone permission is required to record"), android.widget.Toast.LENGTH_SHORT).show(); openApp() }
                        else -> { y0 = e.rawY; active = true; v.parent?.requestDisallowInterceptTouchEvent(true)
                            runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY) }; vm.clipStart() }
                    }
                    h.postDelayed({ paintRec(vm()?.state?.value) }, 80)
                }
                MotionEvent.ACTION_MOVE -> if (active) { val c = y0 - e.rawY > dp(72); if (c != recCancel) { recCancel = c; paintRec(st) } }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (active && vm != null) {
                        val cur = st?.liveMode?.coerceAtMost(1) ?: 0
                        if (recCancel || e.actionMasked == MotionEvent.ACTION_CANCEL) vm.clipCancel() else vm.clipStop(cur, autoPlay = false)
                    }
                    active = false; recCancel = false
                    h.postDelayed({ paintRec(vm()?.state?.value) }, 80); scheduleHide()
                }
            }
            true
        }
    }

    private fun statText(): String {
        val am = getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val avail = mi.availMem / (1 shl 20); val total = mi.totalMem / (1 shl 20)
        val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val ss = if (MicInjector.liveOn) MicInjector.sysStat() else null
        val cpu = ss?.cpu?.takeIf { it >= 0 }?.let { "%.0f%%".format(it) } ?: "—"
        val temp = ss?.temp?.takeIf { it > 0 }?.let { "%.0f℃".format(it) } ?: if (bat > 0) tr("Battery %.0f℃").format(bat / 10f) else "—"
        val rss = ss?.rssMb?.takeIf { it > 0 }?.let { "${it}M" } ?: "—"
        // Single-line display: no breaks within a segment (non-breaking spaces), breaks only between segments when width is insufficient
        val segs = mutableListOf("CPU $cpu", temp, tr("RAM %.1f/%.1fG").format(avail / 1024f, total / 1024f) + if (mi.lowMemory) " ⚠" else "")
        if (ss != null) { segs += tr("Proc {0}", rss); segs += tr("Underruns {0}", ss.underruns) } else segs += tr("Voice changing not started")
        // Inside each segment, glue with non-breaking spaces + word joiner (U+2060), breaking only between segments, avoiding characters split across lines
        return segs.joinToString("  ") { seg -> seg.replace(' ', '\u00A0').toList().joinToString("\u2060") }
    }

    private fun remove() {
        h.removeCallbacksAndMessages(null)
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null; running = false
        LiveService.refresh(applicationContext)
    }
}
