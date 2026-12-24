package com.taocrypt.micmask.repo

/**
 * Slow / interrupted download network hint (dl-net-hint): the pure-Kotlin decision logic, easy to unit-test on the JVM; for dialog state see [DownloadNetHint].
 */
object DownloadNetRules {
    /** Average speed below [SLOW_MIN_BPS] sustained for this long counts as a "slow download" */
    const val SLOW_WINDOW_MS = 15_000L
    const val SLOW_MIN_BPS = 100L * 1024
    /** Sampling interval (fed on every read, but at most one point recorded per this interval) */
    const val SAMPLE_MS = 500L

    private val NET_TYPES = listOf("SocketException", "SocketTimeoutException", "UnknownHostException", "ConnectException",
        "EOFException", "SSLException", "SSLHandshakeException", "SSLProtocolException", "NoRouteToHostException", "InterruptedIOException",
        "PortUnreachableException", "HttpRetryException")
    private val NET_WORDS = listOf("timeout", "timed out", "unable to resolve host", "connection reset", "connection refused", "connection abort",
        "failed to connect", "end of stream", "network is unreachable", "broken pipe", "socketexception", "eofexception", "ssl",
        "ended early", "download interrupted", "http 5", "http 429", "http 408")

    /** Whether this looks like a network problem (disconnect, timeout, DNS, connection reset, 5xx...); checksum failures, LFS pointers, manifest errors, etc. do not count */
    fun isNetwork(t: Throwable?): Boolean {
        var e = t; var depth = 0
        while (e != null && depth < 6) {
            if (e is InterruptedException) return false
            val n = e.javaClass.simpleName
            if (NET_TYPES.any { n == it }) return true
            val m = e.message.orEmpty().lowercase()
            if (NET_WORDS.any { m.contains(it) }) return true
            e = e.cause; depth++
        }
        return false
    }
}

/** Within a single download, report only once when "sustained average < [DownloadNetRules.SLOW_MIN_BPS] over [DownloadNetRules.SLOW_WINDOW_MS]" */
class SlowDownloadDetector(private val windowMs: Long = DownloadNetRules.SLOW_WINDOW_MS, private val minBps: Long = DownloadNetRules.SLOW_MIN_BPS) {
    private val pts = ArrayDeque<LongArray>()   // [t, cumulative bytes]
    private var cum = 0L
    var fired = false; private set

    /** [bytes] bytes read (may be 0, to advance time); returns true only the first time it is judged slow, false forever after */
    @Synchronized fun add(tMs: Long, bytes: Long): Boolean {
        if (pts.isEmpty()) pts.addLast(longArrayOf(tMs, 0L))
        cum += bytes
        if (tMs - pts.last()[0] >= DownloadNetRules.SAMPLE_MS) pts.addLast(longArrayOf(tMs, cum))
        // Keep the window start: the last point with t <= tMs - window serves as the baseline
        while (pts.size >= 2 && pts[1][0] <= tMs - windowMs) pts.removeFirst()
        if (fired) return false
        val base = pts.first()
        val span = tMs - base[0]
        if (span < windowMs) return false
        val bps = (cum - base[1]) * 1000 / span
        if (bps < minBps) { fired = true; return true }
        return false
    }
}

/**
 * round7: refine the download entry (since round8 used to pick anchors on the official resource download page, originally Tencent Channel search tags) (pure logic, no Android / Compose). [entry] = entry DownloadNetHint.TOPIC_*, [item] = file name / TTS path being downloaded (empty = file download not started yet).
 * AI voice conversion / file voice conversion: hubert / rmvpe / fcpe -> #RVC base model (TOPIC_RVC_BASE), everything else (voice synthesizer, index, sentence-level model) -> #RVC voice model (TOPIC_RVC_VOICE);
 * Text-to-speech: reference voices under ref/ -> #GPT-SoVITS voice model (TOPIC_TTS_VOICE), everything else -> #GPT-SoVITS base model (TOPIC_TTS_BASE); other entries unchanged.
 */
