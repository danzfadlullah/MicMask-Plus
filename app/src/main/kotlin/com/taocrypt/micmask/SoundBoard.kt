package com.taocrypt.micmask

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileDescriptor
import java.nio.ByteOrder

/**
 * Sound packs: music / sound-effect clips. On import everything is decoded to 48k mono PCM16LE (.pcm),
 * and on playback the file fd is handed to the injection process, mixed into the mic channel after the effects chain.
 * Directory files/sounds/<group>/<name>.pcm; group = pack name (local imports use PACK_LOCAL).
 */
object SoundBoard {
    const val SR = 48000
    const val MAX_SEC = 600
    const val PACK_FX = SfxGroups.FX
    const val PACK_LOCAL = SfxGroups.LOCAL
    /** Built-in pack version: bump by 1 whenever the mp3s in assets/sfx change; newly added clips get installed */
    private const val BUILTIN_VER = 3
    /** Built-in preset sound-effect names (asset file names in assets/sfx), in display order */
    val PRESET_NAMES = listOf("Laugh", "Applause", "Cheer", "Sigh", "Wow", "Ding", "Fail", "DryJoke", "Crow")
    private val ORDER = PRESET_NAMES

    /** Legacy Chinese names from builds before the English-base migration: one-time rename of pack dirs and clip files. */
    private val LEGACY_PACKS = mapOf("效果包" to PACK_FX, "本地" to PACK_LOCAL)
    private val LEGACY_CLIPS = mapOf(
        "大笑" to "Laugh", "鼓掌" to "Applause", "欢呼" to "Cheer", "唏嘘" to "Sigh", "哇哦" to "Wow",
        "叮" to "Ding", "失败" to "Fail", "冷笑话" to "DryJoke", "乌鸦" to "Crow",
    )
    private const val LEGACY_FLAG = "sfx_names_v1"

    /**
     * One-time migration for users upgrading from a Chinese-named install: rename the preset/local pack
     * directories and the nine preset clips, and rewrite stored pack lists (sfx_builtin_done, packsOff).
     * Idempotent (prefs flag), safe to call at startup before reading the sound list.
     */
    fun migrateLegacy(ctx: Context) {
        val sp = Prefs.main(ctx)
        if (sp.getBoolean(LEGACY_FLAG, false)) return
        val changed = runCatching { migrateLegacyDirs(dir(ctx)) }
            .onFailure { L.w("SFX legacy migration failed: ${it.message}") }
            .getOrDefault(false)
        val done = sp.getStringSet("sfx_builtin_done", emptySet())!!.map { LEGACY_CLIPS[it] ?: it }.toSet()
        val off = sp.getString("packsOff", "")!!.split('\n').filter { it.isNotEmpty() }.map { LEGACY_PACKS[it] ?: it }
        sp.edit().putStringSet("sfx_builtin_done", done).putString("packsOff", off.joinToString("\n")).putBoolean(LEGACY_FLAG, true).apply()
        if (changed) L.i("SFX pack/clip names migrated to English")
    }

    /** Pure directory half of [migrateLegacy] (JVM-testable): moves legacy dirs/clips, updates .pack.json. */
    internal fun migrateLegacyDirs(root: File): Boolean {
        var changed = false
        for ((oldName, newName) in LEGACY_PACKS) {
            val oldDir = File(root, oldName)
            if (!oldDir.isDirectory) continue
            val newDir = File(root, newName)
            if (!newDir.exists()) {
                if (oldDir.renameTo(newDir)) changed = true else continue
            } else {
                oldDir.listFiles()?.forEach { f ->
                    val dst = File(newDir, f.name)
                    if (!dst.exists() && f.renameTo(dst)) changed = true
                }
                if (oldDir.delete()) changed = true
            }
            val meta = File(newDir, META)
            if (meta.isFile) runCatching {
                // Plain-text replace instead of org.json so the pure migration stays JVM-testable.
                val txt = meta.readText()
                val updated = Regex("\"group\"\\s*:\\s*\"" + Regex.escape(oldName) + "\"")
                    .replace(txt) { "\"group\":\"" + newName + "\"" }
                if (updated != txt) { meta.writeText(updated); changed = true }
            }
        }
        val fx = File(root, PACK_FX)
        for ((oldClip, newClip) in LEGACY_CLIPS) {
            val src = File(fx, "$oldClip.pcm")
            if (!src.isFile) continue
            val dst = File(fx, "$newClip.pcm")
            if (!dst.exists() && src.renameTo(dst)) changed = true
        }
        return changed
    }

