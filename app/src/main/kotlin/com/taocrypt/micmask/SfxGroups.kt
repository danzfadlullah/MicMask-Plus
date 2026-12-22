package com.taocrypt.micmask

/**
 * Pure rules for renaming / moving sound-effect pack groups (round5; no Android API, no tr() call, JVM test SfxGroupsTest).
 * Group = files/sounds/<group-name>/ directory; FX is the preset sound-effects group (shown as FX_SHOWN in the UI), LOCAL is local audio.
 */
object SfxGroups {
    const val FX = "Preset SFX"
    const val FX_SHOWN = FX
    const val LOCAL = "Local"

    /** Same as SoundBoard.safe: strip illegal filename characters and surrounding whitespace, max 40 chars; empty -> default name */
    fun safe(n: String, empty: String = "Sound"): String =
        n.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim().take(40).ifEmpty { empty }

    /** Validation result: on Ok, [name] is the normalized group directory name */
    sealed class Check {
        data class Ok(val name: String) : Check()
        object Empty : Check()
        object Reserved : Check()
        object Same : Check()
        data class Exists(val name: String) : Check()
    }

    /**
     * New group name (rename target / group moved to). [current] = original group on rename (null on move).
     * Empty name (including all-whitespace / all illegal chars stripped) -> Empty; LOCAL, FX, FX_SHOWN -> Reserved (the display name FX_SHOWN only maps to the existing preset group);
     * same as the original group -> Same; duplicates an existing other group (case-insensitive) -> Exists.
     */
    fun checkNew(input: String, existing: Collection<String>, current: String? = null): Check {
        val raw = input.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim()
        if (raw.isEmpty() || raw.all { it == '_' || it == '.' }) return Check.Empty
        val n = safe(raw)
        if (n == LOCAL || n == FX || n == FX_SHOWN) return Check.Reserved
        if (current != null && n == current) return Check.Same
        existing.firstOrNull { it != current && it.equals(n, ignoreCase = true) }?.let { return Check.Exists(it) }
        return Check.Ok(n)
    }

    /** Moving to an existing group: FX_SHOWN in the UI maps to the FX directory */
    fun dirOf(shown: String): String = if (shown == FX_SHOWN) FX else shown

    /** Append " (2)", " (3)", ... automatically when the name already exists in the target group */
    fun uniqueName(name: String, taken: (String) -> Boolean): String {
        if (!taken(name)) return name
        var k = 2
        while (taken("$name ($k)")) k++
        return "$name ($k)"
    }

    /** Clip id = "group/name": replace the group in the id after a group rename (other ids unchanged) */
    fun renameId(id: String, from: String, to: String): String = if (id.startsWith("$from/")) to + id.substring(from.length) else id

    /** packsOff (groups not shown in the floating window) migrates with a group rename; a disabled group stays disabled after rename */
    fun renameOff(off: Set<String>, from: String, to: String): Set<String> = if (from in off) off - from + to else off
}