object DownloadTopic {
    fun isRvcBase(name: String): Boolean = name.substringAfterLast('/').lowercase().let {
        it.startsWith("hubert") || it.startsWith("rmvpe") || it.startsWith("fcpe")
    }

    fun refine(entry: Int, item: String): Int = when {
        item.isBlank() -> entry
        entry == DownloadNetHint.TOPIC_MODEL || entry == DownloadNetHint.TOPIC_FILE ->
            if (isRvcBase(item)) DownloadNetHint.TOPIC_RVC_BASE else DownloadNetHint.TOPIC_RVC_VOICE
        entry == DownloadNetHint.TOPIC_TTS -> if (item.startsWith("ref/")) DownloadNetHint.TOPIC_TTS_VOICE else DownloadNetHint.TOPIC_TTS_BASE
        else -> entry
    }
}

/**
 * round8: the official site's "resource download" guide page (site/resources/index.html, one card per resource type, fixed anchor ids). The app only builds this one address + anchor,
 * and never writes any model-repository / cloud-drive address; when the page is opened with ?r=<id> or #<id> it auto-scrolls to the matching card and highlights it (both are included, for compatibility with browsers / launch methods that drop #).
 * Pure logic, covered by unit test ResourcePageTest (does not call tr()).
 */
object ResourcePage {
    /** Official site domain (reused by AboutLinks.SITE on the About page). The upstream site domain (micmask.taocrypt.com) is not used; links point to this fork's repo. */
    const val SITE = "https://github.com/danzfadlullah/MicMask-Plus"
    const val URL = SITE

    const val RVC_BASE = "rvc-base"
    const val RVC_VOICE = "rvc-voice"
    const val MV2_BASE = "meanvc2-base"
    const val MV2_VOICE = "meanvc2-voice"
    const val TTS_BASE = "gptsovits-base"
    const val TTS_VOICE = "gptsovits-voice"
    const val SOUNDPACK = "soundpack"
    const val SHIZUKU = "shizuku"
    val ALL = listOf(RVC_BASE, RVC_VOICE, MV2_BASE, MV2_VOICE, TTS_BASE, TTS_VOICE, SOUNDPACK, SHIZUKU)

    /** Resource page address; the fork repo does not support anchors, so all anchors resolve to the repo URL */
    fun url(anchor: String? = null): String = URL

    /**
     * Download entry (DownloadNetHint.TOPIC_*, already refined by [DownloadTopic.refine]) -> resource page anchor; the first is the primary button; empty = entry cannot be distinguished, open the top of the page.
     * When an AI voice conversion / file voice conversion entry does not yet know which type is missing: the RVC base model is already on this device ([rvcBaseReady] = true) -> offer only the RVC voice;
     * none (false) -> base first, then voice, two buttons; unknown (null) -> voice first, then base. Text-to-speech entry -> base first, then voice (the base is required).
     */
    fun anchors(topic: Int, rvcBaseReady: Boolean? = null): List<String> = when (topic) {
        DownloadNetHint.TOPIC_MV2 -> listOf(MV2_BASE)
        DownloadNetHint.TOPIC_SFX -> listOf(SOUNDPACK)
        DownloadNetHint.TOPIC_RVC_BASE, DownloadNetHint.TOPIC_FCPE -> listOf(RVC_BASE)
        DownloadNetHint.TOPIC_RVC_VOICE -> listOf(RVC_VOICE)
        DownloadNetHint.TOPIC_TTS_BASE -> listOf(TTS_BASE)
        DownloadNetHint.TOPIC_TTS_VOICE -> listOf(TTS_VOICE)
        DownloadNetHint.TOPIC_MODEL, DownloadNetHint.TOPIC_FILE -> when (rvcBaseReady) {
            true -> listOf(RVC_VOICE)
            false -> listOf(RVC_BASE, RVC_VOICE)
            null -> listOf(RVC_VOICE, RVC_BASE)
        }
        DownloadNetHint.TOPIC_TTS -> listOf(TTS_BASE, TTS_VOICE)
        else -> emptyList()
    }
}
