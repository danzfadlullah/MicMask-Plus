package com.taocrypt.micmask

/**
 * fork: permission-mode policy -- mode "normal" (2) removed.
 * The effective permission mode can only be Shizuku(0) or ROOT(1); stored force_normal entries migrate to Shizuku wholesale.
 * Pure logic (no Android dependency), for [PermModePolicyTest] JVM coverage.
 */
object PermModePolicy {
    const val MODE_SHIZUKU = 0
    const val MODE_ROOT = 1

    /** Clamp any incoming/stored mode to modes the fork supports: 2 and unknown values return to Shizuku */
    fun clampMode(mode: Int): Int = if (mode == MODE_ROOT) MODE_ROOT else MODE_SHIZUKU

    /**
     * Stored (forceNormal, rootMode) -> effective (forceNormal, rootMode).
     * Users who chose normal mode migrate to Shizuku; ROOT choice is kept; root_mode stored under normal mode is not kept
     * (the original setPermMode did not write root_mode in normal mode, so stored values may be older leftovers).
     */
    fun effective(storedForceNormal: Boolean, storedRootMode: Boolean): Pair<Boolean, Boolean> =
        false to (storedRootMode && !storedForceNormal)
}
