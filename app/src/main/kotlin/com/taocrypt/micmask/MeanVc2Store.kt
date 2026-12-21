package com.taocrypt.micmask

import android.content.Context
import com.taocrypt.micmask.repo.ModelRepo
import com.taocrypt.micmask.repo.VoicePreview
import org.json.JSONObject
import java.io.File

/**
 * Download and storage of MeanVC2 models (feat/meanvc2).
 *
 * Like other models, only via repos the user enabled under "Settings -> Model repos"; no addresses are hardcoded in the app:
 * manifest = meanvc2/hashes.json next to the repo's models.json (models.json is not modified).
 * A url starting with / resolves against the repo site (CNB LFS direct link), others are relative to hashes.json; files with parts are concatenated in order, then size + sha256 verified as a whole
 * (reusing ModelRepo.receive: .part -> verify -> rename). Multiple repos are tried in order, the first success wins.
 * Stored in filesDir/meanvc2/, file names as in the repo path. Two sets:
 *  - stream_int8 (realtime conversion: fbank, asr, dit, vocos, gtm, about 74 MB), recorded in .ok.json;
 *  - speaker_int8 (P2 voiceprint-extraction speaker encoder speaker/speaker.int8.onnx, about 387 MB, CC BY-SA 3.0), recorded in .ok_speaker.json,
 *    downloaded only when extracting a voiceprint; many shards (275 segments), each landed under speaker/.parts/ first, resuming downloads only fetch missing segments (resumable transfer), then whole-file verification after assembly.
 */
object MeanVc2Store {
    private const val SET = "stream_int8"
    const val SPEAKER_SET = "speaker_int8"
    /** Files with more parts than this land per segment and can resume across runs (speaker encoder 275 segments; realtime-bundle files have <=13 segments each and still use whole-file receive) */
    private const val STAGED_PARTS = 20

    fun dir(ctx: Context) = File(ctx.filesDir, "meanvc2")

    private fun meta(ctx: Context) = File(dir(ctx), ".ok.json")
    private fun speakerMeta(ctx: Context) = File(dir(ctx), ".ok_speaker.json")

    /** All 5 files present and matching the size recorded at the last successful verification */
    fun ready(ctx: Context): Boolean {
        val m = runCatching { JSONObject(meta(ctx).readText()) }.getOrNull() ?: return false
        return MeanVc2Stream.FILES.values.all { f -> File(dir(ctx), f).let { it.isFile && it.length() == m.optLong(f, -1) } }
    }

    /** Realtime bundle footprint (bytes), excluding the speaker encoder */
    fun sizeBytes(ctx: Context): Long = MeanVc2Stream.FILES.values.sumOf { File(dir(ctx), it).takeIf { f -> f.isFile }?.length() ?: 0L }

    /** Realtime bundle footprint (MB), excluding the speaker encoder */
    fun sizeMb(ctx: Context): Long = sizeBytes(ctx) shr 20

    /** Delete the realtime bundle (the speaker encoder is deleted separately by [deleteSpeaker]) */
    fun delete(ctx: Context) {
        MeanVc2Stream.FILES.values.forEach { File(dir(ctx), it).let { f -> OrtLoad.dropCache(f); f.delete() } }
        meta(ctx).delete()
    }

    // ---------------------------------------------------------------- Speaker encoder (P2 voiceprint extraction)
    /** Encoder file (.onnx of sets.speaker_int8 in the hashes.json from the last successful verification); null when not fully downloaded */
    fun speakerFile(ctx: Context): File? {
        val m = runCatching { JSONObject(speakerMeta(ctx).readText()) }.getOrNull() ?: return null
        val keys = m.keys().asSequence().toList()
        if (keys.isEmpty()) return null
        if (!keys.all { k -> File(dir(ctx), k).let { it.isFile && it.length() == m.optLong(k, -1) } }) return null
        return keys.firstOrNull { it.endsWith(".onnx") }?.let { File(dir(ctx), it) }
    }

    fun speakerReady(ctx: Context) = speakerFile(ctx) != null

