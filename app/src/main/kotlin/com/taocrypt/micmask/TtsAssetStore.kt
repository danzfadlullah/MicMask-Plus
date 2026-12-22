package com.taocrypt.micmask

import android.content.Context
import java.io.File

/**
 * Directory management for TTS-side resources (models + text-frontend data tables + reference features).
 *
 * ## Directory layout
 *
 * ```
 * <ext>/tts/                     external private dir preferred (easy adb push)
 *   |- models
 *   |   bert.onnx                 288.2 MB
 *   |   t2s_prefill.onnx            0.2 MB
 *   |   t2s_decode.onnx             0.2 MB
 *   |   t2s_shared.data           145.3 MB   (weights shared by prefill/decode)
 *   |   t2s_encoder.onnx           10.5 MB
 *   |   t2s_step_embed.onnx         8.8 MB
 *   |   vits.onnx                 161.8 MB
 *   |- text frontend (assets/, about 3.4 MB)
 *   |   symbols.txt / syl.txt / charmap.txt / poly.txt / phrases.txt
 *   |   p2s.txt / bert_vocab.txt
 *   `- ref/
 *       ref_joy.refbin / ref_sad.refbin / ref_angry.refbin / ref_calm.refbin
 * ```
 *
 * The internal private directory is the fallback (unpacked from assets on first launch, avoiding unavailable external storage).
 */
object TtsAssetStore {

    /** Model manifest: [file name] -> description. Used for UI display and integrity checks */
    val MODELS = linkedMapOf(
        "bert.onnx" to "Text understanding (char-level RoBERTa, int8)",
        "t2s_encoder.onnx" to "Sequence encoder",
        "t2s_prefill.onnx" to "AR first frame",
        "t2s_decode.onnx" to "AR per-frame",
        "t2s_step_embed.onnx" to "Token position embedding",
        "vits.onnx" to "SoVITS vocoder",
    )

    /** External data both prefill and decode read; listed separately so the user is reminded not to miss it */
    val SHARED_DATA = "t2s_shared.data"

    /** Text-frontend data tables */
    val ASSETS = listOf(
        "symbols.txt", "syl.txt", "charmap.txt", "poly.txt",
        "phrases.txt", "p2s.txt", "bert_vocab.txt",
    )

    fun externalDir(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: File(ctx.filesDir, "ext"), "tts")

    fun internalDir(ctx: Context): File = File(ctx.filesDir, "tts")

    fun candidateDirs(ctx: Context): List<File> = listOf(externalDir(ctx), internalDir(ctx))

    /** Currently active directory (external preferred; if all empty, use external and create it) */
    fun dir(ctx: Context): File =
        candidateDirs(ctx).firstOrNull { d ->
            d.listFiles()?.any { it.isFile || it.name == "ref" } == true
        } ?: Dirs.extOrInternal(externalDir(ctx), internalDir(ctx), "TTS")   // external can't be created (deleted by a cleaner app etc.) -> use internal

    fun modelsDir(ctx: Context): File = dir(ctx)

    /** Deletable large files: the six models + shared weights (text-frontend and reference features are small APK-bundled files, kept) */
    private fun bigFiles(ctx: Context): List<File> =
        candidateDirs(ctx).flatMap { d -> (MODELS.keys + SHARED_DATA).map { File(d, it) } }.filter { it.isFile }
    fun modelBytes(ctx: Context): Long = bigFiles(ctx).sumOf { it.length() }
    /** Delete the synthesis models; returns bytes freed */
    fun deleteModels(ctx: Context): Long {
        var b = 0L
        for (f in bigFiles(ctx)) { b += f.length(); OrtLoad.dropCache(f); f.delete() }
        return b
    }
    fun refDir(ctx: Context): File = File(dir(ctx), "ref").also { it.mkdirs() }

    fun locate(ctx: Context, name: String): File? =
        candidateDirs(ctx).map { File(it, name) }
            .firstOrNull { it.exists() && it.length() > 16 }

    class Item(val name: String, val note: String, val present: Boolean, val bytes: Long)

    class Status(val items: List<Item>, val sharedDataPresent: Boolean) {
        /** Loadable only when all six models + shared weights are present */
        val ready: Boolean get() = items.all { it.present } && sharedDataPresent

        val missing: List<String>
            get() = items.filter { !it.present }.map { it.name } +
                (if (sharedDataPresent) emptyList() else listOf(SHARED_DATA))

        val totalBytes: Long get() = items.sumOf { it.bytes }

        val totalMb: Double get() = totalBytes / 1048576.0
    }

    fun status(ctx: Context): Status {
        val items = MODELS.map { (n, note) ->
            val f = locate(ctx, n)
            Item(n, note, f != null, f?.length() ?: 0L)
        }
        val sd = locate(ctx, SHARED_DATA)
        return Status(items, sd != null)
    }

    /** Whether all text-frontend data tables are present (missing ones degrade G2P to all-UNK) */
    fun assetsReady(ctx: Context): Boolean =
        ASSETS.all { locate(ctx, it) != null }

