package com.taocrypt.micmask

import android.os.Bundle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.launch
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.viewmodel.compose.viewModel
import android.os.SystemClock
import android.view.View
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.withFrameNanos
import androidx.core.animation.doOnEnd
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen

class MainActivity : ComponentActivity() {

    private var vmRef: MainViewModel? = null
    /** uiround2: quick-settings tile requested starting voice conversion (remember it before the UI exists, run it once the ViewModel is ready) */
    private var tileToggle = false

    /** Keep the splash screen until the first frame is drawn, to avoid showing a blank window */
    @Volatile private var firstFrame = false

    override fun onCreate(savedInstanceState: Bundle?) {
        // Previous launch crashed -> go to the :crash process prompt page first (export log / safe mode / ignore); initialize nothing here
        if (CrashGuard.onLaunch(applicationContext)) {
            super.onCreate(savedInstanceState)
            CrashActivity.open(this, "prompt")
            finish()
            return
        }
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val t0 = SystemClock.uptimeMillis()
        // Proceed once the first frame is ready, or after at most 0.8 seconds
        splash.setKeepOnScreenCondition { !firstFrame && SystemClock.uptimeMillis() - t0 < 800 }
        splash.setOnExitAnimationListener { p ->
            // Exit: background and icon fade out together (like GitHub); the icon does not stay behind alone
            p.view.animate().alpha(0f).setDuration(180)
                .setInterpolator(android.view.animation.AccelerateInterpolator())
                .withEndAction { p.remove() }.start()
        }
        enableEdgeToEdge()
        L.init(applicationContext)
        I18n.init(applicationContext)
        if (savedInstanceState == null) handleIntent(intent)
        // Launch check: also check when the switch is off, only for forced updates (Updater only pops up when forced)
        com.taocrypt.micmask.update.Updater.check(applicationContext, silent = true)
        setContent {
            val vm: MainViewModel = viewModel()
            vmRef = vm
            com.taocrypt.micmask.ui2.V2App(vm)
            LaunchedEffect(vm) { if (tileToggle) runTileToggle(vm) }
            LaunchedEffect(Unit) { withFrameNanos { }; firstFrame = true; CrashGuard.onFirstFrame(applicationContext) }
        }
        if (CrashGuard.safeMode) android.widget.Toast.makeText(this,
            tr("Safe mode: plugins and experimental features were not loaded and nothing auto-connected. Next normal launch is back to normal."), android.widget.Toast.LENGTH_LONG).show()
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(i: android.content.Intent?) {
        if (i?.getBooleanExtra(LiveTileService.EXTRA_TOGGLE, false) == true) {
            i.removeExtra(LiveTileService.EXTRA_TOGGLE)
            tileToggle = true
            vmRef?.let { runTileToggle(it) }
        }
        if (i?.getBooleanExtra("open_update", false) == true) com.taocrypt.micmask.update.Updater.dialog.value = true
        // Entered via "Share" or "Open with" from QQ/WeChat/a file manager (borrowed from mobile-rvc): let the UI dispatch by extension
        val uris = when (i?.action) {
            android.content.Intent.ACTION_SEND -> listOfNotNull(androidx.core.content.IntentCompat.getParcelableExtra(i, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java))
            android.content.Intent.ACTION_SEND_MULTIPLE -> androidx.core.content.IntentCompat.getParcelableArrayListExtra(i, android.content.Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
            android.content.Intent.ACTION_VIEW -> listOfNotNull(i.data)
            else -> emptyList()
        }
        if (uris.isNotEmpty()) {
            // Round 6: the share/open-with target was "Import into MicMask sound pack" (activity-alias .SfxImport) -> import a sound pack. round10 removed that alias (only "Import into MicMask" remains); kept here only for old shortcuts
            val toSfx = i?.component?.className?.endsWith(".SfxImport") == true
            L.i("Received share/open for ${uris.size} files type=${i?.type}${if (toSfx) " (importing sound pack)" else ""}")
            SharedIn.toSfx = toSfx; SharedIn.uris.value = uris; i?.action = null
        }
    }

    /**
     * Tile "live voice conversion" start: the app is in the foreground, start with toggleLive() just like the "Start" button (the mic foreground service can only start in the foreground).
     * After 1.5 seconds, if conversion is running and no missing-model / permission explainer popped up, send the app to the background back to the previous app; otherwise stay in the app to show the prompt.
     */
    private fun runTileToggle(vm: MainViewModel) {
        if (!tileToggle) return
        tileToggle = false
        if (vm.state.value.liveOn || com.taocrypt.micmask.inject.MicInjector.liveOn) { LiveTileService.requestUpdate(this); return }
        vm.toggleLive()
        LiveTileService.requestUpdate(this)
        lifecycleScope.launch {
            kotlinx.coroutines.delay(1500)
            val st = vm.state.value
            val needUi = !st.liveOn || st.baseMissDialog || st.mv2MissDialog.isNotEmpty() || st.shellNoRouteAsk || st.shizukuCompatAsk
            L.i("Quick settings tile: starting voice conversion ${if (st.liveOn) "started" else "not started"}${if (needUi) ", staying in the app to show the prompt" else ", returning to the previous app"}")
            if (!needUi) moveTaskToBack(true)
        }
    }

    // Refresh status when returning from the system permission page / accessibility settings
    override fun onResume() {
        super.onResume()
        vmRef?.refreshQqWatchState()
        vmRef?.refreshInjectState()
        vmRef?.refreshFloatingState()
        vmRef?.refreshLiveFloat()
        // Audio relay "auto-connect": on returning to the foreground, restore receiving / connect to the paired receiver (switch under "Advanced" on the relay page, on by default)
        if (!CrashGuard.safeMode) com.taocrypt.micmask.link.LinkHub.onForeground()
    }
}

/** Files sent in via external share/open-with; cleared after the UI takes them */
object SharedIn {
    val uris = kotlinx.coroutines.flow.MutableStateFlow<List<android.net.Uri>>(emptyList())
    /** This batch of files was shared/opened in via "Import into MicMask sound pack" */
    @Volatile var toSfx = false
}
