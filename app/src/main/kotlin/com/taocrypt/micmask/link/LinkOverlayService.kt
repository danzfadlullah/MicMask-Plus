package com.taocrypt.micmask.link

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.TextView
import com.taocrypt.micmask.L
import com.taocrypt.micmask.Prefs
import com.taocrypt.micmask.tr

/**
 * Link performance overlay (round 6, interaction and style redone in round7): a small translucent single-line capsule
 * at the top centre of the screen showing end-to-end latency (dot colour graded: <150 ms green, <300 yellow, higher red) - jitter / buffer - loss - bitrate - peer inference time - local CPU - encryption / sidetone.
 *  - Completely independent of the voice-conversion overlay (LiveFloatService); shown only when the "performance overlay" is on and link send/receive is active;
 *  - The window is only as large as the capsule (WRAP_CONTENT + FLAG_NOT_TOUCH_MODAL); touches elsewhere on the screen still go to the app below;
 *  - round7: centred horizontally by default, flush under the status bar / notch safe-area bottom edge (no longer over the status bar - touches there were eaten by the status bar,
 *    which is inferred to be the cause of alpha.18's "long-press cannot drag, tap does not switch"); long-press then drag (dragging does not count as a tap), position remembered by screen fraction on release;
 *    tap toggles full / compact (compact shows latency only); after screen rotation: re-centre to the top if never dragged, otherwise convert by fraction.
 * Not a Service: use an Application Context with a TYPE_APPLICATION_OVERLAY window (with the "display over other apps" permission); [LinkHub] calls [sync] when send/receive starts and stops.
 */
@SuppressLint("StaticFieldLeak")
object LinkOverlayService {
    private val main = Handler(Looper.getMainLooper())
    private var view: LinearLayout? = null
    private var text: TextView? = null
    private var lp: WindowManager.LayoutParams? = null
    private var app: Context? = null
    private var compact = false
    private val tick = object : Runnable { override fun run() { refresh(); if (view != null) main.postDelayed(this, 500) } }
    /** Reposition on rotation / resolution change */
    private var cfgCb: android.content.ComponentCallbacks? = null
    private var lastW = 0; private var lastH = 0

    /** Show or remove according to the switch + send/receive state + permission (callable from any thread) */
    fun sync(ctx: Context) {
        val c = ctx.applicationContext
        main.post {
            val st = LinkHub.state.value
            // round8: permission check now uses OverlayPerm (canDrawOverlays + appops + addView probe; on HyperOS canDrawOverlays may be stale), logged on every check
            val want = st.overlay && (st.txOn || st.rxOn) && (view != null || OverlayPerm.granted(c, "performance overlay display"))
            if (want && view == null) show(c) else if (!want && view != null) hide()
        }
    }

    private fun dp(v: Int) = (v * (app?.resources?.displayMetrics?.density ?: 3f) + 0.5f).toInt()

