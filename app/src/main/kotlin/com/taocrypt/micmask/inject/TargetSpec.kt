package com.taocrypt.micmask.inject

/**
 * Entry format for the "specified apps" / in-process audio-feeding whitelist (round5: clone apps checked per user; pure logic, no Android API, no tr() calls, JVM unit test TargetSpecTest).
 *
 * Configuration is still a comma-separated string (prefs qqInjectTarget) / string set (prefs zyg_targets); each entry is one of two forms:
 *  - `pkg@userId`: applies only to that app under that user (what the new UI writes when checked). The main space is written `pkg@0` (the user the App itself lives in).
 *  - `pkg`: legacy configuration (before round5). Meaning unchanged = main space + all clones (the injection side adds clones automatically by appId).
 *    In the UI it shows as every user item for that app checked; only when the user first changes any item for that app does it switch to explicit entries for "all users listed at that time" (lazy migration).
 *
 * Module targets.txt (in-process audio feeding): for each package, first write a bare-package-name line (old modules only recognize this, i.e. no per-user split), then `pkg@userId` lines;
 * a new module that sees `@` lines for a package loads only under those users, otherwise by bare package name (all users). Logic matches loader.cpp listed(); see [moduleHit].
 */
object TargetSpec {
    data class Entry(val pkg: String, val user: Int?)

    private val PKG = Regex("[A-Za-z0-9_.]{3,220}")

    fun validPkg(p: String): Boolean = PKG.matches(p) && p.contains('.')

    fun parseToken(t: String): Entry? {
        val s = t.trim()
        if (s.isEmpty()) return null
        val at = s.indexOf('@')
        if (at < 0) return Entry(s, null)
        val u = s.substring(at + 1).toIntOrNull() ?: return null
        if (u < 0) return null
        return Entry(s.substring(0, at), u)
    }

    fun tokens(text: String): List<String> = text.split(',', ' ', ';', '\n').map { it.trim() }.filter { it.isNotEmpty() }

    fun parse(text: String): List<Entry> = tokens(text).mapNotNull { parseToken(it) }.distinct()

    fun token(pkg: String, user: Int): String = "$pkg@$user"

    fun pkgOf(token: String): String = token.trim().substringBefore('@')

    fun pkgs(tokens: Collection<String>): Set<String> = tokens.mapNotNull { parseToken(it)?.pkg }.toCollection(LinkedHashSet())

    /** Whether this item ([pkg] under user [user]) is checked: either the legacy bare package name or the corresponding explicit entry is present */
    fun isOn(sel: Set<String>, pkg: String, user: Int): Boolean = pkg in sel || token(pkg, user) in sel

    /**
     * Check / uncheck one item. A legacy bare package name is first expanded into explicit entries for [usersOfPkg] (all users of that package listed in the UI at the time) before toggling,
     * so one change affects only this item and the other users keep their previous "checked" state.
     */
    fun toggle(sel: Set<String>, pkg: String, user: Int, usersOfPkg: Collection<Int>): Set<String> {
        val out = LinkedHashSet(sel)
        if (pkg in out) {
            out -= pkg
            (usersOfPkg + user).distinct().forEach { out += token(pkg, it) }
        }
        val t = token(pkg, user)
        if (t in out) out -= t else out += t
        return out
    }

    /** Package name → allowed users (null = unrestricted, i.e. a legacy bare package name) */
    fun userFilter(sel: Collection<String>): Map<String, Set<Int>?> {
        val m = LinkedHashMap<String, Set<Int>?>()
        for (e in sel.mapNotNull { parseToken(it) }) {
            if (e.user == null) { m[e.pkg] = null; continue }
            if (m.containsKey(e.pkg) && m[e.pkg] == null) continue
            m[e.pkg] = (m[e.pkg] ?: emptySet()) + e.user
        }
        return m
    }

    /** Save back to configuration: deduplicate, sort by package name then by user */
    fun format(sel: Collection<String>): String = sel.mapNotNull { parseToken(it) }.distinct()
        .sortedWith(compareBy<Entry>({ it.pkg }, { it.user ?: -1 })).joinToString(",") { if (it.user == null) it.pkg else token(it.pkg, it.user) }

    /** In-process audio-feeding targets.txt content (valid package names only; one bare-name line per package for old-module compatibility, plus @ lines) */
    fun zygText(sel: Collection<String>): String {
        val f = userFilter(sel).filterKeys { validPkg(it) }
        if (f.isEmpty()) return ""
        val lines = ArrayList<String>()
        for (p in f.keys.sorted()) {
            lines += p
            f[p]?.sorted()?.forEach { lines += token(p, it) }
        }
        return lines.joinToString("\n", postfix = "\n")
    }

    /** New-module loader decision (matches loader.cpp listed()): if a package has @ lines, only base@userId counts, otherwise the bare package name */
    fun moduleHit(text: String, base: String, userId: Int): Boolean {
        var bare = false; var per = false; var hit = false
        for (t in tokens(text)) {
            if (t == base) bare = true
            else if (t.startsWith("$base@")) { per = true; if (t.substring(base.length + 1).toIntOrNull() == userId) hit = true }
        }
        return if (per) hit else bare
    }

    /** Old-module loader decision (bare package name only): used in logs to note "the old module does not distinguish users" */
    fun oldModuleHit(text: String, base: String): Boolean = tokens(text).any { it == base }
}
