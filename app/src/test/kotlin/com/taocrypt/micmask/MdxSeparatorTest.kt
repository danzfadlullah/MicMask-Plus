package com.taocrypt.micmask

import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class MdxSeparatorTest {
    @Test
    fun planMath() {
        val n = 44100 * 10
        val p = MdxSeparator.plan(n)
        check(p.trim == 3840) { "trim=${p.trim}" }
        check(p.paddedLen > n) { "padded harus lebih panjang" }
        check(p.starts.first() == 0) { "chunk pertama di 0" }
        val step = p.starts[1] - p.starts[0]
        check(step == ((1f - MdxSeparator.OVERLAP) * MdxStft.CHUNK_LEN).toInt()) { "step=$step" }
        // chunk terakhir menyentuh ujung padded
        check(p.starts.last() + MdxStft.CHUNK_LEN >= p.paddedLen) { "chunk terakhir kurang: ${p.starts.last()} + ${MdxStft.CHUNK_LEN} < ${p.paddedLen}" }
        // semua start berurutan step
        for (i in 1 until p.starts.size) {
            check(p.starts[i] - p.starts[i - 1] == step) { "step tidak konstan di $i" }
        }
        println("MdxSeparator: plan math (trim/step/coverage) passed, chunks=${p.starts.size}.")
    }

    @Test
    fun identityModelReconstructsMix() {
        val n = 300_000
        val l = FloatArray(n); val r = FloatArray(n)
        for (t in 0 until n) {
            val x = (sin(2.0 * PI * 220.0 * t / 44100.0) * 0.4 + sin(2.0 * PI * 4400.0 * t / 44100.0) * 0.2).toFloat()
            l[t] = x; r[t] = x * 0.8f
        }
        var chunksSeen = 0
        val (vl, vr) = MdxSeparator.separateVocals(l, r, MdxSeparator.MdxModel { it }) { done, total ->
            chunksSeen = done
            check(done in 1..total) { "progress $done/$total" }
        }
        check(vl.size == n && vr.size == n) { "panjang output harus = input" }
        check(chunksSeen == MdxSeparator.plan(n).starts.size) { "semua chunk harus terlaporkan" }
        // model identitas: vokal ≈ mix * compensate di tengah lagu
        var err = 0.0; var sig = 0.0
        val margin = 16384
        for (t in margin until n - margin) {
            val expect = l[t] * MdxSeparator.COMPENSATE
            val d = (vl[t] - expect).toDouble()
            err += d * d; sig += expect.toDouble() * expect
        }
        check(err / sig < 1e-3) { "identity relErr=${err / sig}" }
        // instrumental dari mix - vokal ≈ mix*(1-compensate) ≈ kecil
        val (il, _) = MdxSeparator.instrumental(l, r, vl, vr)
        var e2 = 0.0; var s2 = 0.0
        for (t in margin until n - margin) {
            val expect = l[t] * (1f - MdxSeparator.COMPENSATE)
            val d = (il[t] - expect).toDouble()
            e2 += d * d; s2 += expect.toDouble() * expect
        }
        check(s2 > 0 && e2 / s2 < 0.05) { "instrumental relErr=${e2 / s2}" }
        println("MdxSeparator: identity model reconstructs (relErr=${err / sig}), passed.")
    }

    @Test
    fun zeroModelGivesSilence() {
        val n = 120_000
        val l = FloatArray(n) { 0.5f }
        val r = FloatArray(n) { -0.5f }
        val (vl, vr) = MdxSeparator.separateVocals(l, r, MdxSeparator.MdxModel { FloatArray(it.size) })
        check(vl.all { it == 0f } && vr.all { it == 0f }) { "model nol harus vokal nol" }
        println("MdxSeparator: zero model -> silence, passed.")
    }
}
