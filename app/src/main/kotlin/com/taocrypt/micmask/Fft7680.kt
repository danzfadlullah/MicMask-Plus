package com.taocrypt.micmask

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * FFT Cooley–Tukey rekursif dengan faktor kecil (2/3/5) — cukup untuk N=7680 (2^9·3·5)
 * yang dipakai STFT MDX-Net. Konvensi: forward exp(-2πi/N); inverse = conjugate + skala 1/N.
 * Ukuran prima jatuh ke DFT naif (hanya untuk ukuran kecil di test).
 */
object Fft7680 {
    fun fft(re: FloatArray, im: FloatArray, inverse: Boolean) {
        require(re.size == im.size) { "ukuran re/im harus sama" }
        val n = re.size
        if (n <= 1) return
        if (inverse) {
            for (i in 0 until n) im[i] = -im[i]
            transform(re, im, n)
            for (i in 0 until n) {
                im[i] = -im[i] / n
                re[i] /= n
            }
        } else {
            transform(re, im, n)
        }
    }

    private fun transform(re: FloatArray, im: FloatArray, n: Int) {
        if (n == 1) return
        val p = smallestFactor(n)
        if (p == n) {
            dft(re, im, n)
            return
        }
        val m = n / p
        val subRe = Array(p) { FloatArray(m) }
        val subIm = Array(p) { FloatArray(m) }
        for (r in 0 until p) {
            for (j in 0 until m) {
                subRe[r][j] = re[p * j + r]
                subIm[r][j] = im[p * j + r]
            }
        }
        for (r in 0 until p) transform(subRe[r], subIm[r], m)
        val outRe = FloatArray(n)
        val outIm = FloatArray(n)
        // X[k1 + m*k2] = sum_r W_n^(r*k1) * W_p^(r*k2) * Xr[k1]
        for (k1 in 0 until m) {
            for (k2 in 0 until p) {
                var sr = 0.0
                var si = 0.0
                for (r in 0 until p) {
                    val a1 = -2.0 * PI * r * k1 / n
                    val a2 = -2.0 * PI * r * k2 / p
                    val wr = subRe[r][k1].toDouble()
                    val wi = subIm[r][k1].toDouble()
                    val c1 = cos(a1); val s1 = sin(a1)
                    val t1r = wr * c1 - wi * s1
                    val t1i = wr * s1 + wi * c1
                    val c2 = cos(a2); val s2 = sin(a2)
                    sr += t1r * c2 - t1i * s2
                    si += t1r * s2 + t1i * c2
                }
                val k = k1 + m * k2
                outRe[k] = sr.toFloat()
                outIm[k] = si.toFloat()
            }
        }
        System.arraycopy(outRe, 0, re, 0, n)
        System.arraycopy(outIm, 0, im, 0, n)
    }

    private fun smallestFactor(n: Int): Int {
        for (p in intArrayOf(2, 3, 5)) if (n % p == 0) return p
        return n
    }

    private fun dft(re: FloatArray, im: FloatArray, n: Int) {
        val outRe = FloatArray(n)
        val outIm = FloatArray(n)
        for (k in 0 until n) {
            var sr = 0.0
            var si = 0.0
            for (t in 0 until n) {
                val a = -2.0 * PI * k * t / n
                val c = cos(a); val s = sin(a)
                sr += re[t] * c - im[t] * s
                si += re[t] * s + im[t] * c
            }
            outRe[k] = sr.toFloat()
            outIm[k] = si.toFloat()
        }
        System.arraycopy(outRe, 0, re, 0, n)
        System.arraycopy(outIm, 0, im, 0, n)
    }
}
