package com.taocrypt.micmask.backup

import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Core packing / unpacking for the configuration backup package (local zip). Pure JVM, no Android dependency (and no org.json, which is a stub in unit tests); see BackupCodecTest.
 *
 * ## Package structure (formatVersion = 1)
 *
 * ```
 * manifest.json                 Format version, app version, creation time, contents list
 * prefs/<name>.json             One SharedPreferences file: {"key":{"t":"s|i|l|f|b|ss","v":value}},
 *                               scalar v is always stored as a string (Long / Float round-trip exactly), ss stores a string set
 * files/<root>/<relative path>  User content directories; only roots in [ROOTS] are recognized
 * ```
 *
 * ## What is backed up, and what is not
 * "All user-customized content, excluding models": all keys in the three preference files [PREF_FILES] except those excluded by [keepPrefKey] (keys added by newer versions are backed up by default),
 * plus user-added / entered files in the three directories in [ROOTS]. Models, weights, logs, crashes, output, recordings, manual caches, plugins, and various caches are never included.
 *
 * On restore: unknown fields in the manifest, unknown prefs files / zip entries are ignored; entry paths are checked for traversal ([safeEntry]).
 */
object BackupCodec {
    const val FORMAT = "micmask-backup"
    const val FORMAT_VERSION = 1
    const val MANIFEST = "manifest.json"

    /** Backed-up SharedPreferences files: micmask = main configuration (Prefs.main), live = real-time voice conversion, ui = appearance / language / collapsed state */
    val PREF_FILES = listOf("micmask", "live", "ui")

    /** Backed-up user content directories (in zip: files/<root>/…): sounds = sound effects / voice packs, voiceprint = voiceprint enrollment, tts_library = TTS favorite clips */
    val ROOTS = listOf("sounds", "voiceprint", "tts_library")

    /** Keys not backed up (applies to all prefs files); each is runtime state / a device identifier / a cache / a migration marker — see [EXCLUDED_KEY_REASONS] for reasons */
    val EXCLUDED_KEY_REASONS: Map<String, String> = linkedMapOf(
        "_migrated" to "Migration marker from the old atri_vc → micmask config; maintained by the target device itself",
        "routeMigrated" to "Hard route-migration marker; maintained by the target device itself",
        "cal_epoch" to "Speed-test benchmark migration marker; maintained by the target device itself",
        "consent_v" to "Version of the privacy / statistics consent dialog; the user should re-confirm on every installation",
        "show_slots" to "Announcement slot runtime state",
        "slot_seen" to "Announcement exposure dedup (per day)",
        "slot_dismiss_ids" to "Records of announcements dismissed that day",
        "sponsors_json" to "Sponsor wall network cache",
        "gh_stars" to "GitHub star count network cache",
        "upd_mirror_cache" to "Update mirror speed-test / list cache",
        "sfx_builtin_done" to "Built-in sound effect install progress (the built-in effects themselves are not packaged; the target device installs them itself)",
        "sfx_builtin_ver" to "Built-in sound effect version (same as above)",
        "self_ok" to "Injection service self-check result; device / installation related",
        "shell_noroute" to "This device's remembered verdict that \"shell has no audio route permission\"; device related",
        "shizuku_compat" to "This device's remembered verdict on the third-party Shizuku-compatible version; device related",
        "link_dev_id" to "Transsion device ID (device identifier); two devices with the same ID will conflict",
        "ts_ok" to "Tailscale plugin ready marker (the plugin is not packaged)",
        "ts_on" to "Tailscale run switch (the plugin is not packaged; if enabled but the plugin is missing, code turns it off automatically)",
        "float_x" to "Screen pixel coordinates of the old floating play button; may fall off-screen after changing device / resolution",
        "float_y" to "Same as above",
        "lf_x" to "Screen pixel coordinates of the live floating window; may fall off-screen after changing device (edge-dock direction lf_right is backed up as usual)",
        "lf_y" to "Same as above",
    )

    /** Excluded key prefixes */
    val EXCLUDED_PREFIX_REASONS: Map<String, String> = linkedMapOf(
        "bench_" to "Per-voice speed-test / performance result summaries; they vary by model, voice, and version and would mislead after switching devices",
        "slot_dismiss_" to "Legacy announcement dismissal records",
    )

    /** Whether the given key in the given prefs file is included in the backup / may be written back from a backup */
    fun keepPrefKey(file: String, key: String): Boolean {
        if (file !in PREF_FILES) return false
        if (key.isEmpty() || key in EXCLUDED_KEY_REASONS) return false
        return EXCLUDED_PREFIX_REASONS.keys.none { key.startsWith(it) }
    }

