package com.taocrypt.micmask.link

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import com.taocrypt.micmask.I18n
import com.taocrypt.micmask.L
import com.taocrypt.micmask.MainActivity
import com.taocrypt.micmask.R
import com.taocrypt.micmask.tr

/**
 * Link foreground service: network send/receive runs in the app process and relies on this service to avoid being frozen by the system after switching to QQ/WeChat/games.
 * Types mediaPlayback (receive playback / injection) + microphone (when voice conversion is off, the app records the raw microphone itself to send; added only with recording permission);
 * when both are denied, fall back to dataSync (keeps network send/receive alive only).
 *
 * alpha.31 (fixes ForegroundServiceDidNotStartInTimeException, user log crash-1104: auto-connect failed after 7 ms -> the foreground service had not yet
 * called startForeground when stopService arrived, crashing 6 times in 40 seconds):
 * - The first thing on every path in onCreate / onStartCommand is [ensureForeground] (including stop actions, repeated starts, and bad arguments);
 * - startForeground itself throwing: degrade the type step by step; if all fail, log and stopSelf, do not crash;
 * - Start/stop goes through [LinkFgGate] (main thread): already in the foreground -> send only a normal intent to refresh; not yet in the foreground -> do not stopService (wait until it reaches the foreground, then it stops itself),
 *   stopping right after reaching the foreground is deferred by 1.5 s, consecutively short-lived runs back off 1 s...30 s, and startForegroundService is no longer called repeatedly.
 */
class LinkService : Service() {
    companion object {
        private const val CH = "micmask_link"
        private const val NID = 43
        private const val ACTION_REFRESH = "refresh"
        private val main by lazy { Handler(Looper.getMainLooper()) }
        /** Read/written on the main thread only */
        private val gate = LinkFgGate()
        private var app: Context? = null
        private val timer = Runnable { app?.let { act(it, gate.onTimer(SystemClock.uptimeMillis())) } }

        fun start(ctx: Context) { val c = ctx.applicationContext; main.post { app = c; act(c, gate.onStartRequest(SystemClock.uptimeMillis())) } }
        fun stop(ctx: Context) { val c = ctx.applicationContext; main.post { app = c; act(c, gate.onStopRequest(SystemClock.uptimeMillis())) } }

        private fun act(c: Context, a: LinkFgGate.Action) {
            main.removeCallbacks(timer)
            when (a) {
                LinkFgGate.Action.START_FG -> runCatching { c.startForegroundService(Intent(c, LinkService::class.java)) }
                    .onFailure { gate.onForegroundFailed(SystemClock.uptimeMillis()); L.w("Link audio: foreground service failed to start ${it.message}") }
                // Already in the foreground: a normal intent only refreshes the notification (with a foreground service the app is not background, so startService is allowed)
                LinkFgGate.Action.REFRESH -> runCatching { c.startService(Intent(c, LinkService::class.java).setAction(ACTION_REFRESH)) }
                    .onFailure { L.w("Link audio: refreshing the foreground notification failed ${it.message}") }
                LinkFgGate.Action.STOP -> runCatching { c.stopService(Intent(c, LinkService::class.java)) }
                LinkFgGate.Action.SCHEDULE -> {
                    val wait = (gate.timerAt - SystemClock.uptimeMillis()).coerceAtLeast(0)
                    if (gate.want && gate.backoffMs() > 0) L.i("Link audio: foreground service stopped quickly ${gate.shortLived} times in a row; restarting in ${wait}ms (backoff)")
                    main.postDelayed(timer, wait)
                }
                LinkFgGate.Action.NONE, LinkFgGate.Action.STOP_SELF -> {}
            }
        }
    }

