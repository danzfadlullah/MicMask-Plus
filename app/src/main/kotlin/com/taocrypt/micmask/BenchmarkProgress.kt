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
            trFn("初筛测速 {0}/{1}", arrayOf(snap.done.coerceAtMost(snap.total), snap.total))
        "replay" ->
            trFn("人声回放验证 {0}/{1}", arrayOf(snap.done.coerceAtMost(snap.total), snap.total))
        "confirm" ->
            trFn("确认最佳配置 {0}/{1}", arrayOf(snap.done.coerceAtMost(snap.total), snap.total))
        "done" ->
            trFn("测速完成", emptyArray())
        else ->
            trFn("准备测速…", emptyArray())
    }
}
