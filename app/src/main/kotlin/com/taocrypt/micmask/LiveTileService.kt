package com.taocrypt.micmask

import android.app.PendingIntent
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService

/**
 * uiround2: Quick Settings tile (uiround3: renamed to "MicMask", identical in both languages and not translated; icon switched to the monochrome vector ic_qs_micmask from the official MicMask logo (generated from the official logo SVG), tinted by the system for light/dark) -- one tap toggles realtime voice conversion, tile light/dark follows the conversion state.
 *
 * - Off: reuses MainViewModel.toggleLive() directly (falls back to MicInjector.stopLive + LiveService.stop when no UI exists in the App process); stopping needs no foreground permission.
 * - On: Android 12+ forbids starting a foreground service from the background and since Android 14 microphone-type foreground services must also start in the foreground, so everything goes through MainActivity:
 *   startActivityAndCollapse opens the App (with [EXTRA_TOGGLE]) and the App, now in the foreground, calls the same toggleLive() as the "Start" button;
 *   if after starting no missing-model / permission explanation popped up, it automatically returns to the previous app (MainActivity.runTileToggle).
 *   When not ready (missing model, Shizuku not authorized, blocking announcement, etc.) it stays in the App showing the existing hints and dialogs.
 * State sync: MainViewModel calls [requestUpdate] when liveOn changes; the tile also re-reads state every time the system wakes it to listen (when Quick Settings is pulled down).
 */
class LiveTileService : TileService() {

    companion object {
        const val EXTRA_TOGGLE = "tile_toggle_live"

        /** Voice-conversion state changed: ask the system to re-read tile state promptly (ignored by the system if the tile was not added) */
        fun requestUpdate(ctx: Context) {
            runCatching { requestListeningState(ctx.applicationContext, ComponentName(ctx.applicationContext, LiveTileService::class.java)) }
        }

        private fun liveNow(): Boolean =
            MainViewModel.current?.state?.value?.liveOn == true || com.taocrypt.micmask.inject.MicInjector.liveOn
    }

    override fun onStartListening() {
        super.onStartListening()
        render()
    }

    override fun onClick() {
        super.onClick()
        runCatching { I18n.init(applicationContext) }
        val vm = MainViewModel.current
        if (liveNow()) {
            L.i("Quick settings tile: stop live voice changing")
            if (vm != null) vm.toggleLive()
            else {
                com.taocrypt.micmask.inject.MicInjector.stopLive(applicationContext)
                LiveService.stop(applicationContext)
            }
            render()
            return
        }
        L.i("Quick settings tile: start live voice changing (via App foreground start)")
        val i = Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            .putExtra(EXTRA_TOGGLE, true)
        runCatching {
            if (Build.VERSION.SDK_INT >= 34) {
                startActivityAndCollapse(PendingIntent.getActivity(this, 7, i, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            } else {
                @Suppress("DEPRECATION") startActivityAndCollapse(i)
            }
        }.onFailure { L.w("Quick settings tile: failed to open the App: ${it.message}") }
    }

    private fun render() {
        val t = qsTile ?: return
        runCatching { I18n.init(applicationContext) }
        val on = liveNow()
        t.state = if (on) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        t.label = "MicMask"
        t.icon = Icon.createWithResource(this, R.drawable.ic_qs_micmask)
        if (Build.VERSION.SDK_INT >= 29) t.subtitle = if (on) tr("Live") else tr("Off")
        t.contentDescription = "MicMask，" + (if (on) tr("Live") else tr("Off"))
        runCatching { t.updateTile() }
    }
}
