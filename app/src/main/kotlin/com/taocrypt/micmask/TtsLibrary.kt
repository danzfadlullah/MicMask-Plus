package com.taocrypt.micmask

import android.content.Context
import java.io.File

/**
 * "Favorite voices" library -- keeps at most [MAX] entries, evicting by **LFU (least frequently used)**.
 *
 * ## Why
 *
 * One on-device synthesis takes tens of seconds (autoregressive AR + SoVITS vocoder all run on the phone),
 * while the same line is often reused (e.g. sending the same sentence several times in QQ).
 * Re-synthesizing every time is pure waste, so keep the recent results and replay them with one tap.
 *
 * ## Eviction policy
 *
 * Each entry carries a use count [Entry.count], **+1 on preview or when set as pending-send**
 * (see [touch]). Once [MAX] entries are stored, each new one evicts one:
 * lowest count goes first; ties go to the **least recently used** (LFU + LRU fallback).
 *
 * ## On-disk format
 *
 * `<external private dir>/tts_library/index.tsv`, one entry per line, tab-separated:
 *
 * ```
 * file name \t count \t last used (ms) \t emotion \t text
 * ```
 *
 * The audio itself is a wav copy in the same directory as the index. A damaged/truncated index is rebuilt from "files that exist",
 * so one bad write cannot wipe the whole favorites list.
 */
object TtsLibrary {

    /** Maximum entries kept (user asked for 10) */
    const val MAX = 10

    private const val INDEX = "index.tsv"

    /** TTS output is fixed 32 kHz mono 16-bit -- duration follows from file length, no header read needed */
    private const val SR = 32000
    private const val BYTES_PER_SAMPLE = 2
    private const val WAV_HEADER = 44

    class Entry(
        val file: File,
        val count: Int,
        val lastUsed: Long,
        val emotion: String,
        val text: String,
    ) {
        /** Duration (seconds), computed directly from the wav file length, avoiding a header read per file just to list them */
        val seconds: Float
            get() {
                val n = (file.length() - WAV_HEADER).coerceAtLeast(0L)
                return n.toFloat() / (SR * BYTES_PER_SAMPLE)
            }

        /** Short text shown in lists */
        val preview: String
            get() = text.replace('\n', ' ').trim().let {
                if (it.length <= 14) it else it.take(14) + "…"
            }
    }

    fun dir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, "tts_library").also { it.mkdirs() }

    private fun indexFile(ctx: Context): File = File(dir(ctx), INDEX)

    /** Read the favorites list, sorted by "most used -> most recently used" */
    fun list(ctx: Context): List<Entry> {
        val rows = readIndex(ctx)
        // Drop entries whose file was deleted externally, and clean the index
        val alive = rows.filter { it.file.exists() && it.file.length() > WAV_HEADER }
        if (alive.size != rows.size) writeIndex(ctx, alive)
        return alive.sortedWith(
            compareByDescending<Entry> { it.count }.thenByDescending { it.lastUsed }
        )
    }

    /**
     * Add one new synthesis result to the library.
     *
     * @param src    synthesized wav on disk
     * @param text   this synthesis's text (shown in lists)
     * @param emo    emotion code (joy/sad/angry/calm)
     */
    fun add(ctx: Context, src: File, text: String, emo: String) {
        if (!src.exists()) return
        val dst = File(dir(ctx), src.name)
        runCatching { if (!dst.exists() || dst.length() != src.length()) src.copyTo(dst, overwrite = true) }
            .onFailure { L.w("TtsLibrary copy failed: ${it.message}"); return }

        val rows = list(ctx).filter { it.file.name != dst.name }.toMutableList()
        rows.add(Entry(dst, 0, System.currentTimeMillis(), emo, text))
        val kept = evict(rows)
        writeIndex(ctx, kept)
        L.i("TtsLibrary stored ${dst.name} (${text.take(12)}…), now ${kept.size}/$MAX entries")
    }

    /** Record one use: count +1 and refresh last-used time. Called by the UI on preview / set-as-pending-send. */
    fun touch(ctx: Context, e: Entry) {
        val rows = list(ctx).map {
            if (it.file.name == e.file.name)
                Entry(it.file, it.count + 1, System.currentTimeMillis(), it.emotion, it.text)
            else it
        }
        writeIndex(ctx, rows)
        L.i("TtsLibrary use count ${e.file.name} ${e.count} -> ${e.count + 1}")
    }

    fun remove(ctx: Context, e: Entry) {
        runCatching { e.file.delete() }
        writeIndex(ctx, list(ctx).filter { it.file.name != e.file.name })
        L.i("TtsLibrary deleted ${e.file.name}")
    }

    /** Over the cap, evict by LFU: lowest count first, ties to the longest-unused */
    private fun evict(rows: MutableList<Entry>): List<Entry> {
        while (rows.size > MAX) {
            val victim = rows.minWithOrNull(
                compareBy<Entry> { it.count }.thenBy { it.lastUsed }
            ) ?: break
            L.i("TtsLibrary LFU-evicted ${victim.file.name} (count=${victim.count})")
            runCatching { victim.file.delete() }
            rows.remove(victim)
        }
        return rows
    }

    // ------------------------------------------------------------ index read/write

    private fun readIndex(ctx: Context): List<Entry> {
        val f = indexFile(ctx)
        if (!f.exists()) return emptyList()
        val d = dir(ctx)
        return runCatching {
            f.readLines().mapNotNull { line ->
                if (line.isBlank()) return@mapNotNull null
                val p = line.split('\t')
                if (p.size < 4) return@mapNotNull null
                Entry(
                    file = File(d, p[0]),
                    count = p[1].toIntOrNull() ?: 0,
                    lastUsed = p[2].toLongOrNull() ?: 0L,
                    emotion = p[3],
                    text = if (p.size >= 5) p.subList(4, p.size).joinToString("\t") else "",
                )
            }
        }.onFailure { L.w("TtsLibrary index read failed: ${it.message}") }.getOrDefault(emptyList())
    }

    private fun writeIndex(ctx: Context, rows: List<Entry>) {
        runCatching {
            // Tabs/newlines in text would break the TSV structure; flatten to spaces before writing
            val body = rows.joinToString("\n") {
                "${it.file.name}\t${it.count}\t${it.lastUsed}\t${it.emotion}\t" +
                    it.text.replace('\t', ' ').replace('\n', ' ')
            }
            indexFile(ctx).writeText(body)
        }.onFailure { L.w("TtsLibrary index write failed: ${it.message}") }
    }
}
