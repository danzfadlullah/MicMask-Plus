package com.taocrypt.micmask

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/*
 * Pure-computation parts for software echo cancellation (SoftAec), no Android dependency, JVM-testable:
 *  - [AecBandBridge]: 48 kHz <-> 16 kHz band split. The webrtc-aec3-kmp 1.0.3 JNI never calls
 *    SplitIntoFrequencyBands/MergeFrequencyBands at 32/48 kHz (upstream only added them in commit b493670 on 2026-09-16; Maven still ships 1.0.3),
 *    so AEC3 always saw an empty reference, never converged, and returned its input unchanged (matches vivo V2329A logs: ERL=-30.0 ERLE=0.2, estimated delay=12 ms).
 *    16 kHz is single-band and unaffected, so AEC3 now runs at 16 kHz: the low band (< ~7 kHz) is handled by AEC3,
 *    the high band = original signal - low band (put through the same decimate/interpolate round trip), attenuated by the same ratio as the low band.
 *  - [PlayoutAligner]: aligns the reference to "the 10 ms that had just sounded when this mic frame was recorded", by the ear-monitor AudioTrack's actual playout position (getTimestamp preferred, playbackHeadPosition fallback);
 *    [CaptureClock] estimates each mic frame's recording instant, [TrackClock] extrapolates timestamps to it.
 *  - [MonQueue]: ear-monitor queue stabilizer (prefill silence to the target queue after start/underrun; write slightly less when the queue stays far above target).
 *  - [AecDuck]: fallback ducking (when AEC stays ineffective, attenuate the mic by at most 8 dB only on echo-dominated frames; never duck near-end speech).
 */

/** Kaiser-window lowpass FIR (odd length, linear phase, group delay (n-1)/2, DC gain 1) */
internal object AecFir {
    fun lowpass(n: Int, cutoffHz: Double, sr: Double, beta: Double): FloatArray {
        require(n % 2 == 1)
        val m = (n - 1) / 2
        val fc = cutoffHz / sr
        val h = DoubleArray(n)
        val i0b = besselI0(beta)
        for (i in 0 until n) {
            val k = i - m
            val sinc = if (k == 0) 2 * fc else sin(2 * PI * fc * k) / (PI * k)
            val r = k.toDouble() / m
            val w = besselI0(beta * sqrt(max(0.0, 1 - r * r))) / i0b
            h[i] = sinc * w
        }
        val s = h.sum()
        return FloatArray(n) { (h[it] / s).toFloat() }
    }

    private fun besselI0(x: Double): Double {
        var sum = 1.0; var term = 1.0; var k = 1
        while (k < 50) { term *= (x / (2 * k)) * (x / (2 * k)); sum += term; if (term < sum * 1e-12) break; k++ }
        return sum
    }
}

/** Streaming 3:1 decimation (causal FIR, group delay (h.size-1)/2 samples at 48k) */
internal class Decim3(private val h: FloatArray) {
    private val hist = FloatArray(h.size - 1 + 480 * 2)

    /** [x] length a multiple of 3 (fixed 480 here) -> [y] length x.size/3 */
    fun process(x: FloatArray, y: FloatArray) {
        val l = h.size - 1
        System.arraycopy(x, 0, hist, l, x.size)
        for (m in 0 until x.size / 3) {
            // y[m] = sum h[k]*x[3m-k] (aligned with the interpolator's zero-stuffing positions; decimate+interpolate together delay exactly 2G)
            val c = l + 3 * m
            var acc = 0f
            for (k in h.indices) acc += h[k] * hist[c - k]
            y[m] = acc
        }
        // Keep the last l samples as history for the next frame
        System.arraycopy(hist, x.size, hist, 0, l)
    }

    fun reset() { java.util.Arrays.fill(hist, 0f) }
}

/** Streaming 1:3 interpolation (zero-stuffing + same lowpass x3, group delay (h.size-1)/2 samples at 48k) */
internal class Interp3(h: FloatArray) {
    // Polyphase decomposition: phase p uses h[p], h[p+3], ...
    private val nTap = (h.size + 2) / 3
    private val ph = Array(3) { p -> FloatArray(nTap) { j -> val k = p + 3 * j; if (k < h.size) 3f * h[k] else 0f } }
    private val hist = FloatArray(nTap - 1 + 160 * 2)

