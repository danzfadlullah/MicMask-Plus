package com.taocrypt.micmask

import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.channels.FileChannel

/**
 * Model loading: first optimize the .onnx and save it separately as .ort (ORT format), afterwards mmap-load it directly.
 * mmap benefit: weights use file-mapped pages directly instead of being read wholly into memory then parsed, so voice/timbre switching and realtime reopening are faster and use less memory.
 * Cache lives in the model directory's .ortcache/, file names carry the original model's size + mtime + ORT version, any change regenerates;
 * mmap load failure auto-deletes the cache and falls back to the original .onnx.
 */
object OrtLoad {
    private const val DIR = ".ortcache"
    // ORT requires both the options and any directly mapped model bytes to outlive their session.
    private class Inputs(val options: OrtSession.SessionOptions, val modelBytes: ByteBuffer?)
    private val keep = java.util.WeakHashMap<OrtSession, Inputs>()

    private fun open(options: OrtSession.SessionOptions, modelBytes: ByteBuffer? = null, create: (OrtSession.SessionOptions) -> OrtSession): OrtSession =
        try {
            create(options).also { session -> synchronized(keep) { keep[session] = Inputs(options, modelBytes) } }
        } catch (t: Throwable) {
            options.close()
            throw t
        }

    internal fun OrtSession.closeOwned() {
        close()
        synchronized(keep) { keep.remove(this) }?.options?.close()
    }

    fun create(env: OrtEnvironment, path: String, mk: () -> OrtSession.SessionOptions) =
        open(mk()) { env.createSession(path, it) }

    private fun ver() = runCatching { OrtEnvironment.getEnvironment().version }.getOrDefault("x").replace(Regex("[^0-9A-Za-z.]"), "")
    private fun cacheOf(f: File) = File(File(f.parentFile, DIR), "${f.name}.${f.length()}.${f.lastModified()}.v${ver()}.ort")

    /** Delete all .ort caches of a model (called when deleting a model, otherwise caches linger occupying space) */
    fun dropCache(f: File) {
        File(f.parentFile, DIR).listFiles()?.filter { it.name.startsWith(f.name + ".") }?.forEach { it.delete() }
    }

    /** mk must return a fresh SessionOptions each time (configuration is added here) */
    fun create(env: OrtEnvironment, f: File, mk: () -> OrtSession.SessionOptions): OrtSession {
        val c = cacheOf(f)
        if (c.isFile && c.length() > 0) {
            val t = System.nanoTime()
            val s = runCatching {
                val buf = RandomAccessFile(c, "r").use { it.channel.map(FileChannel.MapMode.READ_ONLY, 0, it.length()) }
                open(mk(), buf) { options ->
                    options.addConfigEntry("session.use_ort_model_bytes_directly", "1")
                    options.addConfigEntry("session.use_ort_model_bytes_for_initializers", "1")
                    env.createSession(buf, options)
                }
            }.onFailure { L.e("ort cache load failed, deleting and falling back to onnx: ${c.name}", it); c.delete() }.getOrNull()
            if (s != null) { L.i("ort mmap loaded ${f.name} in ${(System.nanoTime() - t) / 1_000_000}ms"); return s }
        }
        // First time: load normally, and save .ort as a side effect
        val t = System.nanoTime()
        val dir = c.parentFile
        val tmp = File(dir, c.name + ".tmp")
        val canSave = runCatching { dir!!.mkdirs(); dir.isDirectory && dir.canWrite() }.getOrDefault(false)
        if (canSave) cleanup(f, dir!!)
        val s = runCatching {
            open(mk()) { options ->
                if (canSave) {
                    options.setOptimizedModelFilePath(tmp.absolutePath)
                    options.addConfigEntry("session.save_model_format", "ORT")
                }
                env.createSession(f.absolutePath, options)
            }
        }.getOrElse {
            tmp.delete()
            // round7 N14: the file itself is corrupt (truncated / not ONNX): no longer misleadingly reports "save failed" and retries, directly report the readable "model file corrupted"
            if (corrupt(it)) { L.e("ort model file corrupted: ${f.name} (${f.length() shr 20}MB)", it); throw IllegalStateException(corruptMsg(f.name), it) }
            // Save failure must not affect use: load again without saving
            L.e("ort save-aside failed, loading ${f.name} directly", it)
            return try {
                create(env, f.absolutePath, mk)
            } catch (e: Throwable) {
                if (corrupt(e)) throw IllegalStateException(corruptMsg(f.name), e)
                throw e
            }
        }
        if (canSave) { if (tmp.isFile && tmp.length() > 0 && tmp.renameTo(c)) L.i("ort cache generated ${c.name} (${c.length() shr 20}MB)") else tmp.delete() }
        L.i("ort first load of ${f.name} took ${(System.nanoTime() - t) / 1_000_000}ms")
        return s
    }

    /** Only a parse failure identifies a corrupt model. An INVALID_GRAPH can be a missing operator. */
    fun corrupt(t: Throwable): Boolean = generateSequence(t) { it.cause }.any { e ->
        val m = e.message.orEmpty(); m.contains("INVALID_PROTOBUF") || m.contains("Protobuf parsing failed") }
    /** Unified corruption prompt (the app side identifies file names by the "model file corrupted:" prefix) */
    fun corruptMsg(name: String) = "Model file corrupted: $name, please delete it and re-download from the model repo"

    /** Delete this model's old caches, and caches whose original model no longer exists */
    private fun cleanup(f: File, dir: File) = runCatching {
        val keepName = cacheOf(f).name
        dir.listFiles()?.forEach { x ->
            val base = x.name.substringBefore(".onnx.", "")
            val stale = base.isEmpty() || !File(f.parentFile, "$base.onnx").exists() || (x.name.startsWith(f.name + ".") && x.name != keepName)
            if (stale) x.delete()
        }
    }

    /** Total cache footprint (bytes), for the Settings page display/cleanup */
    fun size(modelDir: File) = File(modelDir, DIR).listFiles()?.sumOf { it.length() } ?: 0L
    fun clear(modelDir: File) = File(modelDir, DIR).deleteRecursively()
}
