package micmask.core

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * 带限（Kaiser 窗 sinc）重采样器。
 *
 * PC 端基准用的是 ffmpeg swr（也是 windowed-sinc 一族），这里用等效质量的实现，
 * 保证 44.1k→16k 下变频后 HuBERT/音高特征不退化。
 */
class Resampler(val srcRate: Int, val dstRate: Int, tapsPerZero: Int = 16) {

    private val taps = tapsPerZero
    private val ratio = dstRate.toDouble() / srcRate
    private val up = dstRate >= srcRate

    // 抗混叠截止（相对源 Nyquist）
    private val cutoff = if (up) 1.0 else ratio
    private val beta = kaiserBeta(8.0)
    private val kernelHalf: Double = if (up) taps.toDouble() else (taps / ratio)
    // fork: I0(beta) 只算一次（旧实现每个抽头都重算整个级数，整首歌重采样慢数十倍）
    private val besselBeta: Double = besselI0(beta)

    /**
     * fork: 多相查表版 —— 采样率比 dst/src 约分后只有 p 个相位（44100→16000 时 p=160），
     * 每个相位的 Kaiser-sinc 权重只算一次，主循环只剩乘加。数学上与逐样计算完全一致
     * （含边缘：越界抽头权重照样计入 wsum 的归一化，和旧实现相同）。
     * 相位周期过大（非常规采样率）时回落到逐样计算。
     */
    fun resample(x: FloatArray): FloatArray {
        val outLen = (x.size.toLong() * dstRate / srcRate).toInt()
        val out = FloatArray(max(outLen, 1))
        if (outLen <= 0) return out
        val g = gcd(srcRate, dstRate)
        val p = dstRate / g
        val q = srcRate / g
        if (p > 4096) return resampleDirect(x, out, outLen)
        // 建表：相位 ph 对应分数部分 f = ph/p，中心取 f（整数部分 0），相对抽头偏移 rel = j - floor(center)
        val relStart = IntArray(p)
        val weights = Array(p) { DoubleArray(0) }
        val wsums = DoubleArray(p)
        for (ph in 0 until p) {
            val f = ph.toDouble() / p
            val i0 = kotlin.math.ceil(f - kernelHalf).toInt()
            val i1 = kotlin.math.floor(f + kernelHalf).toInt()
            relStart[ph] = i0
            val w = DoubleArray(i1 - i0 + 1)
            var sum = 0.0
            for (k in w.indices) {
                val d = f - (i0 + k) // center - j
                val weight = cutoff * sinc(cutoff * d) * kaiserWindow(d / kernelHalf)
                w[k] = weight
                sum += weight
            }
            weights[ph] = w
            wsums[ph] = sum
        }
        for (i in 0 until outLen) {
            val num = i.toLong() * q // center = num / p
            val n = (num / p).toInt()
            val ph = (num % p).toInt()
            val w = weights[ph]
            val start = relStart[ph] + n
            var acc = 0.0
            for (k in w.indices) {
                val j = start + k
                if (j in 0 until x.size) acc += x[j] * w[k]
            }
            val wsum = wsums[ph]
            out[i] = (if (wsum != 0.0) acc / wsum else acc).toFloat()
        }
        return out
    }

    /** 逐样计算（相位周期过大时的回落路径），与旧实现一致但用预计算的 I0(beta)。 */
    private fun resampleDirect(x: FloatArray, out: FloatArray, outLen: Int): FloatArray {
        val invRatio = 1.0 / ratio
        for (i in 0 until outLen) {
            val center = i * invRatio
            val i0 = kotlin.math.ceil(center - kernelHalf).toInt()
            val i1 = kotlin.math.floor(center + kernelHalf).toInt()
            var acc = 0.0
            var wsum = 0.0
            var j = i0
            while (j <= i1) {
                val d = center - j
                val w = cutoff * sinc(cutoff * d) * kaiserWindow(d / kernelHalf)
                val s = if (j < 0 || j >= x.size) 0.0 else x[j].toDouble()
                acc += s * w
                wsum += w
                j++
            }
            out[i] = (if (wsum != 0.0) acc / wsum else acc).toFloat()
        }
        return out
    }

    private fun sinc(v: Double): Double {
        if (abs(v) < 1e-9) return 1.0
        val p = PI * v
        return sin(p) / p
    }

    private fun kaiserWindow(t: Double): Double {
        val x = 1.0 - t * t
        if (x <= 0.0) return 0.0
        return besselI0(beta * sqrt(x)) / besselBeta
    }

    companion object {
        private fun gcd(a: Int, b: Int): Int {
            var x = abs(a); var y = abs(b)
            while (y != 0) { val r = x % y; x = y; y = r }
            return if (x == 0) 1 else x
        }
        private fun kaiserBeta(atten: Double): Double {
            // 经验式：8 dB 余量，atten ≈ 80 dB -> beta ≈ 8
            return if (atten > 50) 0.1102 * (atten - 8.7) else 0.0
        }

        private fun besselI0(x: Double): Double {
            var sum = 1.0
            var term = 1.0
            var k = 1
            while (k < 64) {
                term *= (x / (2.0 * k)) * (x / (2.0 * k))
                sum += term
                if (term < 1e-16 * sum) break
                k++
            }
            return sum
        }

        /** 便捷函数：任意源采样率 -> 目标采样率 */
        fun convert(x: FloatArray, srcRate: Int, dstRate: Int): FloatArray =
            if (srcRate == dstRate) x else Resampler(srcRate, dstRate).resample(x)
    }
}

/**
 * 线性插值到指定长度。对应 torch 的 F.interpolate(mode="linear")，
 * 这里用于把 f0 从 100Hz 网格对齐到特征帧网格（本管线中 f0 与特征帧率一致，
 * 主要用于兜底对齐）。
 */
object LinearInterp {
    fun toLength(x: FloatArray, n: Int): FloatArray {
        if (x.isEmpty() || n <= 0) return FloatArray(0)
        if (x.size == n) return x.copyOf()
        val out = FloatArray(n)
        val scale = (x.size - 1).toDouble() / max(1, n - 1).toDouble()
        for (i in 0 until n) {
            val p = i * scale
            val i0 = p.toInt()
            val i1 = min(i0 + 1, x.size - 1)
            val f = p - i0
            out[i] = (x[i0] * (1 - f) + x[i1] * f).toFloat()
        }
        return out
    }

    @Suppress("unused")
    private fun unusedRound(v: Double): Long = v.roundToLong()
}