    /** Model / weight file extensions: excluded even if mistakenly placed in a user directory (voiceprint.bin is voiceprint data, not excluded by .bin) */
    val MODEL_EXT = setOf("onnx", "pth", "pt", "ckpt", "index", "alk", "safetensors", "tflite", "mnn", "so", "data", "qnn", "dlc")

    /** The 9 preset sound effects shipped with the app (SoundBoard.ORDER, sounds/<effect packs>/<name>.pcm): installed by the target device at startup, never included, and not deleted on restore */
    val BUILTIN_SFX = com.taocrypt.micmask.SoundBoard.PRESET_NAMES.toSet()

    /** Whether the file at relative path [rel] (separated by /) under a root directory is user content */
    fun keepFile(root: String, rel: String): Boolean {
        if (root !in ROOTS || !safeRel(rel)) return false
        val name = rel.substringAfterLast('/')
        val ext = name.substringAfterLast('.', "").lowercase()
        if (ext in MODEL_EXT) return false
        if (name.endsWith(".tmp") || name.endsWith(".part")) return false
        if (root == "sounds" && rel.substringBefore('/') == com.taocrypt.micmask.SoundBoard.PACK_FX && rel.count { it == '/' } == 1 &&
            ext == "pcm" && name.removeSuffix(".pcm") in BUILTIN_SFX) return false
        return true
    }

    /** Whether a relative path is safe: non-empty, no absolute path / drive letter / backslash / control characters, and no empty segment, ".", or ".." */
    fun safeRel(rel: String): Boolean {
        if (rel.isEmpty() || rel.length > 512 || rel.startsWith("/") || rel.contains('\\') || rel.contains(':')) return false
        if (rel.any { it < ' ' || it == '\u007f' }) return false
        return rel.split('/').all { it.isNotEmpty() && it != "." && it != ".." }
    }

    /** zip entry classification; unsafe or unrecognized entries return null (ignored / rejected on unpack) */
    sealed class Entry {
        object ManifestFile : Entry()
        data class Prefs(val file: String) : Entry()
        data class Data(val root: String, val rel: String) : Entry()
    }

    /** Entry name → classification; path traversal (../, absolute paths, backslashes, drive letters) always returns null */
    fun safeEntry(name: String): Entry? {
        if (!safeRel(name)) return null
        if (name == MANIFEST) return Entry.ManifestFile
        if (name.startsWith("prefs/")) {
            val f = name.removePrefix("prefs/")
            if (f.contains('/') || !f.endsWith(".json")) return null
            return f.removeSuffix(".json").takeIf { it in PREF_FILES }?.let { Entry.Prefs(it) }
        }
        if (name.startsWith("files/")) {
            val r = name.removePrefix("files/")
            val root = r.substringBefore('/', "")
            val rel = r.substringAfter('/', "")
            if (root !in ROOTS || rel.isEmpty()) return null
            return Entry.Data(root, rel)
        }
        return null
    }

    // ---------------------------------------------------------------- Data structures

    class FileItem(val root: String, val rel: String, val file: File)

    class RootInfo(val files: Int, val bytes: Long)

    class Manifest(
        val formatVersion: Int,
        val appVersionName: String,
        val appVersionCode: Long,
        val createdAtMs: Long,
        val createdAt: String,
        /** prefs file name → key count */
        val prefs: Map<String, Int>,
        /** Root directory → file count / byte count; roots listed here are fully overwritten on restore (even with 0 files) */
        val roots: Map<String, RootInfo>,
        /** Summary counts: userPresets / repos / voiceAliases … */
        val counts: Map<String, Int>,
    )

