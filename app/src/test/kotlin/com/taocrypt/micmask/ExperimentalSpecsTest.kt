package com.taocrypt.micmask

import org.junit.Test
import java.io.File

class ExperimentalSpecsTest {
    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/i18n/$name"),
            File("app/src/main/assets/i18n/$name"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("asset i18n tidak ditemukan: $name (cwd=${File(".").absolutePath})")
    }

    // Parser minimal untuk objek JSON datar string->string (sama seperti I18nIdJsonTest).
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
    fun everySpecTextExistsInEnAndId() {
        val en = parseFlat(asset("en.json").readText(Charsets.UTF_8))
        val id = parseFlat(asset("id.json").readText(Charsets.UTF_8))
        val han = Regex("\\p{IsHan}")
        val keys = ExperimentalSpecs.ALL.map { it.key }
        check(keys.distinct().size == keys.size) { "kunci spec harus unik: $keys" }
        val missing = ArrayList<String>()
        val bad = ArrayList<String>()
        fun visit(zh: String) {
            val e = en[zh]; val d = id[zh]
            if (e == null || d == null || e.isBlank() || d.isBlank()) { missing += zh; return }
            if (placeholders(zh) != placeholders(e) || placeholders(zh) != placeholders(d)) bad += zh
            if (han.containsMatchIn(d) || d.contains('\u2014')) bad += zh
        }
        for (spec in ExperimentalSpecs.ALL) {
            visit(spec.titleZh); visit(spec.whatZh)
            spec.prosZh.forEach { visit(it) }
            spec.consZh.forEach { visit(it) }
        }
        check(missing.isEmpty() && bad.isEmpty()) {
            "missing=${missing.size} bad=${bad.size}; contoh missing=${missing.take(4)} bad=${bad.take(4)}"
        }
        println("ExperimentalSpecs: ${ExperimentalSpecs.ALL.size} fitur, semua teks ada di en+id, passed.")
    }
}
