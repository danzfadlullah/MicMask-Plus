package com.taocrypt.micmask

import org.junit.Test

class BenchLocalizerTest {
    private fun assertNoHan(s: String, label: String) {
        check(!Regex("\\p{IsHan}").containsMatchIn(s)) { "$label: masih ada Han: $s" }
    }

    @Test
    fun indonesianBenchSummary() {
        val zh = "高级档：每步 250ms · 特征 259ms · 合成 162ms · 初筛估算负载 104% · NPU 声码器 · HuBERT NPU：本机不可用 · 音高天玑 NPU 46ms"
        val id = BenchLocalizer.localize(zh, english = false, indonesian = true)
        assertNoHan(id, "bench id")
        check(id.contains("Tier pro")) { id }
        check(id.contains("per langkah 250ms")) { id }
        check(id.contains("Fitur 259ms")) { id }
        check(id.contains("Sintesis 162ms")) { id }
        check(id.contains("Estimasi beban awal 104%")) { id }
        check(id.contains("Vokoder NPU")) { id }
        check(id.contains("HuBERT NPU: tidak tersedia di HP ini")) { id }
        check(id.contains("Nada di NPU Dimensity 46ms")) { id }
        println("BenchLocalizer: bench summary id passed -> $id")
    }

    @Test
    fun indonesianStatsAndAutoSwitch() {
        val statsZh = "特征 291ms / 合成 213ms（预算 500ms）· 丢块 15"
        val id = BenchLocalizer.localize(statsZh, english = false, indonesian = true)
        assertNoHan(id, "stats id")
        check(id.contains("Fitur 291ms")) { id }
        check(id.contains("anggaran 500ms")) { id }
        check(id.contains("Blok terbuang 15")) { id }
        val auto = BenchLocalizer.localize("省电档(自动)：每步 500ms · NEON 声码器", english = false, indonesian = true)
        assertNoHan(auto, "auto id")
        check(auto.contains("Tier hemat daya (otomatis)")) { auto }
        check(auto.contains("Vokoder NEON")) { auto }
        val grey = BenchLocalizer.localize("（NPU 校验 17.5 dB 未过，已改用 NEON fp16）", english = false, indonesian = true)
        assertNoHan(grey, "grey id")
        check(grey.contains("cek NPU") && grey.contains("belum lolos")) { grey }
        println("BenchLocalizer: stats/auto/grey id passed.")
    }

    @Test
    fun residualPerfFragments() {
        // Fragmen verbatim dari builder LiveRvc (perfDetail 20-blok + serial + tier-drop reason)
        val perf = "live 汇总(20块) 特征 p50=68 p95=90 max=120ms | 合成 p50=115 p95=140 max=180ms | 就绪到推送 p50=200 p95=260ms | 预算 500ms | 丢块累计 15 静音块累计 8 声纹压低累计 3 | 声码器 NPU 前半图 p50=40 声码器 p50=60 p95=80 max=100ms | 后端 NPU | 输入排队 p50=10 p95=20 max=30ms 等名额 max=40ms 积压处理 3块：静音压缩 120ms（累计 300ms）说话段丢弃 2 块/50ms（累计 5 块/80ms，说话段丢弃样本 1234，上限 147456） 在途满丢块累计 4 | 含输入排队 p50=210 p95=270ms | 大核MHz(当前/上限) 2600/2600 | ADPF 目标 300ms（开）"
        val id = BenchLocalizer.localize(perf, english = false, indonesian = true)
        assertNoHan(id, "perf id")
        val serial = BenchLocalizer.localize("标准档：每步 300ms · 特征 68ms · 合成 115ms · 初筛估算负载 61% · 串行", english = false, indonesian = true)
        assertNoHan(serial, "serial id")
        check(serial.contains("serial")) { serial }
        val drop = BenchLocalizer.localize("10 秒内累计至少三次丢块或输出断流（最近：丢块）", english = false, indonesian = true)
        assertNoHan(drop, "drop id")
        println("BenchLocalizer: residual fragments id passed.")
    }

