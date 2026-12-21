package com.taocrypt.micmask

import android.content.Context
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * On-device Chinese text frontend (G2P) -- a port of GPT-SoVITS's `clean_text(zh)`.
 *
 * ## Why it exists
 *
 * On PC, `clean_text` depends on four Python packages: pypinyin / jieba / g2pw / cn2an.
 * None of them run on-device (g2pw is a RoBERTa model). This replicates it with **pure lookup tables + rules**,
 * measured accuracy **96.27%** (phoneme level) and end-to-end metrics **bit-identical** to the official output (see tools/gsv_g2p_e2e.txt).
 *
 * ## Resources (tools/tts_assets/, about 3.3 MB total)
 *
 * | File | Contents | Size |
 * |---|---|---|
 * | `symbols.txt`  | 732 symbols, line number = id | 8 KB |
 * | `syl.txt`      | syllable -> `initial\|final+tone` (tone3) | 40 KB |
 * | `charmap.txt`  | single char -> candidate readings (tone3, comma-separated) | 620 KB |
 * | `poly.txt`     | **polyphonic words after g2pw disambiguation** (45046 entries) | 1.15 MB |
 * | `phrases.txt`  | pypinyin phrase readings (supplement) | 1.3 MB |
 * | `p2s.txt`      | pinyin+tone -> 2 symbols (opencpop-strict) | 60 KB |
 *
 * `poly.txt` is the **main source** of accuracy: it is g2pw-disambiguated (RoBERTa contextual inference) output,
 * which already pins down polyphonic characters like "yin2,hang2" and "chong2,xin1" for their words.
 *
 * ## Three intentional differences from upstream
 *
 * 1. **Segmentation**: upstream uses jieba's `cut_for_search` (produces overlapping subwords, deduplicated afterwards by
 *    `pre_merge_for_modify`). Here **forward maximum matching** (FMM) scans `poly.txt` directly,
 *    avoiding over-segmentation; measured closer to the official final output than "official segmentation + my rules".
 * 2. **Part of speech**: upstream tone-sandhi rules rely on jieba POS tags (`pos in {n,v,a}` gets neutral tone).
 *    On-device there is no POS, so a heuristic approximation is used (reduplication, word-final chars, allowlists).
 * 3. **Numbers/English**: upstream uses cn2an to turn "123" into its Chinese reading. Here that is **not done**;
 *    non-Han characters are dropped directly -- the UI layer should prompt the user to enter Han text.
 *
 * ## Data table formats (all UTF-8 text, parsed line by line)
 *
 * ```
 * syl.txt       ni3\t n|i3          // syllable tone3 -> initial|final(with tone)
 * charmap.txt   <char>\t ni3,ni2    // single char -> candidate readings (first one taken)
 * poly.txt      <word>\t yin2,hang2 // word -> per-char readings
 * p2s.txt       n i3\t n i3         // pinyin -> symbol pair
 * symbols.txt   (one symbol per line, line number is the id)
 * ```
 */
class TextFrontend(private val assets: File) {

    private val symbols = ArrayList<String>()
    private val symId = HashMap<String, Int>()

    /** Syllable tone3 -> (initial, final with tone letter+digit) */
    private val syl = HashMap<String, Pair<String, String>>()

    /** Single char -> candidate readings (tone3) */
    private val charMap = HashMap<Char, List<String>>()

    /** Polyphonic word / phrase -> per-char readings (tone3) */
    private val poly = HashMap<String, List<String>>()
    private val phrases = HashMap<String, List<String>>()

    /** Pinyin+tone -> (initial symbol, final symbol) */
    private val p2s = HashMap<String, Pair<String, String>>()

    private var maxWordLen = 2

    val loaded: Boolean

    init {
        var ok = true
        ok = ok && loadSymbols()
        ok = ok && loadSyl()
        ok = ok && loadCharMap()
        ok = ok && loadPoly()
        ok = ok && loadPhrases()
        ok = ok && loadP2S()
        loaded = ok && symbols.isNotEmpty() && p2s.isNotEmpty()
    }

