/*
 * MicMask — GPL-3.0-or-later
 *
 * Pure logic of module boot-stuck self-rescue (2.1.4): parse RESCUE.txt / state.txt / status handed from the module to the App, decide whether to hint,
 * and generate the su command for "item-by-item restore". No Android dependency, no tr() calls; JVM unit test ModuleRescueTest attached.
 *
 * Module side (tools/magisk-module):
 *  - post-fs-data.sh: the previous boot did not finish (lasting ≥45 s, or the watchdog restarted it proactively, or system_server / zygote restarted ≥2 times) →
 *    when normal / partial, "soft-disable" mode=soft (skip_mount + zygisk → zygisk.off); on another failure while soft → mode=hard (disable)
 *  - diag-export.sh: copies RESCUE.txt, state.txt, etc. to the App's DE private directory files/module-diag/
 *  - mode= in /dev/micmask/status (plus rescue=<time> when soft / partial)
 */
package com.taocrypt.micmask.inject

object ModuleRescueInfo {
    const val MOD_DIR = "/data/adb/modules/micmask_privapp"
    const val DIAG_DIR = "/data/adb/micmask/diag"

    /** One rescue record (RESCUE.txt) */
    data class Rescue(
        val time: String,
        val epoch: Long,
        /** Level dropped to at rescue time: soft / hard */
        val mode: String,
        /** Guessed cause: privapp-allowlist / micmask-zygisk / zygisk-env / system_server-crash / watchdog-loop / unknown */
        val reason: String,
        val manager: String,
        val incident: String,
    )

    enum class Kind { PRIV, ZYG, ALL }

    fun kv(text: String): Map<String, String> = text.lineSequence().mapNotNull { l ->
        val i = l.indexOf('='); if (i <= 0) null else l.substring(0, i).trim() to l.substring(i + 1).trim()
    }.toMap()

    fun parseRescue(text: String?): Rescue? {
        if (text.isNullOrBlank()) return null
        val m = kv(text)
        val mode = m["mode"].orEmpty()
        if (mode != "soft" && mode != "hard") return null
        return Rescue(m["time"].orEmpty(), m["epoch"]?.toLongOrNull() ?: 0L, mode, m["reason"].orEmpty().ifEmpty { "unknown" },
            m["manager"].orEmpty(), m["incident"].orEmpty())
    }

    /**
     * Current module state: /dev/micmask/status (this boot; present only while the module runs) takes priority, else state.txt in the DE directory (exported after boot completes;
     * the full-disable instance is exported by post-fs-data). normal / soft / partial / hard; "" when neither can be read (new module not installed).
     */
    fun currentMode(status: String?, stateTxt: String?): String {
        kv(status.orEmpty())["mode"]?.takeIf { it.isNotEmpty() }?.let { return it }
        return kv(stateTxt.orEmpty())["mode"].orEmpty()
    }

    /** Whether to show a hint at startup: a rescue record newer than the last read exists and the module is still not normal now (no hint once the user has fully restored) */
    fun shouldPrompt(r: Rescue?, seenEpoch: Long, mode: String): Boolean =
        r != null && r.epoch > seenEpoch && mode != "normal" && mode != ""

    /** su script for item-by-item restore; output contains MM_OK mode=<new state>, MM_NOMOD when the module directory is absent. Takes effect after a phone restart. */
    fun restoreScript(kind: Kind): String = buildString {
        append("M=$MOD_DIR; S=$DIAG_DIR/state; ")
        append("[ -d \$M ] || { echo MM_NOMOD; exit 0; }; ")
        append("rm -f \$M/disable; ")
        if (kind == Kind.PRIV || kind == Kind.ALL) append("rm -f \$M/skip_mount; ")
        if (kind == Kind.ZYG || kind == Kind.ALL) append("if [ -d \$M/zygisk.off ] && [ ! -d \$M/zygisk ]; then mv \$M/zygisk.off \$M/zygisk; fi; ")
        append("if [ ! -f \$M/skip_mount ] && [ ! -d \$M/zygisk.off ]; then m=normal; else m=partial; fi; ")
        append("if [ -f \$S ]; then sed -i \"s/^mode=.*/mode=\$m/; s/^fail=.*/fail=0/\" \$S; fi; ")
        append("echo MM_OK mode=\$m")
    }

    /** New state in the restore result; null on failure */
    fun parseRestore(out: String): String? = Regex("MM_OK mode=(\\w+)").find(out)?.groupValues?.get(1)

    /** Pack the full diagnostics (including KernelSU / APatch's own boot logs) to stdout via su */
    const val PULL_SCRIPT = "cd /data/adb 2>/dev/null || exit 1; L=''; for p in micmask/diag ksu/log ap/log; do [ -e \$p ] && L=\"\$L \$p\"; done; " +
        "[ -n \"\$L\" ] || exit 1; tar -czf - \$L 2>/dev/null"
}
