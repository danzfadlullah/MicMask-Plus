package micmask.core

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Fixed-length radix-2 complex FFT (iterative Cooley-Tukey).
 * Precomputes the twiddle-factor table; error does not accumulate across stages.
 */
object Fft {

    private val tables = HashMap<Int, DoubleArray>()

    /** Returns the length-n twiddle-factor table: first n/2 entries are cos(-2πk/n), last n/2 are sin(-2πk/n) */
    private fun table(n: Int): DoubleArray = tables.getOrPut(n) {
        val half = n / 2
        val t = DoubleArray(n)
        for (k in 0 until half) {
            val ang = -2.0 * PI * k / n
            t[k] = cos(ang)
            t[half + k] = sin(ang)
        }
        t
    }

    /** In-place FFT. re/im must have equal length, a power of 2. */
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        require(n == im.size && n > 0 && (n and (n - 1)) == 0) { "FFT length must be a power of 2" }
        if (n == 1) return
        val tw = table(n)
        val half = n / 2

        // Bit-reversal permutation
        var j = 0
        for (i in 1 until n) {
            var bit = half
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                var tmp = re[i]; re[i] = re[j]; re[j] = tmp
                tmp = im[i]; im[i] = im[j]; im[j] = tmp
            }
        }

        var len = 2
        while (len <= n) {
            val step = n / len
            val h = len / 2
            var i = 0
            while (i < n) {
                var k = 0
                while (k < h) {
                    val twIdx = k * step
                    val wr = tw[twIdx]
                    val wi = tw[half + twIdx]
                    val a = i + k
                    val b = a + h
                    val xr = re[b] * wr - im[b] * wi
                    val xi = re[b] * wi + im[b] * wr
                    val ur = re[a]
                    val ui = im[a]
                    re[a] = ur + xr; im[a] = ui + xi
                    re[b] = ur - xr; im[b] = ui - xi
                    k++
                }
                i += len
            }
            len = len shl 1
        }
    }

    /**
     * One-sided magnitude spectrum of a real signal. Returns n/2+1 bins.
     * Equivalent to torch.stft(..., return_complex=True) followed by sqrt(re^2+im^2).
     */
    fun rfftMagnitude(frame: DoubleArray): DoubleArray {
        val re = frame.copyOf()
        rfftMagnitudeInPlace(re, DoubleArray(frame.size))
        return re.copyOf(frame.size / 2 + 1)
    }

    /** Overwrites the lower half (including Nyquist) of re with magnitudes. */
    internal fun rfftMagnitudeInPlace(re: DoubleArray, im: DoubleArray) {
        im.fill(0.0)
        fft(re, im)
        for (k in 0..re.size / 2) re[k] = kotlin.math.sqrt(re[k] * re[k] + im[k] * im[k])
    }
}