    /** Packing: prefs are filtered by [keepPrefKey] first, files by [keepFile]. Returns the manifest written inside */
    fun pack(
        out: OutputStream,
        appVersionName: String,
        appVersionCode: Long,
        createdAtMs: Long,
        createdAt: String,
        prefs: Map<String, Map<String, Any?>>,
        files: List<FileItem>,
        rootsScanned: Collection<String> = ROOTS,
    ): Manifest {
        val kept = PREF_FILES.filter { it in prefs }.associateWith { f -> filterPrefs(f, prefs.getValue(f)) }
        val items = files.filter { it.file.isFile && keepFile(it.root, it.rel) }
        val roots = linkedMapOf<String, RootInfo>()
        for (r in ROOTS) if (r in rootsScanned) {
            val l = items.filter { it.root == r }
            roots[r] = RootInfo(l.size, l.sumOf { it.file.length() })
        }
        val m = Manifest(FORMAT_VERSION, appVersionName, appVersionCode, createdAtMs, createdAt,
            kept.mapValues { it.value.size }, roots, summaryCounts(kept))
        ZipOutputStream(out.buffered()).use { z ->
            z.putNextEntry(ZipEntry(MANIFEST)); z.write(manifestJson(m).toByteArray()); z.closeEntry()
            for ((f, map) in kept) {
                z.putNextEntry(ZipEntry("prefs/$f.json")); z.write(prefsJson(map).toByteArray()); z.closeEntry()
            }
            for (it in items) {
                z.putNextEntry(ZipEntry("files/${it.root}/${it.rel}"))
                it.file.inputStream().use { i -> i.copyTo(z) }
                z.closeEntry()
            }
        }
        return m
    }

    fun filterPrefs(file: String, all: Map<String, Any?>): Map<String, Any> {
        val o = sortedMapOf<String, Any>()
        for ((k, v) in all) if (v != null && keepPrefKey(file, k) && typeOf(v) != null) o[k] = v
        return o
    }

    private fun typeOf(v: Any): String? = when (v) {
        is String -> "s"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is Boolean -> "b"
        is Set<*> -> if (v.all { it is String }) "ss" else null
        else -> null
    }

    /** Summary counts (shown to the user when confirming a restore) */
    fun summaryCounts(prefs: Map<String, Map<String, Any>>): Map<String, Int> {
        val main = prefs["micmask"].orEmpty()
        val live = prefs["live"].orEmpty()
        fun arrLen(s: Any?): Int = (s as? String)?.let { runCatching { (MiniJson.parse(it) as? List<*>)?.size }.getOrNull() } ?: 0
        val presets = main.filterKeys { it.startsWith("user_presets_") }.values.sumOf { arrLen(it) }
        val repos = (main["repos"]?.let { arrLen(it) }) ?: 0
        val aliases = (main.keys + live.keys).count { it.startsWith("alias_") }
        return linkedMapOf("userPresets" to presets, "repos" to repos, "voiceAliases" to aliases)
    }

    // ---------------------------------------------------------------- Unpacking

    class Limits(val maxEntries: Int = 20_000, val maxEntryBytes: Long = 1L shl 30, val maxTotalBytes: Long = 4L shl 30, val maxSmallBytes: Int = 8 shl 20)

    class Unpacked(
        val manifest: Manifest,
        /** prefs file → filtered key-values (types restored) */
        val prefs: Map<String, Map<String, Any>>,
        /** Files unpacked to staging/<root>/…, as root → relative path list */
        val files: Map<String, List<String>>,
        /** Number of ignored entries (unrecognized / unsafe / filtered out) */
        val ignored: Int,
        val staging: File,
    )

    class BadBackup(msg: String) : Exception(msg)

