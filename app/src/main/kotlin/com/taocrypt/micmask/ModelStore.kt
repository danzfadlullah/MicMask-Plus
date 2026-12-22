package com.taocrypt.micmask

import android.content.Context
import android.os.Environment
import java.io.File
import java.io.FileOutputStream

/**
 * Model repo.
 *
 * Dual-directory lookup (whoever has the file wins):
 *  1. External private directory Android/data/com.taocrypt.micmask/files/models/  -- adb push / file managers can place files here
 *  2. Internal private directory /data/data/com.taocrypt.micmask/files/models/    -- always writable inside the sandbox (run-as copy)
 *
 * Note an Android 11+ pitfall:
 *  - adb push to the external directory leaves the file owned by shell, and the app sometimes still cannot read it;
 *  - a `run-as` process's SELinux domain is runas_app, which cannot pass /sdcard's FUSE and cannot write there.
 *  So on real devices/emulators, "adb push to /data/local/tmp -> run-as cp into the internal directory" is the most reliable way to load models.
 *
 * The three-piece set:
 *  - atri_net_g_t1024_q8.onnx   45.4MB  synthesizer (INT8 static quantization)
 *  - hubert_dyn8.onnx          116.8MB  content feature (INT8 dynamic quantization)
 *  - rmvpe_q8.onnx              94.0MB  pitch (INT8 static quantization)
 *  - index_mobile.bin           30.1MB  faiss IVF retrieval structure (optional)
 */
object ModelStore {

    const val NET_G = "atri_net_g_t1024_q8.onnx"
    const val HUBERT = "hubert_dyn8.onnx"
    const val RMVPE = "rmvpe_q8.onnx"
    /** FCPE pitch model (optional, downloaded on demand, see FcpeStore); not in [optional], not shown in the file-conversion model list */
    const val FCPE = "fcpe_q8.onnx"
    const val INDEX = "index_mobile.bin"
    /** Streaming synthesizer for realtime conversion (48k, optional). Standard name (see [SynthNames]); on-device file name converted via [voiceFile] */
    const val LIVE_NETG = "micmask_stream_qdq.onnx"
    /** Compatibility mode: w-okada voice-changer exported ONNX imported directly (whole-segment dynamic length, fp32), stored as <voice>_stream_compat.onnx */
    const val COMPAT_CANON = "micmask_stream_compat.onnx"
    /** Streaming-synthesizer candidates (standard names): benchmarked one by one at realtime startup, the fastest wins */
    val LIVE_NETG_ALL = listOf("micmask_stream_qdq.onnx", "micmask_stream_b50_qdq.onnx", "micmask_stream_fp32.onnx", "micmask_stream_d8.onnx", COMPAT_CANON)
    /** Default voice/timbre's synthesizer file name on-device (atri48_stream_*.onnx, file name unchanged) */
    val DEFAULT_VOICE_NETG get() = LIVE_NETG_ALL.map { voiceFile(DEFAULT_VOICE, it) }

    val required = listOf(NET_G, HUBERT, RMVPE)
    /** On-disk file names (for model status, import recognition, manifest verification): the default voice/timbre's synthesizer by its actual file name */
    val optional get() = listOf(INDEX) + DEFAULT_VOICE_NETG