    private var lastType = ""

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        // First thing: enter the foreground (whatever onStartCommand brings next)
        ensureForeground("onCreate")
    }

    override fun onDestroy() {
        L.i("Link audio: foreground service stopped")
        val a = gate.onDestroyed(SystemClock.uptimeMillis())
        app?.let { act(it, a) }
        super.onDestroy()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // First thing: enter the foreground. Repeated starts / stop actions / bad arguments (null intent) all enter the foreground first, then do anything else
        if (!ensureForeground("onStartCommand")) return START_NOT_STICKY
        runCatching {
            if (intent?.action == "stop") { LinkHub.stopSend(); LinkHub.stopReceive(); stopSelf(); return START_NOT_STICKY }
        }.onFailure { L.w("Link audio: stopping send/receive failed ${it.message}"); stopSelf(); return START_NOT_STICKY }
        // The gate says it is no longer needed (the connection already failed / closed after the start request was issued): stop after entering the foreground, so the system will not declare a timeout
        if (!gate.want) { L.i("Link audio: send/receive had already ended when the foreground service started; stopping immediately"); stopSelf() }
        return START_NOT_STICKY
    }

    /** Enter the foreground: degrade step by step on notification/type errors; if all fail, log, stopSelf, and return false (no throw, no crash) */
    private fun ensureForeground(from: String): Boolean {
        runCatching { L.init(applicationContext); I18n.init(applicationContext) }
        val n = runCatching { buildNotification() }.getOrElse { e ->
            L.w("Link audio: notification build failed (${e.message}); using a simplified notification")
            runCatching { minimalNotification() }.getOrNull()
        }
        val type = if (n == null) null else startWithFallback(n)
        val now = SystemClock.uptimeMillis()
        if (type == null) {
            L.w("Link audio: foreground service failed to start with every type ($from); stopping the service")
            gate.onForegroundFailed(now)
            runCatching { stopSelf() }
            return false
        }
        if (type != lastType) { lastType = type; L.i("Link audio: foreground service $type ($from)") }
        if (gate.onForegroundUp(now) == LinkFgGate.Action.STOP_SELF && from == "onCreate") {
            // onStartCommand immediately re-checks and stopSelfs; here we only log a note
            L.i("Link audio: send/receive had already ended when the service came to the foreground; stopping soon")
        }
        return true
    }

    /** Try mediaPlayback|microphone (with recording permission) -> mediaPlayback -> dataSync in order; no type before Android 10. Returns the actual type, null if all fail */
    private fun startWithFallback(n: Notification): String? {
        if (Build.VERSION.SDK_INT < 29) return runCatching { startForeground(NID, n); "legacy" }
            .getOrElse { L.w("Link audio: foreground service failed to start: ${it.message}"); null }
        val mic = checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val tries = buildList {
            if (Build.VERSION.SDK_INT >= 30 && mic) add("mediaPlayback|microphone" to (ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK or ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE))
            add("mediaPlayback" to ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
            add("dataSync" to ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        }
        if (!mic) L.i("Link audio: no recording permission; foreground service without the microphone type")
        for ((name, t) in tries) {
            val r = runCatching { startForeground(NID, n, t) }
            if (r.isSuccess) return name
            L.w("Link audio: foreground service ($name) rejected: ${r.exceptionOrNull()?.javaClass?.simpleName} ${r.exceptionOrNull()?.message}; degrading")
        }
        return null
    }

    private fun channel() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, tr("Link"), NotificationManager.IMPORTANCE_LOW))
    }

    private fun minimalNotification(): Notification {
        channel()
        return Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_notify).setContentTitle(tr("Link")).setOngoing(true).build()
    }

    private fun buildNotification(): Notification {
        channel()
        val open = PendingIntent.getActivity(this, 20, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 21, Intent(this, LinkService::class.java).setAction("stop"), PendingIntent.FLAG_IMMUTABLE)
        val st = LinkHub.state.value
        val what = listOfNotNull(if (st.txOn) tr("Sending") else null, if (st.rxOn) tr("Receiving") else null).joinToString(" · ").ifEmpty { tr("Link") }
        // Round 6: when acting as an inference node, the notification states "voice-converting for X" (type is still mediaPlayback: the node streams the converted result back as an audio stream in real time)
        val node = st.vcServing.isNotEmpty() && st.vcNode
        val crypto = listOf(st.txCrypto, st.rxCrypto).firstOrNull { it.isNotEmpty() }
        return Notification.Builder(this, CH)
            .setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(if (node) tr("Changing voice for \"{0}\"", st.vcServing) else tr("Link {0}", what))
            .setContentText(if (LinkHub.proto != LinkHub.PROTO_MM) tr("Unencrypted LAN audio; use only on trusted networks")
                else if (crypto != null && crypto != tr("Encrypted")) tr("MicMask protocol, audio {0}", crypto) else tr("MicMask Link, encrypted"))
            .setContentIntent(open).setOngoing(true)
            .addAction(Notification.Action.Builder(null, tr("Stop"), stop).build())
            .build()
    }
}