    /** [x] one 16k frame (160) -> [y] 48k (480) */
    fun process(x: FloatArray, y: FloatArray) {
        val l = nTap - 1
        System.arraycopy(x, 0, hist, l, x.size)
        for (m in x.indices) {
            val c = l + m
            for (p in 0 until 3) {
                val f = ph[p]; var acc = 0f
                for (j in 0 until nTap) acc += f[j] * hist[c - j]
                y[3 * m + p] = acc
            }
        }
        System.arraycopy(hist, x.size, hist, 0, l)
    }

    fun reset() { java.util.Arrays.fill(hist, 0f) }
}

/** Fixed delay line (float) */
internal class FDelay(private val d: Int) {
    private val buf = FloatArray(max(1, d))
    private var p = 0
    fun process(x: FloatArray, y: FloatArray) {
        if (d == 0) { System.arraycopy(x, 0, y, 0, x.size); return }
        for (i in x.indices) { val v = buf[p]; buf[p] = x[i]; y[i] = v; p++; if (p == d) p = 0 }
    }
    fun reset() { java.util.Arrays.fill(buf, 0f); p = 0 }
}

/**
 * Band bridge between one 48 kHz frame (480) and one 16 kHz frame (160). Usage (once per 10 ms, fixed order):
 *  1. [render48]: reference 48k -> 16k (fed to AEC3's analyzeRender)
 *  2. [capture48]: mic 48k -> 16k (fed to AEC3's analyzeCapture/processCapture, processed in place)
 *  3. [merge]: AEC3-processed 16k + the high band kept from step 2 -> 48k output
 * Latency: low band = decimation G + AEC3's own [aecLat16]x3 + interpolation G; the high band and the "AEC-free low band" are both aligned to the same delay,
 * so when AEC3 leaves the signal unchanged, output = input delayed by [latency48] samples (sample-exact, no aliasing error).
 */
internal class AecBandBridge(private val aecLat16: Int = AEC3_LAT16) {
    companion object {
        const val N48 = 480
        const val N16 = 160
        /** Measured (webrtc-aec3-kmp 1.0.3, 16 kHz): processCapture output lags input by 128 samples (8 ms) */
        const val AEC3_LAT16 = 128
        const val TAPS = 97
        const val CUTOFF_HZ = 7600.0
    }

    private val h = AecFir.lowpass(TAPS, CUTOFF_HZ, 48000.0, 6.0)
    private val g = (TAPS - 1) / 2
    /** Whole-chain latency relative to input (48k samples) */
    val latency48 = 2 * g + 3 * aecLat16

    private val decR = Decim3(h)
    private val decC = Decim3(h)
    private val upA = Interp3(h)   // low band after AEC
    private val upD = Interp3(h)   // low band without AEC (same delay), used to derive the high band
    private val dly16 = FDelay(aecLat16)
    private val dly48 = FDelay(latency48)

    val r16 = FloatArray(N16)
    val c16 = FloatArray(N16)
    private val c16d = FloatArray(N16)
    private val xd = FloatArray(N48)
    private val lowA = FloatArray(N48)
    private val lowD = FloatArray(N48)
    private var eD = 0.0; private var eA = 0.0
    /** High-band gain (tracks the low band's attenuation ratio, smoothed) */
    var hiGain = 1f; private set

    fun render48(x: FloatArray): FloatArray { decR.process(x, r16); return r16 }

    /** Mic 48k -> [c16] (returns the same array, processed in place by AEC3) */
    fun capture48(x: FloatArray): FloatArray {
        decC.process(x, c16)
        dly16.process(c16, c16d)          // 16k without AEC, delayed to align with AEC3 output
        dly48.process(x, xd)              // raw 48k, delayed to align with output
        return c16
    }

    /** [a16] = 16k after AEC3 (usually [c16] itself) -> [out] 48k */
    fun merge(a16: FloatArray, out: FloatArray) {
        upA.process(a16, lowA)
        upD.process(c16d, lowD)
        var ed = 0.0; var ea = 0.0
        for (i in 0 until N16) { ed += c16d[i].toDouble() * c16d[i]; ea += a16[i].toDouble() * a16[i] }
        // Low-band attenuation ratio -> high-band gain: press down fast (immediate follow), release slowly (at most +1.5 dB per frame)
        eD = 0.5 * eD + 0.5 * ed; eA = 0.5 * eA + 0.5 * ea
        val tgt = if (eD <= 1e-3) 1f else min(1.0, sqrt(eA / eD)).toFloat()
        val prev = hiGain
        hiGain = if (tgt < hiGain) tgt else min(tgt, hiGain * 1.19f)
        for (i in 0 until N48) {
            val gg = prev + (hiGain - prev) * (i + 1) / N48
            out[i] = lowA[i] + gg * (xd[i] - lowD[i])
        }
    }

