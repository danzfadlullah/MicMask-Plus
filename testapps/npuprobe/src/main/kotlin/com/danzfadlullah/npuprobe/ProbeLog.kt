package com.danzfadlullah.npuprobe

/** Log berjalan yang ditampilkan di layar dan bisa dibagikan. */
object ProbeLog {
    private val sb = StringBuilder()

    @Synchronized fun add(line: String) {
        sb.append(line).append('\n')
        if (sb.length > 2_000_000) sb.delete(0, sb.length - 1_500_000)
    }

    @Synchronized fun text(): String = sb.toString()

    @Synchronized fun clear() { sb.setLength(0) }
}