// MicMask: system power-saving mode awareness + reading the system "animation duration scale" (shared by the
// Appearance "turn off blur in power saving mode" setting and the expand/collapse animations).
// Approach follows katiusu/NetPilot (Apache-2.0) core/PowerSaveWatcher.kt: ACTION_POWER_SAVE_MODE_CHANGED is
// registered only once per process, and all callers read the same state. This file is original MicMask code
// (changed to StateFlow so Compose can subscribe directly), GPL-3.0.
package com.taocrypt.micmask.ui2.chrome

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** System power-saving mode (PowerManager.isPowerSaveMode). Treated as off when it cannot be read: slightly higher power use is preferable to wrongly degrading quality */
object PowerSave {
    private val _on = MutableStateFlow(false)
    val on: StateFlow<Boolean> = _on
    @Volatile private var registered = false

    /** Idempotent: on first call, reads the current value once and registers the broadcast */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        _on.value = read(app)
        if (registered) return
        registered = true
        runCatching {
            ContextCompat.registerReceiver(app, object : BroadcastReceiver() {
                override fun onReceive(c: Context?, i: Intent?) {
                    if (i?.action != PowerManager.ACTION_POWER_SAVE_MODE_CHANGED) return
                    val v = read(app)
                    if (v != _on.value) {
                        _on.value = v
                        runCatching { com.taocrypt.micmask.L.i(if (v) "System power-saving mode: on (blur off per appearance setting)" else "System power-saving mode: off") }
                    }
                }
            }, IntentFilter(PowerManager.ACTION_POWER_SAVE_MODE_CHANGED), ContextCompat.RECEIVER_NOT_EXPORTED)
        }.onFailure { runCatching { com.taocrypt.micmask.L.w("Failed to register power-saving mode listener: ${it.message ?: it.javaClass.simpleName}") } }
    }

    private fun read(ctx: Context): Boolean = runCatching {
        (ctx.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode ?: false
    }.getOrDefault(false)
}

/** Whether system power-saving mode is currently on (updates live with system changes) */
@Composable
fun rememberPowerSave(): Boolean {
    val ctx = LocalContext.current
    remember { PowerSave.install(ctx) }
    val on by PowerSave.on.collectAsState()
    return on
}

/** System developer option "Animator duration scale"; "Remove animations" = 0 */
fun animatorScale(ctx: Context): Float = runCatching {
    Settings.Global.getFloat(ctx.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
}.getOrDefault(1f)

/** Whether the system has animations disabled (duration scale is 0). Compose animations follow this scale too; here it is used to skip expand/collapse transitions directly */
@Composable
fun rememberAnimationsOff(): Boolean {
    val ctx = LocalContext.current
    return remember(ctx) { animatorScale(ctx) == 0f }
}