    /** Encoder footprint including unfinished shards (MB) */
    fun speakerSizeMb(ctx: Context): Long =
        File(dir(ctx), "speaker").walkTopDown().filter { it.isFile }.sumOf { it.length() } shr 20

    fun deleteSpeaker(ctx: Context) {
        speakerMeta(ctx).delete()
        File(dir(ctx), "speaker").deleteRecursively()
    }

    /** Total size (bytes) of the speaker-encoder set in the repo manifest, for showing its actual size in the first-use dialog; throws when unavailable */
    fun speakerBytes(repos: List<String>): Long {
        if (repos.isEmpty()) throw java.io.IOException(tr("No model repository is enabled"))
        val errs = ArrayList<String>()
        for (repo in repos) {
            val r = runCatching {
                val hu = hashesUrl(repo)
                val (_, items) = setItems(JSONObject(get(hu)), SPEAKER_SET)
                items.sumOf { it.getLong("size") }
            }
            r.getOrNull()?.let { return it }
            errs += repo.substringAfter("://").take(40) + "：" + (r.exceptionOrNull()?.message ?: "?")
        }
        throw java.io.IOException(errs.joinToString("；"))
    }

    /** models.json address -> meanvc2/hashes.json in the same directory */
    fun hashesUrl(repoInput: String): String {
        val mu = ModelRepo.manifestUrl(ModelRepo.normalizeInput(repoInput))
        require(mu.isNotEmpty()) { tr("No model repository set yet") }
        return mu.substringBeforeLast('/') + "/meanvc2/hashes.json"
    }