    @Test
    fun calibrateResultFragments() {
        // Teks verbatim dari builder hasil kalibrasi RvcTuner (jalur Dimensity/PR #3)
        val noWinner = "本次没有配置同时通过连续出声和积压测量，保留原配置。有效初筛 16 组，完成人声回放 0 组。"
        val id1 = BenchLocalizer.localize(noWinner, english = false, indonesian = true)
        assertNoHan(id1, "calibrate no-winner id")
        check(id1.contains("Penyaringan awal valid 16 grup")) { id1 }
        val winner = "本音色测速结果\nprof\n块就绪到推送 p50/p95 200/260 ms，输出排队 p95 300 ms\n本轮人声回放（常规起播）待混音积压 p95 100 ms（目标 < 500 ms，达到目标）\n回放吞吐 1.234×，丢块 5，模拟播放断流 2\n有效初筛 16 组，完成人声回放 3 组。端到端延迟待外部录音测量。"
        val id2 = BenchLocalizer.localize(winner, english = false, indonesian = true)
        assertNoHan(id2, "calibrate winner id")
        check(id2.contains("target tercapai")) { id2 }
        val startup = "按本次实测写入节拍模拟起播。后半段 12 块，常规首读距首块 40 ms，读空 1 次。候选首块观察 30 ms，首读距首块 35 ms，读空 0 次。后半段及全段通过连续性与余量检查。"
        val id3 = BenchLocalizer.localize(startup, english = false, indonesian = true)
        assertNoHan(id3, "startup report id")
        val fail = BenchLocalizer.localize("失败：还没授权 Shizuku", english = false, indonesian = true)
        check(fail.contains("Gagal:")) { fail }
        println("BenchLocalizer: calibrate fragments id passed.")
    }

    @Test
    fun englishLogInputMapsToIdAndZh() {
        val en = "HuBERT NPU: unavailable on this device"
        val id = BenchLocalizer.localize(en, english = false, indonesian = true)
        check(id == "HuBERT NPU: tidak tersedia di HP ini") { "EN→ID: $id" }
        val zh = BenchLocalizer.localize(en, english = false, indonesian = false)
        check(zh == "HuBERT NPU：本机不可用") { "EN→ZH: $zh" }
        val same = BenchLocalizer.localize(en, english = true, indonesian = false)
        check(same == en) { "EN passthrough: $same" }
        val npu = BenchLocalizer.localize("NPU vocoder · NEON vocoder", english = false, indonesian = true)
        check(npu.contains("Vokoder NPU")) { "EN→ID vocoder: $npu" }
        val zh2 = BenchLocalizer.localize("NPU vocoder", english = false, indonesian = false)
        check(zh2.contains("声码器")) { "EN→ZH vocoder: $zh2" }
        println("BenchLocalizer: english log input id/zh passed.")
    }

    @Test
    fun englishShellSummaryMapsToId() {
        val en = "Compat mode·Standard tier: per step 300ms · Feature 173ms · Synthesis 150ms · Initial load est. 84% · serial · NPU vocoder · HuBERT on Dimensity NPU 138ms · Pitch on Dimensity NPU 42ms"
        val id = BenchLocalizer.localize(en, english = false, indonesian = true)
        assertNoHan(id, "shell summary id")
        check(id.contains("Mode kompatibel·")) { id }
        check(id.contains("Tier standar: ")) { id }
        check(id.contains("per langkah 300ms")) { id }
        check(id.contains("Fitur 173ms")) { id }
        check(id.contains("Sintesis 150ms")) { id }
        check(id.contains("Estimasi beban awal 84%")) { id }
        check(id.contains("Vokoder NPU")) { id }
        check(id.contains("HuBERT di NPU Dimensity 138ms")) { id }
        check(id.contains("Nada di NPU Dimensity 42ms")) { id }
        println("BenchLocalizer: english shell summary id passed -> $id")
    }

    @Test
    fun englishAndZhPassthrough() {
        val zh = "省电档：每步 500ms · 特征 234ms · 合成 232ms · 初筛估算负载 47%"
        val en = BenchLocalizer.localize(zh, english = true, indonesian = false)
        assertNoHan(en, "bench en")
        check(en.contains("Power-saving tier")) { en }
        check(en.contains("Feature 234ms")) { en }
        val orig = BenchLocalizer.localize(zh, english = false, indonesian = false)
        check(orig == zh) { "locale zh harus persis sama" }
        println("BenchLocalizer: english + zh passthrough passed.")
    }
}
