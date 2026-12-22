package com.taocrypt.micmask

import ai.alkove.Alkove
import ai.alkove.Event
import ai.alkove.Live
import ai.alkove.Models
import ai.alkove.Voiceprint
import java.io.File

/**
 * Voiceprint focus (Alkove Focus, shell-process side): in LiveRvc.pumpLoop, after io.pull and before the history window / input denoise / voiceprint gate / RVC,
 * run the 48 kHz mono PCM through ai.alkove.Live (Focus + Cue + Timbre), keeping only the enrolled voice (when not enrolled, keep the nearest, loudest voice).
 * The design follows the user's Alkove integration proposal (alkove-micmask.patch), rewritten for this repository as it stands.
 *
 *  - Fixed parameters: gate=false (PCM flows continuously to RVC), normalize=false (levels unchanged), sleep=true (Focus/Cue sleep after 2 s of silence).
 *  - Inside Live: 48k -> 16k (windowed sinc; real-time mode lags half a window = 12 48k samples) -> run Focus in 256-sample (16 ms) hops
 *    (Focus itself lags 256 samples) -> 16k -> 48k (another 12 16k samples of lag). Each push only emits samples that are ready, so the count need not equal the input;
 *    pumpLoop already accumulates by actual sample count, so nothing is padded and no raw audio is mixed in. Algorithmic latency is about 17-33 ms (depending on push vs 16 ms hop alignment, about 25 ms on average).
 *  - Output bandwidth 16 kHz (<= about 7 kHz): RVC's HuBERT / RMVPE take features at 16 kHz anyway, so the effect on voice-conversion results is small.
 *  - Models load from [dir] (the shell's model directory, delivered by the app via TX_LIVE_MODELS); Alkove.configure(dir) points at it, and sha256 is verified at load time.
 *  - Voiceprint JSON arrives from the app via the tune Parcel and persists to [dir]/alkove/voiceprint.json; Live reads it from there when built,
 *    and Live.setVoiceprint applies updates made while running (taking effect at the next silence segment). If it cannot be read (a voiceprint from another Timbre version), run with the nearest voice.
 *  - 2.1.1-alpha.6: processing moved to a dedicated alkove-focus thread ([process] only enqueues and collects processed results; live-pump no longer waits synchronously);
 *    if the oldest pending audio chunk has waited longer than [TIMEOUT_MS] without finishing -> pass that audio through raw instead (order preserved, logged as a "timeout bypass").
 *  - Load tiers, recoverable (debounced): enrolled [LV_FULL] -> if it cannot keep up (processing takes > [RT_LIMIT] of audio duration, or timeout bypass exceeds 20%) first downgrade to
 *    unenrolled (nearest voice) [LV_NEAR] -> if still unable, downgrade to full bypass [LV_BYPASS]; after a downgrade, cool down for [COOL0_S] seconds before trying to step up one tier
 *    (try directly from bypass; stepping from unenrolled to enrolled requires load < [UP_LIMIT]); if it falls behind again within 30 s of stepping up, double the cooldown (at most [COOL_MAX_S] seconds).
 *    When it cannot keep up, [note] shows an "insufficient device performance" hint (displayed on the app's status line).
 *  - Exceptions / missing models -> bypass this voice-conversion session with raw PCM and log it; retry at the next session start ([reset]).
 *  - One summary log line every 10 s: processing-time p50 / max, real-time load, sleep share, input gain, tier, timeout bypasses, bypass reason.
 *
 * Threads: [process] is called only on the live-pump thread; processing runs on alkove-focus; [configure] on a binder thread; [reset] on the startup thread.
 * [q] guards the queue and statistics; [lock] guards the Live object.
 */
class AlkoveFocus(private val dir: File) {
    companion object {
        const val SR = 48000
        val NAMES = listOf("focus", "cue", "timbre")
        private const val STAT_NS = 10_000_000_000L
        /** If processing time exceeds this share of audio duration within one stats window -> cannot keep up in real time, downgrade one tier */
        private const val RT_LIMIT = 0.5
        /** Trial-upgrade condition from unenrolled -> enrolled: load while unenrolled must be below this (enrolled costs about 2-3x unenrolled) */
        private const val UP_LIMIT = 0.2
        /** If timeout-bypassed audio exceeds this share within one stats window, that also counts as not keeping up */
        private const val TIMEOUT_FRAC = 0.2
        const val TIMEOUT_MS = 150L
        const val COOL0_S = 20
        const val COOL_MAX_S = 160
        const val LV_BYPASS = 0
        const val LV_NEAR = 1
        const val LV_FULL = 2
    }

