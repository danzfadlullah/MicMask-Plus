package com.taocrypt.micmask

/**
 * Fill-in validation before exporting logs (pure logic, easy to unit-test): title and "the specific problem encountered" are required; the problem description needs at least [MIN_REASON] "effective characters" and cannot pad the count with repetition.
 * The optional QQ number is checked by [qqValid].
 *
 * Deduplication rules (case-insensitive; only letters / digits / Han characters count, whitespace and punctuation do not):
 * 1. **Effective character count** >= 20: count only [Character.isLetterOrDigit] characters (Han characters, Latin letters, digits); spaces, punctuation and emoji do not count.
 * 2. **Adjacent-repeat folding**: the same character repeated >=3 times in a row (e.g. "aaaa"), or the same 2-10 character span repeated >=2 times in a row (e.g. "stutter stutter stutter", "no sound no sound")
 *    counts only once. Doubled words like "thanks", "look look" and "QQ" (a single character repeated twice) still count normally and are not penalized.
 * 3. **Separated repeated spans**: after folding, a span of >=4 characters that already appeared in full earlier (e.g. "conversion silent, really, conversion silent") counts as just 1 character for the whole span.
 *    Recurrences of at most 3 characters (e.g. "conversion" or "voice" repeated) are normal expression and count normally.
 * 4. **Too few distinct characters**: fewer than [MIN_DISTINCT] distinct characters after dedup (e.g. "one two one two ..."), judged as padding.
 * The "effective content" after rules 2 and 3 must still be >= 20 to pass.
 */
object LogExportCheck {
    const val MIN_REASON = 20
    const val MIN_TITLE = 2
    const val MIN_DISTINCT = 8

    /** Optional QQ number: empty passes; when filled it must be 5-12 digits (surrounding spaces ignored) */
    fun qqValid(qq: String): Boolean = qq.trim().let { it.isEmpty() || Regex("[0-9]{5,12}").matches(it) }
    /** Validation only looks at this many effective characters: enough to judge, without long descriptions slowing the UI on every keystroke */
    private const val SCAN_LIMIT = 600

    enum class Issue { NONE, TITLE_EMPTY, REASON_SHORT, REASON_REPEAT }

    data class Result(val issue: Issue, val reasonCount: Int) {
        val ok get() = issue == Issue.NONE
    }

    /** Effective character (lowercased code point): letter, digit, Han character */
    internal fun effective(s: String): List<Int> {
        val out = ArrayList<Int>()
        var i = 0
        while (i < s.length && out.size < SCAN_LIMIT) {
            val cp = s.codePointAt(i)
            if (Character.isLetterOrDigit(cp)) out += Character.toLowerCase(cp)
            i += Character.charCount(cp)
        }
        return out
    }

    /** Rule 2: adjacent repeats keep only one copy (a single character needs >=3 in a row, a 2-10 character span >=2 in a row) */
    internal fun collapse(s: List<Int>): List<Int> {
        val out = ArrayList<Int>(s.size)
        var i = 0
        while (i < s.size) {
            var bestUnit = 0; var bestSpan = 0
            for (u in 1..10) {
                if (i + 2 * u > s.size) break
                var k = 1
                while (i + (k + 1) * u <= s.size && (0 until u).all { s[i + k * u + it] == s[i + it] }) k++
                val need = if (u == 1) 3 else 2
                if (k >= need && u * k > bestSpan) { bestUnit = u; bestSpan = u * k }
            }
            if (bestUnit > 0) {
                for (t in 0 until bestUnit) out += s[i + t]
                i += bestSpan
            } else { out += s[i]; i++ }
        }
        return out
    }

    /** Rule 3: a >=4-character span that already appeared in full earlier counts as 1 for the whole span; stop at [cap] (enough already) */
    internal fun novelty(s: List<Int>, cap: Int = Int.MAX_VALUE): Int {
        val seen = HashMap<Long, MutableList<Int>>()
        fun gram(p: Int): Long = (s[p].toLong() shl 42) xor (s[p + 1].toLong() shl 28) xor (s[p + 2].toLong() shl 14) xor s[p + 3].toLong()
        var indexed = 0   // Start positions of registered 4-character spans < indexed
        var score = 0; var i = 0
        while (i < s.size && score < cap) {
            // Only register spans lying entirely before i (source does not overlap the current span)
            while (indexed + 4 <= i) { seen.getOrPut(gram(indexed)) { ArrayList(2) } += indexed; indexed++ }
            var best = 0
            if (i + 4 <= s.size) for (j in seen[gram(i)].orEmpty()) {
                var l = 0
                while (i + l < s.size && j + l < i && s[j + l] == s[i + l]) l++
                if (l > best) best = l
            }
            score++
            i += if (best >= 4) best else 1
        }
        return score
    }

    /** "Effective content" character count of "the specific problem encountered" (padding already removed by rules 2 and 3); counted up to [cap] at most */
    fun reasonCount(reason: String, cap: Int = Int.MAX_VALUE): Int = novelty(collapse(effective(reason)), cap)

    fun check(title: String, reason: String): Result {
        val raw = effective(reason)
        if (effective(title).size < MIN_TITLE) return Result(Issue.TITLE_EMPTY, minOf(raw.size, MIN_REASON))
        if (raw.size < MIN_REASON) return Result(Issue.REASON_SHORT, raw.size)
        val n = novelty(collapse(raw), MIN_REASON)
        if (n < MIN_REASON || raw.toSet().size < MIN_DISTINCT) return Result(Issue.REASON_REPEAT, n)
        return Result(Issue.NONE, n)
    }

    /** Export filename sanitizing: strip filesystem-illegal and control characters, collapse whitespace, cap length; null when empty after sanitizing */
    fun safeExportName(title: String): String? {
        val t = title.replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_").replace(Regex("\\s+"), " ").trim().trim('.', ' ', '_')
        return t.take(60).trim().ifEmpty { null }
    }

    /** Main name of the exported zip: prefixed with the problem-type tag when a type was selected, so received logs can be classified at a glance; empty title uses micmask-logs-<time> */
    fun exportBaseName(title: String, kind: String, ts: String): String {
        val base = safeExportName(title) ?: "micmask-logs-$ts"
        val k = safeExportName(kind) ?: return base
        return "[$k] $base"
    }
}
