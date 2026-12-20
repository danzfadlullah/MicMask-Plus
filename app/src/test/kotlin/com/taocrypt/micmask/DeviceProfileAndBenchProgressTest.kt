package com.taocrypt.micmask

import org.junit.Test

class DeviceProfileAndBenchProgressTest {
    @Test
    fun deviceSummaryAndRecommendations() {
        val dimensity = DeviceProfile.Spec(
            manufacturer = "Infinix",
            model = "X6857",
            socModel = "MT6878",
            vendor = DeviceProfile.Vendor.MEDIATEK,
            cores = 8,
            bigCores = 4,
            totalRamMb = 8192L,
            fp16 = true,
            androidRelease = "16",
        )
        val summary = DeviceProfile.formatSummary(dimensity)
        check(summary.contains("Infinix X6857")) { summary }
        check(summary.contains("MT6878 (MediaTek)")) { summary }
        check(summary.contains("8c (4 big)")) { summary }
        check(summary.contains("8 GB RAM")) { summary }
        check(summary.contains("Android 16")) { summary }

        val recHigh = DeviceProfile.recommend(dimensity)
        check(recHigh.tier == 0) { "mid/high should default auto tier: $recHigh" }
        check(recHigh.vocoder == "auto") { "mediatek should keep auto for NPU/NEON probing: $recHigh" }
        check(recHigh.pinBigCores) { "4 big cores should allow pin: $recHigh" }

        val weak = DeviceProfile.Spec(
            manufacturer = "Generic",
            model = "Low",
            socModel = "MT6765",
            vendor = DeviceProfile.Vendor.MEDIATEK,
            cores = 4,
            bigCores = 0,
            totalRamMb = 3072L,
            fp16 = false,
            androidRelease = "12",
        )
        val recWeak = DeviceProfile.recommend(weak)
        check(recWeak.tier == 2) { "low-end should use power-saving tier 2: $recWeak" }
        check(!recWeak.pinBigCores) { "0 big cores should not pin: $recWeak" }
    }

    @Test
    fun benchmarkProgressMonotonicAndRoundTrip() {
        val stages = listOf(
            "anchors" to (0 to 3),
            "anchors" to (3 to 3),
            "discovered" to (1 to 2),
            "baseline" to (1 to 1),
            "alternatives" to (2 to 6),
            "alternatives" to (6 to 6),
            "replay" to (1 to 5),
            "replay" to (5 to 5),
            "confirm" to (1 to 1),
            "done" to (1 to 1),
        )
        var prev = -1
        for ((phase, pair) in stages) {
            val encoded = BenchmarkProgress.encode(phase, pair.first, pair.second)
            val snap = BenchmarkProgress.parse(encoded) ?: error("parse failed for $encoded")
            val pct = (snap.progress * 100f).toInt()
            check(pct >= prev) { "progress regressed at $phase $pair: $pct < $prev" }
            check(snap.phase == phase) { "phase mismatch: $snap" }
            check(snap.done == pair.first && snap.total == pair.second) { "counts mismatch: $snap" }
            prev = pct
        }
        check(prev == 100) { "done should reach 100%, got $prev" }
        check(BenchmarkProgress.parse("") == null)
        check(BenchmarkProgress.parse("bad;payload") == null)
    }
}
