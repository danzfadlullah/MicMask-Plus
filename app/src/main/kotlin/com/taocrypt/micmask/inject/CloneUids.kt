package com.taocrypt.micmask.inject

/**
 * Pure rules for app-clone uids (no Android API, no tr() calls; JVM unit test CloneUidsTest).
 *
 * Android multi-user: uid = userId × 100000 + appId. The same package in the primary space and a clone user (MIUI dual-app user 999,
 * AOSP 14 clone profile, ColorOS / vivo clone users, etc.) has the same appId but a different uid.
 * In "specified app" mode AudioMixingRule matches exactly by uid, so clone-user uids must also be added to the rule.
 * Dual-app-in-a-virtual-space (e.g. parallel space, running inside a host process) is not a system user and is not handled here.
 */
object CloneUids {
    /** AOSP UserHandle.PER_USER_RANGE */
    const val PER_USER_RANGE = 100000
    /** AOSP Process.FIRST_APPLICATION_UID / LAST_APPLICATION_UID */
    const val FIRST_APP_ID = 10000
    const val LAST_APP_ID = 19999
    /** At most this many clone uids discovered only while recording may be added during one voice-change session (prevents repeatedly taking over again in abnormal cases) */
    const val MAX_RUNTIME_ADDS = 8

    fun appId(uid: Int): Int = uid % PER_USER_RANGE
    fun userId(uid: Int): Int = uid / PER_USER_RANGE
    fun uidOf(userId: Int, appId: Int): Int = userId * PER_USER_RANGE + appId % PER_USER_RANGE

    /** appId of a normal third-party app (system uids, isolated-process uids 99000+, etc. do not count) */
    fun isAppUid(uid: Int): Boolean = uid >= 0 && appId(uid) in FIRST_APP_ID..LAST_APP_ID

    /**
     * Parse the output of `pm list users` / `cmd user list` and extract the user ids.
     * Example: "Users:\n\tUserInfo{0:owner:c13} running\n\tUserInfo{999:XSpace:801010} running" → [0, 999]
     */
    fun parsePmUsers(text: String): List<Int> =
        Regex("""UserInfo\{(\d+):""").findAll(text).mapNotNull { it.groupValues[1].toIntOrNull() }.distinct().toList()

    /**
     * Merge: keep the original order of [base], then append uids from [extra] that are not already present, in order of appearance.
     */
    fun merge(base: IntArray, extra: Collection<Int>): IntArray {
        val out = LinkedHashSet<Int>()
        base.forEach { out += it }
        extra.forEach { out += it }
        return out.toIntArray()
    }

    /**
     * Whether uid [u] seen in a recording session is a clone of some target (same appId, uid not yet in the rules).
     * [targetAppIds] = appIds for the target package names; [excluded] = uids of our own side (injection process / MicMask App / recording identity).
     */
    fun isNewClone(u: Int, targetUids: IntArray, targetAppIds: Set<Int>, excluded: Set<Int>): Boolean =
        isAppUid(u) && u !in targetUids && u !in excluded && appId(u) in targetAppIds

    // ---- round5: select per user ----
    /** User category: primary space / app clone / work profile / other user */
    const val KIND_MAIN = 0
    const val KIND_CLONE = 1
    const val KIND_WORK = 2
    const val KIND_OTHER = 3
    /** AOSP UserInfo.FLAG_MANAGED_PROFILE */
    const val FLAG_MANAGED_PROFILE = 0x20

    /**
     * User category (for UI labels): [type] = UserInfo.userType (API 30+, e.g. android.os.usertype.profile.CLONE / .MANAGED, may be empty),
     * [flags] = UserInfo.flags (pass 0 if unknown), [name] = UserInfo.name. [main] = the user the App itself is in.
     * MIUI / ColorOS / vivo dual-app users are mostly 999 (named XSpace etc., without the CLONE type); recognize them by id and name.
     */
    fun userKind(id: Int, main: Int, flags: Int, type: String?, name: String?): Int {
        if (id == main) return KIND_MAIN
        val t = type.orEmpty().uppercase()
        // Prefer type (API 30+); only fall back to flags / id / name when there is no type
        if (t.contains("CLONE")) return KIND_CLONE
        if (t.contains("MANAGED") || (flags and FLAG_MANAGED_PROFILE) != 0) return KIND_WORK
        if (id == 999) return KIND_CLONE
        val n = name.orEmpty()
        if (Regex("(?i)clone|xspace|dual|twin|parallel|分身|双开|应用多开").containsMatchIn(n)) return KIND_CLONE
        if (Regex("(?i)work|工作").containsMatchIn(n)) return KIND_WORK
        return KIND_OTHER
    }

    /** Each user from `pm list users`: (id, name, flags); flags are hexadecimal, recorded as 0 if unparseable */
    fun parsePmUserInfos(text: String): List<Triple<Int, String, Int>> =
        Regex("""UserInfo\{(\d+):([^:}]*):([0-9a-fA-F]+)\}""").findAll(text).mapNotNull { m ->
            val id = m.groupValues[1].toIntOrNull() ?: return@mapNotNull null
            Triple(id, m.groupValues[2], m.groupValues[3].toLongOrNull(16)?.toInt() ?: 0)
        }.distinctBy { it.first }.toList()

    /** Whether this uid is within the user scope of "specified app" mode: [filter] = appId → allowed userIds (null / not in the table = any user, legacy config) */
    fun allowed(uid: Int, filter: Map<Int, Set<Int>?>): Boolean {
        val f = filter[appId(uid)] ?: return true
        return userId(uid) in f
    }

    /** Log: "com.tencent.mm → uid 10234,99910234" */
    fun line(pkg: String, uids: Collection<Int>): String = "$pkg → uid ${uids.joinToString(",")}"
}
