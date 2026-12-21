package com.taocrypt.micmask

import java.io.File

/**
 * Big-core frequencies for the summary every 20 blocks (rt-overload): big-core current / max MHz (scaling_cur_freq / scaling_max_freq),
 * with adjacent cores sharing the same values merged into one segment, e.g. "cpu3-6 1612/1612 cpu7 2304/2304". Same source as the background diagnostic line every 10 s; writes ? when unreadable.
 */
internal object CpuFreq {
    private val cores: List<Int> by lazy {
        val big = runCatching { CpuPin.bigCores() }.getOrDefault(emptyList())
        (if (big.isEmpty()) (0 until Runtime.getRuntime().availableProcessors()).toList() else big).sorted()
    }

    private fun rd(path: String) = runCatching { File(path).readText().trim().toLongOrNull()?.div(1000) }.getOrNull()

    fun bigLine(): String = runCatching {
        val vals = cores.map { c ->
            c to ((rd("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq")?.toString() ?: "?") + "/" +
                (rd("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_max_freq")?.toString() ?: "?"))
        }
        group(vals)
    }.getOrDefault("?")

    /**
     * 2.1.4-alpha.2: current big-core frequency (the highest scaling_cur_freq among big cores, MHz) divided by that core's cpuinfo_max_freq; null when unreadable.
     * Sampled once per second for the target-window summary, to judge whether "the foreground app is being frequency-throttled by the system".
     */
    fun bigNow(): Pair<Int, Float>? = runCatching {
        var best: Pair<Int, Float>? = null
        for (c in cores) {
            val cur = rd("/sys/devices/system/cpu/cpu$c/cpufreq/scaling_cur_freq") ?: continue
            val hw = rd("/sys/devices/system/cpu/cpu$c/cpufreq/cpuinfo_max_freq") ?: continue
            if (hw <= 0) continue
            if (best == null || cur > best.first) best = cur.toInt() to cur.toFloat() / hw
        }
        best
    }.getOrNull()

    /** Merge adjacent cores with the same value into one segment */
    internal fun group(vals: List<Pair<Int, String>>): String {
        if (vals.isEmpty()) return "?"
        val out = ArrayList<String>()
        var i = 0
        while (i < vals.size) {
            var j = i
            while (j + 1 < vals.size && vals[j + 1].second == vals[i].second && vals[j + 1].first == vals[j].first + 1) j++
            out += (if (i == j) "cpu${vals[i].first}" else "cpu${vals[i].first}-${vals[j].first}") + " " + vals[i].second
            i = j + 1
        }
        return out.joinToString(" ")
    }
}
