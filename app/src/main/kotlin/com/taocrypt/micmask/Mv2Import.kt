package com.taocrypt.micmask

import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Pure rules for manual MeanVC2 model import (round5; no Android API, no tr() calls, JVM-tested by Mv2ImportTest).
 *
 * Expected size + sha256 come from the official model repo's meanvc2/hashes.json (MeanVC2-ONNX@2db9743 int8 bundle uploaded 2026-12-12), hardcoded here;
 * no repo addresses are written in the app. When repo files change version, update this table in sync (otherwise manual import rejects new-version files; online download is unaffected).
 */
object Mv2Import {
    /** [name] = file name recognized at import; [path] = relative path under MeanVc2Store.dir (same as the repo path) */
    data class Spec(val name: String, val path: String, val size: Long, val sha256: String, val speaker: Boolean)

    val STREAM = listOf(
        Spec("fbank.onnx", "fbank.onnx", 908_339L, "ecbe193170abe98a8c0ba9299e8fe21b418145aca924e351c667b9257c3e28c8", false),
        Spec("asr.int8.onnx", "asr.int8.onnx", 28_655_587L, "553869e3159af4497582072e66f09c16032a3b98ac2bad5c195b7443627616be", false),
        Spec("dit.int8.onnx", "dit.int8.onnx", 13_849_138L, "52ac682ed1790b196333d1dbf99fa2806b6c52076c85e438c9dede968572675a", false),
        Spec("vocos.int8.onnx", "vocos.int8.onnx", 12_998_461L, "a0dbd4c83708f6e787ceebf1c1b0833398dbdea6af770887d27b19119bba2e16", false),
        Spec("gtm.onnx", "gtm.onnx", 17_441_893L, "f03ff1e9da3c373445f7518fa36fc99980fe4326447235fa89ea1923f57ee224", false),
    )
    val SPEAKER = Spec("speaker.int8.onnx", "speaker/speaker.int8.onnx", 387_106_790L, "ccd31b45eb2162937b94921d6e64fdd2cf5bf77193ad6f738e85f06a914a95ca", true)
    val ALL = STREAM + SPEAKER

    /** Renames from repeated browser/cloud-drive downloads (same canon rule as importModelFiles): " (1)", "(2)", "-1", "_1", " copy" */
    private val DUP = Regex("""(?:\s*[（(]\d{1,3}[)）]|[-_ ]\d{1,3}|\s+copy)$""", RegexOption.IGNORE_CASE)

    /** Recognize which MeanVC2 file a file name refers to (strip directory, case-insensitive, strip repeated-download suffixes); null when not one */
    fun identify(displayName: String): Spec? {
        val n = displayName.substringAfterLast('/').substringAfterLast('\\').trim()
        ALL.firstOrNull { it.name.equals(n, ignoreCase = true) }?.let { return it }
        // Suffix goes before the last extension: asr.int8 (1).onnx
        val ext = n.substringAfterLast('.', "")
        val stem = n.substringBeforeLast('.')
        val cand = (stem.replace(DUP, "") + if (ext.isEmpty()) "" else ".$ext").trim()
        return ALL.firstOrNull { it.name.equals(cand, ignoreCase = true) }
    }

    /** Copy while computing sha256 (streaming, never fully in memory): returns (byte count, lowercase hex sha256); [tick] receives cumulative bytes */
    fun copyHash(input: InputStream, out: OutputStream, tick: (Long) -> Unit = {}): Pair<Long, String> {
        val md = MessageDigest.getInstance("SHA-256")
        val b = ByteArray(1 shl 16); var n = 0L; var last = 0L
        while (true) {
            val k = input.read(b); if (k < 0) break
            out.write(b, 0, k); md.update(b, 0, k); n += k
            if (n - last >= (4L shl 20)) { last = n; tick(n) }
        }
        tick(n)
        return n to md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Verification result: null = passed; "size" = size mismatch; "sha" = content (sha256) mismatch */
    fun mismatch(spec: Spec, size: Long, sha: String): String? = when {
        size != spec.size -> "size"
        !sha.equals(spec.sha256, ignoreCase = true) -> "sha"
        else -> null
    }

    /** Which realtime-bundle files are still missing (by file names that passed verification in [have]) */
    fun missingStream(have: Collection<String>): List<String> = STREAM.map { it.name }.filter { it !in have }
}