    /** Models for realtime conversion handed to shell: features + whichever synthesizers exist locally (do not pass d8 when a quantized version exists; it is slowest on ARM) */
    fun liveNames(ctx: Context): List<String> {
        val v = currentVoice(ctx) ?: return listOf(HUBERT, RMVPE)
        // MeanVC2 voiceprint voice/timbre (feat/meanvc2): send the MeanVC2 bundle + voiceprint file (uniformly mv2_voice.emb on the shell side), do not send the RVC synthesizer
        if (isMv2(ctx, v)) {
            // When the bundle is not downloaded, locate finds nothing -> do not send; shell reports "MeanVC2 model missing" on load, shown in the status line
            return listOf(HUBERT, RMVPE) + MeanVc2Stream.SHELL.values + mv2Emb(v) + voiceprintNames(ctx) + focusNames(ctx) + fcpeNames(ctx)
        }
        val netg = LIVE_NETG_ALL.map { voiceFile(v, it) }.filter { locate(ctx, it) != null }
            .let { l -> if (l.size > 1) l.filterNot { it.endsWith("_d8.onnx") } else l }
        return listOf(HUBERT, RMVPE) + netg + listOfNotNull(voiceFile(v, LIVE_INDEX).takeIf { locate(ctx, it) != null }) + voiceprintNames(ctx) + focusNames(ctx) + fcpeNames(ctx)
    }
    /** FCPE pitch model: hand it to shell together when downloaded (whether selected or not), so switching the pitch algorithm during conversion needs no model retransmission */
    private fun fcpeNames(ctx: Context): List<String> = listOfNotNull(FCPE.takeIf { FcpeStore.ready(ctx) })
    /** Voiceprint-threshold model: hand it to shell together when downloaded (whether the switch is on or not), so toggling the voiceprint threshold during conversion is immediate and needs no retransmission */
    private fun voiceprintNames(ctx: Context): List<String> = listOfNotNull(SpeakerEmbedder.MODEL.takeIf { Voiceprint.modelReady(ctx) })
    /** Voiceprint-focus (Alkove) models: hand all three to shell together once downloaded (regardless of mode), so switching to focus during conversion is immediate */
    private fun focusNames(ctx: Context): List<String> = if (AlkoveStore.modelsReady(ctx)) AlkoveStore.FILES else emptyList()

    // ---------------------------------------------------------------- Multiple voices/timbres
    /** Realtime voice/timbre file: <voice>_stream[_b50]_<qdq|fp32|d8>.onnx; DEFAULT_VOICE is the default voice/timbre ID (the file prefix of the default voice/timbre on-device), unrelated to the standard-name prefix [SynthNames.CANON] */
    val VOICE_RE = Regex("^(.+?)_stream(_b50)?_(qdq|fp32|d8|compat)\\.onnx$")
    /** Voice/timbre retrieval index (converted from an RVC .index to ATRIIDX1): <voice>_stream_index.bin */
    val INDEX_RE = Regex("^(.+?)_stream_index\\.bin$")
    /** MeanVC2 voiceprint voice/timbre: <voice>_mv2.emb (256 floats, text, generated when extracting a voiceprint) */
    val MV2_RE = Regex("^(.+?)_mv2\\.emb$")
    fun mv2Emb(v: String) = "${v}_mv2.emb"
    fun isMv2(ctx: Context, v: String) = locate(ctx, mv2Emb(v)) != null
    /**
     * In-app-process file location for [LiveRvc] (record-and-convert conversion, computer link): swap standard names for that voice/timbre's files;
     * swap shell name mv2_voice.emb for that voice/timbre's <voice>_mv2.emb (RVC voices/timbres have no such file, returns null, the engine runs as RVC).
     */
    fun engineLocate(ctx: Context, voice: String, canon: String): File? = when {
        canon == MeanVc2Stream.SHELL_EMB -> locate(ctx, mv2Emb(voice))
        SynthNames.isCanon(canon) -> locate(ctx, voiceFile(voice, canon))
        else -> locate(ctx, canon)
    }
    /** Retrieval-index standard name */
    const val LIVE_INDEX = "micmask_stream_index.bin"
    /** Default voice/timbre ID (also the prefix of the default voice/timbre's files on-device, atri48_stream_*; used by alias_ / bench_ keys and repo manifests), not the standard-name prefix */
    const val DEFAULT_VOICE = "atri48"
    /** Convert a standard name (micmask_stream_xxx) to a specific voice/timbre's file name */
    fun voiceFile(voice: String, canonical: String) = SynthNames.voiceFile(voice, canonical)
    /** Always use standard names (micmask_stream_xxx) when sending to shell; the shell side does not care about voices/timbres */
    fun canonicalName(file: String): String =
        if (MV2_RE.matches(file)) MeanVc2Stream.SHELL_EMB
        else (VOICE_RE.matchEntire(file) ?: INDEX_RE.matchEntire(file))?.let { SynthNames.canonOf(file, it.groupValues[1]) } ?: file
    fun voiceLabel(v: String) = if (v == DEFAULT_VOICE) tr("Default voice") else v
    /** This voice/timbre has only a compatibility-mode model (w-okada export, not converted to streaming) */
    fun isCompatOnly(ctx: Context, v: String): Boolean {
        val fs = voiceFiles(ctx, v).map { it.name }.filter { it.endsWith(".onnx") }
        return fs.isNotEmpty() && fs.all { it.endsWith("_stream_compat.onnx") }
    }

