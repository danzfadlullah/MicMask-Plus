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
    /** Exact match (package name or process name) → reason (for logs / docs, not part of UI translation) */
    val EXACT: Map<String, String> = linkedMapOf(
        "android" to "framework package (uid 1000)",
        "com.android.systemui" to "Status bar / lock screen / navigation: a crash loop triggers RescueParty reboot into recovery",
        "com.android.settings" to "System Settings: must stay open when needed",
        "com.android.phone" to "Phone / baseband service",
        "com.android.server.telecom" to "Call management",
        "com.android.permissioncontroller" to "Permission dialog (needed for first boot and authorization)",
        "com.google.android.permissioncontroller" to "Permission dialog (GMS variant)",
        "com.android.networkstack" to "Network stack persistent process",
        "com.google.android.networkstack" to "Network stack persistent process (GMS variant)",
        "com.android.bluetooth" to "Bluetooth persistent process",
        "com.android.nfc" to "NFC persistent process",
        "com.android.se" to "Secure Element persistent process",
        "com.google.android.gsf" to "Google Services Framework (persistent)",
        "com.android.vending" to "Play Store (GMS persistent dependency)",
        // Launchers: a crash loop = no way back to the home screen; the UI additionally filters dynamically by all HOME apps on this device (homePkgs)
        "com.android.launcher" to "Launcher", "com.android.launcher2" to "Launcher", "com.android.launcher3" to "Launcher",
        "com.google.android.apps.nexuslauncher" to "Launcher (Pixel)", "com.miui.home" to "Launcher (Xiaomi)",
        "com.mi.android.globallauncher" to "Launcher (Xiaomi Global)", "com.oppo.launcher" to "Launcher (OPPO)",
        "com.coloros.launcher" to "Launcher (ColorOS)", "net.oneplus.launcher" to "Launcher (OnePlus)",
        "com.bbk.launcher2" to "Launcher (vivo)", "com.huawei.android.launcher" to "Launcher (Huawei)",
        "com.hihonor.android.launcher" to "Launcher (Honor)", "com.sec.android.app.launcher" to "Launcher (Samsung)",
        "com.transsion.hilauncher" to "Launcher (Transsion)", "com.zui.launcher" to "Launcher (Lenovo ZUI)",
        "com.meizu.flyme.launcher" to "Launcher (Meizu)",
    )

    /** Prefix match (all processes of that package) */
    val PREFIX: Map<String, String> = linkedMapOf(
        "com.google.android.gms" to "Google Play Services and all its processes (.persistent / .unstable etc.)",
        "com.google.process." to "GMS shared processes (gapps / location etc.)",
        "com.android.providers." to "System content providers (media, settings, contacts…), depended on by all apps",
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
        return if (base in home) "Launcher (this device's HOME app)" else null
    }

    /** Strip critical system processes before writing targets.txt */
    fun allowed(pkgs: Collection<String>, home: Set<String> = homePkgs): List<String> = pkgs.filter { !isCritical(it, home) }

    /** Denied entries among the selected (for UI hints) */
    fun rejected(pkgs: Collection<String>, home: Set<String> = homePkgs): List<String> = pkgs.filter { isCritical(it, home) }
}