    /** Voiceprint-focus switch (sent via tune). When off, LiveRvc only calls [process] while audio is still pending (to flush it out unchanged) */
    @Volatile var enabled = false; private set

    private val lock = Any()
    @Volatile private var models: Models? = null
    @Volatile private var loading = false
    @Volatile private var loadErr: String? = null
    private var live: Live? = null
    /** Which tier the current Live was built at */
    private var liveLevel = -1
    /** Bypass reason for this session (null = working normally); cleared by [reset] */
    @Volatile private var fail: String? = null
    @Volatile private var hasPrint = false
    private var fbuf = FloatArray(4800)

    /** Current tier ([LV_FULL]/[LV_NEAR]/[LV_BYPASS]), adapted by load; the worker rebuilds Live when it finds a mismatch */
    @Volatile var level = LV_FULL; private set
    /** Hint for the app's status line (empty = none): non-empty when device performance is insufficient */
    @Volatile var note = ""; private set
    /** Downgrades this session due to not keeping up in real time (enrolled -> nearest voice / -> bypass); cleared by [reset]. The loudspeaker fallback uses this to switch to the voiceprint gate */
    @Volatile var perfDrops = 0; private set
    /** Yield to the voiceprint gate when on loudspeaker with insufficient compute (set by InjectorService): when true, bypass the whole stream raw and save the focus compute */
    @Volatile var yieldToGate = false

    // ---- Queue (guarded by [q])
    private class Chunk(val x: ShortArray, val t: Long, val gen: Int)
    private val q = Object()
    private val inQ = ArrayDeque<Chunk>()
    private val outQ = ArrayDeque<ShortArray>()
    private var cur: Chunk? = null
    private var gen = 0
    private var worker: Thread? = null

    // ---- Statistics (guarded by [q]; processing times are written by the worker, the rest by pump)
    private val costs = LongArray(4096)
    private var nCost = 0
    private var maxCost = 0L
    private var procNs = 0L
    private var procSamples = 0L
    private var inSamples = 0L
    private var bypassSamples = 0L
    private var timeoutSamples = 0L
    private var timeouts = 0
    private var sleepPushes = 0
    @Volatile private var gainDb = Double.NaN
    private var gainT = 0L
    private var statT = 0L
    private var lastReason: String? = null
    // ---- Tiering (pump thread only)
    private var lvChangeT = 0L
    private var lastUpT = 0L
    private var coolS = COOL0_S

    val printFile: File get() = File(File(dir, "alkove"), "voiceprint.json")

    /**
     * Switch and voiceprint sent via tune. [updatePrint] = the Parcel carried a voiceprint field (older app versions do not -> leave the stored voiceprint alone);
     * empty [json] = unenrolled (delete the stored one, use the nearest voice).
     */
    fun configure(on: Boolean, json: String?, updatePrint: Boolean) {
        if (updatePrint) {
            val f = printFile
            val old = runCatching { if (f.isFile) f.readText() else null }.getOrNull()
            val j = json?.takeIf { it.isNotBlank() }
            if (j != old) {
                runCatching {
                    if (j == null) f.delete()
                    else { f.parentFile?.mkdirs(); val tmp = File(f.path + ".part"); tmp.writeText(j); f.delete(); if (!tmp.renameTo(f)) throw java.io.IOException("rename ${f.name}") }
                }.onSuccess { L.i("Focus: voiceprint ${if (j == null) "deleted (using nearest voice)" else "saved (${j.length} bytes)"} → ${f.path}") }
                    .onFailure { L.e("Focus: failed to write voiceprint to ${f.path}", it) }
                // While running: at the enrolled tier swap the voiceprint in place (Alkove applies it at the next silence segment, no rebuild); on a tier mismatch the worker rebuilds at the new tier
                synchronized(lock) { live?.let { l -> if (liveLevel == LV_FULL) runCatching { l.setVoiceprint(readPrint()) }.onFailure { L.w("Focus: failed to update voiceprint while running: ${it.message}") } else liveLevel = -1 } }
            }
        }
        if (on != enabled) L.i("Voiceprint focus (Alkove) → ${if (on) "on" else "off"}")
        enabled = on
        if (on) { preload(); ensureWorker() } else { synchronized(lock) { live?.let { runCatching { it.close() } }; live = null; liveLevel = -1 }; note = "" }
    }