    /**
     * Check whether an ONNX is an RVC model exported by w-okada voice-changer (inputs feats/p_len/pitch/pitchf/sid).
     * Returning null means it can be imported as compatibility mode, otherwise returns the reason it cannot be imported.
     */
    fun checkCompatOnnx(f: File): String? = runCatching {
        val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        env.createSession(f.absolutePath, ai.onnxruntime.OrtSession.SessionOptions()).use { s ->
            val ins = s.inputInfo
            if ("feats" !in ins || "p_len" !in ins) return tr("Not an RVC model (missing feats/p_len inputs)")
            if ("pitch" !in ins || "pitchf" !in ins) return tr("Only models with pitch (f0) are supported")
            val ft = (ins["feats"]!!.info as? ai.onnxruntime.TensorInfo)
            if (ft?.type != ai.onnxruntime.OnnxJavaType.FLOAT) return tr("Only fp32 models are supported (disable half precision when exporting)")
            val m = s.metadata.customMetadata["metadata"]?.let { org.json.JSONObject(it) }
            val emb = m?.optInt("embChannels", 0)?.takeIf { it > 0 } ?: ft.shape.getOrNull(2)?.toInt() ?: 0
            val layer = m?.optInt("embOutputLayer", if (emb == 256) 9 else 12) ?: if (emb == 256) 9 else 12
            val proj = m?.optBoolean("useFinalProj", emb == 256) ?: (emb == 256)
            val ok = (emb == 768 && layer == 12 && !proj) || (emb == 256 && layer == 9 && proj)
            if (!ok) return tr("Unsupported features: {0} dims, layer {1} (only hubert_base v1/v2)", emb, layer)
            null
        }
    }.getOrElse { tr("Failed to read model: {0}", it.message) }
    /** Display name the user gave a voice/timbre (editing), default when unset */
    fun voiceLabel(ctx: Context, v: String): String =
        ctx.getSharedPreferences("live", 0).getString("alias_$v", null)?.takeIf { it.isNotBlank() } ?: voiceLabel(v)
    fun setVoiceAlias(ctx: Context, v: String, alias: String) {
        ctx.getSharedPreferences("live", 0).edit().putString("alias_$v", alias.trim()).apply()
    }
    /** All files of a voice/timbre (both directories) */
    fun voiceFiles(ctx: Context, v: String): List<File> = candidateDirs(ctx).flatMap { d ->
        d.listFiles()?.filter { it.isFile && (VOICE_RE.matchEntire(it.name) ?: INDEX_RE.matchEntire(it.name) ?: MV2_RE.matchEntire(it.name))?.groupValues?.get(1) == v } ?: emptyList()
    }.let { fs -> staleExternal(ctx).let { st -> if (st.isEmpty()) fs else fs.filterNot { it.parentFile == externalDir(ctx) && it.name in st } } }
    fun hasIndex(ctx: Context, v: String) = locate(ctx, voiceFile(v, LIVE_INDEX)) != null
    fun voiceSize(ctx: Context, v: String): Long = voiceFiles(ctx, v).sumOf { it.length() }
    /** Delete a voice/timbre: delete files + benchmark cache + alias */
    fun deleteVoice(ctx: Context, v: String): Int {
        val fs = voiceFiles(ctx, v)
        fs.forEach { OrtLoad.dropCache(it); NeonVocoder.dropCache(it); it.delete() }
        ctx.getSharedPreferences("live", 0).edit().remove("bench_$v").remove("alias_$v").apply()
        return fs.size
    }
    /** Models used only for file voice conversion (synthesizer + retrieval index); hubert/rmvpe are also used in realtime and are not deleted here */
    val FILE_ONLY = listOf(NET_G, INDEX)
    fun fileOnlyBytes(ctx: Context): Long = FILE_ONLY.sumOf { n -> candidateDirs(ctx).sumOf { File(it, n).takeIf { f -> f.isFile }?.length() ?: 0L } }
    /** Delete file voice-conversion models, returns bytes freed */
    fun deleteFileModels(ctx: Context): Long {
        var b = 0L
        for (d in candidateDirs(ctx)) for (n in FILE_ONLY) {
            val f = File(d, n)
            if (f.isFile) { b += f.length(); OrtLoad.dropCache(f); NeonVocoder.dropCache(f); f.delete() }
        }
        return b
    }
    fun voices(ctx: Context): List<String> = candidateDirs(ctx)
        .flatMap { d -> d.listFiles()?.filter { it.isFile && it.length() > 1024 }?.mapNotNull { (VOICE_RE.matchEntire(it.name) ?: MV2_RE.matchEntire(it.name))?.groupValues?.get(1) } ?: emptyList() }
        .distinct().sortedBy { if (it == DEFAULT_VOICE) "" else it }
    fun currentVoice(ctx: Context): String? {
        val all = voices(ctx)
        val want = ctx.getSharedPreferences("live", 0).getString("voice", DEFAULT_VOICE)
        return if (want in all) want else all.firstOrNull()
    }

