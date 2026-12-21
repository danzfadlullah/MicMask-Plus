package com.taocrypt.micmask.backup

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.taocrypt.micmask.BuildConfig
import com.taocrypt.micmask.L
import com.taocrypt.micmask.SoundBoard
import com.taocrypt.micmask.TtsLibrary
import com.taocrypt.micmask.tr
import java.io.File

/**
 * Android side of Settings → "Backup & Restore": collect / write back SharedPreferences and user content directories, read/write the SAF-selected file.
 * Packing / unpacking, key filtering, and path-traversal checks live in the pure functions in [BackupCodec] (covered by unit tests). Fully local, no network.
 *
 * Logs record only counts, byte sizes, and version numbers — never key values, file names, or other content.
 */
object BackupManager {

    /** Default file name: MicMask-Backup-yyyyMMdd-HHmm.zip (tr() supplies the localized prefix) */
    fun defaultName(now: Long = System.currentTimeMillis()): String =
        tr("MicMask-Backup") + "-" + java.text.SimpleDateFormat("yyyyMMdd-HHmm", java.util.Locale.US).format(java.util.Date(now)) + ".zip"

    /** User content root → local directory on this device */
    fun rootDir(ctx: Context, root: String): File? = when (root) {
        "sounds" -> SoundBoard.dir(ctx)
        "voiceprint" -> File(ctx.filesDir, "voiceprint")
        "tts_library" -> TtsLibrary.dir(ctx)
        else -> null
    }

    private fun listRoot(dir: File): List<Pair<String, File>> {
        if (!dir.isDirectory) return emptyList()
        val base = dir.canonicalFile
        return base.walkTopDown().filter { it.isFile }.mapNotNull { f ->
            val rel = f.canonicalFile.path.removePrefix(base.path + File.separator)
            if (rel == f.canonicalFile.path) null else rel.replace(File.separatorChar, '/') to f
        }.toList()
    }

    class Done(val manifest: BackupCodec.Manifest, val bytes: Long)

    /** Back up to a SAF file (blocking; call on an IO thread). Throws on failure */
    fun backup(ctx: Context, uri: Uri): Done {
        val t0 = System.currentTimeMillis()
        val prefs = BackupCodec.PREF_FILES.associateWith { ctx.getSharedPreferences(it, 0).all }
        val files = BackupCodec.ROOTS.flatMap { r ->
            val d = rootDir(ctx, r) ?: return@flatMap emptyList()
            listRoot(d).map { (rel, f) -> BackupCodec.FileItem(r, rel, f) }
        }
        val created = java.text.SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ssXXX", java.util.Locale.US).format(java.util.Date(t0))
        val counter = CountingOut((runCatching { ctx.contentResolver.openOutputStream(uri, "wt") }.getOrNull() ?: ctx.contentResolver.openOutputStream(uri))
            ?: throw java.io.IOException("openOutputStream null"))   // some document providers do not support the "wt" (truncate) mode
        val m = counter.use { o ->
            BackupCodec.pack(o, BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE.toLong(), t0, created, prefs, files)
        }
        L.i("Backup & Restore: backup complete config keys=${m.prefs.values.sum()} files=${m.roots.values.sumOf { it.files }} package size=${counter.n}B elapsed=${System.currentTimeMillis() - t0}ms")
        return Done(m, counter.n)
    }

    private class CountingOut(val o: java.io.OutputStream) : java.io.FilterOutputStream(o) {
        var n = 0L
        override fun write(b: Int) { o.write(b); n++ }
        override fun write(b: ByteArray, off: Int, len: Int) { o.write(b, off, len); n += len }
    }

    private fun stagingDir(ctx: Context) = File(ctx.cacheDir, "backup-restore")

    /** Read a backup file: unpack into the staging directory in cache and validate (blocking). Throws on failure ([BackupCodec.BadBackup] = not a backup / corrupted backup) */
    fun inspect(ctx: Context, uri: Uri): BackupCodec.Unpacked {
        val st = stagingDir(ctx); st.deleteRecursively(); st.mkdirs()
        try {
            val u = (ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException("openInputStream null")).use { BackupCodec.unpack(it, st) }
            L.i("Backup & Restore: read backup format v${u.manifest.formatVersion} from ${u.manifest.appVersionName}(${u.manifest.appVersionCode}) config keys=${u.prefs.values.sumOf { it.size }} files=${u.files.values.sumOf { it.size }} ignored entries=${u.ignored}")
            return u
        } catch (e: Throwable) { st.deleteRecursively(); throw e }
    }

