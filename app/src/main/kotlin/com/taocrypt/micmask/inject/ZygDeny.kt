/*
 * MicMask — GPL-3.0-or-later
 *
 * Hard-deny list of critical system processes for in-process audio feeding (Zygisk module). Kept in sync with the module loader (kDenyExact / kDenyPrefix in tools/magisk-module/native/loader.cpp):
 * the loader never loads into these processes regardless of whitelist contents; the App likewise does not list them in the whitelist UI (already-selected ones are flagged in red) and strips them when writing targets.txt.
 * Rationale: in-process audio feeding loads code into the target process and hooks recording reads; a crash inside a resident system process means a stuck boot / no way back to the home screen /
 * RescueParty repeatedly rebooting into recovery mode with a "factory reset" prompt. These processes are not recording apps that need voice changing anyway.
 *
 * Pure logic (no Android dependency, no tr() calls), with JVM unit test ZygDenyTest.
 */
package com.taocrypt.micmask.inject

object ZygDeny {
    /** Exact match (package name or process name) → reason (for logs / docs, in Chinese, not part of UI translation) */
    val EXACT: Map<String, String> = linkedMapOf(
        "android" to "框架包（uid 1000）",
        "com.android.systemui" to "状态栏 / 锁屏 / 导航：崩溃循环会触发 RescueParty 重启并进恢复模式",
        "com.android.settings" to "系统设置：出问题时要能打开",
        "com.android.phone" to "电话 / 基带服务",
        "com.android.server.telecom" to "通话管理",
        "com.android.permissioncontroller" to "权限弹窗（开机首屏与授权依赖）",
        "com.google.android.permissioncontroller" to "权限弹窗（GMS 版）",
        "com.android.networkstack" to "网络栈常驻进程",
        "com.google.android.networkstack" to "网络栈常驻进程（GMS 版）",
        "com.android.bluetooth" to "蓝牙常驻进程",
        "com.android.nfc" to "NFC 常驻进程",
        "com.android.se" to "安全元件常驻进程",
        "com.google.android.gsf" to "Google 服务框架（常驻）",
        "com.android.vending" to "Play 商店（GMS 常驻依赖）",
        // Launchers: a crash loop = no way back to the home screen; the UI additionally filters dynamically by all HOME apps on this device (homePkgs)
        "com.android.launcher" to "桌面", "com.android.launcher2" to "桌面", "com.android.launcher3" to "桌面",
        "com.google.android.apps.nexuslauncher" to "桌面（Pixel）", "com.miui.home" to "桌面（小米）",
        "com.mi.android.globallauncher" to "桌面（小米国际）", "com.oppo.launcher" to "桌面（OPPO）",
        "com.coloros.launcher" to "桌面（ColorOS）", "net.oneplus.launcher" to "桌面（一加）",
        "com.bbk.launcher2" to "桌面（vivo）", "com.huawei.android.launcher" to "桌面（华为）",
        "com.hihonor.android.launcher" to "桌面（荣耀）", "com.sec.android.app.launcher" to "桌面（三星）",
        "com.transsion.hilauncher" to "桌面（传音）", "com.zui.launcher" to "桌面（联想 ZUI）",
        "com.meizu.flyme.launcher" to "桌面（魅族）",
    )

    /** Prefix match (all processes of that package) */
    val PREFIX: Map<String, String> = linkedMapOf(
        "com.google.android.gms" to "Google Play 服务及其所有进程（.persistent / .unstable 等）",
        "com.google.process." to "GMS 共享进程（gapps / location 等）",
        "com.android.providers." to "系统内容提供者（媒体库、设置、通讯录…），各应用都依赖",
        "android.process." to "android.process.acore / android.process.media",
    )

    /** Package names of all launcher (HOME) apps on this device: queried once at App startup and filled in here (used for UI filtering and whitelist writing) */
    @Volatile var homePkgs: Set<String> = emptySet()

    /** [name] is a package name or process name (a.b.c / a.b.c:remote); a critical system process that must never load (whitelist or not) → true */
    fun isCritical(name: String, home: Set<String> = homePkgs): Boolean {
        val n = name.trim()
        if (n.isEmpty()) return false
        // round5: whitelist entries may carry a user (pkg@userId); judge by package name
        val base = n.substringBefore(':').substringBefore('@')
        if (base in EXACT || n in EXACT || base in home) return true
        return PREFIX.keys.any { base.startsWith(it) }
    }

    /** Reason for a critical system process; null when it is not one */
    fun reason(name: String, home: Set<String> = homePkgs): String? {
        val base = name.trim().substringBefore(':').substringBefore('@')
        EXACT[base]?.let { return it }
        PREFIX.entries.firstOrNull { base.startsWith(it.key) }?.let { return it.value }
        return if (base in home) "桌面（本机 HOME 应用）" else null
    }

    /** Strip critical system processes before writing targets.txt */
    fun allowed(pkgs: Collection<String>, home: Set<String> = homePkgs): List<String> = pkgs.filter { !isCritical(it, home) }

    /** Denied entries among the selected (for UI hints) */
    fun rejected(pkgs: Collection<String>, home: Set<String> = homePkgs): List<String> = pkgs.filter { isCritical(it, home) }
}