    /** External private directory: Android/data/com.taocrypt.micmask/files/models */
    fun externalDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: File(ctx.filesDir, "ext"), "models")

    /** Internal private directory: /data/data/com.taocrypt.micmask/files/models */
    fun internalDir(ctx: Context): File = File(ctx.filesDir, "models")

    /** Search order: external first (easy to replace at any time), then internal; except same-name stale external copies that cannot be deleted (see [staleExternal], locate prefers internal for them) */
    fun candidateDirs(ctx: Context): List<File> {
        val internal = internalDir(ctx)
        val external = externalDir(ctx)
        if (File(internal, ".pth-ready").isDirectory) {
            try { PthInstall.recover(internal, external) }
            catch (e: Exception) { L.w("Pending voice installation: ${e.message}") }
        }
        return listOf(external, internal)
    }

    /** Locate by file name in candidate directories, null when not found */
    fun locate(ctx: Context, name: String): File? {
        // The MeanVC2 bundle lives in MeanVc2Store's own directory, named mv2_<file name> when handed to shell
        MeanVc2Stream.SHELL.entries.firstOrNull { it.value == name }?.let { (g, _) ->
            return File(MeanVc2Store.dir(ctx), MeanVc2Stream.FILES.getValue(g)).takeIf { it.isFile && it.length() > 1024 }
        }
        val dirs = candidateDirs(ctx)
        val marker = File(internalDir(ctx), ".pth-ready/voice")
        if (marker.isFile && PthInstall.suffixes.any(name::endsWith)) {
            val pending = runCatching { marker.readText() }.getOrNull()
            if (pending == null || PthInstall.suffixes.any { name == pending + it }) return null
        }
        // When a same-name stale external copy cannot be deleted (external directory unwritable), this name prefers the new internal file
        val order = if (name in staleExternal(ctx)) dirs.reversed() else dirs
        return order.map { File(it, name) }.firstOrNull { it.exists() && it.length() > 1024 }
    }

    /** Names whose external copy cannot be deleted but which have a new internal file (see [PthInstall.dropExternal]); once the internal copy is gone it no longer counts and external wins again */
    fun staleExternal(ctx: Context): Set<String> {
        val internal = internalDir(ctx)
        return PthInstall.staleExternal(internal, externalDir(ctx)).filterTo(HashSet()) { File(internal, it).let { f -> f.isFile && f.length() > 1024 } }
    }

    /** After writing a new file into the internal directory, delete the same-name stale external copy; log only when deletion fails, lookups prefer internal */
    fun dropExternal(ctx: Context, name: String, what: String) =
        PthInstall.dropExternal(internalDir(ctx), externalDir(ctx), name, what)

    /** Main directory for display: prefer whichever actually holds things */
    fun primaryDir(ctx: Context): File =
        candidateDirs(ctx).firstOrNull { d -> d.listFiles()?.any { it.isFile } == true }
            ?: externalDir(ctx)

    fun modelDir(ctx: Context): File = primaryDir(ctx).let { d ->
        if (d == externalDir(ctx)) Dirs.extOrInternal(d, internalDir(ctx), "Model directory") else d.also { it.mkdirs() }
    }

    /** Both directories, for troubleshooting */
    fun modelDirHint(ctx: Context): String = candidateDirs(ctx).joinToString("\n") { it.absolutePath }

    class Status(
        val items: List<Item>,
    ) {
        val ready: Boolean get() = required.all { name -> items.first { it.name == name }.present }
    }

    class Item(val name: String, val present: Boolean, val sizeBytes: Long, val required: Boolean)

    fun status(ctx: Context): Status {
        val items = (required.map { it to true } + optional.map { it to false }).map { (n, req) ->
            val f = locate(ctx, n)
            Item(n, f != null, f?.length() ?: 0L, req)
        }
        return Status(items)
    }

    // ---------------------------------------------------------------- Full-package auto-import

    /**
     * Release the models bundled in the APK into the working directory -- the key step for "usable right after install".
     *
     * Only does work in **full packages** (when `model_assets/models/` contains something);
     * lite-package assets have no models/ directory, so this returns 0 immediately and does not affect the original adb push flow.
     *
     * Files already existing with matching size are skipped directly -- so repeated calls are idempotent,
     * and models the user replaced themselves are not overwritten either.
     *
     * @param onProgress callback for copied files / total files (will reach the UI before switching to a background thread)
     * @return number of files actually copied
     */
    fun ensureExtractedFromAssets(
        ctx: Context,
        onProgress: ((done: Int, total: Int, name: String) -> Unit)? = null,
    ): Int {
        val names = try {
            ctx.assets.list("models")?.filter { !it.isNullOrBlank() }?.sorted() ?: emptyList()
        } catch (e: Exception) {
            emptyList()
        }
        if (names.isEmpty()) return 0

        val dir = Dirs.extOrInternal(externalDir(ctx), internalDir(ctx), "Import built-in models")   // Fall back to internal when external cannot be created (lookups recognize both)
        var done = 0
        var copied = 0

        for (n in names) {
            val dst = File(dir, n)
            val assetSize = assetSizeOf(ctx, "models/$n")
            done++
            // Matching size = already imported (also covers "the user replaced it with another model of identical content")
            val upToDate = dst.exists() && dst.length() > 1024 &&
                (assetSize <= 0 || dst.length() == assetSize)
            if (upToDate) {
                onProgress?.invoke(done, names.size, n)
                continue
            }
            try {
                ctx.assets.open("models/$n").use { ins ->
                    FileOutputStream(dst).use { outs -> ins.copyTo(outs, 1 shl 20) }
                }
                copied++
                L.i("Imported model $n ($(%.1f MB))".format(dst.length() / 1048576.0))
            } catch (t: Throwable) {
                L.w("Failed to import model $n: ${t.message}")
                // Partial files must be deleted, otherwise next time they are mistaken for "already exists" and permanently corrupted
                runCatching { if (dst.exists()) dst.delete() }
            }
            onProgress?.invoke(done, names.size, n)
        }
        return copied
    }

    /**
     * Read the byte count of a file in assets.
     *
     * `.onnx` / `.bin` / `.data` are declared noCompress in build.gradle.kts,
     * so openFd() normally yields the real length; if it was compressed it degrades to -1,
     * in which case skip the "size comparison" and use "exists means skip" instead.
     */
    private fun assetSizeOf(ctx: Context, path: String): Long = try {
        ctx.assets.openFd(path).use { it.length }
    } catch (e: Exception) {
        -1L
    }

    /** Whether assets carry models (= this is a full package) */
    fun hasBundledModels(ctx: Context): Boolean = try {
        !ctx.assets.list("models").isNullOrEmpty()
    } catch (e: Exception) {
        false
    }

    fun externalRootHint(): String =
        Environment.getExternalStorageDirectory().absolutePath
}