    /** Called when voice conversion starts: drop the previous stream state and queue, clear the bypass reason, restore the top tier; retry the models if the last load failed (e.g. they had not arrived yet) */
    fun reset() {
        synchronized(q) { gen++; inQ.clear(); outQ.clear(); cur = null; clearStats() }
        synchronized(lock) { live?.let { runCatching { it.close() } }; live = null; liveLevel = -1; fail = null }
        if (loadErr != null && models == null) loadErr = null
        statT = 0L; lastReason = null
        level = LV_FULL; lvChangeT = 0L; lastUpT = 0L; coolS = COOL0_S; note = ""; perfDrops = 0
        if (enabled) { preload(); ensureWorker() }
    }

    /** Load models in the background (read files + sha256 + native init) without occupying the pump thread; [process] bypasses until loading completes */
    private fun preload() {
        if (models != null || loading || loadErr != null) return
        loading = true
        Thread({
            try {
                if (!Alkove.supported) throw IllegalStateException("This device's ABI has no Alkove native library (only arm64-v8a / x86_64)")
                val miss = AlkoveStore.FILES.filter { !File(dir, it).isFile }
                if (miss.isNotEmpty()) throw IllegalStateException("Models not delivered: ${miss.joinToString()}")
                val t0 = System.nanoTime()
                Alkove.configure(dir = dir)
                models = Models.load(NAMES, dir = dir)
                L.i("Focus: model loaded (Alkove ${Alkove.version}, ${NAMES.joinToString("+")}, took ${(System.nanoTime() - t0) / 1_000_000}ms)")
            } catch (t: Throwable) {
                loadErr = t.message ?: t.javaClass.simpleName
                L.e("Focus: model load failed, bypassing to raw audio this time", t)
            } finally { loading = false }
        }, "alkove-load").start()
    }

    /** Stored voiceprint; null when absent or unreadable (a voiceprint from another Timbre version) -> use the nearest voice */
    private fun readPrint(): Voiceprint? {
        val f = printFile
        if (!f.isFile) { hasPrint = false; return null }
        val vp = runCatching { Voiceprint.fromJson(f.readText()) }.onFailure { L.w("Focus: failed to read voiceprint: ${it.message}") }.getOrNull()
        if (vp == null) L.w("Focus: stored voiceprint does not match the current Timbre version or is corrupted; running with nearest voice, please re-enroll")
        hasPrint = vp != null
        return vp
    }

    private fun ensureWorker() {
        synchronized(q) {
            if (worker?.isAlive == true) return
            worker = Thread({ workLoop() }, "alkove-focus").apply { isDaemon = true; start() }
        }
    }

