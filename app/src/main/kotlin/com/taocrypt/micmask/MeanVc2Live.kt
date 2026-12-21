package com.taocrypt.micmask

import micmask.core.Resample3
import micmask.core.SolaPitchShifter
import java.io.File

/**
 * MeanVC2 realtime engine (feat/meanvc2 P1). Hosted by [LiveRvc] when the voice/timbre is a voiceprint voice/timbre (shell receives [MeanVc2Stream.SHELL_EMB]):
 * load / start / stop / release all forward from LiveRvc, so InjectorService needs no two sets.
 *
 * Flow: io.pull (48 kHz, non-blocking) -> 3x decimation to 16 kHz -> [MeanVc2Stream.process] (one DiT step per 120 ms, 0/1/2-step bursts)
 * -> 3x interpolation back to 48 kHz -> io.push. Start prime buffering [PRIME_MS] (handed to the injection service via onConfig).
 *
 * P1 stream-break fixes (12-13 vivo 8 Gen3 real device: within the first 2 s of a session and right after a 10 s silence pause, output-buffer-runout breaks occurred once each; 0 breaks in steady segments):
 *  - Start prime 200 -> [PRIME_MS]=300 ms: output bursts in 0/1/2 blocks (120 ms), the first steps still have cold-start spikes, and 200 ms does not cover them;
 *    the injection service also sets the prime-buffering floor at 300 ms for MeanVC2 (no longer shrinking it after 20 s break-free), after stabilization the buffer trough still falls back to 150 ms during silence via "output buffer reclaim", so latency does not grow with it.
 *  - Warm up once at load (feed 0.5 s of silence, then reset): the session's first step no longer carries ORT's first-run allocation overhead.
 *  - Speaking again after silence: previously about 350-400 ms of input had to accumulate after reset before the first segment came out, while during the pause only about 150 ms remained in the buffer after silence-segment reclaim -> guaranteed break.
 *    Now the most recent [PREROLL_MS] of input is kept during the pause; on speaking, after reset this segment (silence) is fed in first, the model picks up the beat immediately, and the silence output produced by the backfill is pushed as usual
 *    (content zeroed); additionally, if the output buffer is below [PRIME_MS] at the speaking instant, top it up with silence to [PRIME_MS] first, covering this backfill's compute time without emptying the buffer on resume.
 *
 * Silence threshold: below the threshold inference still runs as usual (keeping ASR/DiT caches and beat continuous, output multiplied by 0); only after continuous silence exceeding [IDLE_RESET_MS] does inference stop,
 * pushing silence by input length, and on speaking again the streaming state is reset (one extra ~250 ms first-output delay, absorbed by playback-end backlog trimming).
 * Pitch offset (P3): MeanVC2 already maps pitch into the target voiceprint's range, so "pitch offset" pitch-shifts the whole 48 kHz output ([SolaPitchShifter], 0 semitones fully bypassed).
 * Voice/timbre hot switch (P3): [swap] hands the new voiceprint to the inference thread's setTarget (runs gtm and resets streaming state). Anti-break: the inference thread keeps the most recent [SWAP_HIST_MS] of
 * 16 kHz input, backfills it after reset, then drops from the new output's head the samples overlapping the already-emitted part of the old stream, fading in over the first [SWAP_FADE_MS].
 */
class MeanVc2Live(private val threads: Int) {
    companion object {
        const val SR48 = 48000
        /** Pull at most 20 ms each time (same as the benchmark) */
        const val PULL = 960
        const val IDLE_RESET_MS = 10_000
        const val BLOCK_MS = 120
        /** Start prime buffering (start only once the output buffer reaches this; also the floor of MeanVC2 prime-buffering adaptation) */
        const val PRIME_MS = 300
        /** Input length retained during a silence pause; backfilled first after reset when speaking again (>= the ~350-400 ms of input needed for first output) */
        const val PREROLL_MS = 480
        /** 16 kHz input length backfilled on a voiceprint hot switch */
        const val SWAP_HIST_MS = 640
        /** Fade-in at the head of the new output after a hot switch */
        const val SWAP_FADE_MS = 5

        fun readEmb(f: File): FloatArray {
            val v = f.readText().trim().split(Regex("[\\s,]+")).filter { it.isNotEmpty() }.map { it.toFloat() }.toFloatArray()
            require(v.size == 256) { "Voiceprint file should have 256 values, got ${v.size}" }
            return v
        }
    }

