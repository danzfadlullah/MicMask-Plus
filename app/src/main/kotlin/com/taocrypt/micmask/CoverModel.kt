package com.taocrypt.micmask

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * fork: model separasi vokal Kim_Vocal_2 (UVR MDX-Net), diunduh langsung dari mirror HF
 * aaatmy/uvr-mdx-net-onnx (MIT; kredit: Anjok07/aufr33 dari UVR, KimberleyJensen,
 * arsitektur kuielab). Ukuran + sha256 persis manifest mirror; fork tidak mendistribusikan
 * ulang weights — ponsel pengguna yang mengunduhnya.
 */
object CoverModel {
    const val URL = "https://huggingface.co/aaatmy/uvr-mdx-net-onnx/resolve/main/Kim_Vocal_2.onnx"
    const val SHA256 = "ce74ef3b6a6024ce44211a07be9cf8bc6d87728cc852a68ab34eb8e58cde9c8b"
    const val SIZE = 66759214L

    fun file(ctx: Context): File =
        File(File(ctx.filesDir, "cover").apply { mkdirs() }, "Kim_Vocal_2.onnx")

    fun ready(ctx: Context): Boolean {
        val f = file(ctx)
        return f.isFile && f.length() == SIZE && sha256(f) == SHA256
    }

    fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        f.inputStream().use { ins ->
            val buf = ByteArray(1 shl 20)
            while (true) {
                val n = ins.read(buf)
                if (n < 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    /** Unduh bila belum siap; progres 0..1 per byte. Throw bila ukuran/hash tidak cocok. */
    fun ensureDownloaded(ctx: Context, onProgress: (Float) -> Unit): File {
        val dst = file(ctx)
        if (dst.isFile && dst.length() == SIZE && sha256(dst) == SHA256) {
            onProgress(1f)
            return dst
        }
        val part = File(dst.parentFile, "Kim_Vocal_2.onnx.part")
        var u = URL(URL)
        var conn: HttpURLConnection? = null
        try {
            repeat(7) {
                conn = (u.openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20_000
                    readTimeout = 60_000
                    instanceFollowRedirects = false
                    setRequestProperty("User-Agent", "MicMaskPlus")
                }
                val code = conn!!.responseCode
                if (code in 300..399) {
                    val loc = conn!!.getHeaderField("Location")
                        ?: throw IllegalStateException(tr("HTTP {0}: no redirect location", code))
                    conn!!.disconnect()
                    u = URL(u, loc)
                    return@repeat
                }
                if (code != 200) throw IllegalStateException(tr("HTTP {0}: {1}", code, u.toString()))
                conn!!.inputStream.use { ins ->
                    part.outputStream().use { out ->
                        val buf = ByteArray(1 shl 16)
                        var tot = 0L
                        while (true) {
                            val n = ins.read(buf)
                            if (n < 0) break
                            out.write(buf, 0, n)
                            tot += n
                            onProgress((tot.toFloat() / SIZE).coerceIn(0f, 1f))
                        }
                    }
                }
                if (part.length() != SIZE) throw IllegalStateException(tr("Download size mismatch: {0} != {1}", part.length(), SIZE))
                val sha = sha256(part)
                if (sha != SHA256) throw IllegalStateException(tr("SHA-256 mismatch: {0}", sha))
                if (dst.exists()) dst.delete()
                check(part.renameTo(dst)) { tr("Rename failed") }
                return dst
            }
            throw IllegalStateException(tr("Too many redirects"))
        } finally {
            conn?.disconnect()
            val ok = dst.isFile && dst.length() == SIZE
            if (!ok && part.exists()) runCatching { part.delete() }
        }
    }
}
