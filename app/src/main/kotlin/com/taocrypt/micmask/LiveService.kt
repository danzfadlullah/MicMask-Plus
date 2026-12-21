package com.taocrypt.micmask

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import com.taocrypt.micmask.inject.MicInjector

/** Foreground service: runs streaming RVC in the App process so switching to QQ/WeChat does not get it frozen by the system. */
class LiveService : Service() {

    companion object {
        private var pending: Pair<Triple<String, Float, (String) -> Unit>, Int>? = null
        private const val CH = "micmask_live"

        /**
         * round7 N12: startForegroundService was called but the service has not reached onStartCommand yet (startForeground not called).
         * Calling stopService then makes the system throw ForegroundServiceDidNotStartInTimeException and crash the App
         * (OnePlus PJZ110: repeated taps after a normal voice conversion start failure).
         */
        @Volatile private var starting = false
        @Volatile private var pendingStop = false

        fun start(ctx: Context, target: String, semis: Float, source: Int, status: (String) -> Unit) {
            pending = Triple(target, semis, status) to source
            starting = true; pendingStop = false
            ctx.startForegroundService(Intent(ctx, LiveService::class.java))
        }

        fun stop(ctx: Context) {
            // startForeground not yet called: cannot stopService directly; remember it and stopSelf after startForeground in onStartCommand
            if (starting) { pendingStop = true; pending = null; L.i("LiveService: stop received while starting, will stop after the foreground notification is attached"); return }
            ctx.stopService(Intent(ctx, LiveService::class.java))
        }

        /** Normal voice conversion / sound card: only a persistent notification (no inference in the App process) */
        fun notifyOnly(ctx: Context) {
            pending = null
            starting = true; pendingStop = false
            ctx.startForegroundService(Intent(ctx, LiveService::class.java))
        }

        /** Notification-bar "Stop" callback (set by the ViewModel, using the same stop flow as in-App) */
        @Volatile var onStop: (() -> Unit)? = null
        @Volatile var running = false; private set

        /** Refresh notification text and buttons after floating-window toggle / mode changes */
        fun refresh(ctx: Context) {
            if (!running) return
            scheduleNotify(ctx.applicationContext)
        }

        /**
         * Debounced refresh: repeated notify calls within a short window lose the last one to system
         * notification rate limiting (about 5/second), leaving the "enable/disable floating window" button
         * stuck on its old state. Send once after 300 ms, then again at 1200 ms.
         */
        private val ui by lazy { android.os.Handler(android.os.Looper.getMainLooper()) }
        private var appCtx: Context? = null
        private val doNotify = Runnable {
            val c = appCtx ?: return@Runnable
            if (running) runCatching { c.getSystemService(NotificationManager::class.java).notify(NID, build(c)) }
        }
        private val doNotifyLate = Runnable { doNotify.run() }

        private fun scheduleNotify(ctx: Context) {
            appCtx = ctx
            ui.removeCallbacks(doNotify); ui.removeCallbacks(doNotifyLate)
            ui.postDelayed(doNotify, 300)
            ui.postDelayed(doNotifyLate, 1200)
        }

        private const val NID = 42

        private fun build(ctx: Context): Notification {
            val mode = MicInjector.modeLabel ?: tr("Live Voice Changing")
            val open = PendingIntent.getActivity(ctx, 10, Intent(ctx, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), PendingIntent.FLAG_IMMUTABLE)
            val stop = PendingIntent.getService(ctx, 11, Intent(ctx, LiveService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
            val b = Notification.Builder(ctx, CH)
                .setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(tr("{0} running", mode))
                .setContentText(tr("Tap \"Stop\" to end, or tap \"Stop\" for the current mode in the app"))
                .setContentIntent(open)
                .setOngoing(true)
            val fl = PendingIntent.getService(ctx, 12, Intent(ctx, LiveService::class.java).setAction("float"), PendingIntent.FLAG_IMMUTABLE)
            b.addAction(Notification.Action.Builder(null, if (LiveFloatService.running) tr("Close floating window") else tr("Open floating window"), fl).build())
            b.addAction(Notification.Action.Builder(null, tr("Stop"), stop).build())
            return b.build()
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        L.init(applicationContext)
        I18n.init(applicationContext)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, tr("Live Voice Changing"), NotificationManager.IMPORTANCE_LOW))
        // round7 N12: attach the foreground notification first thing (must startForeground promptly after startForegroundService, otherwise crash)
        runCatching { goForeground() }.onFailure { L.w("LiveService: failed to attach the foreground notification: ${it.message}") }
        starting = false
        if (pendingStop) {
            pendingStop = false; pending = null
            L.i("LiveService: stop received before start, stopping immediately after the foreground notification is attached")
            stopSelf(); return START_NOT_STICKY
        }
        when (intent?.action) {
            "stop" -> {
                val f = onStop
                if (f != null) android.os.Handler(mainLooper).post { f() } else MicInjector.stopLive(applicationContext)
                stopSelf(); return START_NOT_STICKY
            }
            "float" -> {
                if (LiveFloatService.running) {
                    Prefs.main(applicationContext).edit().putBoolean("lf_on", false).apply()
                    LiveFloatService.toggle(applicationContext, false)
                } else if (FloatingPlayService.canDraw(this)) {
                    Prefs.main(applicationContext).edit().putBoolean("lf_on", true).apply()
                    LiveFloatService.toggle(applicationContext, true)
                } else {
                    startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
                }
                return START_NOT_STICKY
            }
        }
        running = true
        // The floating window may be created before or after the notification: refresh once more after a delay; button text follows LiveFloatService.running
        scheduleNotify(applicationContext)

        val p = pending ?: return START_NOT_STICKY
        pending = null
        val (target, semis, status) = p.first
        val source = p.second
        startWork(target, semis, status, source)
        return START_NOT_STICKY
    }

    private fun goForeground() {
        val n = build(this)
        // System permission mode: the real mic is recorded in the App process; a microphone-type foreground service is needed in the background to avoid system muting (Android 11+).
        // Other modes still use only mediaPlayback (recording is in the shell process) and do not enter here
        if (Build.VERSION.SDK_INT >= 30 && MicInjector.privMode && checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == android.content.pm.PackageManager.PERMISSION_GRANTED) {
            runCatching { startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE) }
                .onFailure { L.w("System-permission mode: microphone foreground service start failed (${it.message}), falling back to media playback type; recording may be muted after switching to background"); startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
        } else if (Build.VERSION.SDK_INT >= 29) startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
        else startForeground(NID, n)
    }

    private fun startWork(target: String, semis: Float, status: (String) -> Unit, source: Int) {
        Thread {
            val main = android.os.Handler(mainLooper)
            try {
                if (!MicInjector.shizukuGranted()) { main.post { status(MicInjector.notReadyMsg()) }; stopSelf(); return@Thread }
                main.post { status(tr("Handing models to the inject service…")) }
                val names = ModelStore.liveNames(applicationContext)
                val err = MicInjector.sendLiveModels(applicationContext, names)
                if (err != null) throw IllegalStateException(tr("Failed to transfer models: {0}", err))
                // Run inference in the shell process: when the App is backgrounded the system throttles/freezes it (11-28 s stalls seen in logs); the shell process is spared
                MicInjector.startLive(applicationContext, target, semis,
                    source, external = true,
                    primeMs = 380, rvcInShell = true) { msg ->
                    status(msg)
                    if (!MicInjector.liveOn) stopSelf()
                }
            } catch (t: Throwable) {
                L.e("LiveService", t)
                main.post { status(tr("Failed to start: {0}", t.message)) }
                stopSelf()
            }
        }.start()
    }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }
}