    private var stream: MeanVc2Stream? = null
    private var embKey: String? = null
    @Volatile private var running = false
    private var th: Thread? = null

    // State (for perf / logs)
    @Volatile var steps = 0L; private set
    @Volatile var gatedMs = 0L; private set
    private val wStep = ArrayDeque<Long>()
    @Volatile private var over = 0L

    val loaded get() = stream != null

    /** New voiceprint waiting for the inference thread to swap in (hot switch) */
    private class Swap(val emb: FloatArray, val key: String, val name: String) { val done = java.util.concurrent.CountDownLatch(1); @Volatile var err: Throwable? = null }
    @Volatile private var pendingSwap: Swap? = null

    private fun keyOf(emb: File) = emb.length().toString() + ":" + emb.lastModified() + ":" + emb.readText().hashCode()

    /**
     * Hot-switch the voiceprint voice/timbre during conversion (P3): hand it to the inference thread to setTarget between two process calls, wait until effective, then return (at most 5 s).
     * Returns immediately if the voiceprint is unchanged; swaps on the spot if not running. Throws on failure (the caller falls back to a cold start).
     */
    fun swap(emb: File) {
        val s = checkNotNull(stream) { "MeanVC2 not loaded" }
        val key = keyOf(emb)
        if (key == embKey) { L.i("MeanVC2 realtime: hot-swapped voiceprint same as current, skipping"); return }
        val v = readEmb(emb)
        if (!running) { s.setTarget(v); embKey = key; L.i("MeanVC2 realtime: not running, swapping voiceprint directly (${emb.name})"); return }
        val sw = Swap(v, key, emb.name)
        pendingSwap = sw
        if (!sw.done.await(5, java.util.concurrent.TimeUnit.SECONDS)) { pendingSwap = null; throw IllegalStateException("Inference thread did not swap in the new voiceprint within 5 s") }
        sw.err?.let { throw it }
    }

    /** [file] graph name -> file; [emb] voiceprint file. With models already present, only swap the voiceprint */
    fun load(file: (String) -> File?, emb: File, onLog: (String) -> Unit) {
        check(!running) { "Cannot reload while inference is running" }
        val key = keyOf(emb)
        val fresh = stream == null
        val s = stream ?: run {
            onLog("Loading MeanVC2 …")
            MeanVc2Stream.load(file, threads).also { L.i("MeanVC2 realtime: model loaded ${it.loadMs}ms threads $threads") }
        }
        stream = s
        if (key != embKey) {
            s.setTarget(readEmb(emb)); embKey = key
            L.i("MeanVC2 realtime: target voiceprint set (${emb.name})")
        }
        if (fresh) {
            // Warm-up: ORT's first run of each graph allocates memory and picks kernels (a single step measured 884 ms at session start on a real device); do it at load time
            val t0 = System.nanoTime()
            runCatching { s.process(FloatArray(MeanVc2Stream.SR / 2)) }.onFailure { L.w("MeanVC2 realtime: warmup failed (${it.message}), does not affect use") }
            s.reset()
            L.i("MeanVC2 realtime: warmup 500 ms of silence took ${(System.nanoTime() - t0) / 1_000_000}ms")
        }
    }

