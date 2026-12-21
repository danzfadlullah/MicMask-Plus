package com.taocrypt.micmask.repo

import java.io.File
import java.net.URL
import java.security.MessageDigest

/**
 * Pure logic for model-repository "voice previews" (no Android / org.json, easy to unit-test).
 *
 * Manifest format (all optional; old repositories without it show no preview):
 * - models[].preview = {"male":{url,sha256,size,duration,pitch},"female":{...}}: previews of the male / female source recordings converted through this voice;
 * - top-level previewSource = {text,tts,license,readme,"male":{url,sha256,size,duration,...},"female":{...}}: the original recordings before conversion.
 * url is resolved relative to the directory containing models.json, like other files ([resolve]). sha256 (64 hex digits) and size (>0) are required; a segment missing either is ignored.
 * Cache: cacheDir/previews/<voice id>/<male|female>.m4a, originals under cacheDir/previews/.source/; verified by size + sha256 before every playback,
 * deleted and re-downloaded on mismatch (also auto re-downloaded when a regenerated preview changes the sha).
 */
object VoicePreview {
    const val MALE = "male"
    const val FEMALE = "female"
    val KEYS = listOf(MALE, FEMALE)
    /** Cache directory name for originals: a voice id passed through [safeId] never starts with "." and cannot collide */
    const val SOURCE_DIR = ".source"

    /** One preview clip; [mirrors] are the same file (identical sha256 / size) in other enabled repositories (fall back in repository order) */
    data class Clip(val url: String, val sha256: String, val size: Long, val duration: Double = 0.0, val pitch: Int = 0,
                    val mirrors: List<String> = emptyList()) {
        val sources: List<String> get() = (listOf(url) + mirrors).distinct()
    }

    /** Top-level previewSource: original text / license / the two original clips */
    data class Source(val text: String = "", val license: String = "", val tts: String = "", val clips: Map<String, Clip> = emptyMap())

    private val HEX64 = Regex("^[0-9a-fA-F]{64}$")

    /** Same resolution as files / sounds in ModelRepo.fetch: http(s) URLs used as-is, otherwise relative to the manifest URL; "/..." is relative to the manifest's site */
    fun resolve(manifestUrl: String, raw: String): String = if (raw.startsWith("http")) raw else URL(URL(manifestUrl), raw).toString()

    /** Build a preview clip from manifest fields; returns null (segment ignored) when url is empty, sha256 is not 64 hex digits, or size <= 0 */
    fun clipOf(manifestUrl: String, rawUrl: String?, sha256: String?, size: Long, duration: Double, pitch: Int): Clip? {
        val u = rawUrl?.trim().orEmpty()
        val s = sha256?.trim().orEmpty()
        if (u.isEmpty() || !HEX64.matches(s) || size <= 0L) return null
        val abs = runCatching { resolve(manifestUrl, u) }.getOrNull() ?: return null
        return Clip(abs, s.lowercase(), size, if (duration.isFinite() && duration > 0) duration else 0.0, pitch)
    }

    /** Merge multiple repositories: [primary] wins; URLs of entries in [all] with identical sha256 and size become mirrors (deduplicated, order preserved) */
    fun withMirrors(primary: Clip, all: List<Clip>): Clip {
        val m = all.filter { it.sha256.equals(primary.sha256, true) && it.size == primary.size }
            .flatMap { listOf(it.url) + it.mirrors }.filter { it != primary.url }.distinct()
        return primary.copy(mirrors = (primary.mirrors + m).filter { it != primary.url }.distinct())
    }

    /** Cache directory name: keep only [A-Za-z0-9._-], replace other characters with _, strip leading dots (prevents ".", ".." and collisions with [SOURCE_DIR]) */
    fun safeId(id: String): String {
        val s = id.replace(Regex("[^A-Za-z0-9._-]"), "_").trimStart('.')
        return s.ifEmpty { "_" }
    }

    /** A null [voiceId] means the original recording */
    fun cacheFile(root: File, voiceId: String?, key: String): File {
        require(key in KEYS) { "bad preview key $key" }
        return File(File(root, if (voiceId == null) SOURCE_DIR else safeId(voiceId)), "$key.m4a")
    }

    /** Playback / state key: "<voice id>/male", ".source/male" for originals */
    fun token(voiceId: String?, key: String): String = (voiceId ?: SOURCE_DIR) + "/" + key

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins -> val b = ByteArray(1 shl 16); while (true) { val n = ins.read(b); if (n < 0) break; md.update(b, 0, n) } }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Cache hit: file exists, length equals size, sha256 matches */
    fun cacheHit(f: File, c: Clip): Boolean = f.isFile && f.length() == c.size && sha256(f).equals(c.sha256, true)

    /**
     * Ensure [dst] is the verified [c]: on a cache hit return true directly (not downloaded); otherwise delete the old file and call [download] (trying [Clip.sources] in order)
     * Verify again after downloading; on mismatch delete the file and throw IOException. Returning false means this was a fresh download.
     */
    fun ensure(dst: File, c: Clip, download: (sources: List<String>, dst: File) -> Unit): Boolean {
        if (cacheHit(dst, c)) return true
        dst.delete()
        dst.parentFile?.mkdirs()
        try {
            download(c.sources, dst)
            if (!cacheHit(dst, c)) throw java.io.IOException("preview checksum mismatch: ${dst.name}")
        } catch (t: Throwable) {
            dst.delete(); throw t
        }
        return false
    }

    /** Use the previously selected clip if still available; otherwise prefer male; null if neither exists */
    fun pickKey(saved: String?, available: Set<String>): String? = when {
        saved != null && saved in available -> saved
        MALE in available -> MALE
        FEMALE in available -> FEMALE
        else -> null
    }

    /** Pitch display: +12 / -12 / 0 */
    fun pitchText(p: Int): String = if (p > 0) "+$p" else p.toString()

    /** Playback progress 0..1 (returns 0 when duration is unknown or invalid) */
    fun progress(posMs: Int, durMs: Int): Float = if (durMs <= 0) 0f else (posMs.toFloat() / durMs).coerceIn(0f, 1f)
}