    /** Processing thread: take a chunk -> run it through Live -> queue the result in outQ (chunks judged timed out / reset meanwhile are discarded) */
    private fun workLoop() {
        runCatching { android.os.Process.setThreadPriority(-16) }.onFailure { runCatching { android.os.Process.setThreadPriority(-10) } }
        while (true) {
            val c: Chunk = synchronized(q) {
                while (inQ.isEmpty()) { try { q.wait(200) } catch (_: InterruptedException) { return } }
                inQ.removeFirst().also { cur = it }
            }
            var y: ShortArray? = null
            var cost = 0L; var slept = false
            try {
                val m = models
                if (m != null && fail == null) synchronized(lock) {
                    val lv = level
                    if (live == null || liveLevel != lv) {
                        live?.let { runCatching { it.close() } }; live = null
                        if (lv != LV_BYPASS) {
                            val vp = if (lv == LV_FULL) readPrint() else { hasPrint = printFile.isFile; null }
                            live = Live(m, SR, gate = false, normalize = false, voiceprint = vp, sleep = true)
                            L.i("Focus: started (dedicated thread; 48k→16k Focus→48k, algorithm latency approx. 17–33ms; voiceprint=${if (vp != null) "enrolled" else if (lv == LV_NEAR && hasPrint) "enrolled but using nearest voice (degraded)" else "not enrolled, using nearest voice"}; gate=off normalize=off sleep=on)")
                        }
                        liveLevel = lv
                    }
                    val l = live
                    if (l != null) {
                        val x = c.x
                        if (fbuf.size < x.size) fbuf = FloatArray(x.size)
                        for (i in x.indices) fbuf[i] = x[i] / 32768f
                        val t0 = System.nanoTime()
                        val (out, ev) = l.push(fbuf, x.size)
                        cost = System.nanoTime() - t0
                        for (e in ev) if (e is Event.Diag && e.code == "idle") L.m("Focus: ${if (e.data["asleep"] == true) "silent sleep" else "wake"}")
                        slept = l.sleeping
                        if (t0 - gainT > 1_000_000_000L) { gainT = t0; gainDb = runCatching { l.inputGainDb }.getOrDefault(Double.NaN) }
                        y = ai.alkove.toInt16(out)
                    }
                }
            } catch (t: Throwable) {
                fail = "Processing error: ${t.message ?: t.javaClass.simpleName}"
                L.e("Focus: processing error, bypassing to raw audio this time", t)
                synchronized(lock) { live?.let { runCatching { it.close() } }; live = null; liveLevel = -1 }
            }
            synchronized(q) {
                if (c.gen == gen) {
                    outQ.addLast(y ?: c.x)          // Not processed (bypass / error): pass the raw audio through
                    if (y == null) bypassSamples += c.x.size
                    else {
                        if (nCost < costs.size) costs[nCost++] = cost
                        maxCost = maxOf(maxCost, cost); procNs += cost; procSamples += c.x.size
                        if (slept) sleepPushes++
                    }
                }
                cur = null
            }
        }
    }

    /** Audio still not sent out (when focus is turned off, LiveRvc uses this to call [process] once more and flush it) */
    fun pending(): Boolean = synchronized(q) { inQ.isNotEmpty() || outQ.isNotEmpty() || cur != null }

    /**
     * Process one chunk of 48 kHz mono PCM: enqueue it for alkove-focus and return already-processed output (length may differ from the input, usually lagging about one pull behind).
     * On bypass / when disabled, flush whatever remains in the queue (raw or processed) in order, then append the input unchanged. Called only on the live-pump thread.
     */
    fun process(x: ShortArray): ShortArray {
        val now = System.nanoTime()
        if (statT == 0L) statT = now
        val m = models
        val why = when {
            !enabled -> "disabled"
            fail != null -> fail
            loadErr != null -> "Model load failed: $loadErr"
            m == null -> if (loading) "Model loading" else "Model not loaded"
            level == LV_BYPASS -> "Device performance insufficient, bypassing temporarily"
            yieldToGate -> "On loudspeaker with insufficient compute, using voiceprint gate instead"
            else -> null
        }
        val parts = ArrayList<ShortArray>(4)
        synchronized(q) {
            inSamples += x.size
            if (why == null) {
                if (x.isNotEmpty()) { inQ.addLast(Chunk(x.copyOf(), now, gen)); q.notifyAll() }
                while (outQ.isNotEmpty()) parts += outQ.removeFirst()
                val oldest = cur ?: inQ.firstOrNull()
                if (oldest != null && oldest.gen == gen && now - oldest.t > TIMEOUT_MS * 1_000_000L) {
                    // Timeout: in-flight + queued audio all switch to raw (the in-flight chunk will be discarded on completion because gen changed)
                    gen++
                    var n = 0
                    cur?.let { parts += it.x; n += it.x.size }
                    while (inQ.isNotEmpty()) { val c = inQ.removeFirst(); parts += c.x; n += c.x.size }
                    timeouts++; timeoutSamples += n
                }
            } else {
                // Bypass: first flush what remains in the queue in order (processed + raw in-flight/queued audio), then append this chunk's raw audio
                while (outQ.isNotEmpty()) parts += outQ.removeFirst()
                if (cur != null || inQ.isNotEmpty()) {
                    gen++
                    cur?.let { parts += it.x }
                    while (inQ.isNotEmpty()) parts += inQ.removeFirst().x
                }
                parts += x; bypassSamples += x.size
            }
        }
        val r = fail ?: why?.takeIf { enabled }
        if (r != lastReason) { if (r != null) L.w("Focus: bypass ($r)") else if (lastReason != null) L.i("Focus: processing resumed"); lastReason = r }
        if (enabled && now - statT >= STAT_NS) { report(now); statT = now }
        return when (parts.size) {
            0 -> ShortArray(0)
            1 -> parts[0]
            else -> { val n = parts.sumOf { it.size }; val y = ShortArray(n); var o = 0; for (p in parts) { System.arraycopy(p, 0, y, o, p.size); o += p.size }; y }
        }
    }