    fun reset() {
        decR.reset(); decC.reset(); upA.reset(); upD.reset(); dly16.reset(); dly48.reset()
        eD = 0.0; eA = 0.0; hiGain = 1f
    }
}

/**
 * Aligns the AEC reference by the ear monitor's actual playout position.
 * - [write]: every sample written into the ear-monitor AudioTrack (incl. prefilled silence) is recorded in write order; absolute index from 0 = this AudioTrack's frame number.
 * - [read]: per processed mic frame, take one reference frame = "the last hop samples before the playout position" = the sound that had just come out of the speaker when this mic frame was recorded.
 *   The caller supplies the playout position: since alpha.7 prefer AudioTrack.getTimestamp() (framePosition + nanoTime, incl. HAL/DSP playout delay)
 *   extrapolated to this mic frame's recording instant ([CaptureClock]); if unavailable, fall back to playbackHeadPosition (mixer only, excludes DSP delay).
 *   Playout-position jitter is absorbed by exponential smoothing; only deviations beyond [nudgeMs] trigger a shift (counted in [nudges]):
 *   reference lagging -> skip a few ms; reference ahead (underrun: speaker playing silence, playout position frozen) -> pad the same length of silence, keeping reference and actual playout on one timeline,
 *   instead of chasing with repeated 3 ms hops (each hop looks like an echo-path change to AEC3). Beyond [resyncMs]: ahead by at most [maxZeroMs] -> pad silence in one shot,
 *   otherwise resync directly (both counted in [resyncs]).
 * - playedFrames < 0 (playout position unavailable) falls back to "just-written samples as reference" (as before alpha.6).
 */
class PlayoutAligner(capacity: Int, private val sr: Int = 48000,
                     private val nudgeMs: Int = 3, private val resyncMs: Int = 50, private val maxZeroMs: Int = 250,
                     private val fastSteps: Int = 3) {
    private val buf = ShortArray(capacity)
    /** Total samples written (absolute index of the next written sample) */
    var written = 0L; private set
    private var feed = Long.MIN_VALUE
    /** Silence samples still to emit first (padded while the reference is ahead; [feed] does not advance meanwhile) */
    private var zeroPending = 0L
    private var errS = 0.0
    /** Recent frames' deviations (used when [fastSteps] > 0): [fastSteps] consecutive same-direction deviations past threshold -> shift in one go (with timestamp extrapolation smoothing, a step means a real underrun/jump) */
    private val lastD = DoubleArray(max(1, fastSteps))
    private var nD = 0
    var nudges = 0; private set
    var resyncs = 0; private set
    /** Silence samples padded because the reference was ahead */
    var zeroed = 0L; private set
    /** Samples zero-filled because the reference fell in "not written yet" or "already overwritten" ranges */
    var missing = 0L; private set
    /** Latest frame: reference start relative to the written tail (samples) = estimated write-to-playout duration */
    var lastQueue = 0L; private set

    fun reset() { written = 0; feed = Long.MIN_VALUE; errS = 0.0; zeroPending = 0; nD = 0 }
    fun clearCounters() { nudges = 0; resyncs = 0; missing = 0; zeroed = 0 }

    fun write(src: ShortArray, off: Int, n: Int) {
        for (i in 0 until n) { buf[(written % buf.size).toInt()] = src[off + i]; written++ }
    }

    fun writeZeros(n: Int) {
        for (i in 0 until n) { buf[(written % buf.size).toInt()] = 0; written++ }
    }

    /**
     * Take [hop] reference samples into [dst]; [playedFrames] = frames already played out of the speaker when this mic frame was recorded (this AudioTrack's frame number), -1 if unknown.
     * [smooth] = playout position comes from timestamp extrapolation (smooth): [fastSteps] consecutive same-direction over-threshold deviations shift in one go;
     * false (playhead, one hop 20-40 ms) uses exponential smoothing only, so as not to chase the jitter
     */
    fun read(dst: ShortArray, hop: Int, playedFrames: Long, smooth: Boolean = false) {
        val p = if (playedFrames in 0..written) playedFrames else written
        val ideal = p - hop
        if (feed == Long.MIN_VALUE) { feed = ideal; errS = 0.0; zeroPending = 0 }
        else {
            // Effective read position = feed - not-yet-emitted silence
            val d = (ideal - (feed - zeroPending)).toDouble()
            if (abs(d) > sr * resyncMs / 1000.0) {
                if (d < 0 && -d <= sr * maxZeroMs / 1000.0) zeroPending += (-d).toLong() else { feed = ideal; zeroPending = 0 }
                errS = 0.0; resyncs++; nD = 0
            } else {
                errS = 0.95 * errS + 0.05 * d
                val th = sr * nudgeMs / 1000.0
                if (fastSteps > 0 && smooth) {
                    lastD[nD % fastSteps] = d; nD++
                    if (nD >= fastSteps) {
                        // Look only at the last fastSteps deviations
                        var mn = Double.MAX_VALUE; var pos = 0; var neg = 0
                        for (v in lastD) { if (v >= th) pos++ else if (v <= -th) neg++; mn = min(mn, abs(v)) }
                        if (pos == fastSteps || neg == fastSteps) errS = if (pos > 0) mn else -mn
                    }
                }
                if (abs(errS) >= th) {
                    val s = errS.roundToLong()
                    if (s > 0) { val z = min(s, zeroPending); zeroPending -= z; feed += s - z } else zeroPending += -s
                    errS -= s; nudges++; nD = 0
                }
            }
        }
        val lo = written - buf.size
        val z = min(zeroPending, hop.toLong()).toInt()
        for (i in 0 until z) dst[i] = 0
        zeroPending -= z; zeroed += z
        for (i in z until hop) {
            val k = feed + (i - z)
            dst[i] = if (k < 0 || k >= written || k < lo) { if (k >= 0) missing++; 0 } else buf[(k % buf.size).toInt()]
        }
        lastQueue = written - feed - (hop - z) + zeroPending
        feed += hop - z
    }
}