    fun discard(ctx: Context) { stagingDir(ctx).deleteRecursively() }

    /** The backup comes from a newer version than this device */
    fun fromNewer(m: BackupCodec.Manifest) = m.appVersionCode > BuildConfig.VERSION_CODE.toLong() || m.formatVersion > BackupCodec.FORMAT_VERSION

    /**
     * Overwrite (blocking):
     *  - prefs: for files present in the backup, first delete all "backed-up keys" in the local file, then write the backup's keys; excluded keys (device identifiers, etc.) keep local values.
     *    Keys that already exist locally with a different type are skipped (prevents ClassCastException on read).
     *  - directories: roots listed in the manifest are fully overwritten: delete local user files under that root (excluded items such as preset sound effects are kept), then copy the staged files.
     */
    fun apply(ctx: Context, u: BackupCodec.Unpacked) {
        val t0 = System.currentTimeMillis()
        var keys = 0; var skipped = 0
        for ((name, map) in u.prefs) {
            val sp = ctx.getSharedPreferences(name, 0)
            val cur = sp.all
            val e = sp.edit()
            for (k in cur.keys) if (BackupCodec.keepPrefKey(name, k)) e.remove(k)
            for ((k, v) in map) {
                val old = cur[k]
                if (old != null && !sameType(old, v)) { skipped++; continue }
                when (v) {
                    is String -> e.putString(k, v); is Int -> e.putInt(k, v); is Long -> e.putLong(k, v)
                    is Float -> e.putFloat(k, v); is Boolean -> e.putBoolean(k, v)
                    is Set<*> -> e.putStringSet(k, v.filterIsInstance<String>().toSet())
                    else -> { skipped++; continue }
                }
                keys++
            }
            if (!e.commit()) throw java.io.IOException("prefs commit failed: $name")
        }
        var files = 0
        val roots = (u.manifest.roots.keys + u.files.keys).filter { it in BackupCodec.ROOTS }.distinct()
        for (r in roots) {
            val dst = rootDir(ctx, r) ?: continue
            dst.mkdirs()
            for ((rel, f) in listRoot(dst)) if (BackupCodec.keepFile(r, rel)) f.delete()
            val src = File(u.staging, r)
            for (rel in u.files[r].orEmpty()) {
                val s = File(src, rel); val d = File(dst, rel)
                if (!d.canonicalPath.startsWith(dst.canonicalPath + File.separator)) continue
                d.parentFile?.mkdirs()
                s.copyTo(d, overwrite = true); files++
            }
            // Remove subdirectories left empty by deletions (e.g. a sound-effect group)
            dst.walkBottomUp().filter { it != dst && it.isDirectory && it.list()?.isEmpty() == true }.forEach { it.delete() }
        }
        discard(ctx)
        L.i("Backup & Restore: restore complete config keys=$keys skipped=$skipped files=$files elapsed=${System.currentTimeMillis() - t0}ms")
    }

    private fun sameType(a: Any, b: Any): Boolean = when (a) {
        is String -> b is String; is Int -> b is Int; is Long -> b is Long; is Float -> b is Float
        is Boolean -> b is Boolean; is Set<*> -> b is Set<*>; else -> false
    }

    /** Restart after restore: kill this app's other processes (:ts, etc.), reopen the main screen, then exit the current process so all settings are re-read from disk */
    fun restart(ctx: Context) {
        L.i("Backup & Restore: restarting App")
        val app = ctx.applicationContext
        runCatching {
            app.getSystemService(ActivityManager::class.java)?.runningAppProcesses?.forEach { p ->
                if (p.pid != android.os.Process.myPid() && p.uid == android.os.Process.myUid()) android.os.Process.killProcess(p.pid)
            }
        }
        runCatching {
            val launch = app.packageManager.getLaunchIntentForPackage(app.packageName)?.component
            if (launch != null) app.startActivity(Intent.makeRestartActivityTask(launch))
        }.onFailure { L.w("Backup & Restore: failed to reopen main screen: ${it.message}") }
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
            android.os.Process.killProcess(android.os.Process.myPid())
            Runtime.getRuntime().exit(0)
        }, 300)
    }
}
