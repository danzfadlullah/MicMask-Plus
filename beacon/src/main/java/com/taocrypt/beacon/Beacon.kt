package com.taocrypt.beacon

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder
import java.security.SecureRandom
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Beacon client SDK.
 *
 * - When baseUrl or clientKey is empty the whole SDK is disabled (all calls are no-ops), so the open-source repository need not contain secrets.
 * - Analytics is off by default; call [setAnalyticsEnabled](true) only after user consent.
 * - Only an anonymous install_id is used; IMEI / MAC / Android ID are never read.
 */
object Beacon {
    class Options(
        /** e.g. https://beacon-api.example.workers.dev, without a trailing slash */
        val baseUrl: String,
        val appId: String,
        val clientKey: String,
        /** versionCode, used for notice/flag conditions and update checks */
        val versionCode: Long,
        /** Distribution channel, e.g. github, play */
        val channel: String = "",
        /** Update track: stable / beta */
        val track: String = "stable",
        val debug: Boolean = false,
        /** Public key for verifying sponsor status (SPKI DER base64); defaults to the Beacon server public key */
        val sponsorPublicKey: String = SponsorSig.DEFAULT_KEY,
        /** versionName, only used to show the real version number in backend stats; read from PackageInfo.versionName automatically when empty */
        val versionName: String? = null,
        /**
         * Merge same-name events with identical props before reporting (adds `_n` count and `_te` last time to props) to save server writes.
         * Requires server support for `_n` / `_te`; set the backend flag `beacon_coalesce` to false to disable remotely.
         */
        val coalesce: Boolean = true,
    )

    private const val TAG = "Beacon"
    private const val SESSION_TIMEOUT = 30 * 60_000L
    private const val MAX_QUEUE = 500
    private const val BATCH = 50
    /** Periodic reporting interval. Also reports immediately when entering the background, when the queue reaches [BATCH] entries (after merging), or when [flush] is called; the queue is persisted on every track, so nothing is lost if the process is killed */
    private const val FLUSH_INTERVAL_S = 300L
    /** Delay before resending leftover local events (unsent from last time) found at startup */
    private const val LEFTOVER_DELAY_S = 30L
    /** Per-request body size limit, kept below the server LIMITS.bodyBytes (16 KB) with margin; exceeding it returns 413 and the whole batch is dropped */
    private const val MAX_BODY = 15_000