/**
 * Mic recording-instant estimation: liveLoop reads the mic in bursts (HAL hands over data per period, occasionally stalling tens of ms then delivering several frames at once),
 * so "when this frame is processed" lags "when this frame was recorded" irregularly. Frame n's recording instant is approx t0 + n*10 ms,
 * with t0 = the minimum of (processing instant - n*10 ms) over the last [winFrames] frames (processing can only be late, never early), so the reference is taken by recording instant, immune to read jitter.
 * Frame drops / recording restarts are followed automatically within 1 s (as the window slides past).
 */
class CaptureClock(private val hopNs: Long = 10_000_000L, private val winFrames: Int = 100) {
    private var n = 0L
    private val qv = LongArray(winFrames + 1)
    private val qi = LongArray(winFrames + 1)
    private var qh = 0; private var qt = 0; private var qs = 0
    fun reset() { n = 0; qh = 0; qt = 0; qs = 0 }

    /** Call once per processed frame; [nowNs] = current monotonic clock; returns this frame's (end-instant) estimated recording instant */
    fun frame(nowNs: Long): Long {
        val v = nowNs - n * hopNs
        // Monotonic queue for the sliding-window minimum
        while (qs > 0 && qv[(qt - 1 + qv.size) % qv.size] >= v) { qt = (qt - 1 + qv.size) % qv.size; qs-- }
        qv[qt] = v; qi[qt] = n; qt = (qt + 1) % qv.size; qs++
        while (qi[qh] <= n - winFrames) { qh = (qh + 1) % qv.size; qs-- }
        val t = qv[qh] + n * hopNs
        n++
        return t
    }
}

/**
 * AudioTrack.getTimestamp() extrapolation: timestamp (framePosition, nanoTime) says the speaker was just playing frame framePosition at that instant;
 * extrapolate linearly at the sample rate forward to [atNs]. [written] is the cap (frames not yet written cannot have played). Invalid/stale timestamps (> [maxAgeMs]) return -1.
 */
object TrackClock {
    fun framesAt(tsFrame: Long, tsNs: Long, atNs: Long, sr: Int, written: Long, maxAgeMs: Int = 1000): Long {
        if (tsFrame < 0 || tsNs <= 0) return -1
        val age = atNs - tsNs
        if (age > maxAgeMs * 1_000_000L) return -1
        val f = tsFrame + Math.floorDiv(age * sr, 1_000_000_000L)
        return f.coerceIn(0L, written)
    }
}

