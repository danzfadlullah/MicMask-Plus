package micmask.core

import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.pow

/**
 * RMVPE postprocessing, line-by-line aligned with RMVPE.decode / to_local_average_cents in infer/lib/rmvpe.py,
 * and the f0 -> (pitch, pitchf) transform in infer/modules/vc/pipeline.py.
 */
object Rmvpe {

    private const val N_CLASS = 360
    private const val CENTS_BASE = 1997.3794084376191
    private const val PAD = 4

    private val cents = DoubleArray(N_CLASS) { 20.0 * it + CENTS_BASE }

    /**
     * @param hidden (T, 360) model-output salience
     * @return f0 (T,) in Hz; unvoiced frames are 0
     */
    fun decode(hidden: Array<FloatArray>, thred: Double = 0.03): FloatArray =
        FloatArray(hidden.size) { decodeFrame(hidden[it], 0, thred) }

    /** ORT already supplies contiguous salience rows, including trailing padded frames. */
    fun decode(flat: FloatArray, frames: Int, stride: Int, thred: Double = 0.03): FloatArray {
        require(frames >= 0 && stride >= N_CLASS && frames.toLong() * stride <= flat.size)
        return FloatArray(frames) { decodeFrame(flat, it * stride, thred) }
    }

    private fun decodeFrame(row: FloatArray, offset: Int, thred: Double): Float {
        var best = 0
        var peak = row[offset]
        for (i in 1 until N_CLASS) {
            val v = row[offset + i]
            if (v > peak) { peak = v; best = i }
        }
        if (peak <= thred) return 0f
        var weighted = 0.0
        var weight = 0.0
        for (i in maxOf(0, best - PAD)..minOf(N_CLASS - 1, best + PAD)) {
            val v = row[offset + i].toDouble()
            weighted += v * cents[i]
            weight += v
        }
        if (weight == 0.0) return 0f
        val hz = 10.0 * 2.0.pow((weighted / weight) / 1200.0)
        return if (hz == 10.0) 0f else hz.toFloat()
    }

    /**
     * f0(Hz) -> pitch (integer mel level) / pitchf (float f0).
     * Aligned with infer/modules/vc/pipeline.py:
     *   lo, hi = 1127*ln(1+50/700), 1127*ln(1+1100/700)
     *   m = 1127*ln(1+f0/700); m[m>0] = (m[m>0]-lo)*254/(hi-lo)+1
     *   m[m<=1] = 1; m[m>255] = 255; pitch = rint(m)   // rint rounds half to even
     *
     * @param pitchShift semitones (f0_up_key), applied before conversion
     */
    fun f0ToPitch(f0: FloatArray, pitchShift: Float = 0f): Pair<LongArray, FloatArray> {
        // Bitwise-aligned with numpy float32 arithmetic (RVC / voice-changer f0 is a float32 array):
        // f*2^(k/12), 1+f/700, log, 1127*... are all float32; numpy promotes to float64 for the subtract-lo step, then stores back to float32.
        // A random test on 10M jfk frames disagreed with numpy 2.5 on 1 frame (the original double version: ~7.5e-6)
        val n = f0.size
        val pitch = LongArray(n)
        val pitchf = FloatArray(n)
        val lo = 1127.0 * ln(1.0 + 50.0 / 700.0)
        val hi = 1127.0 * ln(1.0 + 1100.0 / 700.0)
        val scale = 2.0.pow(pitchShift / 12.0).toFloat()

        for (i in 0 until n) {
            val f = f0[i] * scale
            pitchf[i] = f
            val a = 1f + f / 700f
            var m = 1127f * ln(a.toDouble()).toFloat()
            if (m > 0f) m = ((m.toDouble() - lo) * 254.0 / (hi - lo) + 1.0).toFloat()
            if (m <= 1f) m = 1f
            if (m > 255f) m = 255f
            pitch[i] = Math.rint(m.toDouble()).toLong()
        }
        return pitch to pitchf
    }

    /**
     * RMVPE input: pad the frame count to a multiple of 32 with reflection (matching voice-changer / Applio F.pad(mode="reflect")).
     * Previously zero-padded: 0 in log-mel means a very loud flat spectrum, causing ~20% voiced/unvoiced false judgments at the realtime window tail (exactly the frames in use); reflection brings it to ~10% (measured on jfk).
     * Returns the [mel][frame]-flattened array and the padded frame count.
     */
    fun padMel(mel: Array<FloatArray>): Pair<FloatArray, Int> {
        val nMels = mel.size
        val frames = mel[0].size
        val total = 32 * ((frames - 1) / 32 + 1)
        val flat = FloatArray(nMels * total)
        for (m in 0 until nMels) {
            val row = mel[m]; val o = m * total
            System.arraycopy(row, 0, flat, o, frames)
            for (j in frames until total) {
                var k = 2 * (frames - 1) - j
                if (k < 0) k = 0                           // Too few frames (< pad count): degrade to edge replication
                flat[o + j] = row[k]
            }
        }
        return flat to total
    }

    /** Nearest-neighbor upsampling x2 (equivalent to F.interpolate(scale_factor=2), default mode='nearest') */
    fun nearestUp2(x: Array<FloatArray>): Array<FloatArray> {
        val t = x.size
        if (t == 0) return x
        val d = x[0].size
        val out = Array(t * 2) { FloatArray(d) }
        for (i in 0 until t) {
            System.arraycopy(x[i], 0, out[2 * i], 0, d)
            System.arraycopy(x[i], 0, out[2 * i + 1], 0, d)
        }
        return out
    }

    @Suppress("unused")
    private fun unusedAbs(v: Double) = abs(v).let { exp(it) - 1.0 }
}
