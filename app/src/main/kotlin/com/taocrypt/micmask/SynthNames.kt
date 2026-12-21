package com.taocrypt.micmask

import java.io.File

/**
 * "Canonical names" for the real-time synthesizer (the unified file name the App hands to the injection process; the injection process does not care which voice it is).
 *
 * Since 2.1.4-alpha.9 the canonical prefix is micmask: micmask_stream_{qdq,b50_qdq,fp32,d8,compat}.onnx, micmask_stream_index.bin.
 * Before that it reused atri48_stream_* (same as the default voice id atri48). The two are now separate:
 *  - [CANON]: used only for names between the App and the injection process and for file names in the injection-process directory;
 *  - the default voice id stays atri48 ([ModelStore.DEFAULT_VOICE]), and the default voice's files on the phone stay named atri48_stream_*.onnx, unrenamed.
 * Leftover atri48_stream_* files from old versions in the injection-process directory are cleaned by [pruneLegacy] (the App's model directory does not go through here and is unaffected).
 * Pure java.io, no Android dependency (tested directly by JVM tests).
 */
object SynthNames {
    /** Canonical-name prefix */
    const val CANON = "micmask"
    /** Legacy canonical prefix (<= 2.1.4-alpha.8), used only to clean up / migrate old files in the injection-process directory */
    const val LEGACY = "atri48"
    private const val STREAM = "_stream"

    /** Whether this is a (new) canonical-name synthesizer / index */
    fun isCanon(name: String) = name.startsWith(CANON + STREAM)

    /** Canonical name -> a voice's file name on the phone (micmask_stream_qdq.onnx + voice abc -> abc_stream_qdq.onnx) */
    fun voiceFile(voice: String, canonical: String) =
        if (isCanon(canonical)) voice + canonical.removePrefix(CANON) else canonical

    /** Voice file name (with voice id [voice] already split out) -> canonical name */
    fun canonOf(file: String, voice: String) = CANON + file.removePrefix(voice)

    /** New canonical name -> legacy canonical name (for benchmark-config migration and finding old files); returns input unchanged if not a canonical name */
    fun legacyName(name: String) = if (isCanon(name)) LEGACY + name.removePrefix(CANON) else name

    /** Legacy canonical name -> new canonical name; returns input unchanged if not a legacy canonical name */
    fun fromLegacy(name: String) = if (LEGACY_FILE.matches(name)) CANON + name.removePrefix(LEGACY) else name

    /** Legacy canonical-name model files in the injection-process directory (including .part leftovers from interrupted copies) */
    val LEGACY_FILE = Regex("^" + LEGACY + "_stream(?:(?:_b50)?_(?:qdq|fp32|d8|compat)\\.onnx|_index\\.bin)(?:\\.part)?$")
    /** Cache-directory entries belonging to legacy canonical-name models: .ortcache/<file>.<size>...ort, .voccache/<name without extension>__... (incl. NEON splits, Dimensity .mtk / Snapdragon .qnn compiled caches, .running markers) */
    private val LEGACY_CACHE = Regex("^" + LEGACY + "_stream(?:_b50)?_(?:qdq|fp32|d8|compat)(?:\\.onnx\\.|__).*")
    private val CACHE_DIRS = listOf(".ortcache", ".voccache")

    /**
     * Given a new canonical [name] ([size] bytes) not yet in target directory [dir], but the same directory has a legacy canonical-name file with identical content (synthesizers are grouped by content per directory,
     * same directory + same size = same model) -> just rename and reuse: saves a 40-80 MB copy and keeps the modification time (benchmark-config migration relies on it). Returns whether it renamed.
     */
    fun adoptLegacy(dir: File, name: String, size: Long): Boolean {
        if (!isCanon(name)) return false
        val dst = File(dir, name)
        if (dst.exists()) return false
        val old = File(dir, legacyName(name))
        return old.isFile && old.length() == size && old.renameTo(dst)
    }

    class Pruned(val files: Int, val bytes: Long, val renamed: Int)

    /**
     * Clean legacy canonical-name atri48_stream_* files in the injection-process directory [root] (including all s_* synthesizer directories with their .ortcache / .voccache, plus root-level caches), scanning all voices in one pass:
     *  - legacy-name models in s_* directories: no new-name file in the same directory yet -> rename to the new name and keep (other voices need no re-copy when switched back, and benchmark configs can still migrate); new-name file exists -> delete;
     *  - .part leftovers from interrupted copies, legacy-name files loose in the root -> delete;
     *  - caches of legacy-name models (.ort, NEON splits, Dimensity / Snapdragon compiled caches, names containing the legacy prefix) -> delete all; regenerated under the new name when needed.
     * [inUse] = absolute paths of files in use: those files and their caches are untouched. Idempotent: a second run after cleaning has nothing to do (all zeros).
     */
    fun pruneLegacy(root: File, inUse: Set<String>): Pruned {
        var n = 0; var b = 0L; var mv = 0
        fun kill(f: File) {
            val sz = if (f.isDirectory) f.walkTopDown().filter { it.isFile }.sumOf { it.length() } else f.length()
            if (if (f.isDirectory) f.deleteRecursively() else f.delete()) { n++; b += sz }
        }
        val dirs = listOf(root) + (root.listFiles()?.filter { it.isDirectory && it.name.startsWith("s_") } ?: emptyList())
        for (d in dirs) {
            val legacy = d.listFiles()?.filter { it.isFile && LEGACY_FILE.matches(it.name) }.orEmpty()
            // Keep in-use legacy-name files (should not happen: new App versions only send new names) together with their caches
            val keep = legacy.filter { it.absolutePath in inUse }.map { it.name }
            fun kept(entry: String) = keep.any { k -> entry.startsWith("$k.") || entry.startsWith(k.removeSuffix(".onnx") + "__") }
            for (f in legacy) {
                if (f.absolutePath in inUse) continue
                val dst = File(d, fromLegacy(f.name))
                if (d != root && !f.name.endsWith(".part") && !dst.exists() && f.renameTo(dst)) mv++ else kill(f)
            }
            for (c in CACHE_DIRS) File(d, c).listFiles()?.filter { LEGACY_CACHE.matches(it.name) && !kept(it.name) && it.absolutePath !in inUse }?.forEach(::kill)
        }
        return Pruned(n, b, mv)
    }
}
