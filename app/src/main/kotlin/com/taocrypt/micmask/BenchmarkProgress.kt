package com.taocrypt.micmask

/**
 * fork: konversi & codec progres benchmark nyata antara InjectorService (RvcTuning) dan UI wizard.
 * Format kawat di status() menggunakan ';' agar tidak bentrok dengan pemisah '|' dan '=' milik InjectorService.
 */
object BenchmarkProgress {
    data class Snapshot(
        val progress: Float,
        val phase: String,
        val done: Int,
        val total: Int,
    )

    fun percent(phase: String, done: Int, total: Int): Int {
        val safeTotal = total.coerceAtLeast(1)
        val frac = (done.coerceIn(0, safeTotal)).toFloat() / safeTotal
        val pct = when (phase) {
            "anchors" -> 4f + frac * 24f
            "discovered" -> 28f + frac * 8f
            "baseline" -> 36f + frac * 4f
            "alternatives" -> 40f + frac * 24f
            "replay" -> 64f + frac * 30f
            "confirm" -> 94f + frac * 5f
            "done" -> 100f
            else -> 2f
        }
        return pct.toInt().coerceIn(0, 100)
    }

    fun encode(phase: String, done: Int, total: Int): String {
        val safePhase = phase.replace(';', '_').replace('|', '_').replace('=', '_')
        val pct = percent(safePhase, done, total)
        return "$pct;$safePhase;${done.coerceAtLeast(0)};${total.coerceAtLeast(1)}"
    }

    fun parse(raw: String): Snapshot? {
        if (raw.isBlank()) return null
        val parts = raw.split(';')
        if (parts.size < 4) return null
        val pct = parts[0].toIntOrNull() ?: return null
        val phase = parts[1]
        val done = parts[2].toIntOrNull() ?: return null
        val total = parts[3].toIntOrNull()?.takeIf { it > 0 } ?: return null
        return Snapshot(
            progress = (pct.coerceIn(0, 100)) / 100f,
            phase = phase,
            done = done.coerceAtLeast(0),
            total = total,
        )
    }

    fun stageLabel(snap: Snapshot, trFn: (String, Array<out Any?>) -> String): String = when (snap.phase) {
        "anchors", "discovered", "baseline", "alternatives" ->
            trFn("Quick screening {0}/{1}", arrayOf(snap.done.coerceAtMost(snap.total), snap.total))
        "replay" ->
            trFn("Voice playback test {0}/{1}", arrayOf(snap.done.coerceAtMost(snap.total), snap.total))
        "confirm" ->
            trFn("Confirming best config {0}/{1}", arrayOf(snap.done.coerceAtMost(snap.total), snap.total))
        "done" ->
            trFn("Benchmark finished", emptyArray())
        else ->
            trFn("Preparing benchmark...", emptyArray())
    }
}

/**
 * fork (Task 20): probe jalur vokoder wizard — parse hasil MicInjector.liveBench per jalur
 * (1=ORT, 2=NEON, 3=NPU). Format balasan shell: "<ringkasan §kind;hubNpu;fail?>",
 * ringkasan memuat "feature Xms · synthesis Yms". Jalur split (NEON/NPU) yang gagal dibangun
 * engine akan jatuh ke ORT di ringkasan, jadi ketersediaan dibuktikan dari kind-nya.
 */
object WizardPathProbe {
    data class Result(val code: Int, val available: Boolean, val synMs: Int, val featMs: Int, val kind: String)

    fun expectedKind(code: Int): String = when (code) {
        2 -> "NEON"
        3 -> "NPU"
        else -> "ORT"
    }

    fun parse(raw: String, code: Int): Result {
        if (raw.isBlank() || raw.startsWith("失败") || raw.startsWith("Gagal:") || raw.startsWith("Failed:")) {
            return Result(code, false, -1, -1, "")
        }
        val syn = Regex("合成\\s*(\\d+)ms").find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: -1
        val feat = Regex("特征\\s*(\\d+)ms").find(raw)?.groupValues?.get(1)?.toIntOrNull() ?: -1
        val kind = raw.substringAfter('§', "").split(';').firstOrNull().orEmpty()
        val available = syn > 0 && (code == 1 || kind == expectedKind(code))
        return Result(code, available, if (available) syn else -1, feat, kind)
    }

    /**
     * Rekomendasi label saja: jalur tersedia dengan synthesis tercepat, dengan aturan yang sama
     * seperti pemilihan engine saat load (jalur split harus >5% lebih cepat dari ORT,
     * kalau tidak ORT yang direkomendasikan). 0 = tidak ada jalur yang tersedia.
     */
    fun recommend(results: Map<Int, Result>): Int {
        val avail = results.values.filter { it.available }
        if (avail.isEmpty()) return 0
        val best = avail.minByOrNull { it.synMs } ?: return 0
        val ort = results[1]?.takeIf { it.available }
        if (best.code != 1 && ort != null && best.synMs * 100 >= ort.synMs * 95) return 1
        return best.code
    }

    /**
     * fork: boleh menekan "Selesai"? Sudah benar-benar memilih jalur, atau memang tidak ada
     * jalur terukur sama sekali (tes dilewati / semua gagal) — supaya pengguna tidak lolos
     * tanpa memilih saat rekomendasi hanya label.
     */
    fun canFinish(choice: Int, ms: (Int) -> Int): Boolean = choice in 1..3 || (1..3).all { ms(it) < 0 }
}
