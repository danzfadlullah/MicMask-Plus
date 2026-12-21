package com.taocrypt.micmask

import org.junit.Test
import java.io.File

/**
 * fork: file-file baru fork wajib semua literal tr("...")-nya ada di zh.json+id.json,
 * supaya tidak ada teks Mandarin mentah yang tampil di UI Inggris/Indonesia.
 * (Literal dengan interpolasi $ dilewati — harus memakai {0} + argumen.)
 */
class TrLiteralCoverageTest {
    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/i18n/$name"),
            File("app/src/main/assets/i18n/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("asset i18n tidak ditemukan: $name (cwd=${File(".").absolutePath})")
    }

    private fun parseFlat(text: String): LinkedHashMap<String, String> {
        var i = 0
        fun ws() { while (i < text.length && text[i].isWhitespace()) i++ }
        fun str(): String {
            ws()
            check(i < text.length && text[i] == '"') { "diharapkan tanda kutip di $i" }
            i++
            val sb = StringBuilder()
            while (i < text.length) {
                val c = text[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> {
                        check(i < text.length) { "escape terpotong" }
                        when (val e = text[i++]) {
                            '"' -> sb.append('"')
                            '\\' -> sb.append('\\')
                            '/' -> sb.append('/')
                            'n' -> sb.append('\n')
                            'r' -> sb.append('\r')
                            't' -> sb.append('\t')
                            'b' -> sb.append('\b')
                            'f' -> sb.append('\u000C')
                            'u' -> {
                                check(i + 4 <= text.length) { "unicode escape terpotong" }
                                sb.append(text.substring(i, i + 4).toInt(16).toChar())
                                i += 4
                            }
                            else -> error("escape tidak dikenal: \\$e")
                        }
                    }
                    else -> sb.append(c)
                }
            }
            error("string tidak tertutup")
        }
        val out = LinkedHashMap<String, String>()
        ws()
        check(i < text.length && text[i] == '{') { "diharapkan '{' di awal" }
        i++
        ws()
        if (i < text.length && text[i] == '}') return out
        while (true) {
            val k = str()
            ws()
            check(i < text.length && text[i] == ':') { "diharapkan ':' setelah key" }
            i++
            out[k] = str()
            ws()
            check(i < text.length) { "objek terpotong" }
            when (text[i]) {
                ',' -> i++
                '}' -> return out
                else -> error("diharapkan ',' atau '}' di $i")
            }
        }
    }

    @Test
    fun forkFilesTrLiteralsExistInZhAndId() {
        val zh = parseFlat(asset("zh.json").readText(Charsets.UTF_8))
        val id = parseFlat(asset("id.json").readText(Charsets.UTF_8))
        val han = Regex("\\p{IsHan}")
        val files = listOf(
            "src/main/kotlin/com/taocrypt/micmask/ui2/CoverPage.kt",
            "src/main/kotlin/com/taocrypt/micmask/ui2/ExperimentalWarnings.kt",
            "src/main/kotlin/com/taocrypt/micmask/CoverAudio.kt",
            "src/main/kotlin/com/taocrypt/micmask/CoverModel.kt",
        ).map { rel ->
            listOf(File(rel), File("app/$rel")).firstOrNull { it.isFile }
                ?: error("file fork tidak ditemukan: $rel")
        }
        val litRe = Regex("""tr\("([^"$]*)"\)""")
        val missing = ArrayList<String>(); val hanLit = ArrayList<String>()
        for (f in files) {
            for (m in litRe.findAll(f.readText(Charsets.UTF_8))) {
                val lit = m.groupValues[1]
                if (lit !in zh || lit !in id) missing += "${f.name}: $lit"
                if (han.containsMatchIn(lit)) hanLit += "${f.name}: $lit"
            }
        }
        check(missing.isEmpty() && hanLit.isEmpty()) {
            "literal tr() fork hilang dari zh/id (${missing.size}): ${missing.take(8)}; ber-Han (${hanLit.size}): ${hanLit.take(5)}"
        }
        println("TrLiteralCoverage: semua literal tr() file fork ada di zh+id dan tanpa Han, passed.")
    }
}
