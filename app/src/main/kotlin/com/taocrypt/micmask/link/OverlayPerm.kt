package com.taocrypt.micmask.link

import android.app.AppOpsManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Build
import android.os.Looper
import android.os.Process
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import com.taocrypt.micmask.L

/**
 * round8 (alpha.20): check for the "draw over other apps" permission.
 * User report (Xiaomi 25102RKBEC, HyperOS / Android 17, alpha.19): already allowed in system settings, but opening the performance overlay still prompted for permission, and no overlay record appeared in the logs.
 * Inference: on Xiaomi / HyperOS, Settings.canDrawOverlays may return a stale value (not refreshed after returning from the settings page), or appops is MODE_ALLOWED while canDrawOverlays is still false.
 * Now three checks; any one passing counts as granted, and every check is logged:
 *  1. Settings.canDrawOverlays;
 *  2. AppOpsManager OPSTR_SYSTEM_ALERT_WINDOW (unsafeCheckOpNoThrow / checkOpNoThrow) = MODE_ALLOWED;
 *  3. If the first two fail and we are on the main thread: addView a 1x1 transparent TYPE_APPLICATION_OVERLAY window directly; success (removed immediately after) counts as granted.
 */
object OverlayPerm {
    @Volatile private var lastLine = ""
    @Volatile private var lastNs = 0L

    /** appops result: 0 allowed / 1 ignored / 2 denied / 3 default (follows canDrawOverlays) / -1 unavailable */
    fun appOps(ctx: Context): Int = runCatching {
        val ao = ctx.getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
        if (Build.VERSION.SDK_INT >= 29) ao.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), ctx.packageName)
        else ao.checkOpNoThrow(AppOpsManager.OPSTR_SYSTEM_ALERT_WINDOW, Process.myUid(), ctx.packageName)
    }.getOrDefault(-1)

    /** Add a 1x1 transparent overlay window and remove it again: success = the system actually allows it (call only on the main thread) */
    fun probe(ctx: Context): Pair<Boolean, String> {
        if (Looper.myLooper() != Looper.getMainLooper()) return false to "Not on the main thread, not tried"
        val c = ctx.applicationContext
        val wm = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        val v = View(c)
        val p = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT).apply { alpha = 0f; title = "MicMask overlay probe" }
        return try {
            wm.addView(v, p)
            runCatching { wm.removeViewImmediate(v) }
            true to "Success"
        } catch (t: Throwable) {
            false to "${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /**
     * Whether the overlay can be shown. [why] is written to the log (where the check came from). When [tryAdd]=false, skip the addView probe (read-only state, e.g. periodic sync)
     */
    fun granted(ctx: Context, why: String, tryAdd: Boolean = true): Boolean {
        if (Build.VERSION.SDK_INT < 23) return true
        val cd = runCatching { Settings.canDrawOverlays(ctx) }.getOrDefault(false)
        val ops = appOps(ctx)
        var add = "Not tried"
        val ok = when {
            cd -> true
            ops == AppOpsManager.MODE_ALLOWED -> true
            tryAdd -> probe(ctx).also { add = it.second }.first
            else -> false
        }
        val line = "Overlay permission check [$why]: canDrawOverlays=$cd appops=${opsName(ops)} addView=$add → ${if (ok) "granted" else "not granted"} (${Build.MANUFACTURER}/${Build.MODEL} sdk=${Build.VERSION.SDK_INT})"
        val now = System.nanoTime()
        // Log the same result at most once every 10 s (overlay sync calls frequently)
        if (line != lastLine || now - lastNs > 10_000_000_000L) { lastLine = line; lastNs = now; if (ok) L.i(line) else L.w(line) }
        return ok
    }

    private fun opsName(m: Int) = when (m) { 0 -> "0 allowed"; 1 -> "1 ignored"; 2 -> "2 denied"; 3 -> "3 default"; 4 -> "4 foreground only"; -1 -> "unreadable"; else -> "$m" }
}
