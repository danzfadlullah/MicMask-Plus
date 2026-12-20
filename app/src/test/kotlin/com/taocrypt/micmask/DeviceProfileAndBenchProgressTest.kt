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
        check(recHigh.hubertNpu) { "strong MTK balanced should try HuBERT/RMVPE NPU at live load: $recHigh" }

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
    fun presetLatencyQualityAndMergePreservesBenchmarkCore() {
        val dimensity = DeviceProfile.Spec(
            manufacturer = "Infinix", model = "X6857", socModel = "MT6878",
            vendor = DeviceProfile.Vendor.MEDIATEK, cores = 8, bigCores = 4,
            totalRamMb = 8192L, fp16 = true, androidRelease = "16",
        )
        val lat = DeviceProfile.recommend(dimensity, DeviceProfile.Preset.LATENCY, fcpeReady = true)
        check(lat.tier == 0) { "latency must not force Pro 0.25s on MT6878: $lat" }
        check(lat.vocoder == "neon16") { "latency MTK fp16 should use NEON: $lat" }
        check(lat.featThreads == 3 && lat.synThreads == 3) { "latency threads balanced 3/3: $lat" }
        check(lat.backlogMode == RvcBacklog.CAP_1_5) { "latency backlog 1.5: $lat" }
        check(lat.adpfTight) { "latency ADPF tight: $lat" }
        check(lat.fusedNeon) { "latency fused NEON when fp16: $lat" }
        check(lat.indexRate == 0.0f) { "latency index off: $lat" }
        check(lat.protect == 0.5f) { "latency protect off: $lat" }
        check(lat.gateDb == -55f) { "latency gate -55: $lat" }
        check(lat.useFcpeIfReady) { "latency FCPE when ready: $lat" }
        check(lat.hubertNpu) { "latency MTK strong should enable HuBERT/RMVPE NPU attempt: $lat" }
        check(lat.schedMode == RvcSched.PR3) { "MTK sched PR3: $lat" }

        val qua = DeviceProfile.recommend(dimensity, DeviceProfile.Preset.QUALITY)
        check(qua.tier == 0) { "quality auto tier: $qua" }
        check(qua.vocoder == "neon16") { "quality NEON fp16: $qua" }
        check(qua.backlogMode == RvcBacklog.CAP_3) { "quality backlog 3: $qua" }
        check(qua.indexRate == 0.45f) { "quality index 0.45: $qua" }
        check(!qua.fusedNeon) { "quality keeps separate NEON path: $qua" }
        check(qua.phaseLock) { "quality phaseLock on strong device: $qua" }
        check(!qua.useFcpeIfReady) { "quality keeps RMVPE: $qua" }
        check(!qua.hubertNpu) { "quality keeps deterministic CPU feature path: $qua" }

        // Inti benchmark menang (Tier Pro + NPU + utas 4/4 + fused + index on) harus dipertahankan
        // oleh preset, tetapi parameter di luar cacheKey (backlog/ADPF/gate/protect/phaseLock) mengikuti preset.
        val benchCore = DeviceProfile.Recommendation(
            tier = 3, vocoder = "npu", pinBigCores = true, featThreads = 4, synThreads = 4,
            hubertNpu = true, fusedNeon = true, indexRate = 0.3f,
        )
        val merged = DeviceProfile.mergeForPreset(benchCore, lat)
        check(merged.tier == 3) { "merge preserves bench tier: $merged" }
        check(merged.vocoder == "npu") { "merge preserves bench vocoder: $merged" }
        check(merged.featThreads == 4 && merged.synThreads == 4) { "merge preserves bench threads: $merged" }
        check(merged.pinBigCores) { "merge preserves bench pin: $merged" }
        check(merged.hubertNpu && merged.fusedNeon) { "merge preserves bench NPU/fused flags: $merged" }
        check(merged.indexRate == 0.3f) { "merge keeps index bucket on (0.3): $merged" }
        check(merged.backlogMode == RvcBacklog.CAP_1_5) { "merge takes preset backlog: $merged" }
        check(merged.gateDb == -55f && merged.protect == 0.5f) { "merge takes preset gate/protect: $merged" }
        check(!merged.phaseLock) { "merge takes preset phaseLock: $merged" }
        check(merged.preset == DeviceProfile.Preset.LATENCY) { "merge keeps chosen preset label: $merged" }

        val noCore = DeviceProfile.mergeForPreset(null, lat)
        check(noCore === lat) { "null bench core returns preset as-is" }
    }

    @Test
    fun presetCacheIdentitiesAreDistinct() {
        // Task 19: benchmark berjalan per preset; identitas cache PR #3 (RvcCalSettings)
        // ketiga preset harus berbeda agar profil terkalibrasi tidak saling menimpa.
        fun vocBits(r: DeviceProfile.Recommendation): Int {
            val voc = when (r.vocoder) { "ort" -> 1; "neon16" -> 2; "npu" -> 3; else -> 0 }
            return voc or (if (r.hubertNpu) 4 else 0) or (if (r.fusedNeon) 16 else 0)
        }
        fun keyOf(r: DeviceProfile.Recommendation): String =
            RvcCalSettings.of(r.tier, r.featThreads, r.synThreads, r.pinBigCores, r.indexRate, vocBits(r))

        val dimensity = DeviceProfile.Spec(
            manufacturer = "Infinix", model = "X6857", socModel = "MT6878",
            vendor = DeviceProfile.Vendor.MEDIATEK, cores = 8, bigCores = 4,
            totalRamMb = 8192L, fp16 = true, androidRelease = "16",
        )
        val keys = DeviceProfile.Preset.values().map { p ->
            p to keyOf(DeviceProfile.recommend(dimensity, p, fcpeReady = true))
        }
        val distinct = keys.map { it.second }.toSet()
        check(distinct.size == 3) { "ketiga preset harus punya identitas cache berbeda: $keys" }
        keys.forEach { (p, k) -> println("preset $p cacheKey=$k") }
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
