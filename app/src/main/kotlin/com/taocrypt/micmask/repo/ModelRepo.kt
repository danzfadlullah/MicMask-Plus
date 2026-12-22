package com.taocrypt.micmask.repo

import com.taocrypt.micmask.writeAtomic
import com.taocrypt.micmask.tr

import android.content.Context
import com.taocrypt.micmask.L
import com.taocrypt.micmask.ModelStore
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Online model repository.
 *
 * Place a models.json (manifest) at the repository root; format:
 * {
 *   "version": 1,
 *   "base": [ {"name":"hubert_dyn8.onnx","url":"base/hubert_dyn8.onnx","sha256":"…","size":122470000} , … ],
 *   "models": [
 *     {"id":"myvoice","name":"My Voice","author":"...","desc":"...","license":"...","sr":48000,
 *      "files":[ {"name":"myvoice_stream_b50_qdq.onnx","url":"myvoice/myvoice_stream_b50_qdq.onnx","sha256":"…","size":41800000} ]}
 *   ]
 * }
 * url may be an absolute address or a path relative to the directory containing the manifest (GitHub raw / HF resolve both work).
 * base = feature models shared by all voices (hubert/rmvpe), downloaded only when missing (together with any voice download).
 * pitch = optional pitch model (currently only FCPE: {"name":"fcpe_q8.onnx","url":"...","sha256":"...","size":...}); from version 2.1.1-alpha.27 on,
 *   it is downloaded only when the user selects that pitch algorithm. Deliberately kept out of base: old versions read only a fixed set of top-level sections (JSONObject.optJSONArray)
 *   and ignore an unrecognized "pitch" section entirely; placed in base, old versions would count it as a "missing base file" when downloading a voice, and its file name not being in the allowlist would report an "invalid file name" error.
 * Large files may use "parts":[url...] (concatenated in order; sha256/size describe the assembled whole); url still holds the first part for old-version compatibility.
 * Downloads write .part first, verify sha256 (only when present in the manifest), then rename into ModelStore.internalDir.
 */
object ModelRepo {

    data class RFile(val name: String, val url: String, val sha256: String, val size: Long, val parts: List<String> = emptyList())
    data class RModel(
        val id: String, val name: String, val author: String, val desc: String,
        val license: String, val files: List<RFile>,
        /** Category: "gender" from info.json / the manifest: male / female / anime, everything else counts as other */
        val gender: String = "other",
        /** Which repository it came from (address, filled in by fetchAll) */
        val repo: String = "",
        /** Optional preview: manifest "preview":{"male":{...},"female":{...}}, keys are only male / female; empty when absent (no preview shown), see VoicePreview */
        val preview: Map<String, VoicePreview.Clip> = emptyMap(),
    ) {
        val totalSize: Long get() = files.sumOf { it.size }
    }
    /** Sound-pack asset: manifest "sounds":[{"pack":"variety","name":"applause","url":"sounds/variety/applause.mp3","sha256":"...","size":123}] */
    data class RSound(val pack: String, val name: String, val url: String, val sha256: String, val size: Long) {
        val id: String get() = "$pack/$name"
    }
    /** TTS (GPT-SoVITS) file: manifest "tts":[{"name":"bert.onnx","path":"bert.onnx"|"ref/ref_joy.refbin","url":"tts/...","sha256":"...","size":1}] */
    data class RTts(val path: String, val url: String, val sha256: String, val size: Long, val parts: List<String> = emptyList())
    data class Manifest(val base: List<RFile>, val models: List<RModel>, val sounds: List<RSound> = emptyList(), val tts: List<RTts> = emptyList(),
                        /** File voice conversion (sentence-level): full synthesizer + retrieval index, manifest "file":[...] */
                        val file: List<RFile> = emptyList(),
                        /** Optional pitch model (FCPE), manifest "pitch":[...]; fetchAll does not deduplicate, entries from every repository are kept in repository order and tried in turn when downloading */
                        val pitch: List<RFile> = emptyList(),
                        /** fetchAll: repositories that could not be fetched, with reasons */
                        val errors: List<String> = emptyList(),
                        /** Optional: top-level "previewSource" (original recordings for previews), null when absent */
                        val previewSource: VoicePreview.Source? = null) {
        val ttsSize: Long get() = tts.sumOf { it.size }
    }

