package com.taocrypt.micmask.inject

/**
 * Pure rules for the injection process's model directory (/data/local/tmp/micmask-models) self-check (round5; no Android API, no tr() calls; JVM unit test ModelDirDiagTest).
 *
 * 12-10 vivo V2307A: the injection process could not create this directory, nobody checked mkdirs()'s return value, and later model transfers failed when open("….part") reported ENOENT,
 * with the UI showing "model transfer failed: ERROR|ErrnoException: open failed: ENOENT" and the user assuming the imported model was corrupt.
 * Now: at startup, lstat shows clearly what the path is (missing / directory / symlink (whether the target exists) / regular file); broken symlinks and regular files are deleted and recreated;
 * when creation fails, record the real errno and report it to the App (error text starts with [TAG]), and the App rewords it into plain language.
 */
object ModelDirDiag {
    /** Error prefix reported by the injection side (the App recognizes it by this) */
    const val TAG = "MODELDIR|"

    enum class Kind { MISSING, DIR, LINK_OK, LINK_DANGLING, FILE, OTHER, UNKNOWN }

    /** How this path should be handled */
    enum class Action { OK, MKDIR, REMOVE_AND_MKDIR, FAIL }

    fun action(k: Kind, writable: Boolean): Action = when (k) {
        Kind.DIR, Kind.LINK_OK -> if (writable) Action.OK else Action.FAIL
        Kind.MISSING -> Action.MKDIR
        Kind.LINK_DANGLING, Kind.FILE -> Action.REMOVE_AND_MKDIR
        Kind.OTHER, Kind.UNKNOWN -> Action.FAIL
    }

    fun kindName(k: Kind): String = when (k) {
        Kind.MISSING -> "不存在"
        Kind.DIR -> "目录"
        Kind.LINK_OK -> "软链接（目标存在）"
        Kind.LINK_DANGLING -> "失效软链接（目标不存在）"
        Kind.FILE -> "普通文件"
        Kind.OTHER -> "其他类型"
        Kind.UNKNOWN -> "读不到（lstat 失败）"
    }

    /** One line for logs / reporting: path, type, parent directory, errno, uid */
    fun detail(path: String, k: Kind, parent: Kind, errno: String?, uid: Int, link: String? = null): String =
        "$path：${kindName(k)}" + (link?.let { " → $it" } ?: "") + "；上级 /data/local/tmp：${kindName(parent)}" +
            (errno?.let { "；错误 $it" } ?: "") + "；进程 uid $uid"

    /** App side: whether this error is "the model directory could not be created" (new injection side carries [TAG]; legacy injection side has only ENOENT + path) */
    fun isModelDirError(err: String?): Boolean {
        val e = err ?: return false
        return e.contains(TAG) || (e.contains("ENOENT") && (e.contains("micmask-models") || e.contains("open failed")))
    }

    /** Extract the detail shown to the user from the error text (strip the ERROR| / exception-class-name prefix) */
    fun extract(err: String): String {
        val i = err.indexOf(TAG)
        return if (i >= 0) err.substring(i + TAG.length).trim() else err.removePrefix("ERROR|").trim()
    }
}