    private fun get(url: String): String {
        val c = java.net.URL(url).openConnection() as java.net.HttpURLConnection
        c.connectTimeout = 15000; c.readTimeout = 30000; c.setRequestProperty("User-Agent", "MicMask")
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP ${c.responseCode}：$url")
            return c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
        } finally { c.disconnect() }
    }

    /** Download the realtime bundle from enabled repos [repos]; [progress] 0..1. Throws with a user-facing message when unavailable */
    fun download(ctx: Context, repos: List<String>, progress: (Float, String) -> Unit) {
        if (ready(ctx)) { progress(1f, ""); return }
        fromRepos(repos) { repo -> downloadFrom(ctx, repo, SET, meta(ctx), progress) }
    }

    /** Download the speaker encoder from enabled repos (called only when extracting a voiceprint); throwing inside [progress] aborts (downloaded shards are kept and resumed next time) */
    fun downloadSpeaker(ctx: Context, repos: List<String>, progress: (Float, String) -> Unit) {
        if (speakerReady(ctx)) { progress(1f, ""); return }
        fromRepos(repos) { repo -> downloadFrom(ctx, repo, SPEAKER_SET, speakerMeta(ctx), progress) }
    }

    private fun fromRepos(repos: List<String>, one: (String) -> Unit) {
        if (repos.isEmpty()) throw java.io.IOException(tr("No model repository is enabled"))
        val errs = ArrayList<String>()
        for (repo in repos) {
            val r = runCatching { one(repo) }
            if (r.isSuccess) return
            val e = r.exceptionOrNull()
            if (e is java.util.concurrent.CancellationException) throw e
            if (e is InterruptedException) throw e
            val why = e?.let { it.message ?: it.javaClass.simpleName } ?: "?"
            L.w("MeanVC2 model: repo $repo download failed: $why")
            errs += repo.substringAfter("://").take(40) + "：" + why
        }
        throw java.io.IOException(errs.joinToString("；"))
    }

    private fun setItems(root: JSONObject, set: String): Pair<List<String>, List<JSONObject>> {
        val want = root.optJSONObject("sets")?.optJSONArray(set)?.let { a -> List(a.length()) { a.getString(it) } }
            ?: throw java.io.IOException(tr("The repository has no MeanVC2 models"))
        val files = root.getJSONArray("files")
        val byPath = (0 until files.length()).map { files.getJSONObject(it) }.associateBy { it.getString("path") }
        return want to want.map { p -> byPath[p] ?: throw java.io.IOException(tr("The repository manifest is missing {0}", p)) }
    }

    private fun downloadFrom(ctx: Context, repo: String, set: String, metaFile: File, progress: (Float, String) -> Unit) {
        val hu = hashesUrl(repo)
        val (_, items) = setItems(JSONObject(get(hu)), set)
        val total = items.sumOf { it.getLong("size") }.coerceAtLeast(1)
        var done = 0L
        val d = dir(ctx).apply { mkdirs() }
        val ok = JSONObject()
        for (it in items) {
            val path = it.getString("path"); val size = it.getLong("size"); val sha = it.getString("sha256")
            val dst = File(d, path)
            dst.parentFile?.mkdirs()
            val parts = it.optJSONArray("parts")?.let { a -> List(a.length()) { i -> VoicePreview.resolve(hu, a.getString(i)) } }
                ?: listOf(VoicePreview.resolve(hu, it.getString("url")))
            if (!(dst.isFile && dst.length() == size && sha256(dst).equals(sha, true))) {
                L.i("MeanVC2 model: downloading $path ${size shr 20}MB (${parts.size} parts, ${hu.substringAfter("://").substringBefore('/')})")
                val base = done
                val tick = { b: Long -> progress(((base + b).toFloat() / total).coerceAtMost(1f), path) }
                if (parts.size > STAGED_PARTS) receiveStaged(parts, dst, size, sha, tick)
                else ModelRepo.receive(parts, dst, size, sha) { b -> tick(b) }
            }
            done += size; ok.put(path, size)
            progress((done.toFloat() / total).coerceAtMost(1f), path)
        }
        metaFile.writeText(ok.toString())
        L.i("MeanVC2 model: $set ready ${total shr 20}MB ($hu)")
    }

    /**
     * Large many-shard files: each segment lands separately via ModelRepo.receive at <file>.parts/pNNN (reusing its LFS pointer detection, shard length checks and one retry),
     * already-complete segments are skipped next time (cross-run resumable transfer; segment completeness relies on receive's length check plus the final whole-file sha256 as backstop).
     * Once all are present, assemble in order into .part, verify size + sha256 as a whole, rename only on success; on mismatch delete all shards and redownload.
     */
    private fun receiveStaged(urls: List<String>, dst: File, size: Long, sha: String, progress: (Long) -> Unit) {
        val pd = File(dst.parentFile, ".parts").apply { mkdirs() }
        // Remember the target sha these shards correspond to; a file-version change discards old shards
        val tag = File(pd, "sha256")
        if (tag.isFile && !tag.readText().trim().equals(sha, true)) { pd.deleteRecursively(); pd.mkdirs() }
        tag.writeText(sha)
        var have = 0L
        val files = urls.indices.map { File(pd, "p%03d".format(it)) }
        var resumed = 0
        for ((i, u) in urls.withIndex()) {
            if (Thread.currentThread().isInterrupted) throw InterruptedException()
            val pf = files[i]
            if (pf.isFile && pf.length() > 0) { have += pf.length(); resumed++; progress(have); continue }
            val base = have
            ModelRepo.receive(listOf(u), pf, 0L, "") { b -> progress(base + b) }
            have += pf.length()
            progress(have)
        }
        if (resumed > 0) L.i("MeanVC2 model: ${dst.name} resuming, reusing the $resumed / ${urls.size} parts already downloaded")
        if (have != size) { pd.deleteRecursively(); throw java.io.IOException(tr("{0}: incomplete download (file length mismatch). Please download again", dst.name)) }
        val tmp = File(dst.parentFile, dst.name + ".part")
        tmp.delete()
        val md = java.security.MessageDigest.getInstance("SHA-256")
        tmp.outputStream().buffered(1 shl 20).use { out ->
            val b = ByteArray(1 shl 16)
            for (pf in files) {
                pf.inputStream().use { i -> while (true) { val n = i.read(b); if (n < 0) break; out.write(b, 0, n); md.update(b, 0, n) } }
                pf.delete()   // Delete while assembling, peak footprint about one file
            }
        }
        val got = md.digest().joinToString("") { "%02x".format(it) }
        pd.deleteRecursively()
        if (tmp.length() != size || !got.equals(sha, true)) {
            tmp.delete()
            throw java.io.IOException(tr("{0} checksum mismatch (sha256)", dst.name))
        }
        dst.delete()
        if (!tmp.renameTo(dst)) { tmp.delete(); throw java.io.IOException(tr("Rename failed: {0}", dst.name)) }
    }

    // ---------------------------------------------------------------- round5: manual import (not via repos)
    /** Import result of one file: [err] = null means passed; otherwise the reason shown to the user */
    class Imported(val spec: Mv2Import.Spec, val err: String?)

    /**
     * Manually import one MeanVC2 file: stream-write to <target>.part while computing sha256, verify size + sha256 against the built-in table ([Mv2Import]),
     * rename to the corresponding dir path only on success; on mismatch delete .part and report what is wrong. .ok*.json is not written here (see [finishImport]).
     */
    fun importOne(ctx: Context, spec: Mv2Import.Spec, input: java.io.InputStream, tick: (Long) -> Unit = {}): Imported {
        val dst = File(dir(ctx), spec.path); dst.parentFile?.mkdirs()
        val tmp = File(dst.parentFile, dst.name + ".part"); tmp.delete()
        val (n, sha) = tmp.outputStream().buffered(1 shl 20).use { o -> Mv2Import.copyHash(input, o, tick) }
        val bad = Mv2Import.mismatch(spec, n, sha)
        if (bad != null) {
            tmp.delete()
            L.w("MeanVC2 manual import: ${spec.name} verification mismatch ($bad: ${n} bytes sha256 ${sha.take(12)}…, expected ${spec.size} bytes ${spec.sha256.take(12)}…)")
            return Imported(spec, if (bad == "size") tr("{0} has the wrong size ({1} bytes, expected {2}); it may be incomplete or not the official file", spec.name, n, spec.size)
                else tr("{0} failed verification (sha256 mismatch); it isn't the official file or is corrupted", spec.name))
        }
        if (spec.speaker) speakerMeta(ctx).delete() else meta(ctx).delete()
        OrtLoad.dropCache(dst)
        dst.delete()
        if (!tmp.renameTo(dst)) { tmp.delete(); return Imported(spec, tr("Rename failed: {0}", dst.name)) }
        L.i("MeanVC2 manual import: ${spec.name} verification passed (${n shr 20} MB) → ${spec.path}")
        return Imported(spec, null)
    }

    /**
     * Post-import tidy-up: [verified] = file names that passed verification this time. Write .ok.json when all 5 realtime-bundle files are present with matching sizes (the files not imported this time are sha256-recomputed from the built-in table first);
     * write .ok_speaker.json when the encoder passes. Returns the realtime-bundle file names still missing (empty when complete).
     */
    fun finishImport(ctx: Context, verified: Set<String>): List<String> {
        val d = dir(ctx)
        if (Mv2Import.SPEAKER.name in verified) speakerMeta(ctx).writeText(JSONObject().put(Mv2Import.SPEAKER.path, Mv2Import.SPEAKER.size).toString())
        if (Mv2Import.STREAM.none { it.name in verified } && ready(ctx)) return emptyList()
        val oldMeta = runCatching { JSONObject(meta(ctx).readText()) }.getOrNull()
        val ok = HashSet(verified)
        for (sp in Mv2Import.STREAM) {
            if (sp.name in ok) continue
            val f = File(d, sp.path)
            if (!f.isFile || f.length() != sp.size) continue
            if (oldMeta?.optLong(sp.path, -1) == sp.size || sha256(f).equals(sp.sha256, true)) ok += sp.name
        }
        val miss = Mv2Import.missingStream(ok)
        if (miss.isEmpty()) {
            val m = JSONObject(); Mv2Import.STREAM.forEach { m.put(it.path, it.size) }
            meta(ctx).writeText(m.toString())
            L.i("MeanVC2 manual import: realtime set ready")
        }
        return miss
    }

    private fun sha256(f: File): String {
        val md = java.security.MessageDigest.getInstance("SHA-256")
        f.inputStream().use { i -> val b = ByteArray(1 shl 16); while (true) { val n = i.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
