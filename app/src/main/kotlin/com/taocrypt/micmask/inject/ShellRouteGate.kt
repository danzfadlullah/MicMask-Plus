package com.taocrypt.micmask.inject

/**
 * Memory of "the current ROM's shell lacks the MODIFY_AUDIO_ROUTING permission" (measured on a HUAWEI ADY-AL10, Android 12: tapping Start failed 43 times over 14 minutes).
 *
 * This failure is determined by the ROM (shell uid 2000 has no audio-routing permission, so [InjectorService.arm] cannot register an AudioPolicy); retrying does not help.
 * The first time it happens, record "device fingerprint | authorization mode | App version"; afterwards, under the same key, tapping Start shows the explanation directly without launching the injection process.
 * If any part of the key changes (authorization mode switched, in-process audio feeding toggled, App upgraded, system upgraded changing the fingerprint), the record is voided and cleared, and detection runs again next time.
 * Pure logic, no Android dependency; storage is delegated to [Store] (in the App, a string in the main-config prefs).
 */
object ShellRouteGate {
    /** prefs key */
    const val PREF = "shell_noroute"
    /** Title of the corresponding section in the manual's "FAQ" (without ###); the App uses Md.slug to compute the anchor and jump there — change the heading on both sides together */
    const val MANUAL_HEADING = "Tapping start says \"The system does not allow Shizuku / adb microphone injection\""

    interface Store {
        fun get(): String?
        fun set(v: String?)
    }

    enum class Check { NONE, BLOCKED, CLEARED }

    /** Whether an error returned by the injection service is "shell lacks the audio-routing permission" (the server-side wording is hardcoded in InjectorService.arm and not translated) */
    fun isRoutingErr(err: String?): Boolean = err != null && err.contains("MODIFY_AUDIO_ROUTING")

    /**
     * Authorization mode: priv / root / shizuku, plus +shm when in-process audio feeding is on (no routing permission needed).
     * In system-permission mode the App has routing permission itself, so this error never occurs and nothing is gated.
     */
    fun mode(priv: Boolean, root: Boolean, shm: Boolean): String =
        (if (priv) "priv" else if (root) "root" else "shizuku") + (if (shm) "+shm" else "")

    fun key(device: String, mode: String, versionCode: Int): String = "${device.replace('|', '_')}|$mode|$versionCode"

    /** Whether this mode gets gated (system-permission mode is never gated) */
    fun gated(mode: String): Boolean = !mode.startsWith("priv")

    fun remember(s: Store, key: String) { s.set(key) }

    fun clear(s: Store) { s.set(null) }

    /**
     * Whether the current key is already remembered: match → BLOCKED; a record exists but the key changed → clear it and return CLEARED; no record → NONE.
     * System-permission mode: an existing record is likewise cleared (the mode changed), but BLOCKED is never returned.
     */
    fun check(s: Store, key: String): Check {
        val v = s.get() ?: return Check.NONE
        if (v == key && gated(key.split('|').getOrElse(1) { "" })) return Check.BLOCKED
        s.set(null)
        return Check.CLEARED
    }
}