    fun start(io: LiveRvc.Io, gateDb: () -> Float, semis: () -> Float) {
        val s = checkNotNull(stream) { "MeanVC2 not loaded" }
        if (running) return
        s.reset(); steps = 0; gatedMs = 0; over = 0; synchronized(wStep) { wStep.clear() }
        running = true
        th = Thread({
            runCatching { android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_URGENT_AUDIO) }
            try { loop(s, io, gateDb, semis) }
            catch (_: InterruptedException) {}
            catch (t: Throwable) { L.e("MeanVC2 realtime: inference thread error", t); running = false }
        }, "mv2-live").apply { start() }
        L.i("MeanVC2 realtime: start (pull every ${PULL * 1000 / SR48}ms, block ${BLOCK_MS}ms, startup prebuffer ${PRIME_MS}ms, post-silence refill ${PREROLL_MS}ms, threads $threads, pitch shift ${semis()} semitones (${SolaPitchShifter.ALGO}))")
    }

    private fun loop(s: MeanVc2Stream, io: LiveRvc.Io, gateDb: () -> Float, semis: () -> Float) {
        val down = Resample3.Down(); val up = Resample3.Up()
        // Pitch offset: pitch-shift the whole 48 kHz output (0 semitones bypassed)
        val ps = SolaPitchShifter(SR48)
        var lastSemis = Float.NaN
        // For hot switching: a ring of the most recent SWAP_HIST_MS of 16 kHz input, and 16 kHz sample counts fed / emitted since the last reset
        val histN = MeanVc2Stream.SR * SWAP_HIST_MS / 1000
        val hist16 = FloatArray(histN); var hW = 0; var hFill = 0
        var fed16 = 0L; var out16 = 0L
        /** Number of 48 kHz samples dropped from the new output's head after a hot switch; fade in once dropped */
        var dropLeft = 0; var fadeLeft = 0
        val fadeN = SR48 * SWAP_FADE_MS / 1000
        var quietMs = 0L
        var idle = false
        var statT = System.nanoTime(); var nCalls = 0; var maxMs = 0L
        // Input ring during a silence pause (48 kHz), backfilled when speaking again
        val preN = SR48 * PREROLL_MS / 1000
        val pre = FloatArray(preN); var preW = 0; var preFill = 0
        /** Remaining samples (48 kHz) of backfill-produced output (silence-segment conversion result) to zero out */
        var muteLeft = 0
        while (running) {
            val raw = io.pull(PULL)
            if (raw.isEmpty()) { Thread.sleep(5); continue }
            val x = FloatArray(raw.size) { raw[it] / 32768f }
            val sv = semis()
            if (sv != lastSemis) {
                ps.setSemis(sv); lastSemis = sv
                val (a, b) = ps.delayRangeMs()
                L.i("MeanVC2 realtime: pitch shift ${"%.1f".format(sv)} semitones (${SolaPitchShifter.ALGO}${if (b > 0f) ", extra latency ${"%.1f".format(a)}–${"%.1f".format(b)}ms" else ", bypassed"})")
            }
            var swapHist: FloatArray? = null
            pendingSwap?.let { sw ->
                pendingSwap = null
                val t0 = System.nanoTime()
                try {
                    s.setTarget(sw.emb); embKey = sw.key
                    if (!idle) {
                        swapHist = FloatArray(hFill) { hist16[(hW - hFill + it + histN) % histN] }
                        val lag = fed16 - out16
                        dropLeft = ((hFill - lag).coerceAtLeast(0L) * 3).toInt(); fadeLeft = fadeN
                        L.i("MeanVC2 realtime: hot-swap voiceprint (${sw.name}) gtm+reset ${(System.nanoTime() - t0) / 1_000_000}ms, refill ${hFill * 1000 / MeanVc2Stream.SR}ms, old stream in flight ${lag * 1000 / MeanVc2Stream.SR}ms, dropped at the start of the new output ${dropLeft * 1000 / SR48}ms")
                    } else L.i("MeanVC2 realtime: hot-swap voiceprint (${sw.name}), currently paused in silence, the new voiceprint will be used directly when speaking resumes")
                    fed16 = 0; out16 = 0; hFill = 0
                } catch (t: Throwable) { sw.err = t; L.e("MeanVC2 realtime: hot-swap voiceprint failed", t) }
                finally { sw.done.countDown() }
            }
            var peak = 0f; var e = 0.0
            for (v in x) { val a = kotlin.math.abs(v); if (a > peak) peak = a; e += v * v }
            val db = if (e <= 0) -120f else (10 * kotlin.math.log10(e / x.size)).toFloat()
            val gate = gateDb()
            val quiet = gate > -80f && db < gate
            val ms = raw.size * 1000L / SR48
            quietMs = if (quiet) quietMs + ms else 0
            if (quiet) gatedMs += ms
            var feed = x
            if (idle && !quiet) {
                idle = false; s.reset(); down.reset(); up.reset(); ps.reset()
                fed16 = 0; out16 = 0; hFill = 0; dropLeft = 0; fadeLeft = 0
                // At the speaking instant the output buffer (silence pushed by input length throughout the pause, ~150 ms after silence-segment reclaim) is below the start prime -> top up with silence to the start prime first,
                // covering the compute of this backfill below (~3-4 steps), so the buffer does not run dry on resume
                val q = (io as? LiveRvc.BufferedIo)?.firstSpeechOutputSamples()
                val padN = if (q == null) 0 else (SR48 * PRIME_MS / 1000 - q).coerceAtLeast(0)
                if (padN > 0) io.push(ShortArray(padN))
                // Backfill the last PREROLL_MS of input from the pause (silence); the model has enough context immediately after reset, output aligns with input and first output is no longer waited for in vain
                val hist = FloatArray(preFill) { pre[(preW - preFill + it + preN) % preN] }
                feed = hist + x
                // The backfill segment corresponds to silence before speaking; leave the last 60 ms unzeroed so a slightly late threshold judgement of speaking does not clip the syllable head
                muteLeft = (hist.size - SR48 * 60 / 1000).coerceAtLeast(0)
                L.i("MeanVC2 realtime: speaking again after silence, resetting streaming state; refill ${hist.size * 1000 / SR48}ms, output buffer ${if (q == null) "?" else (q * 1000 / SR48).toString()}ms, silence padding ${padN * 1000 / SR48}ms (startup amount ${PRIME_MS}ms)")
                preFill = 0
            }
            if (!idle && quietMs >= IDLE_RESET_MS) { idle = true; preFill = 0; L.i("MeanVC2 realtime: silence ${IDLE_RESET_MS / 1000}s, pausing inference") }
            if (idle) {
                for (v in x) { pre[preW] = v; preW = (preW + 1) % preN }
                preFill = minOf(preN, preFill + x.size)
                io.push(ShortArray(raw.size)); continue
            }
            val t0 = System.nanoTime()
            val x16 = down.process(feed)
            val in16 = swapHist?.let { it + x16 } ?: x16
            val y16 = s.process(in16)
            fed16 += in16.size; out16 += y16.size
            for (v in x16) { hist16[hW] = v; hW = (hW + 1) % histN }
            hFill = minOf(histN, hFill + x16.size)
            val dt = (System.nanoTime() - t0) / 1_000_000
            if (y16.isEmpty()) continue
            val n = maxOf(1, (y16.size + 160) / 1920)
            steps += n; nCalls++; if (dt > maxMs) maxMs = dt
            if (dt > BLOCK_MS * n) over++
            synchronized(wStep) { wStep.addLast(dt); while (wStep.size > 30) wStep.removeFirst() }
            var y = up.process(y16)
            if (dropLeft > 0) { val d = minOf(dropLeft, y.size); dropLeft -= d; y = y.copyOfRange(d, y.size) }
            if (dropLeft == 0 && fadeLeft > 0) {
                var k = 0
                while (k < y.size && fadeLeft > 0) { y[k] *= (fadeN - fadeLeft + 0.5f) / fadeN; fadeLeft--; k++ }
            }
            y = ps.process(y)
            if (y.isEmpty()) continue
            val mute = quietMs > 300   // Zero only after more than 300 ms below the threshold, to avoid clipping the syllable tail
            val m0 = minOf(muteLeft, y.size); muteLeft -= m0   // Zero the backfill segment's output (silence-segment conversion result)
            io.push(ShortArray(y.size) { if (mute || it < m0) 0 else (y[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() })
            val now = System.nanoTime()
            if (now - statT > 5_000_000_000L) {
                L.m("MeanVC2 realtime/5s steps=$steps calls=$nCalls max=${maxMs}ms over-budget total=$over threshold-silence total=${gatedMs}ms input=${"%.0f".format(db)}dB" +
                    (if (kotlin.math.abs(lastSemis) >= SolaPitchShifter.EPS) " shift ${"%.1f".format(lastSemis)} semitones mean extra latency ${"%.1f".format(ps.takeMeanDelayMs())}ms" else ""))
                statT = now; nCalls = 0; maxMs = 0
            }
        }
    }

    /**
     * Record-and-convert (offline): feed the whole 48 kHz segment at once, no threshold / silence pause / start prime buffering, append 1 s of silence at the end to flush in-flight blocks.
     * Streaming output aligns with input sample-for-sample (the hot-switch drop logic likewise assumes this), so truncate directly to the input length.
     */
    fun offline(pcm48: ShortArray, semis: Float, progress: (Float) -> Unit): ShortArray {
        val s = checkNotNull(stream) { "MeanVC2 not loaded" }
        check(!running) { "Cannot do record-and-convert while inference is running" }
        s.reset()
        val down = Resample3.Down(); val up = Resample3.Up()
        val ps = SolaPitchShifter(SR48).also { it.setSemis(semis) }
        val total = pcm48.size + SR48
        val out = FloatArray(total + SR48)
        var w = 0; var pos = 0
        val t0 = System.nanoTime()
        while (pos < total) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val n = minOf(SR48 / 10, total - pos)
            val x = FloatArray(n) { i -> val j = pos + i; if (j < pcm48.size) pcm48[j] / 32768f else 0f }
            pos += n
            val y16 = s.process(down.process(x))
            if (y16.isNotEmpty()) {
                val y = ps.process(up.process(y16))
                val k = minOf(y.size, out.size - w)
                System.arraycopy(y, 0, out, w, k); w += k
            }
            progress(pos.toFloat() / total)
        }
        s.reset()
        L.i("MeanVC2 record-convert: input ${pcm48.size * 1000L / SR48}ms, output ${w * 1000L / SR48}ms, took ${(System.nanoTime() - t0) / 1_000_000}ms, pitch shift $semis semitones")
        return ShortArray(pcm48.size) { i -> if (i < w) (out[i].coerceIn(-1f, 1f) * 32767f).toInt().toShort() else 0 }
    }

    fun stop() {
        if (!running) return
        running = false
        th?.interrupt()
        runCatching { th?.join(2000) }
        th = null
        L.i("MeanVC2 realtime: stopped, $steps steps total, over budget $over, threshold silence ${gatedMs}ms")
    }

    fun release() { stop(); runCatching { stream?.close() }; stream = null; embKey = null }

    fun perf(): String {
        val l = synchronized(wStep) { wStep.toList().sorted() }
        if (l.isEmpty()) return "blk:$BLOCK_MS;n:0;gated:0;drop:0"
        val p50 = l[(l.size - 1) / 2]; val p95 = l[((l.size - 1) * 0.95).toInt()]
        return "blk:$BLOCK_MS;feat:0;syn:$p50;lag:$p50;fp95:0;sp95:$p95;lp95:$p95;work:$p50;over:$over;n:$steps;drop:0;gated:0"
    }
}