    private fun lines(name: String): List<String> {
        val f = File(assets, name)
        if (!f.exists()) return emptyList()
        return f.readText(StandardCharsets.UTF_8).split('\n').filter { it.isNotEmpty() }
    }

    private fun loadSymbols(): Boolean {
        lines("symbols.txt").forEachIndexed { i, s ->
            val t = s.trimEnd('\r')
            symbols.add(t)
            symId[t] = i
        }
        return symbols.isNotEmpty()
    }

    private fun loadSyl(): Boolean {
        for (l in lines("syl.txt")) {
            val p = l.trimEnd('\r').split('\t')
            if (p.size != 2) continue
            val iv = p[1].split('|')
            if (iv.size != 2) continue
            syl[p[0]] = iv[0] to iv[1]
        }
        return syl.isNotEmpty()
    }

    private fun loadCharMap(): Boolean {
        for (l in lines("charmap.txt")) {
            val p = l.trimEnd('\r').split('\t')
            if (p.size != 2 || p[0].isEmpty()) continue
            charMap[p[0][0]] = p[1].split(',')
        }
        return charMap.isNotEmpty()
    }

    private fun loadDict(name: String, dst: HashMap<String, List<String>>): Boolean {
        for (l in lines(name)) {
            val p = l.trimEnd('\r').split('\t')
            if (p.size != 2 || p[0].isEmpty()) continue
            val v = p[1].split(',')
            // Keep only self-consistent entries ("char count == reading count") to prevent out-of-bounds
            if (v.size != p[0].length) continue
            dst[p[0]] = v
            if (p[0].length > maxWordLen) maxWordLen = p[0].length
        }
        return dst.isNotEmpty()
    }

    private fun loadPoly(): Boolean = loadDict("poly.txt", poly)
    private fun loadPhrases(): Boolean = loadDict("phrases.txt", phrases)

    private fun loadP2S(): Boolean {
        for (l in lines("p2s.txt")) {
            val p = l.trimEnd('\r').split('\t')
            if (p.size != 2) continue
            val v = p[1].split(' ')
            if (v.size != 2) continue
            p2s[p[0]] = v[0] to v[1]
        }
        return p2s.isNotEmpty()
    }

    // ------------------------------------------------------------------ normalization

    private val repMap = mapOf(
        '：' to ",", '；' to ",", '，' to ",", '。' to ".", '！' to "!", '？' to "?",
        '\n' to ".", '·' to ",", '、' to ",", '$' to ".", '/' to ",", '—' to "-",
        '~' to "…", '～' to "…",
    )

    /** Punctuation set (aligned with upstream `symbols.punctuation`; also the sentence-splitting basis) */
    private val punct = "!?…,.-"

    private fun normalize(text: String): String {
        val sb = StringBuilder()
        var i = 0
        val t = text.replace("嗯", "恩").replace("呣", "母")
        while (i < t.length) {
            if (i + 2 < t.length && t.substring(i, i + 3) == "...") {
                sb.append('…'); i += 3; continue
            }
            val c = t[i]
            val rep = repMap[c]
            when {
                rep != null -> sb.append(rep)
                isHan(c) -> sb.append(c)
                c in punct -> sb.append(c)
                // everything else (digits/English/other symbols) dropped
            }
            i++
        }
        // Collapse runs of punctuation
        val out = StringBuilder()
        for (c in sb) {
            if (c in punct && out.isNotEmpty() && out.last() in punct && out.last() == c) continue
            if (c in punct && out.isNotEmpty() && out.last() in punct) {
                out.setCharAt(out.length - 1, c); continue
            }
            out.append(c)
        }
        return out.toString()
    }

    private fun isHan(c: Char) = c.code in 0x4e00..0x9fa5

    // ------------------------------------------------------------------ segmentation