    /**
     * Unpack into [staging] (the caller supplies an empty directory). A missing / malformed manifest throws [BadBackup];
     * a path-traversal entry rejects the whole package (a tampered package is untrusted).
     */
    fun unpack(input: InputStream, staging: File, limits: Limits = Limits()): Unpacked {
        staging.mkdirs()
        val base = staging.canonicalFile
        var manifestText: String? = null
        val prefsText = HashMap<String, String>()
        val files = linkedMapOf<String, MutableList<String>>()
        var ignored = 0; var count = 0; var total = 0L
        ZipInputStream(input.buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (++count > limits.maxEntries) throw BadBackup("too many entries")
                if (e.isDirectory) { z.closeEntry(); continue }
                val name = e.name
                val kind = safeEntry(name)
                if (kind == null) {
                    if (name.split('/', '\\').any { it == ".." } || name.startsWith("/") || name.startsWith("\\") || Regex("^[A-Za-z]:").containsMatchIn(name))
                        throw BadBackup("unsafe entry: $name")
                    ignored++; z.closeEntry(); continue
                }
                when (kind) {
                    is Entry.ManifestFile -> manifestText = String(readSmall(z, limits.maxSmallBytes), Charsets.UTF_8)
                    is Entry.Prefs -> prefsText[kind.file] = String(readSmall(z, limits.maxSmallBytes), Charsets.UTF_8)
                    is Entry.Data -> {
                        if (!keepFile(kind.root, kind.rel)) { ignored++; z.closeEntry(); continue }
                        val dst = File(base, "${kind.root}/${kind.rel}").canonicalFile
                        if (!dst.path.startsWith(base.path + File.separator)) throw BadBackup("unsafe entry: $name")
                        dst.parentFile?.mkdirs()
                        var n = 0L
                        dst.outputStream().use { o ->
                            val buf = ByteArray(64 * 1024)
                            while (true) {
                                val k = z.read(buf); if (k < 0) break
                                n += k; total += k
                                if (n > limits.maxEntryBytes || total > limits.maxTotalBytes) throw BadBackup("too large")
                                o.write(buf, 0, k)
                            }
                        }
                        files.getOrPut(kind.root) { mutableListOf() } += kind.rel
                    }
                }
                z.closeEntry()
            }
        }
        val m = parseManifest(manifestText ?: throw BadBackup("no manifest"))
        val prefs = linkedMapOf<String, Map<String, Any>>()
        for (f in PREF_FILES) prefsText[f]?.let { t -> prefs[f] = parsePrefs(f, t) }
        return Unpacked(m, prefs, files, ignored, staging)
    }

    private fun readSmall(i: InputStream, max: Int): ByteArray {
        val o = java.io.ByteArrayOutputStream()
        val buf = ByteArray(16 * 1024)
        while (true) {
            val k = i.read(buf); if (k < 0) break
            o.write(buf, 0, k)
            if (o.size() > max) throw BadBackup("entry too large")
        }
        return o.toByteArray()
    }

    // ---------------------------------------------------------------- JSON

    fun prefsJson(map: Map<String, Any>): String {
        val o = linkedMapOf<String, Any?>()
        for ((k, v) in map) {
            val t = typeOf(v) ?: continue
            o[k] = linkedMapOf("t" to t, "v" to if (v is Set<*>) v.map { it as String }.sorted() else v.toString())
        }
        return MiniJson.write(o)
    }

    /** Read prefs back; keys with an unrecognized type / unparseable value are ignored (no crash), then filtered by [keepPrefKey] */
    fun parsePrefs(file: String, text: String): Map<String, Any> {
        val root = MiniJson.parse(text) as? Map<*, *> ?: throw BadBackup("bad prefs $file")
        val o = linkedMapOf<String, Any>()
        for ((k0, e0) in root) {
            val k = k0 as? String ?: continue
            if (!keepPrefKey(file, k)) continue
            val e = e0 as? Map<*, *> ?: continue
            val v = e["v"]
            val value: Any? = when (e["t"]) {
                "s" -> v as? String
                "i" -> (v as? String)?.toIntOrNull()
                "l" -> (v as? String)?.toLongOrNull()
                "f" -> (v as? String)?.toFloatOrNull()
                "b" -> (v as? String)?.toBooleanStrictOrNull()
                "ss" -> (v as? List<*>)?.takeIf { l -> l.all { it is String } }?.map { it as String }?.toSet()
                else -> null
            }
            if (value != null) o[k] = value
        }
        return o
    }

    fun manifestJson(m: Manifest): String = MiniJson.write(linkedMapOf(
        "format" to FORMAT,
        "formatVersion" to m.formatVersion,
        "appVersionName" to m.appVersionName,
        "appVersionCode" to m.appVersionCode,
        "createdAt" to m.createdAt,
        "createdAtMs" to m.createdAtMs,
        "prefs" to m.prefs,
        "roots" to m.roots.mapValues { linkedMapOf("files" to it.value.files, "bytes" to it.value.bytes) },
        "counts" to m.counts,
        "excludes" to listOf("models", "voice/model weights", "logs", "crash", "output", "recordings", "clips", "manual", "plugins", "caches"),
    ))

    fun parseManifest(text: String): Manifest {
        val o = runCatching { MiniJson.parse(text) }.getOrNull() as? Map<*, *> ?: throw BadBackup("bad manifest")
        if (o["format"] != FORMAT) throw BadBackup("not a MicMask backup")
        val fv = (o["formatVersion"] as? Number)?.toInt() ?: throw BadBackup("bad manifest")
        fun num(k: String) = (o[k] as? Number)?.toLong() ?: 0L
        val prefs = (o["prefs"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> (k as? String)?.let { kk -> (v as? Number)?.let { kk to it.toInt() } } }.toMap()
        val roots = (o["roots"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) ->
            val r = k as? String ?: return@mapNotNull null
            if (r !in ROOTS) return@mapNotNull null
            val m = v as? Map<*, *> ?: return@mapNotNull null
            r to RootInfo((m["files"] as? Number)?.toInt() ?: 0, (m["bytes"] as? Number)?.toLong() ?: 0L)
        }.toMap()
        val counts = (o["counts"] as? Map<*, *>).orEmpty().mapNotNull { (k, v) -> (k as? String)?.let { kk -> (v as? Number)?.let { kk to it.toInt() } } }.toMap()
        return Manifest(fv, o["appVersionName"] as? String ?: "?", num("appVersionCode"), num("createdAtMs"), o["createdAt"] as? String ?: "", prefs, roots, counts)
    }
}

