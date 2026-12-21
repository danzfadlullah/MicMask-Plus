package com.taocrypt.micmask

import micmask.core.VocoderSplit
import java.io.File

/** Only this dual-output export has been compared bit for bit with its v1 subgraph. */
internal object RvcHubertV1 {
    private const val SOURCE_SHA = "a2e68d92b6f172c5bbffcae0c957c21e2edfd638f91bd1833ecdd6c176f65cd0"
    private const val HEAD_SHA = "8b7b62da634853c0ece834336509aa549070ddec1f9c1a53bceb7008f47cf53c"
    private const val SOURCE_SIZE = 123262434L
    private const val HEAD_SIZE = 101674419L
    private var verified = ""
    /** Sources already failed in this process (identity string): never re-read 123 MB for sha, never regenerate */
    private val failed = HashSet<String>()

    /**
     * Return the verified feat9-derived model; null when unavailable, callers use the full HuBERT (RVC_HUBERT fallback=full).
     * sidefx fixes:
     * - Verification result recorded in .ortcache/hubert-feat9-v1.ok (source and derived file paths / sizes / mtimes), so later processes no longer sha256 224 MB every time;
     * - Generation failures recorded in .ortcache/hubert-feat9-v1.failed (source identity), the same source is never regenerated repeatedly; retry only when the source file changes (size or time);
     * - When free space is below 2 x derived size, do not generate (no failure recorded, retry when space suffices).
     */
    @Synchronized fun model(source: File): File? {
        if (source.length() != SOURCE_SIZE) return null
        val cache = File(source.absoluteFile.parentFile, ".ortcache")
        val out = File(cache, "hubert-feat9-v1.onnx")
        val okMark = File(cache, "hubert-feat9-v1.ok")
        val failMark = File(cache, "hubert-feat9-v1.failed")
        val src = "${source.absolutePath}:${source.length()}:${source.lastModified()}"
        fun identity() = "$src:${out.lastModified()}:${out.length()}"
        if (verified == identity()) return out
        if (src in failed) return null
        if (runCatching { failMark.readText() }.getOrNull() == src) { failed += src; return null }
        if (out.length() == HEAD_SIZE && runCatching { okMark.readText() }.getOrNull() == identity()) { verified = identity(); return out }
        if (QnnPack.sha256(source) != SOURCE_SHA) { failed += src; return null }
        if (out.length() != HEAD_SIZE || QnnPack.sha256(out) != HEAD_SHA) {
            cache.mkdirs()
            if (cache.usableSpace in 0 until 2 * HEAD_SIZE) {
                L.w("RVC_HUBERT derived model: insufficient space (${cache.usableSpace shr 20} MB left), using the full HuBERT this time"); failed += src; return null
            }
            try {
                writeAtomic(out) { tmp ->
                    VocoderSplit.writeHubertV1(VocoderSplit.map(source), tmp)
                    check(QnnPack.sha256(tmp) == HEAD_SHA) { "HuBERT v1 derived model verification failed" }
                }
            } catch (e: Throwable) {
                if (e is InterruptedException || e is java.util.concurrent.CancellationException ||
                    (e !is Exception && e !is OutOfMemoryError)) throw e
                failed += src
                runCatching { writeAtomic(failMark) { it.writeText(src) } }
                L.w("RVC_HUBERT derived model generation failed, using the full HuBERT afterwards, will not regenerate: ${e.message}")
                return null
            }
        }
        verified = identity()
        runCatching { writeAtomic(okMark) { it.writeText(verified) } }
        failMark.delete()
        return out
    }
}