    /** Dictionary lookup: poly wins over phrases */
    private fun lookup(w: String): List<String>? = poly[w] ?: phrases[w]

    private class Seg(val word: String, val syls: List<String>)

    /**
     * Forward maximum matching. A dictionary hit takes the whole word's reading; otherwise a single char takes its first-choice reading;
     * punctuation forms its own segment (reading = itself).
     */
    private fun segment(text: String): List<Seg> {
        val out = ArrayList<Seg>()
        var i = 0
        while (i < text.length) {
            val maxL = minOf(maxWordLen, text.length - i)
            var hit: Seg? = null
            for (len in maxL downTo 2) {
                val w = text.substring(i, i + len)
                val r = lookup(w)
                if (r != null) {
                    hit = Seg(w, r); break
                }
            }
            if (hit == null) {
                val c = text[i]
                hit = if (c in punct) Seg(c.toString(), listOf(c.toString()))
                else {
                    val cand = charMap[c]
                    Seg(c.toString(), listOf(if (cand.isNullOrEmpty()) "e5" else cand[0]))
                }
            }
            out.add(hit)
            i += hit.word.length
        }
        return out
    }

    /** Merge "bu"/"yi" into the following word; merge adjacent identical words (reduplication) */
    private fun preMerge(segs: List<Seg>): List<Seg> {
        val step1 = ArrayList<Seg>()
        for (s in segs) {
            val last = step1.lastOrNull()
            if (last != null && (last.word == "不" || last.word == "一")) {
                step1[step1.size - 1] = Seg(last.word + s.word, last.syls + s.syls)
            } else {
                step1.add(s)
            }
        }
        val step2 = ArrayList<Seg>()
        for (s in step1) {
            val last = step2.lastOrNull()
            if (last != null && last.word == s.word) {
                step2[step2.size - 1] = Seg(last.word + s.word, last.syls + s.syls)
            } else {
                step2.add(s)
            }
        }
        return step2
    }

    // ------------------------------------------------------------------ tone sandhi

    private fun toneOf(s: String): Char = if (s.isEmpty()) '5' else s.last()

    private fun setTone(s: String, t: Char): String =
        if (s.isEmpty()) "" else s.dropLast(1) + t

    /** "bu" sandhi: following char in tone 4 -> read in tone 2; sandwiched in a 3-char word -> neutral tone */
    private fun buSandhi(w: String, f: MutableList<String>): MutableList<String> {
        if (w.length == 3 && w[1] == '不') {
            f[1] = setTone(f[1], '5')
        } else {
            for (i in w.indices) {
                if (w[i] == '不' && i + 1 < w.length && toneOf(f[i + 1]) == '4') {
                    f[i] = setTone(f[i], '2')
                }
            }
        }
        return f
    }

    /** "yi" sandhi: following char in tone 4 -> tone 2; following char not tone 4 and not punctuation -> tone 4 */
    private fun yiSandhi(w: String, f: MutableList<String>): MutableList<String> {
        if (w.contains('一') && w.filter { it != '一' }.all { it.isDigit() }) return f
        if (w.length == 3 && w[1] == '一' && w[0] == w[2]) {
            f[1] = setTone(f[1], '5')
        } else if (w.startsWith("第一")) {
            f[1] = setTone(f[1], '1')
        } else {
            for (i in w.indices) {
                if (w[i] == '一' && i + 1 < w.length) {
                    if (toneOf(f[i + 1]) == '4') f[i] = setTone(f[i], '2')
                    else if (w[i + 1] !in punct) f[i] = setTone(f[i], '4')
                }
            }
        }
        return f
    }