    fun isFx(s: Sound) = s.pack != PACK_LOCAL
    /** Preset sound effects: the 9 bundled with the App, cannot be deleted/renamed (other clips the user adds to the FX_SHOWN group delete normally) */
    fun isPreset(s: Sound) = s.pack == PACK_FX && s.name in ORDER

    /** First launch: decode the streamer-favorite effects in assets/sfx into the FX pack; deleted ones are not restored */
    fun installBuiltins(ctx: Context) {
        migrateLegacy(ctx)
        val sp = Prefs.main(ctx)
        if (sp.getInt("sfx_builtin_ver", 0) >= BUILTIN_VER) return
        val names = runCatching { ctx.assets.list("sfx")?.toList() }.getOrNull().orEmpty().filter { it.endsWith(".mp3") || it.endsWith(".mim3") }
            .sortedBy { ORDER.indexOf(it.substringBeforeLast('.')).let { i -> if (i < 0) 99 else i } }
        val done = sp.getStringSet("sfx_builtin_done", emptySet())!!.toMutableSet()
        for (a in names) {
            val n = a.substringBeforeLast('.')
            // Preset effects cannot be deleted: restore previously deleted ones too (skip if the file is already there)
            if (File(File(dir(ctx), PACK_FX), "$n.pcm").exists()) { done += n; continue }
            runCatching {
                val tmp = File(ctx.cacheDir, "sfx_tmp.mp3")
                ctx.assets.open("sfx/$a").use { i -> tmp.outputStream().use { i.copyTo(it) } }
                importFile(ctx, tmp, PACK_FX, n); tmp.delete()
                done += n
            }.onFailure { L.e("built-in FX pack $a decode failed", it) }
        }
        sp.edit().putStringSet("sfx_builtin_done", done).putInt("sfx_builtin_ver", BUILTIN_VER).apply()
    }