    private fun lvName(lv: Int) = when (lv) { LV_FULL -> "enrolled"; LV_NEAR -> "nearest voice"; else -> "bypass" }

    /** 10 s summary + load tiering (pump thread) */
    private fun report(now: Long) {
        val n: Int; val a: LongArray; val load: Double; val audioS: Double; val tFrac: Double
        val mx: Long; val sl: Int; val bp: Long; val tos: Int; val tSamp: Long
        synchronized(q) {
            n = nCost; a = costs.copyOf(n); mx = maxCost; sl = sleepPushes; bp = bypassSamples; tos = timeouts; tSamp = timeoutSamples
            audioS = inSamples.toDouble() / SR
            load = if (procSamples > 0) procNs / 1e9 / (procSamples.toDouble() / SR) else 0.0
            tFrac = if (inSamples > 0) timeoutSamples.toDouble() / inSamples else 0.0
            clearStats()
        }
        val maxLv = if (printFile.isFile) LV_FULL else LV_NEAR
        val lv0 = level
        // ---- Tiering: cannot keep up -> downgrade one tier; after cooldown try upgrading (debounced: falling behind again soon after an upgrade doubles the cooldown)
        if (fail == null && models != null) {
            val over = (n > 0 && load > RT_LIMIT) || tFrac > TIMEOUT_FRAC
            if (lv0 > maxLv) level = maxLv
            if (over && lv0 > LV_BYPASS) {
                val to = if (lv0 == LV_FULL && maxLv == LV_FULL) LV_NEAR else LV_BYPASS
                if (lastUpT != 0L && now - lastUpT < 30_000_000_000L) coolS = minOf(coolS * 2, COOL_MAX_S)
                level = to; lvChangeT = now; perfDrops++
                note = "Voice focus: this device is not fast enough; downgraded"
                L.w("Focus: cannot keep up in real time (processing takes ${(load * 100).toInt()}% of audio duration, timeout bypass ${(tFrac * 100).toInt()}%) → ${lvName(to)}; retry in ${coolS}s (insufficient device performance)")
            } else if (!over && level < maxLv && lvChangeT != 0L && now - lvChangeT >= coolS * 1_000_000_000L &&
                (level == LV_BYPASS || load < UP_LIMIT)) {
                val to = level + 1
                L.i("Focus: load dropped (${if (level == LV_BYPASS) "bypass ${coolS}s" else "usage ${(load * 100).toInt()}%"}) → trying to restore to ${lvName(to)}")
                level = to; lvChangeT = now; lastUpT = now
            } else if (!over && lastUpT != 0L && now - lastUpT > 60_000_000_000L) {
                coolS = COOL0_S; lastUpT = 0L
            }
            if (level == maxLv && !over) note = ""
        }
        val head = if (n > 0) {
            a.sort()
            "Processing time p50=${"%.2f".format(a[n / 2] / 1e6)}ms max=${"%.2f".format(mx / 1e6)}ms ($n calls, real-time load ${(load * 100).toInt()}%, sleep ${sl * 100 / n}%)"
        } else "Processing time — (nothing processed in this 10 s)"
        val g = gainDb
        val bpS = if (bp > 0) "Bypassed ${bp * 1000 / SR}ms audio, reason: ${fail ?: lastReason ?: "?"}" else "Bypass reason: none"
        L.i("Focus: $head · input gain ${if (g.isNaN()) "?" else "%.1f".format(g)}dB · level ${lvName(level)}${if (level != lv0) " (this window ${lvName(lv0)})" else ""} · " +
            "Timeout bypass $tos times ${tSamp * 1000 / SR}ms · voiceprint=${if (printFile.isFile) "enrolled" else "not enrolled (nearest voice)"} · $bpS · used ${"%.1f".format(audioS)}s of audio")
    }

    private fun clearStats() { nCost = 0; maxCost = 0L; procNs = 0L; procSamples = 0L; inSamples = 0L; bypassSamples = 0L; timeoutSamples = 0L; timeouts = 0; sleepPushes = 0 }
}
