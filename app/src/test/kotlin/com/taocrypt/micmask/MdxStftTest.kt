package com.taocrypt.micmask

import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random

class MdxStftTest {
    @Test
    fun fftMatchesNaiveDft() {
        val rng = Random(42)
        for (n in listOf(8, 12, 30)) {
            val re = FloatArray(n) { rng.nextFloat() - 0.5f }
            val im = FloatArray(n) { rng.nextFloat() - 0.5f }
            val expRe = FloatArray(n); val expIm = FloatArray(n)
            for (k in 0 until n) {
                var sr = 0.0; var si = 0.0
                for (t in 0 until n) {
                    val a = -2.0 * PI * k * t / n
                    sr += re[t] * cos(a) - im[t] * sin(a)
                    si += re[t] * sin(a) + im[t] * cos(a)
                }
                expRe[k] = sr.toFloat(); expIm[k] = si.toFloat()
            }
            val r = re.copyOf(); val i = im.copyOf()
            Fft7680.fft(r, i, inverse = false)
            var maxErr = 0f
            for (k in 0 until n) {
                maxErr = maxOf(maxErr, abs(r[k] - expRe[k]), abs(i[k] - expIm[k]))
            }
            check(maxErr < 1e-3f) { "n=$n fft err=$maxErr" }
            // roundtrip
            Fft7680.fft(r, i, inverse = true)
            var rtErr = 0f
            for (t in 0 until n) rtErr = maxOf(rtErr, abs(r[t] - re[t]), abs(i[t] - im[t]))
            check(rtErr < 1e-4f) { "n=$n roundtrip err=$rtErr" }
        }
        println("MdxStft: FFT matches naive DFT (n=8/12/30) + roundtrip, passed.")
    }

    @Test
    fun fft7680SinePeaksAtBin() {
        val n = 7680
        val re = FloatArray(n); val im = FloatArray(n)
        val bin = 100
        for (t in 0 until n) re[t] = cos(2.0 * PI * bin * t / n).toFloat()
        val origRe = re.copyOf()
        Fft7680.fft(re, im, inverse = false)
        var peak = 0; var peakMag = -1.0
        for (k in 0 until n) {
            val m = abs(re[k].toDouble()) + abs(im[k].toDouble())
            if (m > peakMag) { peakMag = m; peak = k }
        }
        // cos nyata: puncak kembar di bin dan n-bin dengan magnitudo sama (n/2)
        check(peak == bin || peak == n - bin) { "peak bin=$peak harus $bin atau ${n - bin}" }
        val mag100 = kotlin.math.hypot(re[bin].toDouble(), im[bin].toDouble())
        check(abs(mag100 - n / 2.0) < 1.0) { "magnitudo bin100=$mag100 harus ~${n / 2}" }
        // verifikasi bin sampel terhadap DFT naif parsial
        for (k in listOf(100, 1000, 3839)) {
            var sr = 0.0; var si = 0.0
            for (t in 0 until n) {
                val a = -2.0 * PI * k * t / n
                sr += origRe[t] * cos(a)
                si += origRe[t] * sin(a)
            }
            val err = kotlin.math.hypot(re[k] - sr, im[k] - si)
            check(err < 0.5) { "bin $k err=$err" }
        }
        println("MdxStft: FFT7680 sine peak at bin $bin (or mirror), sampled DFT ok, passed.")
    }

    @Test
    fun stftIstftRoundtripLowFreq() {
        val chunkLen = MdxStft.CHUNK_LEN
        val l = FloatArray(chunkLen); val r = FloatArray(chunkLen)
        // deterministic low-freq content (bins well below DIM_F, above bin 3)
        for (t in 0 until chunkLen) {
            val x = sin(2.0 * PI * 220.0 * t / 44100.0) * 0.4 + sin(2.0 * PI * 4400.0 * t / 44100.0) * 0.2
            l[t] = x.toFloat()
            r[t] = (x * 0.8).toFloat()
        }
        val spec = MdxStft.stftStereo(l, r)
        check(spec.size == 4 * MdxStft.DIM_F * MdxStft.DIM_T) { "spec size ${spec.size}" }
        // bin 0..2 harus nol (UVR)
        var bin012max = 0f
        for (p in 0 until 4) for (b in 0 until 3) for (t in 0 until MdxStft.DIM_T) {
            bin012max = maxOf(bin012max, abs(spec[p * MdxStft.DIM_F * MdxStft.DIM_T + b * MdxStft.DIM_T + t]))
        }
        check(bin012max == 0f) { "bin 0..2 harus nol, max=$bin012max" }
        val (ol, orr) = MdxStft.istftStereo(spec, chunkLen)
        var errL = 0.0; var sigL = 0.0; var errR = 0.0; var sigR = 0.0
        // lewati tepi (refleksi center) — tengah harus nyaris identik
        val margin = 8192
        for (t in margin until chunkLen - margin) {
            val dl = (ol[t] - l[t]).toDouble(); val dr = (orr[t] - r[t]).toDouble()
            errL += dl * dl; sigL += l[t].toDouble() * l[t]
            errR += dr * dr; sigR += r[t].toDouble() * r[t]
        }
        check(errL / sigL < 1e-3) { "L relErr=${errL / sigL}" }
        check(errR / sigR < 1e-3) { "R relErr=${errR / sigR}" }
        println("MdxStft: STFT->iSTFT roundtrip (low-freq) relErr L=${errL / sigL} R=${errR / sigR}, passed.")
    }
}