/** Just-good-enough JSON read/write (objects / arrays / strings / numbers / booleans / null) for backup packages; no org.json dependency, runnable in unit tests */
object MiniJson {
    fun write(v: Any?): String = StringBuilder().also { w(it, v) }.toString()

    private fun w(sb: StringBuilder, v: Any?) {
        when (v) {
            null -> sb.append("null")
            is String -> str(sb, v)
            is Boolean -> sb.append(v)
            is Int, is Long -> sb.append(v)
            is Number -> { val d = v.toDouble(); if (d.isNaN() || d.isInfinite()) str(sb, v.toString()) else sb.append(v) }
            is Map<*, *> -> { sb.append('{'); var first = true
                for ((k, x) in v) { if (!first) sb.append(','); first = false; str(sb, k.toString()); sb.append(':'); w(sb, x) }
                sb.append('}') }
            is Iterable<*> -> { sb.append('['); var first = true
                for (x in v) { if (!first) sb.append(','); first = false; w(sb, x) }
                sb.append(']') }
            else -> str(sb, v.toString())
        }
    }

    private fun str(sb: StringBuilder, s: String) {
        sb.append('"')
        for (c in s) when (c) {
            '"' -> sb.append("\\\""); '\\' -> sb.append("\\\\"); '\n' -> sb.append("\\n"); '\r' -> sb.append("\\r"); '\t' -> sb.append("\\t")
            else -> if (c < ' ' || c == '\u2028' || c == '\u2029') sb.append("\\u%04x".format(c.code)) else sb.append(c)
        }
        sb.append('"')
    }

    fun parse(s: String): Any? {
        val p = P(s); p.ws(); val v = p.value(0); p.ws()
        if (p.i != s.length) throw IllegalArgumentException("trailing data at ${p.i}")
        return v
    }

    private class P(val s: String) {
        var i = 0
        fun ws() { while (i < s.length && s[i].isWhitespace()) i++ }
        fun err(): Nothing = throw IllegalArgumentException("bad json at $i")
        fun value(depth: Int): Any? {
            if (depth > 64) err()
            if (i >= s.length) err()
            return when (s[i]) {
                '{' -> { i++; val m = linkedMapOf<String, Any?>(); ws()
                    if (i < s.length && s[i] == '}') { i++; return m }
                    while (true) { ws(); if (i >= s.length || s[i] != '"') err(); val k = string(); ws()
                        if (i >= s.length || s[i] != ':') err(); i++; ws(); m[k] = value(depth + 1); ws()
                        if (i >= s.length) err(); if (s[i] == ',') { i++; continue }; if (s[i] == '}') { i++; return m }; err() } }
                '[' -> { i++; val l = ArrayList<Any?>(); ws()
                    if (i < s.length && s[i] == ']') { i++; return l }
                    while (true) { ws(); l += value(depth + 1); ws()
                        if (i >= s.length) err(); if (s[i] == ',') { i++; continue }; if (s[i] == ']') { i++; return l }; err() } }
                '"' -> string()
                't' -> lit("true", true); 'f' -> lit("false", false); 'n' -> lit("null", null)
                else -> number()
            }
        }
        fun lit(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) err(); i += w.length; return v }
        fun number(): Number {
            val st = i
            while (i < s.length && (s[i].isDigit() || s[i] in "+-.eE")) i++
            val t = s.substring(st, i); if (t.isEmpty()) err()
            return if (t.any { it in ".eE" }) t.toDouble() else t.toLongOrNull() ?: t.toDouble()
        }
        fun string(): String {
            i++; val sb = StringBuilder()
            while (true) {
                if (i >= s.length) err()
                val c = s[i++]
                when (c) {
                    '"' -> return sb.toString()
                    '\\' -> { if (i >= s.length) err(); when (val e = s[i++]) {
                        'n' -> sb.append('\n'); 't' -> sb.append('\t'); 'r' -> sb.append('\r'); 'b' -> sb.append('\b'); 'f' -> sb.append('\u000c')
                        'u' -> { if (i + 4 > s.length) err(); sb.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> sb.append(e) } }
                    else -> sb.append(c)
                }
            }
        }
    }
}
