package com.taocrypt.micmask

import org.junit.Test

class WizardPathProbeTest {
    private fun summary(syn: Int, kind: String): String =
        "Standard tier: per step 300ms · Feature 173ms · Synthesis ${syn}ms · Initial load est. 84% · NEON vocoder§$kind;0"

    @Test
    fun parsePathsAndFallbackDetection() {
        val ort = WizardPathProbe.parse(summary(190, "ORT"), 1)
        check(ort.available && ort.synMs == 190 && ort.featMs == 173) { "ORT probe: $ort" }

        val neon = WizardPathProbe.parse(summary(208, "NEON"), 2)
        check(neon.available && neon.synMs == 208) { "NEON probe: $neon" }

        // NEON/NPU yang gagal dibangun engine jatuh ke ORT di ringkasan -> tidak tersedia untuk jalurnya
        val neonFallback = WizardPathProbe.parse(summary(190, "ORT"), 2)
        check(!neonFallback.available && neonFallback.synMs == -1) { "NEON fallback harus unavailable: $neonFallback" }

        val npu = WizardPathProbe.parse("Standard tier: per step 300ms · Feature 170ms · Synthesis 150ms · Initial load est. 70% · NPU vocoder§NPU;0", 3)
        check(npu.available && npu.synMs == 150) { "NPU probe: $npu" }

        val npuFail = WizardPathProbe.parse("Failed: no QNN component", 3)
        check(!npuFail.available) { "NPU fail raw: $npuFail" }

        check(!WizardPathProbe.parse("", 1).available) { "empty raw" }
        check(!WizardPathProbe.parse("Gagal: timeout", 2).available) { "localized fail raw" }
    }

    @Test
    fun finishRequiresRealChoiceUnlessNoPathMeasured() {
        val measured = { c: Int -> mapOf(1 to 344, 2 to 369, 3 to 232)[c] ?: -1 }
        check(!WizardPathProbe.canFinish(0, measured)) { "belum memilih, jalur terukur -> belum boleh selesai" }
        check(WizardPathProbe.canFinish(1, measured)) { "sudah memilih ORT" }
        check(WizardPathProbe.canFinish(3, measured)) { "sudah memilih NPU" }
        val none = { _: Int -> -1 }
        check(WizardPathProbe.canFinish(0, none)) { "tes dilewati / semua gagal -> boleh selesai" }
    }

    @Test
    fun recommendFastestWithFivePercentRule() {
        fun r(code: Int, syn: Int, avail: Boolean = true) =
            code to WizardPathProbe.Result(code, avail, if (avail) syn else -1, 170, WizardPathProbe.expectedKind(code))

        // NPU jelas tercepat (>5% dari ORT) -> NPU
        val m1 = mapOf(r(1, 190), r(2, 208), r(3, 150))
        check(WizardPathProbe.recommend(m1) == 3) { "NPU fastest: ${WizardPathProbe.recommend(m1)}" }

        // NEON hanya 3% lebih cepat dari ORT -> tetap ORT (aturan engine saat load)
        val m2 = mapOf(r(1, 190), r(2, 185), r(3, -1, avail = false))
        check(WizardPathProbe.recommend(m2) == 1) { "within 5% should recommend ORT: ${WizardPathProbe.recommend(m2)}" }

        // NEON >5% lebih cepat, NPU tidak tersedia -> NEON
        val m3 = mapOf(r(1, 220), r(2, 180), r(3, -1, avail = false))
        check(WizardPathProbe.recommend(m3) == 2) { "NEON fastest available: ${WizardPathProbe.recommend(m3)}" }

        // Tidak ada yang tersedia -> 0
        val m4 = mapOf(r(1, -1, avail = false), r(2, -1, avail = false), r(3, -1, avail = false))
        check(WizardPathProbe.recommend(m4) == 0) { "none available -> 0" }

        // Hanya ORT tersedia
        val m5 = mapOf(r(1, 300), r(2, -1, avail = false), r(3, -1, avail = false))
        check(WizardPathProbe.recommend(m5) == 1) { "ORT only -> 1" }
    }
}