/**
 * Ear-monitor queue stabilizer (pure logic). Call [plan] before writing each frame to the ear monitor:
 * - first write of a fresh AudioTrack, or just after an underrun with the queue below half the target: prefill silence up to [targetMs] first;
 * - once per second, take the queue minimum; if the whole second stayed above target by more than [excessMs], write a bit less for the next frames (drop the oldest few ms) to pull the queue back to target.
 * The result goes into [prefill] (silence samples to write first) and [skip] (samples to drop at this frame's head).
 */
class MonQueue(private val sr: Int = 48000, val targetMs: Int = 40, private val excessMs: Int = 25, private val statSkipMs: Int = 300) {
    var prefill = 0; private set
    var skip = 0; private set
    private var started = false
    private var winMin = Long.MAX_VALUE
    private var winN = 0
    private var pendingSkip = 0L
    /** round16: frames elapsed since start (playhead moving, first prefill done); the first [statSkipMs] are excluded from queue stats and backlog checks */
    private var sinceStart = 0
    /** Stats (caller reads and clears) */
    var prefills = 0
    var prefillSamples = 0L
    var trimmedSamples = 0L
    /** round16: samples withheld while the playhead had not started moving, to avoid piling up */
    var waitTrimmed = 0L
    var qSum = 0L; var qN = 0; var qMin = Long.MAX_VALUE; var qMax = 0L

    fun reset() { started = false; winMin = Long.MAX_VALUE; winN = 0; pendingSkip = 0; sinceStart = 0 }
    fun clearStats() { prefills = 0; prefillSamples = 0; trimmedSamples = 0; waitTrimmed = 0; qSum = 0; qN = 0; qMin = Long.MAX_VALUE; qMax = 0 }

    /**
     * [queued] = unplayed samples in the ear monitor before this write (written - playhead, -1 if unknown); [underran] = whether the underrun count rose since the last write; [n] = this frame's sample count;
     * [headMoving] = the playhead has started moving (round16: a fresh AudioTrack's playhead takes tens of ms to start moving, and silence prefilled before that only piles up in the buffer,
     * then looks like an over-high queue once the head moves and gets trimmed as backlog. Now: no prefill while the head is still, write limited once the queue reaches target; prefill and start timing only after it moves,
     * and queue values within [statSkipMs] after start are excluded from stats and backlog checks)
     */
    fun plan(queued: Long, underran: Boolean, n: Int, hopsPerSec: Int = 100, headMoving: Boolean = true) {
        prefill = 0; skip = 0
        val target = sr.toLong() * targetMs / 1000
        if (queued < 0) { if (!started) started = true; return }
        if (!started) {
            if (!headMoving) {
                val over = queued + n - target
                if (over > 0) { skip = minOf(n.toLong(), over).toInt(); waitTrimmed += skip }
                return
            }
            started = true; sinceStart = 0
            prefill = max(0L, target - queued).toInt()
        } else if (underran && queued < target / 2) {
            prefill = (target - queued).toInt()
        }
        val counting = sinceStart >= statSkipMs * hopsPerSec / 1000
        if (sinceStart < Int.MAX_VALUE) sinceStart++
        if (counting) { qSum += queued; qN++; qMin = min(qMin, queued); qMax = max(qMax, queued) }
        if (prefill > 0) { prefills++; prefillSamples += prefill; winMin = Long.MAX_VALUE; winN = 0; pendingSkip = 0; return }
        if (!counting) return
        winMin = min(winMin, queued); winN++
        if (winN >= hopsPerSec) {
            val ex = winMin - target
            if (ex > sr.toLong() * excessMs / 1000) pendingSkip = ex
            winMin = Long.MAX_VALUE; winN = 0
        }
        if (pendingSkip > 0) {
            // Drop at most 1/4 frame per frame, spread over several frames, to avoid one big jump
            val s = min(pendingSkip, (n / 4).toLong()).toInt()
            skip = s; pendingSkip -= s; trimmedSamples += s
        }
    }
}