    private val mustNeuralTail = "吧呢哈啊呐噻嘛吖嗨哦哒额滴哩哟喽啰耶喔诶"
    private val mustNotNeural = setOf(
        "男子", "女子", "分子", "原子", "量子", "莲子", "石子", "瓜子", "电子", "人人",
        "虎虎", "幺幺", "干嘛", "学子", "哈哈", "数数", "袅袅", "局地", "以下", "想想",
        "攘攘", "卵子", "死死", "冉冉", "恳恳", "佼佼", "吵吵", "打打", "考考", "整整",
        "莘莘", "落地", "算子", "家家户户", "青青", "天天", "年年", "娃娃", "家家",
        "人人", "区区",
    )

    /** Neutral tone: reduplication / word-final function words / measure word "ge" */
    private fun neuralSandhi(w: String, f: MutableList<String>): MutableList<String> {
        if (w !in mustNotNeural) {
            for (j in 1 until w.length) {
                if (w[j] == w[j - 1]) f[j] = setTone(f[j], '5')
            }
        }
        val ge = w.indexOf('个')
        when {
            w.isNotEmpty() && w.last() in mustNeuralTail -> f[f.size - 1] = setTone(f.last(), '5')
            w.isNotEmpty() && (w.last() == '的' || w.last() == '地' || w.last() == '得') ->
                f[f.size - 1] = setTone(f.last(), '5')
            w.length == 1 && (w[0] == '了' || w[0] == '着' || w[0] == '过') ->
                f[0] = setTone(f[0], '5')
            w.length > 1 && (w.last() == '们' || w.last() == '子') && w !in mustNotNeural ->
                f[f.size - 1] = setTone(f.last(), '5')
            w.length > 1 && (w.last() == '上' || w.last() == '下' || w.last() == '里') ->
                f[f.size - 1] = setTone(f.last(), '5')
            w.length > 1 && (w.last() == '来' || w.last() == '去') &&
                w[w.length - 2] in "上下进出回过起开" -> f[f.size - 1] = setTone(f.last(), '5')
            w.length == 2 && w[0] == w[1] && w !in mustNotNeural ->
                f[f.size - 1] = setTone(f.last(), '5')
            (ge >= 1 && (w[ge - 1].isDigit() || w[ge - 1] in "几有两半多各整每做是这那哪好些")) ||
                w == "个" -> f[ge] = setTone(f[ge], '5')
        }
        return f
    }

    /** Third-tone sandhi: two chars both in tone 3 -> the first becomes tone 2 */
    private fun threeSandhi(w: String, f: MutableList<String>): MutableList<String> {
        if (w.length == 2 && f.all { toneOf(it) == '3' }) {
            f[0] = setTone(f[0], '2')
        } else if (w.length == 3 && f.all { toneOf(it) == '3' }) {
            // split as 2+1 or 1+2
            val first2IsWord = lookup(w.substring(0, 2)) != null
            if (first2IsWord) {
                f[0] = setTone(f[0], '2'); f[1] = setTone(f[1], '2')
            } else {
                f[1] = setTone(f[1], '2')
            }
        } else if (w.length == 4) {
            for (s in 0..1) {
                val a = s * 2
                if (toneOf(f[a]) == '3' && toneOf(f[a + 1]) == '3') f[a] = setTone(f[a], '2')
            }
        }
        return f
    }

    private fun modifiedTone(w: String, orig: List<String>): List<String> {
        var f = orig.toMutableList()
        f = buSandhi(w, f)
        f = yiSandhi(w, f)
        f = neuralSandhi(w, f)
        f = threeSandhi(w, f)
        return f
    }

    private val mustErhua = setOf("小院儿", "胡同儿", "范儿", "老汉儿", "撒欢儿",
        "寻老礼儿", "妥妥儿", "媳妇儿")
    private val notErhuaTail = setOf("女儿", "男儿", "婴儿", "幼儿", "孤儿", "患儿",
        "花儿", "鸟儿", "虫儿", "马儿", "狗儿", "猫儿", "猪儿", "少儿")

