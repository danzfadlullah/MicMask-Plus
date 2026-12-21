package com.taocrypt.micmask

import org.junit.Test
import java.io.File

class I18nIdJsonTest {
    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/i18n/$name"),
            File("app/src/main/assets/i18n/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("asset i18n tidak ditemukan: $name (cwd=${File(".").absolutePath})")
    }

    // Parser minimal untuk objek JSON datar string->string (tanpa dependensi org.json di JVM test).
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

    private fun placeholders(s: String): Set<String> =
        Regex("""\{\d+}""").findAll(s).map { it.value }.toSet()

    @Test
    fun translationMapsUseEnglishKeysAndMatchingPlaceholders() {
        // Base language is English: keys come from tr("...") literals in code.
        val zh = parseFlat(asset("zh.json").readText(Charsets.UTF_8))
        val id = parseFlat(asset("id.json").readText(Charsets.UTF_8))
        check(zh.size >= 2277) { "zh.json harus minimal 2277 key, dapat ${zh.size}" }
        check(id.size >= 2277) { "id.json harus minimal 2277 key, dapat ${id.size}" }
        val han = Regex("\\p{IsHan}")
        val missing = ArrayList<String>(); val extra = ArrayList<String>()
        val empty = ArrayList<String>(); val badPh = ArrayList<String>()
        val hanKey = ArrayList<String>(); val hanInId = ArrayList<String>(); val emDashId = ArrayList<String>()
        for ((k, z) in zh) {
            val v = id[k]
            if (v == null) { missing += k; continue }
            if (z.isBlank() || v.isBlank()) empty += k
            if (placeholders(k) != placeholders(z) || placeholders(k) != placeholders(v)) badPh += k
            if (han.containsMatchIn(k)) hanKey += k
            if (han.containsMatchIn(v)) hanInId += k
            if (v.contains('\u2014')) emDashId += k
        }
        for (k in id.keys) if (k !in zh) extra += k
        check(missing.isEmpty() && extra.isEmpty() && empty.isEmpty() && badPh.isEmpty() &&
            hanKey.isEmpty() && hanInId.isEmpty() && emDashId.isEmpty()) {
            "missing=${missing.size} extra=${extra.size} empty=${empty.size} placeholder=${badPh.size} " +
                "hanKey=${hanKey.size} hanId=${hanInId.size} emDash=${emDashId.size}; contoh missing=${missing.take(3)} " +
                "extra=${extra.take(3)} ph=${badPh.take(3)} hanKey=${hanKey.take(3)} hanId=${hanInId.take(3)}"
        }
        println("I18nIdJson: ${id.size} keys (English base) konsisten, passed.")
    }
}