    private val io = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "beacon").apply { isDaemon = true } }
    private val main = Handler(Looper.getMainLooper())
    private lateinit var app: Context
    private lateinit var prefs: SharedPreferences
    private var opts: Options? = null
    private val queue = ArrayList<JSONObject>()
    private var sessionId = ""
    private var lastActive = 0L
    private var started = 0

    @Volatile var config: BeaconConfig? = null
        private set

    val isEnabled: Boolean get() = opts != null

    /** Call in Application.onCreate */
    @JvmStatic
    fun init(context: Context, options: Options) {
        app = context.applicationContext
        prefs = app.getSharedPreferences("beacon", Context.MODE_PRIVATE)
        if (options.baseUrl.isBlank() || options.clientKey.isBlank() || options.appId.isBlank()) {
            log("baseUrl / appId / clientKey is empty, SDK disabled")
            return
        }
        opts = options
        prefs.getString("config", null)?.let { runCatching { config = BeaconConfig(JSONObject(it)) } }
        io.execute {
            loadQueue()
            if (synchronized(queue) { queue.isNotEmpty() }) io.schedule({ flushNow() }, LEFTOVER_DELAY_S, TimeUnit.SECONDS)
        }
        (app as? Application)?.registerActivityLifecycleCallbacks(Lifecycle)
        io.scheduleWithFixedDelay({ flushNow() }, FLUSH_INTERVAL_S, FLUSH_INTERVAL_S, TimeUnit.SECONDS)
    }

    // ---------------- Analytics ----------------

    /**
     * Essential analytics events (added in the MicMask copy): launch (active users), and notice/slot impressions and clicks.
     * When [setEssentialEnabled] is on, these events are still reported even if full analytics is off, and without device model or OS version.
     */
    private val ESSENTIAL = setOf("\$launch", "\$notice_view", "\$notice_click", "\$slot_view", "\$slot_click")

    /** Whether the user consented to analytics (default false). Disabling clears non-essential events from the local queue */
    @JvmStatic
    fun setAnalyticsEnabled(enabled: Boolean) {
        if (!::prefs.isInitialized) return
        prefs.edit().putBoolean("analytics", enabled).apply()
        if (!enabled) io.execute { dropQueued(); saveQueue() }
    }

    @JvmStatic
    fun isAnalyticsEnabled(): Boolean = ::prefs.isInitialized && prefs.getBoolean("analytics", false)

    /** Essential analytics switch (added in the MicMask copy; enable after the user accepts the usage notice). Disabling clears essential events from the queue */
    @JvmStatic
    fun setEssentialEnabled(enabled: Boolean) {
        if (!::prefs.isInitialized) return
        prefs.edit().putBoolean("essential", enabled).apply()
        if (!enabled) io.execute { dropQueued(); saveQueue() }
    }

    @JvmStatic
    fun isEssentialEnabled(): Boolean = ::prefs.isInitialized && prefs.getBoolean("essential", false)

    private fun allowed(name: String) = isAnalyticsEnabled() || (isEssentialEnabled() && name in ESSENTIAL)

    /** Remove events not allowed under the current two switches from the queue */
    private fun dropQueued() = synchronized(queue) {
        val full = isAnalyticsEnabled(); val ess = isEssentialEnabled()
        queue.removeAll { !full && !(ess && it.optString("n") in ESSENTIAL) }
    }

    /** Anonymous install ID (randomly generated; changes on uninstall/reinstall) */
    @JvmStatic
    fun installId(): String {
        prefs.getString("iid", null)?.let { return it }
        val b = ByteArray(16).also { SecureRandom().nextBytes(it) }
        val id = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        prefs.edit().putString("iid", id).apply()
        return id
    }

    /**
     * Track an event. name: starts with a letter, max 40 chars; up to 10 props, values are string/number/boolean.
     * Discarded if analytics consent has not been given.
     */
    @JvmStatic
    @JvmOverloads
    fun track(name: String, props: Map<String, Any?> = emptyMap()) {
        if (opts == null || !allowed(name)) return
        val now = System.currentTimeMillis()
        touchSession(now)
        val p = JSONObject()
        for ((k, v) in props.entries.take(10)) {
            when (v) {
                is String -> p.put(k, v.take(100))
                is Number, is Boolean -> p.put(k, v)
                else -> {}
            }
        }
        val e = JSONObject().put("n", name).put("t", now).put("p", p)
        io.execute { enqueue(e) }
    }

    /**
     * Synchronous [track] (added in the MicMask copy): waits (up to [timeoutMs]) until the event is written to the local queue file before returning.
     * For crash handlers — the process is about to be killed, so async writes would not finish in time.
     */
    @JvmStatic
    @JvmOverloads
    fun trackSync(name: String, props: Map<String, Any?> = emptyMap(), timeoutMs: Long = 1500) {
        if (opts == null || !allowed(name)) return
        val p = JSONObject()
        for ((k, v) in props.entries.take(10)) {
            when (v) {
                is String -> p.put(k, v.take(100))
                is Number, is Boolean -> p.put(k, v)
                else -> {}
            }
        }
        val e = JSONObject().put("n", name).put("t", System.currentTimeMillis()).put("p", p)
        val write = Runnable {
            synchronized(queue) { queue.add(e); while (queue.size > MAX_QUEUE) queue.removeAt(0) }
            saveQueue()
        }
        if (Thread.currentThread().name == "beacon") { write.run(); return }
        runCatching { io.submit(write).get(timeoutMs, TimeUnit.MILLISECONDS) }.onFailure {
            // Write thread busy/timed out: write on the current thread directly (may race with the queue thread, but better than dropping it)
            runCatching { write.run() }
        }
    }

    @JvmStatic
    fun screen(name: String) = track("\$screen", mapOf("name" to name))

    /** Report immediately (also called automatically when entering the background) */
    @JvmStatic
    fun flush() { if (opts != null) io.execute { flushNow() } }

    /** Delete all server data for this install and reset install_id */
    @JvmStatic
    @JvmOverloads
    fun forgetMe(callback: ((Boolean) -> Unit)? = null) {
        val o = opts
        if (o == null) { callback?.let { main.post { it(false) } }; return }
        val iid = installId()
        io.execute {
            val ok = runCatching { Http.request("${o.baseUrl}/v1/${o.appId}/forget", "POST", o.clientKey, JSONObject().put("iid", iid).toString()).code == 200 }.getOrDefault(false)
            if (ok) {
                prefs.edit().remove("iid").apply()
                synchronized(queue) { queue.clear() }; saveQueue()
            }
            callback?.let { main.post { it(ok) } }
        }
    }

    // ---------------- Config ----------------

    /** Fetch config (notices, slots, flags, updates) with ETag caching; callback on the main thread */
    @JvmStatic
    @JvmOverloads
    fun fetchConfig(callback: ((BeaconConfig?) -> Unit)? = null) {
        val o = opts
        if (o == null) { callback?.let { main.post { it(null) } }; return }
        io.execute {
            val q = buildString {
                append("ver=").append(o.versionCode)
                append("&lang=").append(enc(Locale.getDefault().toLanguageTag()))
                if (o.channel.isNotEmpty()) append("&ch=").append(enc(o.channel))
                append("&track=").append(enc(o.track))
                append("&iid=").append(installId())
            }
            val r = runCatching { Http.request("${o.baseUrl}/v1/${o.appId}/config?$q", "GET", o.clientKey, etag = prefs.getString("etag", null)) }.getOrNull()
            when (r?.code) {
                200 -> runCatching {
                    config = BeaconConfig(JSONObject(r.body))
                    prefs.edit().putString("config", r.body).putString("etag", r.etag).apply()
                }
                304 -> {}
                else -> log("fetchConfig failed: ${r?.code} ${r?.body}")
            }
            callback?.let { main.post { it(config) } }
        }
    }

    @JvmStatic fun flag(key: String, default: Boolean) = config?.flag(key, default) ?: default
    @JvmStatic fun flag(key: String, default: Long) = config?.flag(key, default) ?: default
    @JvmStatic fun flag(key: String, default: String) = config?.flag(key, default) ?: default

    // ---------------- Notices ----------------

    /** Select notices that should be shown now per frequency rules (excluding already-shown once / shown-today daily notices) */
    @JvmStatic
    fun pendingNotices(): List<Notice> {
        val c = config ?: return emptyList()
        val today = System.currentTimeMillis() / 86_400_000L
        val list = c.notices.filter {
            when {
                it.force == "block" -> true
                it.force == "ack" -> prefs.getLong("na_${it.id}", -1) != it.rev && !shownThisLaunch.contains(it.id)
                prefs.getLong("nm_${it.id}", -1) == it.rev -> false  // User tapped "Don't show again" (same revision)
                else -> when (it.frequency) {
                "once" -> prefs.getLong("n_${it.id}", -1) != it.rev
                "daily" -> prefs.getLong("nd_${it.id}", -1) != today
                    else -> !shownThisLaunch.contains(it.id)
                }
            }
        }
        // block > ack (forced reading) > normal
        return list.sortedBy { when (it.force) { "block" -> 0; "ack" -> 1; else -> 2 } }
    }

    /** Currently active blocking notice (e.g. service maintenance); when non-null the user should be prevented from continuing. The built-in dialog handles this automatically */
    @JvmStatic
    fun blockingNotice(): Notice? = config?.notices?.firstOrNull { it.force == "block" }

    /** User confirmed reading a forced notice (called automatically by the built-in dialog); not shown again for the same revision, but confirmation is required again after the notice changes */
    @JvmStatic
    fun markNoticeAcked(n: Notice) {
        prefs.edit().putLong("na_${n.id}", n.rev).apply()
        track("\$notice_ack", mapOf("notice" to n.id))
    }

    /** User checked "Don't show again": not shown for the same revision (rev); shown again if the backend changes the content (rev changes). Blocking/forced-reading notices are unaffected */
    @JvmStatic
    fun markNoticeMuted(n: Notice) {
        prefs.edit().putLong("nm_${n.id}", n.rev).apply()
        track("\$notice_mute", mapOf("notice" to n.id))
    }

    private val shownThisLaunch = HashSet<Long>()

    /** Mark a notice as shown (called automatically by the built-in dialog) */
    @JvmStatic
    fun markNoticeShown(n: Notice) {
        shownThisLaunch.add(n.id)
        prefs.edit().putLong("n_${n.id}", n.rev).putLong("nd_${n.id}", System.currentTimeMillis() / 86_400_000L).apply()
        track("\$notice_view", mapOf("notice" to n.id))
    }

    @JvmStatic
    fun reportNoticeClick(n: Notice, button: String) = track("\$notice_click", mapOf("notice" to n.id, "button" to button))

    /** Show pending dialog notices one by one with the system AlertDialog */
    @JvmStatic
    fun showNotices(activity: Activity) = Ui.showNotices(activity, pendingNotices().filter { it.style == "dialog" || it.force != "none" })

    // ---------------- Banners ----------------

    /** Banners to show now (already ordered by the backend, with time and conditions filtered) */
    @JvmStatic fun banners(): List<Banner> = config?.banners ?: emptyList()
    /** Call when a banner first enters the screen (reported only once per banner per launch) */
    @JvmStatic fun reportBannerView(b: Banner) { if (bannerSeen.add(b.id)) track("\$banner_view", mapOf("banner" to b.id)) }
    @JvmStatic fun reportBannerClick(b: Banner) = track("\$banner_click", mapOf("banner" to b.id))
    /** Report a click; if there is popup content and an Activity was passed, show the popup first (button then navigates), otherwise open the link in the browser directly */
    @JvmStatic fun openBanner(context: Context, b: Banner) {
        reportBannerClick(b)
        if (b.popup.isNotBlank() && context is android.app.Activity) Ui.showBannerPopup(context, b)
        else b.url?.let { Ui.openUrl(context, it) }
    }

    /** Zero-dependency mini image loader (background thread download + memory cache), callback on main thread; null on failure. Projects already using Glide/Coil can just use those */
    @JvmStatic fun loadImage(url: String, maxWidthPx: Int = 1080, callback: (android.graphics.Bitmap?) -> Unit) = Images.load(url, maxWidthPx, callback)
    private val bannerSeen = HashSet<Long>()

    // ---------------- Slots ----------------

    @JvmStatic fun pickSlot(position: String): Slot? = config?.pickSlot(position)
    @JvmStatic fun reportSlotView(s: Slot) = track("\$slot_view", mapOf("slot" to s.id, "pos" to s.position))
    @JvmStatic fun reportSlotClick(s: Slot) = track("\$slot_click", mapOf("slot" to s.id, "pos" to s.position))

    /** Report a click and open the slot link in the browser */
    @JvmStatic
    fun openSlot(context: Context, s: Slot) { reportSlotClick(s); s.url?.let { Ui.openUrl(context, it) } }

    // ---------------- Update ----------------

    @JvmStatic fun update(): Update? = config?.update

    /** Show a dialog when an update is available; cannot be dismissed when force=true. Returns whether it was shown */
    @JvmStatic
    @JvmOverloads
    fun showUpdateDialog(activity: Activity, ignoreSkipped: Boolean = false): Boolean {
        val u = update() ?: return false
        if (!u.force && !ignoreSkipped && prefs.getLong("skip", -1) == u.versionCode) return false
        track("\$update_view", mapOf("to" to u.versionCode))
        Ui.showUpdate(activity, u) { prefs.edit().putLong("skip", u.versionCode).apply() }
        return true
    }

    // ---------------- Feedback ----------------

    // ---------------- Sponsors ----------------

    /** Fetch the public sponsor wall (sponsors, manual contributors, GitHub contributors, tiers); no analytics consent needed; callback on main thread, null on failure */
    @JvmStatic
    fun fetchSponsors(callback: (SponsorWall?) -> Unit) {
        val o = opts
        if (o == null) { main.post { callback(null) }; return }
        io.execute {
            val r = runCatching { Http.request("${o.baseUrl}/v1/${o.appId}/sponsors", "GET", o.clientKey) }.getOrNull()
            val w = if (r?.code == 200) runCatching { SponsorWall.parse(JSONObject(r.body)) }.getOrNull() else null
            main.post { callback(w) }
        }
    }

    /** This device's sponsor expiry time (ms): from the sponsor field of the latest config; returned only if the signature verifies and it has not expired, otherwise null */
    @JvmStatic
    fun sponsorUntil(): Long? {
        val o = opts ?: return null
        val s = config?.raw?.optJSONObject("sponsor") ?: return null
        val until = s.optLong("until"); val iat = s.optLong("iat"); val sig = s.optString("sig")
        if (until <= System.currentTimeMillis() || sig.isEmpty()) return null
        return until.takeIf { SponsorSig.verify(o.sponsorPublicKey, o.appId, installId(), until, iat, sig) }
    }

    /** Whether this device is a valid sponsor device (can be used to hide slots) */
    @JvmStatic fun isSponsor(): Boolean = sponsorUntil() != null

    /** Afdian order link; the order binds to this device automatically; empty planId means a custom amount */
    @JvmStatic
    fun sponsorOrderUrl(planId: String? = null): String? {
        val o = opts ?: return null
        val p = if (planId.isNullOrEmpty()) "" else "plan_id=${enc(planId)}&"
        return "https://afdian.com/order/create?${p}product_type=0&custom_order_id=${enc("${o.appId}:${installId()}")}"
    }

    /** "Already sponsored? Enter order number": refetches config automatically after a successful bind; callback on main thread */
    @JvmStatic
    fun bindSponsor(orderNo: String, callback: (SponsorBindResult) -> Unit) {
        val o = opts
        if (o == null) { main.post { callback(SponsorBindResult(false, null, 0, "disabled", null)) }; return }
        io.execute {
            val body = JSONObject().put("iid", installId()).put("order_no", orderNo.trim()).toString()
            val r = runCatching { Http.request("${o.baseUrl}/v1/${o.appId}/sponsors/bind", "POST", o.clientKey, body) }.getOrNull()
            val j = runCatching { JSONObject(r!!.body) }.getOrNull() ?: JSONObject()
            val res = if (r?.code == 200) SponsorBindResult(true, j.optLong("until"), j.optInt("evicted"), null, null)
                else SponsorBindResult(false, null, 0, j.optStringOrNull("error") ?: "network", if (j.has("next_at")) j.optLong("next_at") else null)
            if (res.ok) { prefs.edit().remove("etag").apply(); fetchConfig { main.post { callback(res) } } } else main.post { callback(res) }
        }
    }


    /**
     * Submit feedback (2-2000 chars). meta can hold extra info such as device model, max 10 entries; callback on main thread.
     * files: attachments (max 5, each ≤8MB, ≤12MB total), supporting screenshots png/jpg/webp/gif/heic, screen recordings mp4, pdf, zip/gz,
     * and txt/log/json/csv/xml/md text. May be a content:// or file:// Uri, or a java.io.File.
     */
    @JvmStatic
    @JvmOverloads
    fun sendFeedback(content: String, contact: String? = null, meta: Map<String, Any?> = emptyMap(), files: List<Any> = emptyList(), callback: ((Boolean, String?) -> Unit)? = null) {
        val o = opts
        if (o == null) { callback?.let { main.post { it(false, "disabled") } }; return }
        io.execute {
            val m = JSONObject().put("model", Build.MODEL ?: "").put("sdk", Build.VERSION.SDK_INT)
            for ((k, v) in meta.entries.take(8)) {
                if (v is String || v is Number || v is Boolean) m.put(k, v)
            }
            val b = JSONObject().put("content", content).put("ver", o.versionCode).put("meta", m)
            contact?.takeIf { it.isNotBlank() }?.let { b.put("contact", it) }
            if (isAnalyticsEnabled()) b.put("iid", installId())
            val parts = files.take(5).mapNotNull { f -> attachment(f) }
            val r = runCatching {
                if (parts.isEmpty()) Http.request("${o.baseUrl}/v1/${o.appId}/feedback", "POST", o.clientKey, b.toString())
                else Http.multipart("${o.baseUrl}/v1/${o.appId}/feedback", o.clientKey,
                    buildMap {
                        put("content", content); put("ver", o.versionCode.toString()); put("meta", m.toString())
                        contact?.takeIf { it.isNotBlank() }?.let { put("contact", it) }
                        if (isAnalyticsEnabled()) put("iid", installId())
                    }, parts)
            }.getOrNull()
            val ok = r?.code == 201
            // MicMask copy: errors include the HTTP status code, e.g. "file_too_large (413)", "429"
            val err = if (ok) null else if (r == null) "network" else {
                val e = runCatching { JSONObject(r.body).optString("error") }.getOrNull().orEmpty()
                if (e.isEmpty()) "${r.code}" else "$e (${r.code})"
            }
            callback?.let { main.post { it(ok, err) } }
        }
    }

    // ---------------- Internal ----------------

    private fun attachment(f: Any): Pair<String, () -> java.io.InputStream>? = when (f) {
        is File -> if (f.isFile) f.name to { f.inputStream() } else null
        is android.net.Uri -> {
            val name = runCatching {
                app.contentResolver.query(f, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                    if (c.moveToFirst()) c.getString(0) else null
                }
            }.getOrNull() ?: f.lastPathSegment ?: "file"
            name to { app.contentResolver.openInputStream(f) ?: throw java.io.FileNotFoundException(f.toString()) }
        }
        else -> null
    }

    private fun touchSession(now: Long) {
        if (sessionId.isEmpty() || now - lastActive > SESSION_TIMEOUT) {
            val b = ByteArray(12).also { SecureRandom().nextBytes(it) }
            sessionId = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        }
        lastActive = now
    }

    private var vnCache: String? = null
    private fun versionName(o: Options): String = o.versionName?.takeIf { it.isNotBlank() } ?: vnCache ?: runCatching {
        @Suppress("DEPRECATION") app.packageManager.getPackageInfo(app.packageName, 0).versionName
    }.getOrNull().orEmpty().also { vnCache = it }

    /** Call only on the io thread */
    private fun enqueue(e: JSONObject) {
        val size = synchronized(queue) {
            queue.add(e)
            if (queue.size > MAX_QUEUE) compactLocked()
            while (queue.size > MAX_QUEUE) queue.removeAt(0)
            if (queue.size >= BATCH) compactLocked()
            queue.size
        }
        saveQueue()
        if (size >= BATCH) flushNow()
    }

    private fun coalesceOn(o: Options) = o.coalesce && config?.flag("beacon_coalesce", true) != false

    /** Merge mergeable events in the queue (call while holding the queue lock); returns whether anything changed */
    private fun compactLocked(): Boolean {
        val o = opts ?: return false
        if (!coalesceOn(o) || queue.size < 2) return false
        val merged = Coalesce.merge(queue)
        if (merged === queue || merged.size == queue.size) return false
        queue.clear(); queue.addAll(merged)
        return true
    }

    /** Take a batch from the head of the queue: at most [BATCH] entries, and at most [budget] bytes once serialized (at least 1 entry) */
    private fun takeBatch(budget: Int): List<JSONObject> = synchronized(queue) {
        val out = ArrayList<JSONObject>(minOf(BATCH, queue.size))
        var bytes = 0
        for (e in queue) {
            if (out.size >= BATCH) break
            val len = e.toString().length + 1
            if (out.isNotEmpty() && bytes + len > budget) break
            out.add(e); bytes += len
        }
        out
    }

    private fun flushNow() {
        val o = opts ?: return
        val full = isAnalyticsEnabled()
        if (!full && !isEssentialEnabled()) return
        if (!full) dropQueued()
        if (synchronized(queue) { compactLocked() }) saveQueue()
        while (true) {
            val head = JSONObject()
                .put("iid", installId()).put("sid", sessionId.ifEmpty { "s" + installId() })
                .put("ver", o.versionCode).put("vn", versionName(o)).put("ch", o.channel)
                .put("os", if (full) "Android " + (Build.VERSION.RELEASE ?: "") else "Android").put("dev", if (full) Build.MODEL ?: "" else "")
                .put("lang", Locale.getDefault().toLanguageTag())
            val batch = takeBatch(MAX_BODY - head.toString().length - 8)
            if (batch.isEmpty()) return
            val body = head.put("ev", JSONArray(batch))
            val code = runCatching { Http.request("${o.baseUrl}/v1/${o.appId}/events", "POST", o.clientKey, body.toString()).code }.getOrDefault(-1)
            // Remove from queue on 2xx or 4xx (bad data; retrying is useless); keep 429/5xx/network errors for next time
            if (code in 200..299 || (code in 400..499 && code != 429)) {
                synchronized(queue) { repeat(batch.size) { if (queue.isNotEmpty()) queue.removeAt(0) } }
                saveQueue()
                if (code !in 200..299) log("events rejected: $code")
            } else {
                log("events report failed: $code, retrying later"); return
            }
        }
    }

    private val queueFile get() = File(app.filesDir, "beacon_queue.json")
    private fun loadQueue() = runCatching {
        if (!queueFile.exists()) return@runCatching
        val a = JSONArray(queueFile.readText())
        synchronized(queue) { for (i in 0 until a.length()) a.optJSONObject(i)?.let { queue.add(it) } }
    }
    /** Write to a temp file then rename (atomic replace): if the process is killed mid-write, no corrupt queue file is left behind */
    private fun saveQueue() = runCatching {
        val text = JSONArray(synchronized(queue) { queue.toList() }).toString()
        val tmp = File(app.filesDir, "beacon_queue.json.tmp")
        tmp.writeText(text)
        if (!tmp.renameTo(queueFile)) { queueFile.writeText(text); tmp.delete() }
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    private fun log(m: String) { if (opts?.debug != false) Log.d(TAG, m) }

    private object Lifecycle : Application.ActivityLifecycleCallbacks {
        override fun onActivityStarted(a: Activity) {
            if (started++ == 0) {
                val now = System.currentTimeMillis()
                val newSession = sessionId.isEmpty() || now - lastActive > SESSION_TIMEOUT
                if (newSession) track("\$launch")
                touchSession(now)
            }
        }
        override fun onActivityStopped(a: Activity) {
            if (--started <= 0) { started = 0; lastActive = System.currentTimeMillis(); flush() }
        }
        override fun onActivityCreated(a: Activity, b: Bundle?) {}
        override fun onActivityResumed(a: Activity) {}
        override fun onActivityPaused(a: Activity) {}
        override fun onActivitySaveInstanceState(a: Activity, b: Bundle) {}
        override fun onActivityDestroyed(a: Activity) {}
    }
}