    /**
     * Erhua: a word-final "er" char is read as `er` + the previous char's tone (e.g. -> `er4`).
     * Upstream `_merge_erhua` also checks POS; here only the wordlist exclusion for genuine "er"-char words like "daughter" is applied.
     */
    private fun erhua(w: String, ini: List<String>, fin: List<String>):
        Pair<List<String>, List<String>> {
        if (fin.size != w.length || fin.size < 2 || w.last() != '儿') return ini to fin
        if (w.takeLast(2) in notErhuaTail && w !in mustErhua) return ini to fin
        val nf = fin.toMutableList()
        nf[nf.size - 1] = "er" + toneOf(nf[nf.size - 2])
        return ini to nf
    }

    // ------------------------------------------------------------------ main entry

    class Result(val phones: IntArray, val word2ph: IntArray, val norm: String)

    /**
     * Text -> phone id sequence + word2ph.
     *
     * - `phones` are directly line numbers into `symbols.txt`, feedable to ONNX as-is
     * - `word2ph[i]` is how many phones character i takes (Han = 2, punctuation = 1);
     *   the BERT side uses it to expand `[1,L,1024]` into `[sum(word2ph),1024]`
     */
    fun g2p(text: String): Result {
        val norm = normalize(text)
        val phones = ArrayList<Int>()
        val word2ph = ArrayList<Int>()

        // Split sentences at punctuation (upstream g2p split mode: (?<=[punct])\s*)
        val sents = ArrayList<String>()
        var cur = StringBuilder()
        for (c in norm) {
            cur.append(c)
            if (c in punct) { sents.add(cur.toString()); cur = StringBuilder() }
        }
        if (cur.isNotEmpty()) sents.add(cur.toString())

        for (sent in sents) {
            if (sent.isBlank()) continue
            for (seg in preMerge(segment(sent))) {
                val w = seg.word
                val ini = ArrayList<String>()
                val fin = ArrayList<String>()
                for (s in seg.syls) {
                    val iv = syl[s]
                    when {
                        iv != null -> { ini.add(iv.first); fin.add(iv.second) }
                        s.length == 1 && s[0] in punct -> { ini.add(s); fin.add(s) }
                        else -> { ini.add(""); fin.add("e5") }
                    }
                }
                val fin2 = modifiedTone(w, fin)
                val (ini2, fin3) = erhua(w, ini, fin2)

                for (i in ini2.indices) {
                    val c = ini2[i]
                    val v = if (i < fin3.size) fin3[i] else "e5"
                    if (c == v) {
                        phones.add(symId[c] ?: symId["SP"] ?: 0)
                        word2ph.add(1)
                        continue
                    }
                    val tone = toneOf(v)
                    val vNoTone = if (v.isEmpty()) "" else v.dropLast(1)
                    var py = c + vNoTone
                    if (c.isNotEmpty()) {
                        py = when (vNoTone) {
                            "uei" -> c + "ui"; "iou" -> c + "iu"; "uen" -> c + "un"
                            else -> c + vNoTone
                        }
                    } else {
                        py = when (py) {
                            "ing" -> "ying"; "i" -> "yi"; "in" -> "yin"; "u" -> "wu"
                            else -> {
                                val head = py.firstOrNull()
                                when (head) {
                                    'v' -> "yu" + py.drop(1)
                                    'e' -> "e" + py.drop(1)
                                    'i' -> "y" + py.drop(1)
                                    'u' -> "w" + py.drop(1)
                                    else -> py
                                }
                            }
                        }
                    }
                    val pair = p2s[py]
                    if (pair == null) {
                        phones.add(symId["UNK"] ?: 0)
                        word2ph.add(1)
                    } else {
                        phones.add(symId[pair.first] ?: 0)
                        phones.add(symId[pair.second + tone] ?: 0)
                        word2ph.add(2)
                    }
                }
            }
        }
        return Result(phones.toIntArray(), word2ph.toIntArray(), norm)
    }

    /** Char->id table for BERT (Chinese RoBERTa is a char-level vocab, no WordPiece needed) */
    fun symbolCount(): Int = symbols.size
}