    /** The FX pack accepts only .mim3 */
    fun isMim3(ctx: Context, uri: Uri): Boolean =
        runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }
            .getOrNull()?.lowercase()?.endsWith(".mim3") == true

    // ---------------------------------------------------------------- .mim3 packs
    /**
     * .mim3 = zip: manifest.json at the root + audio files (mostly mp3; ogg/m4a/wav/flac also accepted).
     * manifest.json example:
     * {"format":"mim3","version":1,"group":"<group>","author":"<author>","description":"...","created":"2026-11-19",
     *  "sounds":[{"file":"laugh.mp3","name":"Laugh"}]}
     * group decides the import group; without sounds, clips are imported by their audio file names in the zip.
     * Legacy compat: a non-zip .mim3 is imported as a single mp3 into the FX group.
     */
    data class PackInfo(val group: String, val author: String = "", val description: String = "", val count: Int = 0)
    private val AUDIO_EXT = Regex("\\.(mp3|ogg|m4a|aac|wav|flac|opus)$", RegexOption.IGNORE_CASE)
    private const val META = ".pack.json"

    private fun isZip(f: File) = runCatching { f.inputStream().use { val b = ByteArray(4); it.read(b) == 4 && b[0] == 'P'.code.toByte() && b[1] == 'K'.code.toByte() } }.getOrDefault(false)

    /** Import one .mim3 file (zip or legacy bare mp3); returns the imported clips */
    fun importMim3(ctx: Context, src: File, fallbackName: String): List<Sound> {
        if (!isZip(src)) return listOf(importFile(ctx, src, PACK_FX, fallbackName))
        val work = File(ctx.cacheDir, "mim3_${System.nanoTime()}").also { it.mkdirs() }
        try {
            var manifest: org.json.JSONObject? = null
            val files = HashMap<String, File>()
            var total = 0L
            java.util.zip.ZipInputStream(src.inputStream().buffered()).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    if (e.isDirectory) continue
                    val base = e.name.substringAfterLast('/')
                    if (base.startsWith(".") || e.name.contains("..")) continue
                    if (base.equals("manifest.json", true)) {
                        manifest = org.json.JSONObject(z.readBytes().toString(Charsets.UTF_8).removePrefix("\uFEFF"))
                    } else if (AUDIO_EXT.containsMatchIn(base)) {
                        val f = File(work, "${files.size}_" + safe(base))
                        f.outputStream().use { o -> val b = ByteArray(1 shl 16); while (true) { val n = z.read(b); if (n < 0) break; total += n
                            if (total > 300L shl 20) throw java.io.IOException(tr("Sound pack too large")); o.write(b, 0, n) } }
                        files[base] = f
                    }
                }
            }
            val m = manifest ?: throw IllegalArgumentException(tr("Sound pack is missing manifest.json"))
            if (m.optString("format", "mim3") != "mim3") throw IllegalArgumentException(tr("Not a mim3 manifest"))
            if (m.optInt("version", 1) > 1) throw IllegalArgumentException(tr("Sound pack version is too new, please update MicMask"))
            val group = safe(m.optString("group").ifBlank { m.optString("name").ifBlank { fallbackName } })
            require(group != PACK_LOCAL) { tr("Group name can't be \"Local\"") }
            val list = m.optJSONArray("sounds")
            val pairs = ArrayList<Pair<File, String>>()
            if (list != null && list.length() > 0) {
                for (i in 0 until list.length()) {
                    val o = list.optJSONObject(i) ?: continue
                    val fn = o.optString("file"); val f = files[fn.substringAfterLast('/')] ?: run { L.w("mim3 missing file $fn"); null } ?: continue
                    pairs += f to o.optString("name").ifBlank { fn.substringBeforeLast('.') }
                }
            } else files.forEach { (k, f) -> pairs += f to k.substringBeforeLast('.') }
            require(pairs.isNotEmpty()) { tr("No audio in the sound pack") }
            val out = pairs.mapNotNull { (f, n) -> runCatching { importFile(ctx, f, group, n) }.onFailure { L.e("mim3 decode of $n failed", it) }.getOrNull() }
            require(out.isNotEmpty()) { tr("None of the audio in the sound pack could be decoded") }
            runCatching {
                val meta = org.json.JSONObject().put("group", group).put("author", m.optString("author")).put("description", m.optString("description"))
                    .put("created", m.optString("created")).put("version", m.optInt("version", 1))
                File(File(dir(ctx), group), META).writeText(meta.toString())
            }
            L.i("mim3 import group=$group author=${m.optString("author")} total ${out.size}/${pairs.size}")
            return out
        } finally { work.deleteRecursively() }
    }

    fun importMim3Uri(ctx: Context, uri: Uri): List<Sound> {
        val tmp = File(ctx.cacheDir, "in_${System.nanoTime()}.mim3")
        try {
            ctx.contentResolver.openInputStream(uri)!!.use { i -> tmp.outputStream().use { i.copyTo(it) } }
            return importMim3(ctx, tmp, safe(displayName(ctx, uri)))
        } finally { tmp.delete() }
    }

    /** Group info (author, description); null when there is no manifest file */
    fun packInfo(ctx: Context, group: String): PackInfo? = runCatching {
        val f = File(File(dir(ctx), group), META); if (!f.exists()) return null
        val o = org.json.JSONObject(f.readText())
        PackInfo(group, o.optString("author"), o.optString("description"))
    }.getOrNull()

    data class PackItem(val uri: Uri, val name: String, val ext: String)

    /** Pack the selected audio as-is (no transcoding) into a .mim3 at Download/MicMask/<group>.mim3; returns the path */
    fun buildMim3(ctx: Context, group: String, author: String, desc: String, items: List<PackItem>): String {
        val g = safe(group); require(g != PACK_LOCAL) { tr("Group name can't be \"Local\"") }
        require(items.isNotEmpty()) { tr("Select at least one audio file") }
        val used = HashSet<String>()
        val arr = org.json.JSONArray()
        val entries = items.map { it ->
            var fn = safe(it.name) + "." + it.ext.lowercase(); var k = 2
            while (!used.add(fn.lowercase())) fn = safe(it.name) + " ($k)." + it.ext.lowercase().also { k++ }
            arr.put(org.json.JSONObject().put("file", fn).put("name", safe(it.name)))
            fn to it.uri
        }
        val m = org.json.JSONObject().put("format", "mim3").put("version", 1).put("group", g).put("author", author.trim())
            .put("description", desc.trim()).put("created", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()))
            .put("app", "MicMask " + BuildConfig.VERSION_NAME).put("sounds", arr)
        val name = writeMim3(ctx, g, m, entries.map { (fn, u) -> fn to { z: java.io.OutputStream -> ctx.contentResolver.openInputStream(u)!!.use { it.copyTo(z) }; Unit } })
        L.i("mim3 pack group=$g author=$author total ${entries.size} items → Download/MicMask/$name")
        return tr("Download/MicMask/{0}", name)
    }

    /** Write a .mim3 (zip) to Download/MicMask/; returns the actual file name */
    private fun writeMim3(ctx: Context, g: String, m: org.json.JSONObject, entries: List<Pair<String, (java.io.OutputStream) -> Unit>>): String {
        // round5 lint NewApi: MediaStore.Downloads is API 29
        if (android.os.Build.VERSION.SDK_INT < 29) throw IllegalStateException(tr("Exporting sound packs to Downloads isn't supported on Android 9 and below"))
        var name = "$g.mim3"
        val cv = android.content.ContentValues().apply {
            put(android.provider.MediaStore.Downloads.DISPLAY_NAME, name)
            put(android.provider.MediaStore.Downloads.MIME_TYPE, "application/octet-stream")
            put(android.provider.MediaStore.Downloads.RELATIVE_PATH, android.os.Environment.DIRECTORY_DOWNLOADS + "/MicMask")
        }
        val out = ctx.contentResolver.insert(android.provider.MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv) ?: throw IllegalStateException(tr("Can't create a file in the Download folder"))
        try {
            ctx.contentResolver.openOutputStream(out)!!.use { os ->
                java.util.zip.ZipOutputStream(os).use { z ->
                    z.putNextEntry(java.util.zip.ZipEntry("manifest.json")); z.write(m.toString(1).toByteArray()); z.closeEntry()
                    for ((fn, w) in entries) { z.putNextEntry(java.util.zip.ZipEntry(fn)); w(z); z.closeEntry() }
                }
            }
        } catch (t: Throwable) { runCatching { ctx.contentResolver.delete(out, null, null) }; throw t }
        runCatching { ctx.contentResolver.query(out, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) name = c.getString(0) } }
        return name
    }

    /** Export one imported group as .mim3 (audio stored as 48k mono WAV); returns the path */
    fun exportGroup(ctx: Context, group: String, author: String = "", desc: String = ""): String {
        val list = list(ctx).filter { it.pack == group }
        require(list.isNotEmpty()) { tr("This group is empty") }
        val info = packInfo(ctx, group)
        val arr = org.json.JSONArray()
        val used = HashSet<String>()
        val entries = list.map { so ->
            var fn = safe(so.name) + ".wav"; var k = 2
            while (!used.add(fn.lowercase())) fn = safe(so.name) + " ($k).wav".also { k++ }
            arr.put(org.json.JSONObject().put("file", fn).put("name", so.name))
            fn to { z: java.io.OutputStream ->
                val n = so.file.length().toInt()
                val hd = java.nio.ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
                hd.put("RIFF".toByteArray()).putInt(36 + n).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(16)
                    .putShort(1).putShort(1).putInt(SR).putInt(SR * 2).putShort(2).putShort(16).put("data".toByteArray()).putInt(n)
                z.write(hd.array()); so.file.inputStream().use { it.copyTo(z) }; Unit
            }
        }
        val g = group
        val m = org.json.JSONObject().put("format", "mim3").put("version", 1).put("group", g)
            .put("author", author.ifBlank { info?.author.orEmpty() }).put("description", desc.ifBlank { info?.description.orEmpty() })
            .put("created", java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US).format(java.util.Date()))
            .put("app", "MicMask " + BuildConfig.VERSION_NAME).put("sounds", arr)
        val name = writeMim3(ctx, safe(g), m, entries)
        L.i("mim3 export group=$group total ${entries.size} items → Download/MicMask/$name")
        return tr("Download/MicMask/{0}", name)
    }

    /** Groups already in the sound packs (for group selection in "add sound effect") */
    fun fxGroups(ctx: Context): List<String> = list(ctx).map { it.pack }.filter { it != PACK_LOCAL }.distinct()

    fun audioExt(ctx: Context, uri: Uri): String {
        val n = runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }.getOrNull().orEmpty()
        val e = n.substringAfterLast('.', "").lowercase()
        if (e in setOf("mp3", "ogg", "m4a", "aac", "wav", "flac", "opus")) return e
        return when (ctx.contentResolver.getType(uri)) { "audio/mpeg" -> "mp3"; "audio/ogg" -> "ogg"; "audio/mp4", "audio/aac" -> "m4a"; "audio/wav", "audio/x-wav" -> "wav"; "audio/flac" -> "flac"; else -> "mp3" }
    }

    data class Sound(val pack: String, val name: String, val file: File) {
        val id: String get() = "$pack/$name"
        val durMs: Long get() = file.length() / 2 * 1000 / SR
    }

    fun dir(ctx: Context) = File(ctx.filesDir, "sounds").also { it.mkdirs() }

    fun list(ctx: Context): List<Sound> =
        (dir(ctx).listFiles() ?: emptyArray()).filter { it.isDirectory }.sortedBy { if (it.name == PACK_LOCAL) "" else it.name }
            .flatMap { d -> (d.listFiles() ?: emptyArray()).filter { it.name.endsWith(".pcm") }
                .sortedWith(compareBy<File>({ ORDER.indexOf(it.name.removeSuffix(".pcm")).let { i -> if (i < 0) 99 else i } }, { it.lastModified() }))
                .map { Sound(d.name, it.name.removeSuffix(".pcm"), it) } }

    fun find(ctx: Context, id: String): Sound? = list(ctx).firstOrNull { it.id == id }

    fun safe(n: String) = SfxGroups.safe(n)

    fun displayName(ctx: Context, uri: Uri): String =
        runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }
            .getOrNull()?.substringBeforeLast('.')
            ?: uri.takeIf { it.scheme == "file" }?.lastPathSegment?.substringBeforeLast('.')   // local file handed back by quick recording
            ?: "Sound"

    /** Import from SAF; returns the saved clip */
    fun importUri(ctx: Context, uri: Uri, pack: String = PACK_LOCAL): Sound {
        val name = safe(displayName(ctx, uri))
        val pcm = ctx.contentResolver.openFileDescriptor(uri, "r")!!.use { decode(it.fileDescriptor, null) }
        return save(ctx, pack, name, pcm)
    }

    /**
     * Audio arriving via share / open-with (content:// from WeChat, QQ, file managers etc.): copy the whole stream to a private cache dir first, then decode.
     * Some providers (FileProvider / streaming Uris) cannot give a seekable descriptor, so MediaExtractor.setDataSource(fd) would fail directly.
     * Name comes from DISPLAY_NAME (extension stripped); the temp file is deleted right after copying. Failures throw with a user-facing message.
     */
    fun importShared(ctx: Context, uri: Uri, pack: String = PACK_LOCAL): Sound {
        val full = runCatching { ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null } }
            .getOrNull() ?: uri.lastPathSegment?.substringAfterLast('/') ?: "Sound"
        val name = safe(full.substringBeforeLast('.').ifEmpty { full })
        val ext = full.substringAfterLast('.', "").lowercase().takeIf { it.length in 1..5 && it.all { c -> c.isLetterOrDigit() } } ?: "audio"
        val tmpDir = File(ctx.cacheDir, "share-import").also { it.mkdirs() }
        val tmp = File(tmpDir, "${System.nanoTime()}.$ext")
        try {
            val n = (ctx.contentResolver.openInputStream(uri) ?: throw java.io.IOException(tr("Can't open the shared file"))).use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            if (n <= 0L) throw java.io.IOException(tr("The shared file is empty"))
            val head = runCatching { tmp.inputStream().use { s -> ByteArray(12).let { b -> val k = s.read(b); if (k > 0) String(b, 0, k, Charsets.ISO_8859_1) else "" } } }.getOrDefault("")
            if (head.contains("#!SILK")) throw IllegalArgumentException(tr("This is a QQ/WeChat SILK voice clip, which Android can't decode. Convert it to mp3/wav first"))
            return save(ctx, pack, name, decode(null, tmp.absolutePath))
        } finally { tmp.delete() }
    }

    fun importFile(ctx: Context, src: File, pack: String, name: String): Sound {
        val pcm = decode(null, src.absolutePath)
        return save(ctx, safe(pack), safe(name), pcm)
    }

    private fun save(ctx: Context, pack: String, name: String, pcm: ShortArray): Sound {
        require(pcm.size > SR / 20) { tr("No sound after decoding") }
        val d = File(dir(ctx), safe(pack)).also { it.mkdirs() }
        var f = File(d, "$name.pcm"); var k = 2
        while (f.exists()) f = File(d, "$name ($k).pcm").also { k++ }
        val bb = java.nio.ByteBuffer.allocate(pcm.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        bb.asShortBuffer().put(pcm)
        f.writeBytes(bb.array())
        L.i("voice pack import ${f.parentFile?.name}/${f.name} ${pcm.size * 1000L / SR}ms")
        return Sound(d.name, f.name.removeSuffix(".pcm"), f)
    }

    fun delete(s: Sound) { if (isPreset(s)) return; s.file.delete(); s.file.parentFile?.let { d -> if (d.list()?.none { it.endsWith(".pcm") } == true) d.deleteRecursively() } }

    fun rename(s: Sound, newName: String): Boolean {
        if (isPreset(s)) return false
        val dst = File(s.file.parentFile, safe(newName) + ".pcm")
        return !dst.exists() && s.file.renameTo(dst)
    }

    /**
     * round5: group rename (directory rename + group sync in .pack.json). Returns null = success, otherwise a user-facing reason.
     * The preset-effects group (FX) cannot be renamed: preset effects are fixed here.
     */
    fun renameGroup(ctx: Context, from: String, input: String): Pair<String?, String?> {
        if (from == PACK_FX || from == PACK_LOCAL) return null to tr("The preset sounds and local audio groups can't be renamed")
        val src = File(dir(ctx), from)
        if (!src.isDirectory) return null to tr("Group not found")
        val groups = list(ctx).map { it.pack }.distinct() + ((dir(ctx).listFiles() ?: emptyArray()).filter { it.isDirectory }.map { it.name })
        return when (val c = SfxGroups.checkNew(input, groups.distinct(), from)) {
            is SfxGroups.Check.Empty -> null to tr("Group name can't be empty")
            is SfxGroups.Check.Reserved -> null to tr("\"{0}\" is a reserved name; choose another", input.trim())
            is SfxGroups.Check.Same -> from to null
            is SfxGroups.Check.Exists -> null to tr("A group named \"{0}\" already exists. To merge, multi-select the sounds and use \"Move to group\"", c.name)
            is SfxGroups.Check.Ok -> {
                val dst = File(dir(ctx), c.name)
                if (!src.renameTo(dst)) return null to tr("Rename failed")
                runCatching {
                    val m = File(dst, META); if (m.exists()) { val o = org.json.JSONObject(m.readText()); o.put("group", c.name); m.writeText(o.toString()) }
                }.onFailure { L.w("group rename: failed to update $META ${it.message}") }
                L.i("SFX group renamed $from → ${c.name}")
                c.name to null
            }
        }
    }

    /** round5: move a clip to group [group] (created if absent); same-named clips in the target get numbered automatically. Preset effects never move. Returns the moved clip */
    fun moveTo(ctx: Context, s: Sound, group: String): Sound? {
        if (isPreset(s) || s.pack == group) return null
        val d = File(dir(ctx), group).also { it.mkdirs() }
        val n = SfxGroups.uniqueName(s.name) { File(d, "$it.pcm").exists() }
        val dst = File(d, "$n.pcm")
        if (!s.file.renameTo(dst)) { s.file.copyTo(dst); s.file.delete() }
        // Source group empty: remove it together with its manifest file (same as clip deletion)
        s.file.parentFile?.let { p -> if (p.list()?.none { it.endsWith(".pcm") } == true && p.name != PACK_FX) p.deleteRecursively() }
        return Sound(group, n, dst)
    }

    /** Any audio Android can decode -> 48k mono PCM16 (at most MAX_SEC seconds) */
    fun decode(fd: FileDescriptor?, path: String?): ShortArray {
        val ex = MediaExtractor()
        if (fd != null) ex.setDataSource(fd) else ex.setDataSource(path!!)
        try {
            val ti = (0 until ex.trackCount).firstOrNull { ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
                ?: throw IllegalArgumentException(tr("Not an audio file"))
            ex.selectTrack(ti)
            val inFmt = ex.getTrackFormat(ti)
            val codec = MediaCodec.createDecoderByType(inFmt.getString(MediaFormat.KEY_MIME)!!)
            codec.configure(inFmt, null, null, 0)
            codec.start()
            var sr = inFmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var ch = inFmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var isFloat = false
            var mono = FloatArray(1 shl 18); var n = 0
            val info = MediaCodec.BufferInfo()
            var inEos = false; var outEos = false
            val maxIn = MAX_SEC.toLong() * 192000
            try {
                while (!outEos) {
                    if (!inEos) {
                        val ii = codec.dequeueInputBuffer(10_000)
                        if (ii >= 0) {
                            val buf = codec.getInputBuffer(ii)!!
                            val sz = ex.readSampleData(buf, 0)
                            if (sz < 0) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true }
                            else { codec.queueInputBuffer(ii, 0, sz, ex.sampleTime, 0); ex.advance() }
                        }
                    }
                    val oi = codec.dequeueOutputBuffer(info, 10_000)
                    if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = codec.outputFormat
                        sr = f.getInteger(MediaFormat.KEY_SAMPLE_RATE); ch = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        isFloat = f.containsKey(MediaFormat.KEY_PCM_ENCODING) && f.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    } else if (oi >= 0) {
                        val ob = codec.getOutputBuffer(oi)!!.order(ByteOrder.LITTLE_ENDIAN)
                        ob.position(info.offset); ob.limit(info.offset + info.size)
                        val frames = if (isFloat) info.size / 4 / ch else info.size / 2 / ch
                        if (n + frames > mono.size) mono = mono.copyOf(maxOf(mono.size * 2, n + frames))
                        if (isFloat) { val fb = ob.asFloatBuffer(); for (i in 0 until frames) { var s = 0f; for (c in 0 until ch) s += fb.get(); mono[n++] = s / ch } }
                        else { val sb = ob.asShortBuffer(); for (i in 0 until frames) { var s = 0f; for (c in 0 until ch) s += sb.get() / 32768f; mono[n++] = s / ch } }
                        codec.releaseOutputBuffer(oi, false)
                        if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                        if (n.toLong() * 4 > maxIn) outEos = true
                    }
                }
            } finally { runCatching { codec.stop() }; codec.release() }
            // Linear-interpolation resample to 48k
            val outN = (n.toLong() * SR / sr).toInt().coerceAtMost(SR * MAX_SEC)
            val step = sr.toDouble() / SR
            var peak = 1e-6f
            for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(mono[i]))
            val norm = if (peak > 0.99f) 0.99f / peak else 1f
            return ShortArray(outN) { i ->
                val x = i * step; val j = x.toInt(); val fr = (x - j).toFloat()
                val a = mono[j.coerceAtMost(n - 1)]; val b = mono[(j + 1).coerceAtMost(n - 1)]
                ((a + (b - a) * fr) * norm * 32767f).toInt().coerceIn(-32768, 32767).toShort()
            }
        } finally { ex.release() }
    }
}
