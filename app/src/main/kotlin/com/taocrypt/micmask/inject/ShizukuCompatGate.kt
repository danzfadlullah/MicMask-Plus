package com.taocrypt.micmask.inject

/**
 * Detection and memory of third-party "Shizuku-compatible" builds (measured on a vivo V2196A, Android 15: the launcher com.adblanhe.cjd.shizukucompat.server.UserServiceStarter
 * handed the injection process's binder to the server, then threw BadParcelableException while reading the Bundle in sendBinder:
 * ClassNotFoundException moe.shizuku.api.BinderContainer, immediately followed by System.exit(1); the injection process vanished about 30~90 ms after connecting,
 * and the App reported "model transfer failed: call failed", identically across 13 Start taps).
 *
 * This exception happens inside the compatible build's own launcher code (the classloader it uses to read the Bundle cannot find that class), which this side cannot fix:
 * Parcel unmarshalling of a Parcelable uses the Bundle's own classloader, not the thread's contextClassLoader (inferred from reading the code).
 * The workaround is to bypass its user service: use Shizuku's newProcess to self-launch app_process running ShellMain (the existing "self-launched injection process" path,
 * with the binder handed back via ShellBinderProvider), never touching the compatible build's UserServiceStarter.
 *
 * Stages:
 *  - First detected → [Check.SELF]: from then on, in Shizuku mode use a self-launched injection process;
 *  - Self-launch also fails to hand back a binder → [Check.BLOCKED]: tapping Start shows the explanation directly, without launching the injection;
 *  - If any part of the key changes (device fingerprint | authorization mode | App version | official Shizuku manager's install stamp) → clear ([Check.CLEARED]) and re-detect next time.
 *    Installing the official Shizuku changes the install stamp; re-authorizing Shizuku or "reset source" also clears it.
 * Pure logic, no Android dependency; storage reuses [ShellRouteGate.Store] (in the App, a string in the main-config prefs, with value "<stage>:<key>").
 */
object ShizukuCompatGate {
    /** prefs key */
    const val PREF = "shizuku_compat"
    /** Title of the corresponding section in the manual's "FAQ" (without ###); the App uses Md.slug to compute the anchor and jump there — change the heading on both sides together */
    const val MANUAL_HEADING = "It says \"The current Shizuku is not the official version\""
    /** Official Shizuku manager package name (RikkaApps) */
    const val OFFICIAL_PKG = "moe.shizuku.privileged.api"

    enum class Check { NONE, SELF, BLOCKED, CLEARED }

    private val cnfRe = Regex("ClassNotFoundException[^\\n]*moe\\.shizuku\\.api\\.BinderContainer")

    /** Whether the shell-side logcat / stdout-stderr tail captured when the injection process died carries the compatible build's signature */
    fun isCompatDeath(text: String?): Boolean =
        text != null && (text.contains("shizukucompat", ignoreCase = true) || cnfRe.containsMatchIn(text))

    /** Only Shizuku mode goes through its user service (ROOT / system-permission mode never touches the Shizuku launcher); in-process audio feeding has no effect and is not part of the key */
    fun mode(priv: Boolean, root: Boolean): String = ShellRouteGate.mode(priv, root, false)

    fun gated(mode: String): Boolean = mode == "shizuku"

    fun key(device: String, mode: String, versionCode: Int, managerStamp: String): String =
        ShellRouteGate.key(device, mode, versionCode) + "|" + managerStamp.replace('|', '_')

    private const val SELF = "self"
    private const val BLOCK = "block"

    private fun parse(v: String): Pair<String, String>? {
        val i = v.indexOf(':')
        if (i <= 0) return null
        val st = v.substring(0, i)
        return if (st == SELF || st == BLOCK) st to v.substring(i + 1) else null
    }

    private fun modeOf(key: String) = key.split('|').getOrElse(1) { "" }

    /**
     * Stage under the current key: match → SELF / BLOCKED; a record exists but the key changed (or the record is corrupt) → clear it and return CLEARED; no record → NONE.
     * Non-Shizuku mode: an existing record is likewise cleared (the mode changed), but SELF / BLOCKED is never returned.
     */
    fun check(s: ShellRouteGate.Store, key: String): Check {
        val v = s.get() ?: return Check.NONE
        val p = parse(v)
        if (p != null && p.second == key && gated(modeOf(key))) return if (p.first == BLOCK) Check.BLOCKED else Check.SELF
        s.set(null)
        return Check.CLEARED
    }

    /**
     * An injection process started via the Shizuku user service died carrying the compatible build's signature: no record → record SELF (use self-launch next time), return SELF;
     * already SELF / BLOCKED → unchanged, return the existing stage; non-Shizuku mode → record nothing, return NONE.
     */
    fun onCompatDeath(s: ShellRouteGate.Store, key: String): Check {
        if (!gated(modeOf(key))) return Check.NONE
        return when (val c = check(s, key)) {
            Check.SELF, Check.BLOCKED -> c
            else -> { s.set("$SELF:$key"); Check.SELF }
        }
    }

    /** In the SELF stage, self-launch also failed to hand back a binder → record BLOCKED, return true; other stages untouched, return false */
    fun onSelfFailed(s: ShellRouteGate.Store, key: String): Boolean {
        if (check(s, key) != Check.SELF) return false
        s.set("$BLOCK:$key")
        return true
    }

    /** Self-launch handed back a binder: BLOCKED (handed back late, after the self-launch timeout) → revert to SELF, return true; other stages untouched, return false */
    fun onSelfOk(s: ShellRouteGate.Store, key: String): Boolean {
        if (check(s, key) != Check.BLOCKED) return false
        s.set("$SELF:$key")
        return true
    }

    fun clear(s: ShellRouteGate.Store) { s.set(null) }
}