    /**
     * after-211: automatically fix a repository address entered by the user (used when adding / editing a repository):
     * strip all whitespace and zero-width characters; convert Chinese / full-width punctuation to half-width (see the map in the code below);
     * fix mistyped scheme heads (htps, http:/, https//, hhttps, HTTPS, duplicated scheme heads, etc.) to http(s)://;
     * prepend https:// when no scheme head was given (owner/repo shorthand is kept unchanged).
     */
    fun normalizeInput(input: String): String {
        var s = input.filterNot { it.isWhitespace() || it == '\u200B' || it == '\u200C' || it == '\u200D' || it == '\uFEFF' || it == '\u3000' }
        val map = mapOf('：' to ':', '／' to '/', '。' to '.', '．' to '.', '，' to ',', '？' to '?', '＝' to '=', '＆' to '&',
            '＃' to '#', '％' to '%', '～' to '~', '＿' to '_', '－' to '-', '＼' to '/', '\\' to '/')
        s = s.map { map[it] ?: it }.joinToString("")
        s = s.trim('"', '\'', '“', '”', '‘', '’', '<', '>', '(', ')', '（', '）', '[', ']', '【', '】', '《', '》')
        // Scheme head: the letters look like http / https (extra/missing letters and any case allowed); fix any wrong number of colons and slashes after it
        val m = Regex("^([A-Za-z]{3,6})[:;]*/*", RegexOption.IGNORE_CASE).find(s)
        if (m != null) {
            val w = m.groupValues[1].lowercase()
            val sep = m.value.substring(m.groupValues[1].length)
            val looksHttp = w.length >= 3 && w.count { it == 't' } >= 1 && w.first() == 'h' && w.all { it in "htps" }
            if (looksHttp && (sep.isNotEmpty() || w != "http" && w != "https")) {
                s = (if ('s' in w) "https://" else "http://") + s.substring(m.value.length)
            }
        }
        // Duplicated scheme head https://https://x
        while (Regex("^https?://https?:/*", RegexOption.IGNORE_CASE).containsMatchIn(s))
            s = s.replaceFirst(Regex("^https?://", RegexOption.IGNORE_CASE), "")
        // Lowercase the host name, keep the path as-is
        Regex("^(https?://)([^/?#]+)(.*)$").matchEntire(s)?.let { r -> s = r.groupValues[1] + r.groupValues[2].lowercase() + r.groupValues[3] }
        if (!s.startsWith("http://") && !s.startsWith("https://") && s.isNotEmpty()) {
            val shorthand = Regex("^[\\w-]+/[\\w.-]+$").matches(s)
            if (!shorthand) s = "https://" + s.trimStart('/')
        }
        return s.replace(Regex("(?<!:)/{2,}"), "/")
    }

    /** User-entered repository address -> manifest URL. Accepts a direct models.json link or a GitHub repository home page. */
    fun manifestUrl(input: String): String {
        val s = input.trim().trimEnd('/')
        if (s.isEmpty()) return ""
        if (s.endsWith(".json")) return s
        // https://cnb.cool|cnb.build/group/repo[/-/tree/branch] -> raw (CNB domestic/international)
        Regex("^(?:https?://)?(cnb\\.(?:cool|build))/(.+?)(?:\\.git)?(?:/-/tree/([^/]+))?$").matchEntire(s)?.let { m ->
            val br = m.groupValues[3].ifEmpty { "main" }
            return "https://${m.groupValues[1]}/${m.groupValues[2]}/-/git/raw/$br/models.json"
        }
        // https://modelscope.cn/models/owner/repo[/files|/summary|/tree/branch] -> resolve (ModelScope domestic/international site)
        Regex("^(?:https?://)?(?:www\\.)?(modelscope\\.(?:cn|ai))/models/([^/]+)/([^/]+?)(?:/(?:files|summary|feedback))?(?:/tree/([^/]+))?$").matchEntire(s)?.let { m ->
            val br = m.groupValues[4].ifEmpty { "master" }
            return "https://${m.groupValues[1]}/models/${m.groupValues[2]}/${m.groupValues[3]}/resolve/$br/models.json"
        }
        // https://github.com/owner/repo[/tree/branch] → raw
        Regex("^https?://github\\.com/([^/]+)/([^/]+?)(?:\\.git)?(?:/tree/([^/]+))?$").matchEntire(s)?.let { m ->
            val br = m.groupValues[3].ifEmpty { "main" }
            return "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/$br/models.json"
        }
        // owner/repo shorthand
        Regex("^([\\w.-]+)/([\\w.-]+)$").matchEntire(s)?.let { m ->
            return "https://raw.githubusercontent.com/${m.groupValues[1]}/${m.groupValues[2]}/main/models.json"
        }
        return "$s/models.json"
    }