/**
 * Reference pre-delay (round16, pure logic): on vivo V2329A speaker playback the speaker path carries about 200 ms that getTimestamp() does not report,
 * so AEC3's estimated delay sat at 200-250 ms and ERLE stayed < 2 dB, never converging (alpha.8 on device). Here the reference is pushed further back by AEC3's own estimated delay,
 * bringing the residual delay AEC3 sees back to about [residualMs].
 * - Counts only when [step]'s allowed (AEC on + speaker playback) and the reference is active;
 * - Trigger: [needReads] consecutive readings (about every 100 ms -> 3 s) with ERLE < [trigErleDb], estimated delays all > [trigDelayMs] and mutually within [spreadMs]
 *   -> pre-delay += median - [residualMs] (capped at [maxMs]);
 * - Overshot (pre-delay > 0, estimated delay <= [lowMs] while ERLE still low, again [needReads] consecutive times) -> pre-delay -= [backMs];
 * - No further adjustment for [holdReads] readings after each change (let AEC3 re-estimate); ERLE reaching threshold clears the counters (converged, keep as-is).
 * Devices whose estimated delay is already small (healthy timestamp alignment) never trigger; behavior unchanged.
 */
class AecPreDelay(val maxMs: Int = 300, private val trigDelayMs: Int = 100, private val trigErleDb: Float = 3f,
                  private val needReads: Int = 30, private val spreadMs: Int = 30, private val residualMs: Int = 20,
                  private val lowMs: Int = 4, private val backMs: Int = 40, private val holdReads: Int = 50) {
    var preMs = 0; private set
    var changes = 0; private set
    /** Explanation of the latest adjustment (for logging) */
    var lastWhy = ""; private set
    private val hist = IntArray(needReads)
    private var n = 0
    private var low = 0
    private var hold = 0

    fun reset() { preMs = 0; n = 0; low = 0; hold = 0; lastWhy = "" }
    fun clearCounters() { changes = 0 }

    /** Call once per new AEC3 metric reading. Returns true = [preMs] changed (caller logs it) */
    fun step(delayMs: Int, erleDb: Float, refActive: Boolean, allowed: Boolean): Boolean {
        if (!allowed) {
            val changed = preMs != 0
            reset()
            if (changed) { changes++; lastWhy = "left loudspeaker playback" }
            return changed
        }
        if (hold > 0) { hold--; return false }
        if (!refActive || delayMs < 0 || !erleDb.isFinite()) { n = 0; low = 0; return false }
        if (erleDb >= trigErleDb) { n = 0; low = 0; return false }
        if (preMs > 0 && delayMs <= lowMs) {
            n = 0
            if (++low >= needReads) {
                val old = preMs; preMs = max(0, preMs - backMs); low = 0; hold = holdReads; changes++
                lastWhy = "estimated delay ${delayMs} ms already at floor, ERLE ${"%.1f".format(erleDb)} dB still low, falling back $old → $preMs ms"
                return preMs != old
            }
            return false
        }
        low = 0
        if (delayMs <= trigDelayMs) { n = 0; return false }
        hist[n % needReads] = delayMs; n++
        if (n < needReads) return false
        val a = hist.copyOf(); a.sort()
        if (a.last() - a.first() > spreadMs) return false   // estimate still jumping: keep waiting (window slides)
        val med = a[a.size / 2]
        val old = preMs
        preMs = min(maxMs, preMs + med - residualMs)
        n = 0; hold = holdReads
        if (preMs == old) return false
        changes++
        lastWhy = "AEC estimated delay median $med ms ($needReads consecutive readings > $trigDelayMs ms), ERLE ${"%.1f".format(erleDb)} dB, $old → $preMs ms"
        return true
    }
}

/**
 * Fallback ducking (pure logic, gentler since alpha.7): works only when [allowed] (AEC on + speaker playback).
 * - Engage (same as alpha.7): AEC3 ERLE stays < [trigErleDb] for a cumulative [trigMs] while the reference is active;
 *   release: ERLE >= [relErleDb] for a cumulative [relMs] while the reference is active, or no longer allowed.
 * - Once engaged it no longer "ducks 15-25 dB the moment the reference sounds"; instead each frame is judged echo-dominant or not, ducking only echo-dominant frames, by at most [maxDuckDb] (default 8 dB):
 *   1) levels are first smoothed in the power domain over [smoothFrames] frames (removes per-frame fluctuation);
 *   2) echo lag: correlation of mic level with "reference level lagged by L frames" (L = 0~[maxLagFrames], ~2 s smoothing), take the best-correlating L;
 *   3) coupling = [couplingQ] quantile of (mic - lag-L reference) (quantile tracking; near-end speech only enlarges the difference, so take a low quantile);
 *      expected echo = max(lag-L reference, max reference over L+/-2 frames - 3 dB) + coupling (tolerates 10-20 ms of alignment jitter);
 *   4) near-end speech = mic > expected echo + [nearMarginDb] -> release immediately, no ducking for the following [nearHoldMs] (preserves tails), counted in [nearCount];
 *   5) echo-dominant = lagged reference active AND correlation >= [minCorr] (the mic really follows the reference) AND not near-end;
 *   6) duck in slowly ([attackDb] per frame), and after echo-dominance ends hold [holdMs] then release at [releaseDb] per frame.
 * [step] is called every 10 ms and returns this frame's target gain (dB, <= 0); the caller ramps linearly from the previous frame's gain inside the frame.
 */