    /** Which reference features are present */
    fun refsReady(ctx: Context): List<String> =
        RefFeatureStore.EMOTIONS.filter { RefFeatureStore.exists(ctx, it) }

    /**
     * First launch: unpack the text-frontend data tables bundled in assets/ into the working directory.
     *
     * Small files only (a few MB). Large models go through [ensureExtractedFromAssets], which reports progress.
     * Note: reference-feature refbin files are also handled centrally by [ensureExtractedFromAssets] (magic-version checked).
     */
    fun unpackTextAssets(ctx: Context): Int {
        val dst = dir(ctx)
        dst.mkdirs()
        var n = 0
        for (name in ASSETS) {
            val out = File(dst, name)
            if (out.exists() && out.length() > 16) continue
            runCatching {
                ctx.assets.open("tts/$name").use { input ->
                    out.outputStream().use { input.copyTo(it) }
                }
                n++
            }.onFailure { L.w("unpack $name failed: ${it.message}") }
        }
        if (n > 0) L.i("unpackTextAssets unpacked $n files to $dst")
        return n
    }

    // ---------------------------------------------------------------- full-package auto import

    /** Whether assets bundle the large TTS models (= full package) */
    fun hasBundledModels(ctx: Context): Boolean = try {
        val have = ctx.assets.list("tts").orEmpty().toSet()
        MODELS.any { (name, _) -> name in have }
    } catch (e: Exception) {
        false
    }

    /** Files actually present in assets (tts/xxx, tts/ref/xxx); slim packages have no large models or reference features */
    private fun bundledPaths(ctx: Context): Set<String> {
        val s = HashSet<String>()
        runCatching { ctx.assets.list("tts").orEmpty().forEach { s += "tts/$it" } }
        runCatching { ctx.assets.list("tts/ref").orEmpty().forEach { s += "tts/ref/$it" } }
        return s
    }

    /**
     * Extract the APK's TTS resources to the working directory: the six models + t2s_shared.data +
     * text-frontend data tables + 4 reference features.
     *
     * Difference from [unpackTextAssets]: this function is idempotent via **size comparison**
     * (re-copying 610 MB of models costs too much), and it reports progress.
     * refbin files additionally get a magic-version check -- v01 lacks the phones segment, which would break xy_pos length vs the baseline.
     *
     * @return number of files actually copied
     */
    fun ensureExtractedFromAssets(
        ctx: Context,
        onProgress: ((done: Int, total: Int, name: String) -> Unit)? = null,
    ): Int {
        val dst = dir(ctx).also { it.mkdirs() }
        val rd = refDir(ctx)

        // Job table: (assets path, target file, magic-version checked?)
        val jobs = mutableListOf<Triple<String, File, Boolean>>()
        for ((name, _) in MODELS) jobs += Triple("tts/$name", File(dst, name), false)
        jobs += Triple("tts/$SHARED_DATA", File(dst, SHARED_DATA), false)
        for (name in ASSETS) jobs += Triple("tts/$name", File(dst, name), false)
        for (emo in RefFeatureStore.EMOTIONS) {
            jobs += Triple("tts/ref/ref_$emo.refbin", File(rd, "ref_$emo.refbin"), true)
        }

        var done = 0
        var copied = 0
        val bundled = bundledPaths(ctx)
        var absent = 0
        for ((assetPath, out, byMagic) in jobs) {
            done++
            // Slim packages carry no large models / reference features: skip absent ones instead of reporting "import failed" per file
            if (assetPath !in bundled) { absent++; onProgress?.invoke(done, jobs.size, out.name); continue }
            // refbin accepts only the current magic: legacy v01 lacks the phones segment and must be overwritten
            val upToDate = if (byMagic) {
                out.exists() && out.length() > 64 && magicOf(out) == RefFeatureStore.MAGIC
            } else {
                val want = assetSizeOf(ctx, assetPath)
                out.exists() && out.length() > 16 && (want <= 0 || out.length() == want)
            }
            if (upToDate) {
                onProgress?.invoke(done, jobs.size, out.name)
                continue
            }
            try {
                ctx.assets.open(assetPath).use { ins ->
                    out.outputStream().use { outs -> ins.copyTo(outs, 1 shl 20) }
                }
                copied++
                L.i("imported ${out.name} (%.1f MB)".format(out.length() / 1048576.0))
            } catch (t: Throwable) {
                L.w("import of ${out.name} failed: ${t.message}")
                runCatching { if (out.exists()) out.delete() }
            }
            onProgress?.invoke(done, jobs.size, out.name)
        }
        if (absent > 0 && copied == 0) L.d("TTS: installer bundle lacks $absent files; download from the model repository")
        return copied
    }

    private fun assetSizeOf(ctx: Context, path: String): Long = try {
        ctx.assets.openFd(path).use { it.length }
    } catch (e: Exception) {
        -1L
    }

    /** Read the first 8 bytes of a file as magic (empty string on failure) */
    private fun magicOf(f: File): String = runCatching {
        val b = ByteArray(8)
        f.inputStream().use { it.read(b) }
        String(b, Charsets.US_ASCII)
    }.getOrDefault("")
}
