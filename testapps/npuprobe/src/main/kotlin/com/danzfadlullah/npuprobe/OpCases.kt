package com.danzfadlullah.npuprobe

import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Kasus uji per-operator: graf mini berisi satu/beberapa operator yang dipakai HuBERT,
 * dengan pembanding Kotlin. Dijalankan di CPU lalu NPU untuk mencari operator penghasil NaN.
 */
object OpCases {
    class Case(
        val name: String,
        val inputs: List<FloatArray>,
        val shapes: List<IntArray>,
        val build: (HubertGraph.B) -> Int,
        val ref: (List<FloatArray>) -> FloatArray,
    )

    private fun wave(n: Int, seed: Int = 0): FloatArray = FloatArray(n) { i -> (sin((i + seed) * 0.37) * 0.9).toFloat() }

    private fun softmaxRow(x: FloatArray, off: Int, n: Int, out: FloatArray) {
        var m = -1e30f
        for (i in 0 until n) if (x[off + i] > m) m = x[off + i]
        var s = 0.0
        for (i in 0 until n) s += exp((x[off + i] - m).toDouble())
        for (i in 0 until n) out[off + i] = (exp((x[off + i] - m).toDouble()) / s).toFloat()
    }

    /** erf aproksimasi Abramowitz-Stegun 7.1.26 (galat < 1.5e-7). */
    private fun erf(x: Double): Double {
        val t = 1.0 / (1.0 + 0.3275911 * kotlin.math.abs(x))
        val y = 1.0 - (((((1.061405429 * t - 1.453152027) * t) + 1.421413741) * t - 0.284496736) * t + 0.254829592) * t * exp(-x * x)
        return if (x >= 0) y else -y
    }