    /** Convert non-ASCII characters such as those in Chinese paths to %XX */
    private fun ascii(url: String): URL = URL(url).let { u ->
        URL(java.net.URI(u.protocol, u.userInfo, u.host, u.port, java.net.URLDecoder.decode(u.path.replace("+", "%2B"), "UTF-8"), u.query, null).toASCIIString())
    }

    /** The download turned out to be a Git LFS pointer rather than the file itself */
    private fun checkLfs(f: File) {
        if (f.length() in 1..1024 && f.readText(Charsets.UTF_8).startsWith("version https://git-lfs"))
            throw java.io.IOException(tr("{0} is an LFS pointer in the repository and the raw URL can't fetch the content; put this file in a Release asset and use an absolute URL in the manifest", f.name))
    }

    private fun open(url: String): HttpURLConnection {
        var u = ascii(url)
        repeat(6) {
            val c = (u.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 30000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MicMask")
            }
            val code = try { c.responseCode } catch (e: java.io.IOException) { c.disconnect(); throw e }
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: throw java.io.IOException(tr("Redirect without location"))
                c.disconnect(); u = URL(u, loc); return@repeat
            }
            if (code != 200) { c.disconnect(); throw java.io.IOException("HTTP $code：$u") }
            return c
        }
        throw java.io.IOException(tr("Too many redirects"))
    }

    /**
     * Multiple repositories: fetch each manifest and merge. Voices deduplicated by id, sounds by pack/name, base / file voice conversion / TTS by file name; earlier repositories win.
     * One failing repository does not affect the others; reasons go into errors; an exception is thrown only when all fail.
     */
    fun fetchAll(inputs: List<String>): Manifest {
        val ok = ArrayList<Manifest>(); val err = ArrayList<String>()
        for (u in inputs) runCatching { fetch(u).let { m -> m.copy(models = m.models.map { it.copy(repo = u) }) } }.onSuccess { ok += it }.onFailure {
            L.w("Model repository $u fetch failed: ${it.message}"); err += (u.substringAfter("://").take(40) + "：" + (it.message ?: tr("Unknown error")))
        }
        if (ok.isEmpty()) throw java.io.IOException(err.joinToString("；"))
        fun <T, K> merge(sel: (Manifest) -> List<T>, key: (T) -> K) = ok.flatMap(sel).distinctBy(key)
        // Previews: the highest-priority repository wins; previews with the same id and sha256 / size in other repositories serve as mirrors (ModelScope / CNB / self-hosted repositories fall back in order)
        val allModels = ok.flatMap { it.models }
        val models = merge({ it.models }, { it.id }).map { m ->
            if (m.preview.isEmpty()) m else m.copy(preview = m.preview.mapValues { (k, c) ->
                VoicePreview.withMirrors(c, allModels.filter { it.id == m.id }.mapNotNull { it.preview[k] }) })
        }
        val srcs = ok.mapNotNull { it.previewSource }
        val previewSource = srcs.firstOrNull()?.let { s -> s.copy(clips = s.clips.mapValues { (k, c) -> VoicePreview.withMirrors(c, srcs.mapNotNull { it.clips[k] }) }) }
        return Manifest(base = merge({ it.base }, { it.name }), models = models,
            sounds = merge({ it.sounds }, { it.id }), tts = merge({ it.tts }, { it.path }), file = merge({ it.file }, { it.name }),
            pitch = ok.flatMap { it.pitch }, errors = err, previewSource = previewSource)
    }

    fun fetch(repoInput: String): Manifest {
        val mu = manifestUrl(repoInput)
        require(mu.isNotEmpty()) { tr("No model repository set yet") }
        val text = open(mu).let { c -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.also { c.disconnect() } }
        return parse(mu, text)
    }

    /** Check result when adding a repository: non-empty error = unusable; warnings = usable but irregular; summary = content overview */
    data class Check(val manifestUrl: String, val error: String = "", val warnings: List<String> = emptyList(), val summary: String = "")

    /**
     * after-211: before adding / editing a repository, fetch the manifest once and check its format, flagging irregularities immediately (instead of only reporting "some repositories failed to load" at refresh time).
     * Reads the manifest only; does not download model files.
     */
    fun check(repoInput: String): Check {
        val mu = manifestUrl(normalizeInput(repoInput))
        if (mu.isEmpty()) return Check(mu, tr("No model repository set yet"))
        if (!mu.startsWith("http://") && !mu.startsWith("https://")) return Check(mu, tr("The address must start with http:// or https://"))
        val text = try { open(mu).let { c -> c.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }.also { c.disconnect() } } }
            catch (e: Exception) { return Check(mu, tr("Can't open manifest {0}: {1}", mu, e.message ?: e.javaClass.simpleName)) }
        return checkText(mu, text)
    }

    /** Plain-text check (for unit tests) */
    internal fun checkText(mu: String, text: String): Check {
        val t = text.trimStart('\uFEFF', ' ', '\n', '\r', '\t')
        if (t.startsWith("<")) return Check(mu, tr("This address returns a web page, not models.json. Use the repository home page or the raw link to the manifest"))
        if (t.startsWith("version https://git-lfs")) return Check(mu, tr("models.json is an LFS pointer. Don't store the manifest in LFS"))
        val root = try { JSONObject(t) } catch (e: Exception) { return Check(mu, tr("models.json is not valid JSON: {0}", e.message ?: "")) }
        val m = try { parse(mu, t) } catch (e: Exception) { return Check(mu, tr("Manifest field missing or wrong type: {0}", e.message ?: "")) }
        val total = m.models.size + m.sounds.size + m.base.size + m.tts.size + m.file.size + m.pitch.size
        if (total == 0) return Check(mu, tr("The manifest is empty (models, sounds, base, etc. are all empty or missing)"))
        val w = ArrayList<String>()
        val ids = m.models.groupBy { it.id }.filter { it.value.size > 1 }.keys
        if (ids.isNotEmpty()) w += tr("Duplicate voice ids: {0} (only the first is shown)", ids.take(3).joinToString("、"))
        m.models.filter { it.files.isEmpty() }.takeIf { it.isNotEmpty() }?.let { l -> w += tr("{0} voices have no files and can't be downloaded: {1}", l.size, l.take(3).joinToString("、") { it.id }) }
        val all = m.models.flatMap { it.files } + m.base + m.file + m.pitch
        all.filter { it.sha256.isEmpty() }.takeIf { it.isNotEmpty() }?.let { l -> w += tr("{0} files have no sha256, so downloads can't be verified: {1}", l.size, l.take(3).joinToString("、") { it.name }) }
        all.filter { it.size <= 0L }.takeIf { it.isNotEmpty() }?.let { l -> w += tr("{0} files have no size, so progress and completeness can't be checked: {1}", l.size, l.take(3).joinToString("、") { it.name }) }
        val sum = tr("{0} voices, {1} sounds, {2} base files", m.models.size, m.sounds.size, m.base.size)
        return Check(mu, warnings = w, summary = sum)
    }

    /** Parse manifest text (shared by fetch and check) */
    internal fun parse(mu: String, text: String): Manifest {
        val root = JSONObject(text.trimStart('\uFEFF'))
        val baseDir = mu.substringBeforeLast('/') + "/"
        // Relative paths resolve against the manifest's directory; "/..." against the manifest's site (the same manifest works on domestic cnb.cool / international cnb.build)
        fun abs(raw: String): String = VoicePreview.resolve(mu, raw)
        // Preview section: {"male":{...},"female":{...}}; a segment with incomplete fields is ignored (VoicePreview.clipOf), a wholly missing section means no preview
        fun clips(o: JSONObject?): Map<String, VoicePreview.Clip> = if (o == null) emptyMap() else VoicePreview.KEYS.mapNotNull { k ->
            val c = o.optJSONObject(k) ?: return@mapNotNull null
            VoicePreview.clipOf(mu, c.optString("url", ""), c.optString("sha256", ""), c.optLong("size", 0L),
                c.optDouble("duration", 0.0), c.optInt("pitch", 0))?.let { k to it }
        }.toMap()
        fun parts(o: JSONObject): List<String> = o.optJSONArray("parts")?.let { a -> (0 until a.length()).map { abs(a.getString(it)) } } ?: emptyList()
        fun files(a: org.json.JSONArray?): List<RFile> = if (a == null) emptyList() else (0 until a.length()).map { i ->
            val o = a.getJSONObject(i)
            val raw = o.getString("url")
            RFile(o.getString("name"), abs(raw),
                o.optString("sha256", ""), o.optLong("size", 0L), parts(o))
        }
        val ms = root.optJSONArray("models")
        val models = if (ms == null) emptyList() else (0 until ms.length()).map { i ->
            val o = ms.getJSONObject(i)
            RModel(o.getString("id"), o.optString("name", o.getString("id")), o.optString("author", ""),
                o.optString("desc", ""), o.optString("license", ""), files(o.optJSONArray("files")),
                o.optString("gender", "").lowercase().let { if (it in setOf("female", "male", "anime")) it else "other" },
                preview = clips(o.optJSONObject("preview")))
        }
        val ss = root.optJSONArray("sounds")
        val sounds = if (ss == null) emptyList() else (0 until ss.length()).map { i ->
            val o = ss.getJSONObject(i); val raw = o.getString("url")
            RSound(o.optString("pack", "Repository"), o.optString("name", raw.substringAfterLast('/').substringBeforeLast('.')),
                abs(raw), o.optString("sha256", ""), o.optLong("size", 0L))
        }
        val ta = root.optJSONArray("tts")
        val tts = if (ta == null) emptyList() else (0 until ta.length()).map { i ->
            val o = ta.getJSONObject(i); val raw = o.getString("url")
            RTts(o.optString("path", o.optString("name")), abs(raw),
                o.optString("sha256", ""), o.optLong("size", 0L), parts(o))
        }
        val pitch = files(root.optJSONArray("pitch"))
        val previewSource = root.optJSONObject("previewSource")?.let { o ->
            VoicePreview.Source(o.optString("text", ""), o.optString("license", ""), o.optString("tts", ""), clips(o))
        }?.takeIf { it.clips.isNotEmpty() }
        L.i("Model repository $mu: ${models.size} voices, ${root.optJSONArray("base")?.length() ?: 0} base files, ${sounds.size} sounds, ${tts.size} TTS, ${pitch.size} pitch models, ${models.count { it.preview.isNotEmpty() }} previews")
        return Manifest(files(root.optJSONArray("base")), models, sounds, tts, files(root.optJSONArray("file")), pitch, previewSource = previewSource)
    }

    /** Whether this voice is installed locally (at least one synthesizer file present) */
    fun installed(ctx: Context, m: RModel): Boolean =
        m.files.any { ModelStore.locate(ctx, it.name) != null }

    /** Synthesizer files of an installed voice that are missing locally (e.g. only b50 downloaded, standard tier missing); empty when not installed */
    fun missing(ctx: Context, m: RModel): List<RFile> {
        val miss = m.files.filter { ModelStore.locate(ctx, it.name) == null }
        return if (miss.size < m.files.size) miss else emptyList()
    }

    /**
     * Download one voice (together with any missing base files). [progress] callback reports 0..1.
     * Only legitimate file names are accepted (known to ModelStore, or <voice>_stream_...onnx), preventing strange paths from the manifest.
     */
    fun download(ctx: Context, man: Manifest, m: RModel, onlyMissing: Boolean = false, progress: (Float, String) -> Unit) {
        // Base files: download the missing ones; also re-download files the app itself placed in the internal directory whose size disagrees with the manifest (repository updated, e.g. hubert gained v1 feature output)
        val inner = ModelStore.internalDir(ctx)
        val need = man.base.filter { b ->
            val cur = ModelStore.locate(ctx, b.name)
            cur == null || (b.size > 0 && cur.parentFile == inner && cur.length() != b.size)
        } + (if (onlyMissing) m.files.filter { ModelStore.locate(ctx, it.name) == null } else m.files)
        if (onlyMissing) L.i("Completing voice ${m.id}: missing ${need.joinToString { it.name }}")
        for (f in need) {
            val okName = f.name == f.name.substringAfterLast('/') &&
                (f.name in ModelStore.required || f.name in ModelStore.optional || ModelStore.VOICE_RE.matches(f.name))
            require(okName) { tr("Invalid file name in manifest: {0}", f.name) }
        }
        val total = need.sumOf { it.size }.coerceAtLeast(1L)
        var done = 0L
        val dir = ModelStore.internalDir(ctx).also { it.mkdirs() }
        for (f in need) {
            val dst = File(dir, f.name)
            if (dst.exists() && f.size > 0 && dst.length() == f.size && (f.sha256.isEmpty() || sha256(dst) == f.sha256.lowercase())) {
                done += f.size; progress(done.toFloat() / total, f.name); continue
            }
            receive(f.parts.ifEmpty { listOf(f.url) }, dst, f.size, f.sha256) { bytes ->
                progress(((done + bytes).toFloat() / total).coerceAtMost(1f), f.name)
            }
            done += dst.length()
            ModelStore.dropExternal(ctx, f.name, "Repository download")
            L.i("Repository download complete ${f.name} ${dst.length() / 1048576}MB")
        }
        progress(1f, "")
    }

    /** Download the file voice conversion (sentence-level) model: synthesizer + index + missing base files */
    fun downloadFileModel(ctx: Context, man: Manifest, progress: (Float, String) -> Unit) {
        require(man.file.isNotEmpty()) { tr("No sentence model in the repository") }
        download(ctx, man, RModel("file", tr("Sentence model"), "", "", "", man.file), progress = progress)
    }

    /** TTS file name allowlist (including the ref/ subdirectory), preventing strange paths from the manifest */
    private val TTS_RE = Regex("^(?:[\\w.]+\\.(?:onnx|data|txt)|ref/[\\w.]+\\.(?:refbin|txt))$")

    /** Download all TTS files to [dst] (only those missing or with mismatched size/checksum). */
    fun downloadTts(man: Manifest, dst: File, progress: (Float, String) -> Unit) {
        require(man.tts.isNotEmpty()) { tr("No TTS model in the repository") }
        man.tts.forEach { require(TTS_RE.matches(it.path)) { tr("Invalid TTS path in manifest: {0}", it.path) } }
        val total = man.ttsSize.coerceAtLeast(1L)
        var done = 0L
        for (f in man.tts) {
            val out = File(dst, f.path).also { it.parentFile?.mkdirs() }
            if (out.exists() && f.size > 0 && out.length() == f.size && (f.sha256.isEmpty() || sha256(out) == f.sha256.lowercase())) {
                done += f.size; progress(done.toFloat() / total, f.path); continue
            }
            receive(f.parts.ifEmpty { listOf(f.url) }, out, f.size, f.sha256) { bytes ->
                progress(((done + bytes).toFloat() / total).coerceAtMost(1f), f.path)
            }
            done += out.length()
            L.i("TTS download complete ${f.path} ${out.length() / 1048576}MB")
        }
        progress(1f, "")
    }

    /**
     * Download one asset and decode it into the sound pack. round6: [progress] reports downloaded bytes (about every 0.2 s); data reads feed [DownloadNetHint] (slow-download hint),
     * and the caller hands failures to DownloadNetHint.failed (network problems show the "slow or interrupted download?" sound-pack variant).
     */
    fun downloadSound(ctx: Context, s: RSound, progress: (Long) -> Unit = {}): com.taocrypt.micmask.SoundBoard.Sound {
        val tmp = File(ctx.cacheDir, "sfx_${System.currentTimeMillis()}.${s.url.substringAfterLast('.').take(5)}")
        val md = MessageDigest.getInstance("SHA-256")
        val c = open(s.url)
        try { c.inputStream.use { ins -> tmp.outputStream().use { out ->
            val b = ByteArray(1 shl 16); var tot = 0L; var lastTick = 0L
            while (true) { val n = ins.read(b); if (n < 0) break; out.write(b, 0, n); md.update(b, 0, n); tot += n
                DownloadNetHint.bytes(n.toLong())
                val now = System.nanoTime()
                if (now - lastTick >= 200_000_000L) { progress(tot); lastTick = now }
                if (tot > 200L shl 20) throw java.io.IOException(tr("Asset too large")) }
            progress(tot)
            val length = c.contentLengthLong
            if (c.contentEncoding == null && length >= 0 && tot != length) throw java.io.EOFException(tr("{0} download incomplete (connection interrupted), please try again", s.name))
        } } } finally { c.disconnect() }
        try {
            checkLfs(tmp)
            val hex = md.digest().joinToString("") { "%02x".format(it) }
            if (s.sha256.isNotEmpty() && hex != s.sha256.lowercase()) throw java.io.IOException(tr("{0} checksum failed", s.name))
            return if (tmp.name.endsWith(".mim3", true)) com.taocrypt.micmask.SoundBoard.importMim3(ctx, tmp, s.name).first()
                   else com.taocrypt.micmask.SoundBoard.importFile(ctx, tmp, s.pack, s.name)
        } finally { tmp.delete() }
    }

    /**
     * Direct-link download of a single file (fixed files not in a repository manifest, such as speaker-embedding models): [mirrors] are several addresses for the same file, tried in order,
     * writing .part first and renaming to [dst] after verifying size and sha256. Returns immediately when already present and valid. Throws when every address fails (with each address's reason).
     */
    fun downloadDirect(mirrors: List<String>, dst: File, sha256: String, size: Long, progress: (Float) -> Unit) =
        downloadMirrors(mirrors.map { listOf(it) }, dst, sha256, size, progress = progress)

    /**
     * Optional pitch model (manifest pitch section, currently only FCPE): find the entry named [name] in [man].pitch,
     * take the first (highest-priority repository) as authoritative, and treat entries with the same sha256 in every repository as mirrors falling back in repository order;
     * parts are concatenated as usual, and sha256 + size must match. Returns false (no throw) when no repository has this file.
     */
    fun downloadPitch(man: Manifest, name: String, dst: File, progress: (Float) -> Unit): Boolean {
        val all = man.pitch.filter { it.name == name && it.sha256.isNotEmpty() }
        val first = all.firstOrNull() ?: return false
        val src = all.filter { it.sha256.equals(first.sha256, true) && it.size == first.size }
            .map { it.parts.ifEmpty { listOf(it.url) } }.distinct()
        downloadMirrors(src, dst, first.sha256, first.size, progress = progress)
        return true
    }

    /**
     * Download a preview clip to [dst] (cache directory): try [VoicePreview.Clip.sources] in order (this repository's address + same-sha mirrors from other repositories),
     * using the same receive path as models (.part -> verify size / sha256 -> rename). Throws when all fail.
     */
    fun downloadPreview(c: VoicePreview.Clip, dst: File) =
        downloadMirrors(c.sources.map { listOf(it) }, dst, c.sha256, c.size, hint = false) { }

    /** Each item of [sources] is one source of the same file (a single address or parts to concatenate in order); tried in order, the first success wins */
    private fun downloadMirrors(sources: List<List<String>>, dst: File, sha256: String, size: Long, hint: Boolean = true, progress: (Float) -> Unit) {
        if (dst.isFile && dst.length() == size && sha256(dst) == sha256.lowercase()) { progress(1f); return }
        dst.parentFile?.mkdirs()
        val errs = ArrayList<String>()
        for (u in sources) {
            val r = runCatching {
                receive(u, dst, size, sha256, hint) { bytes ->
                    progress((bytes.toFloat() / size.coerceAtLeast(1L)).coerceAtMost(1f))
                }
            }
            if (r.isSuccess) { L.i("Direct-link download complete ${dst.name} ${dst.length() / 1048576}MB (${u.first()})"); progress(1f); return }
            val why = r.exceptionOrNull()?.let { it.message ?: it.javaClass.simpleName } ?: "?"
            L.w("Direct-link download failed ${dst.name} (${u.first()}): $why")
            errs += u.first().substringAfter("://").substringBefore('/') + "：" + why
        }
        throw java.io.IOException(errs.joinToString("；"))
    }

    @JvmName("receive")
    internal fun receive(urls: List<String>, dst: File, size: Long, expectedSha: String, hint: Boolean = true, progress: (Long) -> Unit) {
        require(urls.isNotEmpty())
        writeAtomic(dst.absoluteFile) { tmp ->
            java.io.RandomAccessFile(tmp, "rw").use { out ->
                val buf = ByteArray(1 shl 16)
                var lastTick = 0L
                for (url in urls) {
                    val start = out.filePointer
                    var retried = false
                    while (true) {
                        try {
                            val c = open(url)
                            try {
                                c.inputStream.buffered().use { input ->
                                    val prefix = "version https://git-lfs".toByteArray()
                                    input.mark(prefix.size)
                                    val peek = java.io.DataInputStream(input)
                                    val head = ByteArray(prefix.size)
                                    try { peek.readFully(head) } catch (_: java.io.EOFException) { }
                                    input.reset()
                                    if (head.contentEquals(prefix)) throw java.io.IOException(tr("{0} downloaded as an LFS pointer; this object hasn't been uploaded to the repository yet", dst.name))
                                    while (true) {
                                        val n = input.read(buf)
                                        if (n < 0) break
                                        out.write(buf, 0, n)
                                        if (hint) DownloadNetHint.bytes(n.toLong())
                                        val now = System.nanoTime()
                                        if (now - lastTick >= 200_000_000L) { progress(out.filePointer); lastTick = now }
                                    }
                                    val length = c.contentLengthLong
                                    if (c.contentEncoding == null && length >= 0 && out.filePointer - start != length)
                                        throw java.io.EOFException("Model shard ended early")
                                }
                            } finally { c.disconnect() }
                            break
                        } catch (e: java.io.IOException) {
                            val interruptedTransfer = e is java.net.SocketException || e is java.net.SocketTimeoutException ||
                                e is java.io.EOFException || (e is java.net.ProtocolException && e.message.orEmpty().contains("end of stream", true))
                            if (retried || !interruptedTransfer || Thread.currentThread().isInterrupted) throw e
                            retried = true
                            if (hint) DownloadNetHint.retry(e)
                            out.setLength(start); out.seek(start)
                            progress(start)
                            L.w("Model download shard retry: ${dst.name} kept ${start} bytes, ${e.javaClass.simpleName}")
                        }
                    }
                }
            }
            if (tmp.length() == 0L || (size > 0 && tmp.length() != size))
                throw java.io.IOException(tr("{0}: incomplete download (file length mismatch). Please download again", dst.name))
            if (expectedSha.isNotEmpty() && !sha256(tmp).equals(expectedSha, ignoreCase = true))
                throw java.io.IOException(tr("{0} checksum mismatch (sha256)", dst.name))
        }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins -> val b = ByteArray(1 shl 16); while (true) { val n = ins.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
