package com.taocrypt.micmask

import org.junit.Test
import kotlin.math.abs

class CoverAudioTest {
    @Test
    fun mixGainsAndPeakNormalize() {
        val instL = floatArrayOf(0.5f, -0.5f, 0.25f)
        val instR = floatArrayOf(0.5f, -0.5f, 0.25f)
        val vocL = floatArrayOf(0.8f, 0f, 0f)
        val vocR = floatArrayOf(0.8f, 0f, 0f)
        // tanpa gain: 0.5+0.8=1.3 -> dinormalisasi ke peak 0.95
        val (ml, _) = CoverAudio.mixCover(instL, instR, vocL, vocR, vocGainDb = 0f, instGainDb = 0f)
        check(abs(ml[0] - 0.95f) < 1e-5f) { "peak harus 0.95: ${ml[0]}" }
        check(abs(ml[1] - (-0.5f * (0.95f / 1.3f))) < 1e-5f) { "skala konsisten: ${ml[1]}" }
        check(abs(ml[2] - (0.25f * (0.95f / 1.3f))) < 1e-5f) { "skala konsisten: ${ml[2]}" }
        // vokal +6 dB (~x2): 0.5+1.6=2.1 -> peak tetap 0.95, rasio terhadap inst berubah
        val (m2, _) = CoverAudio.mixCover(instL, instR, vocL, vocR, vocGainDb = 6f, instGainDb = 0f)
        check(abs(m2[0] - 0.95f) < 1e-5f) { "peak +6dB tetap 0.95: ${m2[0]}" }
        check(abs(m2[1] / m2[0]) < abs(ml[1] / ml[0]) * 0.9f) { "vokal +6dB harus dominan: ${m2[1] / m2[0]} vs ${ml[1] / ml[0]}" }
        // hening tetap hening (tanpa pembagian nol)
        val (sil, _) = CoverAudio.mixCover(FloatArray(3), FloatArray(3), FloatArray(3), FloatArray(3), 0f, 0f)
        check(sil.all { it == 0f }) { "hening harus tetap hening" }
        println("CoverAudio: mix gains + peak normalize + silence passed.")
    }

    @Test
    fun interleaveRoundtrip() {
        val l = floatArrayOf(0.1f, -0.2f, 0.3f)
        val r = floatArrayOf(-0.4f, 0.5f, -0.6f)
        val inter = CoverAudio.interleave(l, r)
        check(inter.size == 6) { "interleave size" }
        check(abs(inter[0] - 0.1f) < 1e-7f && abs(inter[1] + 0.4f) < 1e-7f && abs(inter[2] + 0.2f) < 1e-7f) { "urutan LRLR" }
        val (bl, br) = CoverAudio.deinterleave(inter)
        check(bl.contentEquals(l) && br.contentEquals(r)) { "roundtrip harus identik" }
        println("CoverAudio: interleave/deinterleave roundtrip passed.")
    }
}