    fun all(): List<Case> {
        val cases = ArrayList<Case>()

        // 1. LayerNorm [8,64] (MEAN/SUB/MUL/SQRT/DIV/ADD)
        run {
            val shape = intArrayOf(8, 64)
            val x = wave(8 * 64)
            val gamma = FloatArray(64) { 1f + 0.01f * (it % 7) }
            val beta = FloatArray(64) { 0.001f * it }
            cases += Case("layernorm", listOf(x), listOf(shape), { b -> val t = b.g.input("x", shape); b.norm(t, 1, gamma, beta, "ln") }) { ins ->
                val src = ins[0]
                val out = FloatArray(src.size)
                for (r in 0 until 8) {
                    var m = 0.0
                    for (c in 0 until 64) m += src[r * 64 + c]
                    m /= 64
                    var v = 0.0
                    for (c in 0 until 64) { val d = src[r * 64 + c] - m; v += d * d }
                    v /= 64
                    val den = sqrt(v + 1e-5)
                    for (c in 0 until 64) out[r * 64 + c] = ((src[r * 64 + c] - m) / den * gamma[c] + beta[c]).toFloat()
                }
                out
            }
        }

        // 2. GELU exact [8,64]
        run {
            val shape = intArrayOf(8, 64); val x = wave(8 * 64, 5)
            cases += Case("gelu_exact", listOf(x), listOf(shape), { b -> b.gelu(b.g.input("x", shape)) }) { ins ->
                val src = ins[0]
                FloatArray(src.size) { i -> (0.5 * src[i] * (1.0 + erf(src[i] / sqrt(2.0)))).toFloat() }
            }
        }

        // 3. Softmax [2,4,8] (axis terakhir)
        run {
            val shape = intArrayOf(2, 4, 8); val x = wave(2 * 4 * 8, 11)
            cases += Case("softmax", listOf(x), listOf(shape), { b -> b.softmax(b.g.input("x", shape)) }) { ins ->
                val src = ins[0]
                val out = FloatArray(src.size)
                for (v in 0 until 2 * 4) softmaxRow(src, v * 8, 8, out)
                out
            }
        }

        // 4. BATCH_MATMUL adj_y: q[2,8,16] x k[2,8,16] -> [2,8,8]
        run {
            val q = wave(2 * 8 * 16, 3); val k = wave(2 * 8 * 16, 17)
            cases += Case(
                "bmm_adj_y", listOf(q, k), listOf(intArrayOf(2, 8, 16), intArrayOf(2, 8, 16)),
                { b -> b.bmm(b.g.input("q", intArrayOf(2, 8, 16)), b.g.input("k", intArrayOf(2, 8, 16)), true) },
            ) { ins ->
                val out = FloatArray(2 * 8 * 8)
                for (bat in 0 until 2) for (i in 0 until 8) for (j in 0 until 8) {
                    var acc = 0f
                    for (t in 0 until 16) acc += ins[0][(bat * 8 + i) * 16 + t] * ins[1][(bat * 8 + j) * 16 + t]
                    out[(bat * 8 + i) * 8 + j] = acc
                }
                out
            }
        }

        // 5. FULLY_CONNECTED [8,64] -> [8,32]
        run {
            val shape = intArrayOf(8, 64); val x = wave(8 * 64, 23)
            val w = FloatArray(32 * 64) { i -> (sin(i * 0.11) * 0.05).toFloat() }
            val bias = FloatArray(32) { 0.01f * it }
            cases += Case("fully_connected", listOf(x), listOf(shape), { b -> b.fcDense(b.g.input("x", shape), w, 32, bias, "fc") }) { ins ->
                val src = ins[0]
                val out = FloatArray(8 * 32)
                for (r in 0 until 8) for (o in 0 until 32) {
                    var acc = bias[o]
                    for (i in 0 until 64) acc += w[o * 64 + i] * src[r * 64 + i]
                    out[r * 32 + o] = acc
                }
                out
            }
        }

        // 6. RESHAPE + TRANSPOSE [8,4,16] -> [4,8,16]
        run {
            val shape = intArrayOf(8, 4, 16); val x = wave(8 * 4 * 16, 31)
            cases += Case("reshape_transpose", listOf(x), listOf(shape), { b ->
                b.transpose(b.g.input("x", shape), intArrayOf(1, 0, 2))
            }) { ins ->
                val src = ins[0]
                val out = FloatArray(src.size)
                for (i in 0 until 8) for (o in 0 until 4) for (j in 0 until 16)
                    out[(o * 8 + i) * 16 + j] = src[(i * 4 + o) * 16 + j]
                out
            }
        }

        // 7. PAD + SLICE + CONCAT (hasil akhir = input)
        run {
            val shape = intArrayOf(1, 1, 8, 4); val x = wave(8 * 4, 41)
            cases += Case("pad_slice_concat", listOf(x), listOf(shape), { b ->
                val t = b.g.input("x", shape)
                val p = b.pad(t, intArrayOf(0, 0, 0, 0, 2, 2, 0, 0))
                val mid = b.slice(p, intArrayOf(0, 0, 2, 0), intArrayOf(1, 1, 8, 4))
                val h1 = b.slice(mid, intArrayOf(0, 0, 0, 0), intArrayOf(1, 1, 8, 2))
                val h2 = b.slice(mid, intArrayOf(0, 0, 0, 2), intArrayOf(1, 1, 8, 2))
                b.concat(intArrayOf(h1, h2), 3)
            }) { ins -> ins[0].copyOf() }
        }

        // 8. GroupNorm 4D ala HuBERT: norm per kanal atas sumbu waktu, input [1,1,16,64]
        run {
            val shape = intArrayOf(1, 1, 16, 64); val x = wave(16 * 64, 53)
            val gamma = FloatArray(64) { 1f + 0.01f * (it % 5) }
            val beta = FloatArray(64) { 0.002f * it }
            cases += Case("groupnorm4d", listOf(x), listOf(shape), { b -> b.norm(b.g.input("x", shape), 2, gamma, beta, "gn") }) { ins ->
                val src = ins[0]
                val out = FloatArray(src.size)
                for (ch in 0 until 64) {
                    var m = 0.0
                    for (t in 0 until 16) m += src[t * 64 + ch]
                    m /= 16
                    var v = 0.0
                    for (t in 0 until 16) { val d = src[t * 64 + ch] - m; v += d * d }
                    v /= 16
                    val den = sqrt(v + 1e-5)
                    for (t in 0 until 16) out[t * 64 + ch] = ((src[t * 64 + ch] - m) / den * gamma[ch] + beta[ch]).toFloat()
                }
                out
            }
        }

        // 9-11. MEAN 4D pada ukuran besar: axis=2 keep, axis=2 tanpa keep, axis=3 keep
        fun meanRef(src: FloatArray, t: Int, c: Int, axis2: Boolean): FloatArray {
            return if (axis2) FloatArray(c) { ch -> (0 until t).sumOf { src[it * c + ch].toDouble() }.div(t).toFloat() }
            else FloatArray(t) { tt -> (0 until c).sumOf { src[tt * c + it].toDouble() }.div(c).toFloat() }
        }
        run {
            val t = 256; val c = 64
            val shape = intArrayOf(1, 1, t, c); val x = wave(t * c, 61)
            val ref = meanRef(x, t, c, true)
            cases += Case("mean_axis2_keep", listOf(x), listOf(shape), { b -> b.mean(b.g.input("x", shape), 2) }) { ref }
            cases += Case("mean_axis2_nokeep", listOf(x), listOf(shape), { b -> b.mean(b.g.input("x", shape), 2, keep = false) }) { ref }
        }
        run {
            val t = 64; val c = 256
            val shape = intArrayOf(1, 1, t, c); val x = wave(t * c, 67)
            val ref = meanRef(x, t, c, false)
            cases += Case("mean_axis3_keep", listOf(x), listOf(shape), { b -> b.mean(b.g.input("x", shape), 3) }) { ref }
        }

        return cases
    }
}