class AecDuck(
    private val hopMs: Int = 10,
    private val activeDb: Float = -50f,
    private val trigErleDb: Float = 3f,
    private val relErleDb: Float = 6f,
    private val trigMs: Int = 2000,
    private val relMs: Int = 1500,
    val maxDuckDb: Float = 8f,
    private val nearMarginDb: Float = 5f,
    private val nearHoldMs: Int = 400,
    private val holdMs: Int = 60,
    private val minCorr: Float = 0.4f,
    val maxLagFrames: Int = 50,
    private val attackDb: Float = 2f,
    private val releaseDb: Float = 2f,
    private val smoothFrames: Int = 3,
    private val couplingQ: Float = 0.3f,
) {
    var engaged = false; private set
    var gainDb = 0f; private set
    private var lowMs = 0
    private var okMs = 0
    private var holdLeft = 0
    private var nearLeft = 0
    private var nearPrev = false
    // Raw powers for smoothing
    private val rawR = DoubleArray(smoothFrames)
    private val rawM = DoubleArray(smoothFrames)
    private var rp = 0
    // Smoothed level history (dB, floored at FLOOR) and correlation statistics
    private val refHist = FloatArray(maxLagFrames + 4)
    private var hp = 0
    private var mMean = 0.0; private var mVar = 1.0
    private var rMean = 0.0; private var rVar = 1.0
    private val cxy = DoubleArray(maxLagFrames + 1)
    private var nStat = 0
    /** Current estimates: echo lag (frames), correlation, coupling (mic - reference, dB; NaN = not estimated yet) */
    var lag = 0; private set
    var corr = 0f; private set
    var couplingDb = Float.NaN; private set
    /** This frame's mic - lagged reference (dB; NaN when the lagged reference is silent), for tests/diagnostics */
    var lastDiff = Float.NaN; private set
    var lastAlignedRefDb = FLOOR; private set
    /** Whether this frame was judged near-end speech / echo-dominant (diagnostics) */
    var lastNear = false; private set
    var lastEchoDom = false; private set
    /** Stats (caller reads and clears) */
    var engages = 0
    var duckFrames = 0
    var duckDbSum = 0.0
    var maxDuck = 0f
    /** Near-end verdicts while engaged (counted on each not-near -> near transition) */
    var nearCount = 0
    /** Frames while engaged where the lagged reference was active but near-end/low-correlation spared ducking */
    var spareFrames = 0

    fun clearStats() { engages = 0; duckFrames = 0; duckDbSum = 0.0; maxDuck = 0f; nearCount = 0; spareFrames = 0 }
    fun reset() {
        engaged = false; gainDb = 0f; lowMs = 0; okMs = 0; holdLeft = 0; nearLeft = 0; nearPrev = false
        java.util.Arrays.fill(rawR, 0.0); java.util.Arrays.fill(rawM, 0.0); rp = 0
        java.util.Arrays.fill(refHist, FLOOR); hp = 0; mMean = 0.0; mVar = 1.0; rMean = 0.0; rVar = 1.0
        java.util.Arrays.fill(cxy, 0.0); nStat = 0; lag = 0; corr = 0f; couplingDb = Float.NaN; lastDiff = Float.NaN
        lastNear = false; lastEchoDom = false; lastAlignedRefDb = FLOOR
    }
    init { reset() }

    private fun refAt(l: Int): Float = refHist[((hp - 1 - l) % refHist.size + refHist.size) % refHist.size]
    private fun toDb(p: Double) = max(FLOOR, (10 * log10(p + 1e-12)).toFloat())

    /**
     * [refDb] = this frame's reference level fed to AEC, [micDb] = this frame's raw mic level (pre-AEC), [erleDb] = AEC3's current ERLE.
     * Returns true = engage/release state changed this step; caller logs it
     */
    fun step(refDb: Float, micDb: Float, erleDb: Float, allowed: Boolean): Boolean {
        var changed = false
        rawR[rp] = 10.0.pow(max(refDb, FLOOR) / 10.0); rawM[rp] = 10.0.pow(max(micDb, FLOOR) / 10.0); rp = (rp + 1) % smoothFrames
        val r = toDb(rawR.average()); val m = toDb(rawM.average())
        refHist[hp] = r; hp = (hp + 1) % refHist.size
        // ---- correlation (updated only while reference or mic is active, ~2 s smoothing)
        if (r > activeDb || m > activeDb) {
            val a = if (nStat < 200) 1.0 / (nStat + 1) else 0.005
            nStat++
            mMean += a * (m - mMean); mVar += a * ((m - mMean) * (m - mMean) - mVar)
            // Reference mean/variance use the current frame (statistics are near-identical across lags)
            rMean += a * (r - rMean); rVar += a * ((r - rMean) * (r - rMean) - rVar)
            for (l in 0..maxLagFrames) cxy[l] += a * ((m - mMean) * (refAt(l) - rMean) - cxy[l])
            var best = 0; var bv = -2.0
            val den = sqrt(max(1e-6, rVar * mVar))
            for (l in 0..maxLagFrames) { val c = cxy[l] / den; if (c > bv) { bv = c; best = l } }
            lag = best; corr = bv.toFloat()
        }
        // Lagged reference: coupling computed at the estimated lag L; expected echo takes the max over L+/-2 frames (an upper bound tolerating ~20 ms alignment jitter; near-end detection stays conservative)
        val r0 = refAt(lag)
        var rl = FLOOR
        for (l in max(0, lag - 2)..min(maxLagFrames + 2, lag + 2)) rl = max(rl, refAt(l))
        val refActive = rl >= activeDb
        lastAlignedRefDb = rl
        lastDiff = if (r0 >= activeDb) m - r0 else Float.NaN
        // ---- coupling: couplingQ quantile of the difference (updated only when the reference is clearly active, ~+/-0.5 dB per frame)
        if (r0 >= activeDb + 10f) {
            val d = m - r0
            couplingDb = if (couplingDb.isNaN()) d else if (d < couplingDb) couplingDb - 1f * (1 - couplingQ) else couplingDb + 1f * couplingQ
        }
        // ---- engage / release (ERLE, gated on lagged-reference activity)
        if (!allowed) {
            if (engaged) { engaged = false; changed = true }
            lowMs = 0; okMs = 0
        } else if (refActive) {
            if (!engaged) {
                lowMs = if (erleDb < trigErleDb) lowMs + hopMs else 0
                if (lowMs >= trigMs) { engaged = true; engages++; okMs = 0; changed = true }
            } else {
                okMs = if (erleDb >= relErleDb) okMs + hopMs else 0
                if (okMs >= relMs) { engaged = false; lowMs = 0; changed = true }
            }
        }
        // ---- near-end / echo-dominant
        val expected = if (couplingDb.isNaN()) Float.NaN else max(r0, rl - 3f) + couplingDb
        // The raw (unsmoothed) mic also joins near-end detection: releases faster at speech onset
        val near = refActive && !expected.isNaN() && max(m, micDb) > expected + nearMarginDb
        if (near) { nearLeft = nearHoldMs; if (engaged && !nearPrev) nearCount++ } else if (nearLeft > 0) nearLeft -= hopMs
        nearPrev = near
        val echoDom = engaged && refActive && !expected.isNaN() && corr >= minCorr && !near && nearLeft <= 0
        lastNear = near; lastEchoDom = echoDom
        if (echoDom) holdLeft = holdMs else if (holdLeft > 0) holdLeft -= hopMs
        if (engaged && refActive && !echoDom) spareFrames++
        val target = if (engaged && nearLeft <= 0 && (echoDom || holdLeft > 0)) -maxDuckDb else 0f
        gainDb = when {
            nearLeft > 0 -> 0f                                   // near-end speech: release immediately
            target < gainDb -> max(target, gainDb - attackDb)
            else -> min(target, gainDb + releaseDb)
        }
        if (gainDb < -0.5f) { duckFrames++; duckDbSum += -gainDb; maxDuck = max(maxDuck, -gainDb) }
        return changed
    }

    companion object {
        const val FLOOR = -90f
        fun levelDb(x: ShortArray, n: Int): Float {
            var e = 0.0
            for (i in 0 until n) e += x[i].toDouble() * x[i]
            return (10 * log10(e / max(1, n) / (32768.0 * 32768.0) + 1e-12)).toFloat()
        }
    }
}