    /** Current screen width/height (including system bars; the window is placed in full-screen coordinates with FLAG_LAYOUT_IN_SCREEN) */
    private fun screen(wm: WindowManager, c: Context): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else c.resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    /** Bottom edge of the top safe area (larger of status bar and notch); falls back to status_bar_height when unreadable */
    @SuppressLint("DiscouragedApi")
    private fun safeTop(wm: WindowManager, c: Context): Int {
        if (Build.VERSION.SDK_INT >= 30) runCatching {
            val ins = wm.currentWindowMetrics.windowInsets
                .getInsetsIgnoringVisibility(android.view.WindowInsets.Type.statusBars() or android.view.WindowInsets.Type.displayCutout())
            return ins.top
        }
        val id = c.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) c.resources.getDimensionPixelSize(id) else dp(24)
    }

    /** Place at the remembered position (or centred at the top by default); gravity = TOP|CENTER_HORIZONTAL, x is the offset from the screen centre line */
    private fun place(wm: WindowManager, c: Context, v: View, p: WindowManager.LayoutParams) {
        val (w, h) = screen(wm, c); lastW = w; lastH = h
        val top = safeTop(wm, c)
        val sp = Prefs.main(c)
        if (!sp.getBoolean("link_overlay_moved", false)) { p.x = 0; p.y = top }
        else {
            val vw = maxOf(v.width, dp(40)); val vh = maxOf(v.height, dp(16))
            val cx = (sp.getFloat("link_overlay_rx", 0.5f) * w).toInt()
            val ty = (sp.getFloat("link_overlay_ry", 0f) * h).toInt()
            p.x = (cx - w / 2).coerceIn(-(w - vw) / 2, (w - vw) / 2)
            p.y = ty.coerceIn(top, maxOf(top, h - vh))
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun show(c: Context) {
        app = c
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        compact = Prefs.main(c).getBoolean("link_overlay_compact", false)
        val tv = TextView(c).apply {
            setTextColor(Color.WHITE); textSize = 10f
            // Light font weight (300); sans-serif-light below Android 9
            typeface = if (Build.VERSION.SDK_INT >= 28) Typeface.create(Typeface.DEFAULT, 300, false) else Typeface.create("sans-serif-light", Typeface.NORMAL)
            maxLines = 1; isSingleLine = true; includeFontPadding = false; letterSpacing = 0f
        }
        val v = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
            background = GradientDrawable().apply { cornerRadius = dp(9).toFloat(); setColor(0x66101014) }
            setPadding(dp(7), dp(1), dp(7), dp(2))
            addView(tv)
        }
        val p = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            if (Build.VERSION.SDK_INT >= 28) layoutInDisplayCutoutMode = if (Build.VERSION.SDK_INT >= 30) WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS else WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            title = "MicMask link overlay"
        }
        place(wm, c, v, p)
        // Long-press (system long-press duration) enters dragging; releasing after a drag does not count as a tap; releasing before the long-press with movement within touchSlop is a tap (toggles full / compact)
        val slop = android.view.ViewConfiguration.get(c).scaledTouchSlop
        val longMs = android.view.ViewConfiguration.getLongPressTimeout().toLong()
        var downX = 0f; var downY = 0f; var startX = 0; var startY = 0
        var dragging = false; var cancelled = false
        val arm = Runnable { if (!cancelled) { dragging = true; v.alpha = 0.7f; runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) } } }
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startX = p.x; startY = p.y; dragging = false; cancelled = false
                    main.postDelayed(arm, longMs); true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    if (!dragging) { if (kotlin.math.abs(dx) > slop || kotlin.math.abs(dy) > slop) { cancelled = true; main.removeCallbacks(arm) } }
                    else {
                        val (w, h) = screen(wm, c); val top = safeTop(wm, c)
                        p.x = (startX + dx.toInt()).coerceIn(-(w - v.width) / 2, (w - v.width) / 2)
                        p.y = (startY + dy.toInt()).coerceIn(top, maxOf(top, h - v.height))
                        runCatching { wm.updateViewLayout(v, p) }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(arm)
                    if (dragging) {
                        v.alpha = 1f
                        val (w, h) = screen(wm, c)
                        Prefs.main(c).edit().putBoolean("link_overlay_moved", true)
                            .putFloat("link_overlay_rx", (p.x + w / 2f) / w).putFloat("link_overlay_ry", p.y.toFloat() / h).apply()
                    } else if (!cancelled && e.actionMasked == MotionEvent.ACTION_UP) {
                        compact = !compact; Prefs.main(c).edit().putBoolean("link_overlay_compact", compact).apply(); refresh()
                    }
                    dragging = false
                    true
                }
                else -> false
            }
        }
        runCatching { wm.addView(v, p) }.onFailure { L.w("Link audio: performance overlay failed to show (addView ${it.javaClass.simpleName}: ${it.message}; canDrawOverlays=${Settings.canDrawOverlays(c)} appops=${OverlayPerm.appOps(c)})"); return }
        L.i("Link audio: performance overlay shown (addView succeeded)")
        view = v; text = tv; lp = p
        // Width changes with content (full / compact): if dragged, re-clamp by fraction; if not dragged, gravity centring keeps it automatically
        v.addOnLayoutChangeListener { _, l, _, r, _, ol, _, or2, _ ->
            if (r - l != or2 - ol && Prefs.main(c).getBoolean("link_overlay_moved", false)) main.post { if (view === v) { place(wm, c, v, p); runCatching { wm.updateViewLayout(v, p) } } }
        }
        cfgCb = object : android.content.ComponentCallbacks {
            override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
                // Window metrics update a moment after rotation; reposition slightly later
                main.postDelayed({
                    val vv = view ?: return@postDelayed; val pp = lp ?: return@postDelayed
                    val (w, h) = screen(wm, c)
                    if (w != lastW || h != lastH) { place(wm, c, vv, pp); runCatching { wm.updateViewLayout(vv, pp) } }
                }, 150)
            }
            @Deprecated("Deprecated in Java") override fun onLowMemory() {}
        }.also { c.registerComponentCallbacks(it) }
        L.i("Link audio: performance overlay shown")
        main.post(tick)
    }

    private fun hide() {
        val v = view ?: return
        view = null; text = null
        runCatching { (app?.getSystemService(Context.WINDOW_SERVICE) as WindowManager).removeView(v) }
        cfgCb?.let { cb -> runCatching { app?.unregisterComponentCallbacks(cb) } }; cfgCb = null
        main.removeCallbacks(tick)
        L.i("Link audio: performance overlay closed")
    }

    private fun levelColor(ms: Int): Int = when { ms < 0 -> 0xFF9E9E9E.toInt(); ms < 150 -> 0xFF4ADE80.toInt(); ms < 300 -> 0xFFFBBF24.toInt(); else -> 0xFFF87171.toInt() }

    private fun refresh() {
        val tv = text ?: return
        val st = LinkHub.state.value
        val b = SpannableStringBuilder()
        fun dim(s: String) { val a = b.length; b.append(s); b.setSpan(ForegroundColorSpan(0xB3FFFFFF.toInt()), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        val e2e = st.e2eMs
        val a = b.length; b.append("●"); b.setSpan(ForegroundColorSpan(levelColor(e2e)), a, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        b.append(if (e2e >= 0) " $e2e ms" else " — ms")
        if (!compact) {
            val crypto = listOf(st.txCrypto, st.rxCrypto).firstOrNull { it.isNotEmpty() }
            dim(" · "); b.append(tr("jit {0}", "%.0f".format(st.jitterMs))); dim(" / "); b.append(tr("buf {0}", st.rxBufMs))
            val loss = if (st.txPeerLoss >= 0f) "%.1f%%".format(st.txPeerLoss * 100) else if (st.rxPackets > 0) "%.1f%%".format(st.rxLost * 100.0 / (st.rxPackets + st.rxLost)) else "—"
            dim(" · "); b.append(tr("loss {0}", loss))
            if (st.txKbps > 0) { dim(" · "); b.append("${st.txKbps}k") }
            val node = Regex("(\\d+) ms").find(st.vcPeer.ifEmpty { st.vcNodeLine })?.groupValues?.get(1)
            if (node != null) { dim(" · "); b.append(tr("infer {0}", node)) }
            val (cpu, _, _) = LinkHub.sysLoad()
            dim(" · "); b.append("CPU $cpu%")
            if (LinkMonitor.src != LinkMonitor.SRC_NONE) { dim(" · "); b.append(tr("mon {0}", if (LinkMonitor.latencyMs >= 0) "${LinkMonitor.latencyMs}" else "—")) }
            if (crypto != null && crypto != tr("Encrypted")) { dim(" · "); val c0 = b.length; b.append(tr("Unencrypted")); b.setSpan(ForegroundColorSpan(0xFFFBBF24.toInt()), c0, b.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE) }
        }
        tv.text = b
    }
}
