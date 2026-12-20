package com.danzfadlullah.npuprobe

import kotlin.math.abs
import kotlin.math.sqrt

/** Perhitungan pembanding hasil CPU vs NPU (murni, bisa diuji di JVM). */
object ProbeMath {
    fun nanCount(x: FloatArray): Int = x.count { it.isNaN() }

    fun infCount(x: FloatArray): Int = x.count { it.isInfinite() }

    /** Cosine per vektor ukuran [dim]; NaN bila panjang beda atau ada NaN pada salah satu sisi. */
    fun cosine(a: FloatArray, b: FloatArray, dim: Int = 0): Double {
        if (a.isEmpty() || b.isEmpty() || a.size != b.size) return Double.NaN
        val d = if (dim > 0) dim else a.size
        var acc = 0.0
        var i = 0
        while (i + d <= a.size) {
            var ab = 0.0; var aa = 0.0; var bb = 0.0
            for (j in 0 until d) {
                val x = a[i + j].toDouble(); val y = b[i + j].toDouble()
                ab += x * y; aa += x * x; bb += y * y
            }
            acc += ab / sqrt(aa * bb + 1e-30)
            i += d
        }
        return if (i == 0) Double.NaN else acc / (i / d)
    }

    /** Nilai absolut terbesar yang finite (mengabaikan NaN/inf), -1 bila tidak ada. */
    fun finiteMaxAbs(x: FloatArray): Double {
        var m = -1.0
        for (v in x) if (v.isFinite()) { val a = abs(v.toDouble()); if (a > m) m = a }
        return m
    }

    /** Jumlah elemen yang mendekati/melewati batas fp16 (65504); petunjuk overflow saat NPU berhitung fp16. */
    fun nearFp16Limit(x: FloatArray, limit: Float = 60000f): Int = x.count { it.isFinite() && abs(it) > limit }

    fun maxAbsDiff(a: FloatArray, b: FloatArray): Double {
        val n = minOf(a.size, b.size)
        var m = 0.0
        for (i in 0 until n) {
            if (a[i].isNaN() || b[i].isNaN()) return Double.NaN
            m = maxOf(m, abs(a[i].toDouble() - b[i].toDouble()))
        }
        return m
    }

    /** Ringkasan satu keluaran terhadap pembanding. */
    fun describe(label: String, got: FloatArray?, ref: FloatArray?): String {
        if (got == null) return "$label: tidak ada keluaran"
        val nan = nanCount(got); val inf = infCount(got)
        val cos = if (ref != null) cosine(got, ref) else Double.NaN
        val diff = if (ref != null) maxAbsDiff(got, ref) else Double.NaN
        val cosText = if (cos.isNaN()) "NaN" else "%.4f".format(cos)
        val diffText = if (diff.isNaN()) "NaN" else "%.3e".format(diff)
        return "$label: n=${got.size} NaN=$nan inf=$inf cosine=$cosText maxdiff=$diffText"
    }
}