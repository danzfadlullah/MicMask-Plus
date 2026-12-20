package com.danzfadlullah.npuprobe

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/** Sumber model hubert_dyn8.onnx: pilih sendiri atau unduh dari backup models-v1 lalu verifikasi. */
object ModelSource {
    const val NAME = "hubert_dyn8.onnx"
    const val URL = "https://github.com/danzfadlullah/micmask-id/releases/download/models-v1/hubert_dyn8.onnx"
    const val SHA256 = "a2e68d92b6f172c5bbffcae0c957c21e2edfd638f91bd1833ecdd6c176f65cd0"
    const val SIZE = 123_262_434L

    fun target(ctx: Context): File =
        File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, NAME)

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

    /** null = cocok dengan model resmi; selain itu alasan. */
    fun verify(f: File): String? {
        if (!f.isFile || f.length() == 0L) return "file tidak ada"
        if (f.length() != SIZE) return "ukuran ${f.length()} != $SIZE"
        val sha = sha256(f)
        return if (sha == SHA256) null else "sha256 $sha != $SHA256"
    }

    /** Unduh dengan mengikuti redirect GitHub; menulis ke .part lalu di-rename. */
    fun download(ctx: Context, onProgress: (Long, Long) -> Unit): File {
        val dst = target(ctx)
        if (verify(dst) == null) return dst
        val tmp = File(dst.path + ".part")
        var conn: HttpURLConnection? = null
        var url = URL(URL)
        for (hop in 0 until 6) {
            val c = (url.openConnection() as HttpURLConnection).apply {
                connectTimeout = 15_000
                readTimeout = 30_000
                instanceFollowRedirects = false
                setRequestProperty("User-Agent", "MicMaskNpuProbe")
            }
            val code = c.responseCode
            if (code in 300..399) {
                val loc = c.getHeaderField("Location") ?: error("HTTP $code tanpa Location")
                c.disconnect()
                url = URL(url, loc)
                continue
            }
            if (code != 200) { c.disconnect(); error("HTTP $code saat mengunduh") }
            conn = c
            break
        }
        val c = conn ?: error("terlalu banyak redirect")
        val total = c.getHeaderFieldLong("Content-Length", -1L)
        var done = 0L
        try {
            c.inputStream.use { ins ->
                tmp.outputStream().use { outs ->
                    val buf = ByteArray(1 shl 16)
                    while (true) {
                        val n = ins.read(buf)
                        if (n < 0) break
                        outs.write(buf, 0, n)
                        done += n
                        onProgress(done, total)
                    }
                }
            }
        } finally {
            c.disconnect()
        }
        require(tmp.length() == SIZE) { "unduhan ${tmp.length()} byte, seharusnya $SIZE" }
        dst.delete()
        require(tmp.renameTo(dst)) { "gagal memindahkan hasil unduhan" }
        verify(dst)?.let { throw IllegalStateException("verifikasi gagal: $it") }
        return dst
    }
}