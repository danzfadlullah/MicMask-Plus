package com.taocrypt.micmask

/**
 * fork: status bench/perf dibangun LiveRvc di proses shell (selalu China, tidak lewat tr()).
 * Lokalisasi dilakukan di sisi tampil (app process) dengan pemetaan frasa tetap,
 * seperti pola localize() di CrashActivity. Locale zh: string asli apa adanya.
 */
object BenchLocalizer {
    fun localize(s: String, english: Boolean, indonesian: Boolean): String {
        if (!english && !indonesian) return s
        var out = s
        val table = if (indonesian) ID_TABLE else EN_TABLE
        for ((zh, loc) in table) out = out.replace(zh, loc)
        return out
    }

    private val ID_TABLE: List<Pair<String, String>> = listOf(
        "标准档(已恢复)" to "Tier standar (pulih)",
        "省电档(自动)" to "Tier hemat daya (otomatis)",
        "兼容模式·" to "Mode kompatibel·",
        "高级档：" to "Tier pro: ",
        "标准档：" to "Tier standar: ",
        "省电档：" to "Tier hemat daya: ",
        "HuBERT NPU：连续出错，已改用 CPU" to "HuBERT NPU: terus gagal, beralih ke CPU",
        "音高 NPU：连续出错，已改用 CPU" to "Nada di NPU: terus gagal, beralih ke CPU",
        "HuBERT NPU：本机不可用" to "HuBERT NPU: tidak tersedia di HP ini",
        "HuBERT NPU：本机不支持" to "HuBERT NPU: tidak didukung HP ini",
        "HuBERT NPU：比 CPU 慢，未用" to "HuBERT NPU: lebih lambat dari CPU, tidak dipakai",
        "HuBERT NPU：新维度先用 CPU" to "HuBERT NPU: dimensi baru pakai CPU dulu",
        "HuBERT NPU：试跑出错" to "HuBERT NPU: gagal saat dicoba",
        "音高 NPU：还没有 NPU 组件" to "Nada di NPU: komponen NPU belum ada",
        "音高 NPU：本机不可用" to "Nada di NPU: tidak tersedia di HP ini",
        "音高 NPU：比 CPU 慢，未用" to "Nada di NPU: lebih lambat dari CPU, tidak dipakai",
        "音高 NPU：试跑出错" to "Nada di NPU: gagal saat dicoba",
        "HuBERT 天玑 NPU " to "HuBERT di NPU Dimensity ",
        "HuBERT 骁龙 NPU " to "HuBERT di NPU Snapdragon ",
        "音高天玑 NPU" to "Nada di NPU Dimensity",
        "音高骁龙 NPU" to "Nada di NPU Snapdragon",
        "（沿用）" to " (tetap dipakai)",
        "沿用本次降档" to "lanjut dari penurunan tier sesi ini",
        "初筛估算负载 " to "Estimasi beban awal ",
        "（NPU 校验 " to " (cek NPU ",
        " dB 未过" to " dB belum lolos",
        "，已改用 NEON fp16）" to ", sudah pakai NEON fp16)",
        "，音质可能下降）" to ", kualitas bisa turun)",
        "NPU 声码器" to "Vokoder NPU",
        "NEON 声码器" to "Vokoder NEON",
        "每步 " to "per langkah ",
        "（预算 " to " (anggaran ",
        "ms）· 丢块 " to "ms) · Blok terbuang ",
        "丢块累计 " to "total blok terbuang ",
        "静音块累计 " to "total blok senyap ",
        "特征 " to "Fitur ",
        "合成 " to "Sintesis ",
        "丢块" to "Blok terbuang",
        "静音块" to "blok senyap",
        "声码器" to "vokoder",
        "（" to " (",
        "）" to ")",
        "：" to ": ",
    )

    private val EN_TABLE: List<Pair<String, String>> = listOf(
        "标准档(已恢复)" to "Standard tier (restored)",
        "省电档(自动)" to "Power-saving tier (auto)",
        "兼容模式·" to "Compat mode·",
        "高级档：" to "Pro tier: ",
        "标准档：" to "Standard tier: ",
        "省电档：" to "Power-saving tier: ",
        "HuBERT NPU：连续出错，已改用 CPU" to "HuBERT NPU: keeps failing, switched to CPU",
        "音高 NPU：连续出错，已改用 CPU" to "Pitch on NPU: keeps failing, switched to CPU",
        "HuBERT NPU：本机不可用" to "HuBERT NPU: unavailable on this device",
        "HuBERT NPU：本机不支持" to "HuBERT NPU: unsupported on this device",
        "HuBERT NPU：比 CPU 慢，未用" to "HuBERT NPU: slower than CPU, not used",
        "HuBERT NPU：新维度先用 CPU" to "HuBERT NPU: new dimension uses CPU first",
        "HuBERT NPU：试跑出错" to "HuBERT NPU: trial run failed",
        "音高 NPU：还没有 NPU 组件" to "Pitch on NPU: no NPU component yet",
        "音高 NPU：本机不可用" to "Pitch on NPU: unavailable on this device",
        "音高 NPU：比 CPU 慢，未用" to "Pitch on NPU: slower than CPU, not used",
        "音高 NPU：试跑出错" to "Pitch on NPU: trial run failed",
        "HuBERT 天玑 NPU " to "HuBERT on Dimensity NPU ",
        "HuBERT 骁龙 NPU " to "HuBERT on Snapdragon NPU ",
        "音高天玑 NPU" to "Pitch on Dimensity NPU",
        "音高骁龙 NPU" to "Pitch on Snapdragon NPU",
        "（沿用）" to " (kept)",
        "沿用本次降档" to "keeping this session's downgrade",
        "初筛估算负载 " to "Initial load est. ",
        "（NPU 校验 " to " (NPU check ",
        " dB 未过" to " dB failed",
        "，已改用 NEON fp16）" to ", using NEON fp16)",
        "，音质可能下降）" to ", quality may drop)",
        "NPU 声码器" to "NPU vocoder",
        "NEON 声码器" to "NEON vocoder",
        "每步 " to "per step ",
        "（预算 " to " (budget ",
        "ms）· 丢块 " to "ms) · dropped blocks ",
        "丢块累计 " to "total dropped ",
        "静音块累计 " to "total silent blocks ",
        "特征 " to "Feature ",
        "合成 " to "Synthesis ",
        "丢块" to "dropped blocks",
        "静音块" to "silent blocks",
        "声码器" to "vocoder",
        "（" to " (",
        "）" to ")",
        "：" to ": ",
    )
}
