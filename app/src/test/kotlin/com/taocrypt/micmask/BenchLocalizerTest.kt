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
