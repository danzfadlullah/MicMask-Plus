package com.taocrypt.micmask.repo

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.taocrypt.micmask.L
import com.taocrypt.micmask.R
import com.taocrypt.micmask.tr

/**
 * Foreground service used during model/TTS/asset downloads: persistent progress notification + partial wake lock.
 * On the Xiaomi M332BF, 2604FRK1EC, and OnePlus PJD110, switching to the background breaks downloads (SocketException / model download failed),
 * presumably because background apps are network-throttled / frozen; while a foreground service runs the app does not count as background (alpha.7).
 * The download itself still runs in a ViewModel coroutine; this service only handles "keep-alive + show progress".
 */
class DownloadService : Service() {
    private var wake: PowerManager.WakeLock? = null
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        com.taocrypt.micmask.I18n.init(applicationContext)
        runCatching {
            ServiceCompat.startForeground(this, NID, note(applicationContext),
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        }.onFailure { L.w("Download foreground service failed to start: ${it.message}"); gate.onDestroyed(); stopSelf(); return START_NOT_STICKY }
        // round5: the download finished before startForeground (e.g. failed immediately with no repository enabled) -> now already foreground, stop after pairing
        if (gate.onForeground()) { L.i("Download foreground service: download already ended early, stopping immediately after going foreground"); stopSelf(); return START_NOT_STICKY }
        if (wake == null) runCatching {
            wake = (getSystemService(POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "micmask:download").apply { setReferenceCounted(false); acquire(60 * 60_000L) }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wake?.release() }; wake = null
        gate.onDestroyed()
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        super.onDestroy()
    }

    companion object {
        private const val CH = "model_download"
        private const val NID = 4107
        @Volatile private var title = ""
        @Volatile private var pct = -1
        @Volatile private var sub = ""
        @Volatile private var lastNotify = 0L
        @Volatile private var running = false
        /** round5: pairing of startForegroundService with startForeground / stopService (see FgStopGate) */
        private val gate = FgStopGate()

        private fun nm(ctx: Context): NotificationManager {
            val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null)
                nm.createNotificationChannel(NotificationChannel(CH, tr("Model downloads"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            return nm
        }

        private fun note(ctx: Context): android.app.Notification {
            nm(ctx)
            val open = ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.let {
                PendingIntent.getActivity(ctx, 0, it, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT) }
            val text = (if (pct >= 0) "$pct%" else tr("Preparing download…")) + if (sub.isNotEmpty()) " · $sub" else ""
            return NotificationCompat.Builder(ctx, CH).setSmallIcon(R.drawable.ic_notify)
                .setContentTitle(title).setContentText(text)
                .setOnlyAlertOnce(true).setOngoing(true).setSilent(true).setShowWhen(false)
                .setCategory(NotificationCompat.CATEGORY_PROGRESS)
                .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
                .setProgress(100, pct.coerceAtLeast(0), pct < 0)
                .apply { if (open != null) setContentIntent(open) }.build()
        }

        /** Called when a download starts (a foreground service can only be started while the app is in the foreground); [topic] = DownloadNetHint.TOPIC_* (network-hint item 3 resource download page anchor; originally what to search on the Tencent Channel) */
        fun start(ctx: Context, what: String, topic: Int = DownloadNetHint.TOPIC_GENERIC) {
            title = tr("Downloading {0}", what); pct = -1; sub = ""; running = true
            DownloadNetHint.begin(topic)   // dl-net-hint: show the network explanation only once per download
            gate.onStartRequested()
            runCatching {
                val i = Intent(ctx, DownloadService::class.java)
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            }.onFailure { L.w("Download foreground service failed to start: ${it.message}"); gate.onDestroyed() }
        }

        /** Progress 0..1; refresh the notification at most once every 0.5 s */
        fun progress(ctx: Context, p: Float, name: String) {
            DownloadNetHint.item(name)   // round7: record the file being downloaded; network / failure hints use it to give the base or voice tag
            if (!running) return
            pct = (p * 100).toInt().coerceIn(0, 100); sub = name
            val now = System.currentTimeMillis()
            if (now - lastNotify < 500) return
            lastNotify = now
            runCatching { nm(ctx).notify(NID, note(ctx)) }
        }

        fun stop(ctx: Context) {
            running = false
            // round5: stopService must not be called before the service has called startForeground (the system would throw ForegroundServiceDidNotStartInTimeException and crash the main thread);
            // record a "pending stop"; onStartCommand stops itself once it has gone foreground
            if (gate.onStopRequested()) runCatching { ctx.stopService(Intent(ctx, DownloadService::class.java)) }
            else L.i("Download foreground service: not yet foreground, waiting until it goes foreground before stopping")
        }
    }
}
