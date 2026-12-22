package com.taocrypt.micmask

import java.io.File

/**
 * Shared directory-creation logic (added after an NPU component download hit ENOENT): File.mkdirs() failure only returns false with no reason,
 * and a subdirectory under the external Android/data/<package>/files tree deleted by a cleaner app may silently fail to be recreated, surfacing only as ENOENT when a file is later written.
 */
object Dirs {
    /** Create a directory (java.nio Files.createDirectories); null on success, the real reason (exception class name + message) on failure */
    fun mkdirsWhy(dir: File): String? {
        if (dir.isDirectory) return null
        return try {
            java.nio.file.Files.createDirectories(dir.toPath())
            if (dir.isDirectory) null else "createDirectories returned without error but the directory still does not exist"
        } catch (t: Throwable) {
            if (dir.isDirectory) null else "${t.javaClass.simpleName}: ${t.message}"
        }
    }

    /**
     * Only for directories the app process itself reads and writes (TTS, timbre models: both reading and handing to the injection process are done by the app):
     * use the external directory if it can be created; if not, record the reason and fall back to the internal directory (both places already look in the internal directory).
     */
    fun extOrInternal(ext: File, internal: File, what: String, log: (String) -> Unit = { L.w(it) }): File {
        val why = mkdirsWhy(ext) ?: return ext
        log("$what: could not create external directory ${ext.path} ($why), falling back to internal directory ${internal.path}")
        mkdirsWhy(internal)?.let { log("$what: could not create internal directory ${internal.path} either ($it)") }
        return internal
    }
}

/**
 * The external private directory (getExternalFilesDir, Android/data/com.taocrypt.micmask/files) exists but is not writable:
 * commonly after clearing data / reinstalling left the directory owner messed up, or after a root / shell process wrote to it (logs show EACCES for qq_pending.txt and files under tts and models).
 * Checked once at app startup: each process logs only one line; the hint is shown only once (stored in prefs), cleared when the directory becomes writable again, and shown again if it breaks again.
 */
object ExtDirCheck {
    private const val KEY = "ext_unwritable_hinted"
    @Volatile private var checked = false

    /** Directory exists and is writable / does not exist -> null; exists but not writable -> reason (exception class name + message) */
    fun unwritable(dir: java.io.File?): String? {
        if (dir == null || !dir.isDirectory) return null
        val probe = java.io.File(dir, ".mm-write-probe")
        return try {
            java.nio.file.Files.write(probe.toPath(), byteArrayOf(1))
            java.nio.file.Files.deleteIfExists(probe.toPath())
            null
        } catch (e: Exception) { "${e.javaClass.simpleName}: ${e.message}" }
    }

    /** Check on this process's first call; return the hint text when the user should be told (only once), otherwise null. Does disk IO; do not call on the main thread */
    fun onAppStart(ctx: android.content.Context): String? {
        if (checked) return null
        checked = true
        val dir = ctx.getExternalFilesDir(null)
        val why = unwritable(dir)
        val sp = ctx.getSharedPreferences("ext_dir", 0)
        if (why == null) {
            if (sp.getBoolean(KEY, false)) { sp.edit().remove(KEY).apply(); L.i("External data directory is writable again: ${dir?.path}") }
            return null
        }
        val first = !sp.getBoolean(KEY, false)
        L.w("External data directory is not writable: ${dir?.path} ($why); features depending on it (pending QQ recordings, TTS text, recordings / output, external model directory) may fail; ${if (first) "user has been notified" else "previously notified, not notifying again this time"}")
        if (!first) return null
        sp.edit().putBoolean(KEY, true).apply()
        return tr("The app's external data folder (Android/data/com.taocrypt.micmask) can't be written, so some features may fail. Delete that folder with a file manager or root, then restart the app")
    }
}
