package com.taocrypt.micmask

import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption.ATOMIC_MOVE
import java.nio.file.StandardCopyOption.REPLACE_EXISTING

/** A committed pair can finish installing after process death. Both weights exist before publication starts. */
internal object PthInstall {
    val suffixes = listOf("_stream_qdq.onnx", "_stream_b50_qdq.onnx")
    private val voiceId = Regex("[\\p{L}\\p{N}_-]+")
    private val active = java.util.concurrent.ConcurrentHashMap<Pair<String, String>, java.util.concurrent.FutureTask<String>>()
    private val conversion = Any()
    private val staleLock = Any()

    fun convertOnce(uri: String, name: String, work: () -> String): String {
        val key = uri to name
        val task = java.util.concurrent.FutureTask { synchronized(conversion) { work() } }
        val existing = active.putIfAbsent(key, task)
        if (existing != null) return awaitNativeWork { existing.get() }
        return try { task.run(); awaitNativeWork { task.get() } } finally { active.remove(key, task) }
    }

    @Synchronized fun publish(dir: File, external: File, staged: File, voice: String) {
        require(voiceId.matches(voice) && staged.parentFile == dir)
        require(suffixes.all { File(staged, voice + it).length() > 0 })
        recover(dir, external)
        File(staged, "voice").writeText(voice)
        Files.move(staged.toPath(), File(dir, ".pth-ready").toPath(), ATOMIC_MOVE)
        recover(dir, external)
    }

    @Synchronized fun recover(dir: File, external: File, log: (String) -> Unit = { L.w(it) },
                             del: (java.nio.file.Path) -> Boolean = Files::deleteIfExists) {
        val ready = File(dir, ".pth-ready")
        if (!ready.isDirectory) return
        val marker = File(ready, "voice")
        if (!marker.exists() && ready.list()?.isEmpty() == true) { Files.delete(ready.toPath()); return }
        // Incomplete leftover .pth-ready (left by an alpha.3 failure, files already missing, etc.): log one line, discard wholesale and return normally, do not throw --
        // otherwise recover at publish's start keeps failing, every later voice/timbre import fails, and startup warns every time (alpha.4 real-device logs)
        val voice = if (marker.isFile) runCatching { marker.readText() }.getOrNull() else null
        if (voice == null || !voiceId.matches(voice)) {
            discard(ready, "Voice marker ${if (voice == null) "missing / unreadable" else "invalid ($voice)"}", log); return
        }
        val bad = incomplete(dir, ready, voice)
        if (bad != null) { discard(ready, "voice=$voice missing $bad", log); return }
        for (suffix in suffixes) {
            val name = voice + suffix
            val src = File(ready, name)
            val dst = File(dir, name)
            if (src.isFile) Files.move(src.toPath(), dst.toPath(), ATOMIC_MOVE, REPLACE_EXISTING)
            check(dst.isFile && dst.length() > 0) { "Missing the converted model $name" }
        }
        // The model is already in the internal directory; a same-name stale external copy that cannot be deleted (external-directory ownership messed up, etc., EACCES) logs one line only and does not fail the whole install
        for (suffix in suffixes) dropExternal(dir, external, voice + suffix, "pth install", log, del)
        Files.delete(marker.toPath())
        Files.delete(ready.toPath())
    }

    /**
     * Whether leftover ready is complete; returns missing file names when incomplete (null = complete). Legal states are only: the first few tiers in [suffixes] order already moved into [dir],
     * the rest still in [ready] (process killed mid-recover). A tier missing from both ready and internal, or a later tier gone from ready while an earlier one remains
     * (only one tier left, this install was incomplete to begin with), counts as incomplete and is discarded
     */
    private fun incomplete(dir: File, ready: File, voice: String): String? {
        var moved = true
        for (suffix in suffixes) {
            val name = voice + suffix
            val inReady = File(ready, name).let { it.isFile && it.length() > 0 }
            if (inReady) { moved = false; continue }
            if (!moved) return "$name (missing this tier in ready, the other tier is still in ready)"
            if (!File(dir, name).let { it.isFile && it.length() > 0 }) return "$name (in neither ready nor the internal directory)"
        }
        return null
    }

    /** Discard the whole .pth-ready (including leftover files inside); when undeletable, rename it aside so later publishes can use .pth-ready. Throws only when both fail */
    private fun discard(ready: File, why: String, log: (String) -> Unit) {
        val left = ready.list()?.joinToString(",").orEmpty()
        val gone = ready.deleteRecursively()
        val aside = if (gone) null else File(ready.parentFile, ".pth-stale-${System.nanoTime()}")
        val moved = aside != null && runCatching { Files.move(ready.toPath(), aside.toPath(), ATOMIC_MOVE); true }.getOrDefault(false)
        val tail = if (gone) "" else if (moved) "; directory could not be deleted, renamed to ${aside?.name}" else "; directory could not be deleted or renamed"
        log("pth install: leftover incomplete pending install, discarded ($why; leftover files: ${left.ifEmpty { "none" }})$tail")
        check(gone || moved) { "Leftover pending install cannot be deleted: ${ready.path}" }
    }

    /** Manifest under the internal directory: same-name stale copies still visible externally that could not be deleted (name\tlength\tmtime). Lookups prefer internal files for these names */
    const val STALE = ".ext-stale"

    /**
     * After new files are written into the internal directory [internal], delete same-name stale copies in the external directory [external].
     * Deletion failure (any exception) logs one line only; stale copies that remain visible are recorded in [STALE], afterwards ModelStore lookups skip them and use the internal ones.
     */
    fun dropExternal(internal: File, external: File, name: String, what: String, log: (String) -> Unit = { L.w(it) },
                     del: (java.nio.file.Path) -> Boolean = Files::deleteIfExists) {
        val f = File(external, name)
        val err = try { del(f.toPath()); null } catch (e: Exception) { e }
            ?: return
        log("$what: external old copy cannot be deleted, ignored (the new file in the internal directory takes precedence): ${f.path} (${err.javaClass.simpleName}: ${err.message})")
        val seen = try { f.isFile } catch (_: Exception) { false }
        if (!seen) return
        try {
            synchronized(staleLock) {
                val list = File(internal, STALE)
                val keep = readStale(list).filterKeys { it != name }
                val line = "$name\t${f.length()}\t${f.lastModified()}"
                list.writeText((keep.values + line).joinToString("\n", postfix = "\n"))
            }
        } catch (e: Exception) { log("$what: failed to record the external old copy: ${e.javaClass.simpleName}: ${e.message}") }
    }

    /** File names in external still equal to "the copy that could not be deleted then" (length and mtime unchanged); entries whose external file vanished or was replaced are cleaned up opportunistically */
    fun staleExternal(internal: File, external: File): Set<String> {
        val list = File(internal, STALE)
        if (!list.isFile) return emptySet()
        return try {
            synchronized(staleLock) {
                val all = readStale(list)
                val live = all.filter { (n, line) ->
                    val p = line.split('\t'); val f = File(external, n)
                    p.size == 3 && f.isFile && f.length().toString() == p[1] && f.lastModified().toString() == p[2]
                }
                if (live.size != all.size) {
                    if (live.isEmpty()) list.delete() else list.writeText(live.values.joinToString("\n", postfix = "\n"))
                }
                live.keys
            }
        } catch (_: Exception) { emptySet() }
    }

    private fun readStale(list: File): Map<String, String> =
        if (!list.isFile) emptyMap()
        else list.readLines().filter { it.isNotBlank() }.associateBy { it.substringBefore('\t') }
}
