package com.taocrypt.micmask

/**
 * fork: 权限模式策略 —— 模式「普通」(2) 已移除。
 * 有效权限模式只可能是 Shizuku(0) 或 ROOT(1)；存量 force_normal 一律迁移到 Shizuku。
 * 纯逻辑（无 Android 依赖），供 [PermModePolicyTest] JVM 覆盖。
 */
object PermModePolicy {
    const val MODE_SHIZUKU = 0
    const val MODE_ROOT = 1

    /** 把任意传入/存储模式钳制到 fork 支持的模式：2 与未知值一律回到 Shizuku */
    fun clampMode(mode: Int): Int = if (mode == MODE_ROOT) MODE_ROOT else MODE_SHIZUKU

    /**
     * 存储的 (forceNormal, rootMode) -> 有效 (forceNormal, rootMode)。
     * 选过普通模式的用户迁移到 Shizuku；ROOT 选择保留；普通模式下存的 root_mode 不保留
     * （原 setPermMode 在普通模式时不写 root_mode，存量值可能是更早的残留）。
     */
    fun effective(storedForceNormal: Boolean, storedRootMode: Boolean): Pair<Boolean, Boolean> =
        false to (storedRootMode && !storedForceNormal)
}
