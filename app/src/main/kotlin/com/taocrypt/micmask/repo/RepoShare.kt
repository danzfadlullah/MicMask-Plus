package com.taocrypt.micmask.repo

/**
 * Model repository share text + clipboard auto-fill (add-repository dialog). Pure Kotlin, does not call tr(), easy to unit-test.
 * Share format: "MicMask model repo: <note name>\n<address>", or "MicMask model repo\n<address>" when there is no note name; the English UI uses "MicMask model repo" and the Chinese UI uses the corresponding Chinese heading (HEAD_ZH).
 * Parsing accepts both the Chinese and English headings.
 */
object RepoShare {
    const val HEAD_ZH = "MicMask 模型仓库"
    const val HEAD_EN = "MicMask model repo"
    private val HEAD = Regex("^\\s*MicMask\\s*(?:模型仓库|model\\s*repo(?:sitory)?)\\s*[:：]?\\s*(.*)$", RegexOption.IGNORE_CASE)

    fun format(name: String, url: String, english: Boolean = false): String {
        val h = if (english) HEAD_EN else HEAD_ZH
        val n = name.trim()
        return (if (n.isEmpty()) h else if (english) "$h: $n" else "$h：$n") + "\n" + url.trim()
    }

    data class Parsed(val name: String, val url: String)

    /** Share text -> note name + address; returns null if not in share format */
    fun parseShare(text: String?): Parsed? {
        val lines = text.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        val i = lines.indexOfFirst { HEAD.matches(it) }
        if (i < 0) return null
        var name = HEAD.matchEntire(lines[i])!!.groupValues[1].trim()
        // Address: the first link-like line after the heading line; also tolerate the address on the same line as the heading (name empty)
        val rest = lines.drop(i + 1)
        val raw = rest.firstOrNull { looksLikeUrl(it) } ?: if (looksLikeUrl(name)) name.also { name = "" } else return null
        val url = ModelRepo.normalizeInput(raw)
        if (!url.startsWith("http://") && !url.startsWith("https://")) return null
        return Parsed(name.take(20), url)
    }

    private fun looksLikeUrl(s: String) = ModelRepo.normalizeInput(s).let { it.startsWith("http://") || it.startsWith("https://") } &&
        Regex("[a-z0-9-]+\\.[a-z]{2,}", RegexOption.IGNORE_CASE).containsMatchIn(s)

    private val HOSTS = Regex("^https?://(?:www\\.)?(?:cnb\\.cool|cnb\\.build|modelscope\\.cn|modelscope\\.ai|github\\.com)/[^/?#]+/[^/?#]+", RegexOption.IGNORE_CASE)

    /** A single link that looks like a model repository (CNB / ModelScope / GitHub repository, or an http(s) link ending in models.json): return the normalized address */
    fun repoLink(text: String?): String? {
        val t = text.orEmpty().trim()
        if (t.isEmpty() || t.length > 500 || t.contains('\n')) return null
        val u = ModelRepo.normalizeInput(t)
        if (!u.startsWith("http://") && !u.startsWith("https://")) return null
        val path = u.substringBefore('#').substringBefore('?')
        return if (HOSTS.containsMatchIn(u) || path.endsWith("/models.json", ignoreCase = true)) u else null
    }

    sealed class Fill {
        object None : Fill()
        data class Filled(val name: String, val url: String) : Fill()
        /** The repository on the clipboard is already in the list */
        data class Exists(val url: String) : Fill()
    }

    /** When the add-repository dialog opens: clipboard -> whether to auto-fill. [existing] = already-added repository addresses; comparison is by manifest address, so different spellings still count as the same */
    fun clipFill(text: String?, existing: List<String>): Fill {
        val p = parseShare(text) ?: repoLink(text)?.let { Parsed("", it) } ?: return Fill.None
        val mu = runCatching { ModelRepo.manifestUrl(p.url) }.getOrDefault(p.url)
        val dup = existing.any { e -> e.trim() == p.url || runCatching { ModelRepo.manifestUrl(e) }.getOrNull()?.let { it.isNotEmpty() && it == mu } == true }
        return if (dup) Fill.Exists(p.url) else Fill.Filled(p.name, p.url)
    }
}
