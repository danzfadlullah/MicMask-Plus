package com.danzfadlullah.npuprobe

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Semua hasil probe dipaket jadi satu ZIP lalu disimpan ke folder Download.
 * Isi: log.txt (seluruh log uji), meta.txt (perangkat, waktu, model + sha256),
 * dan ringkas.txt (baris hasil penting supaya cepat dibaca).
 */
object LogShare {
    fun saveZip(ctx: Context): String {
        val stamp = SimpleDateFormat("MMdd_HHmmss", Locale.US).format(Date())
        val name = "npuprobe_$stamp.zip"
        val bytes = buildZip()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/zip")
                    put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
                }
                val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                if (uri != null) {
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
                    return "Download/$name"
                }
            }
        }
        val f = File(ctx.getExternalFilesDir(null) ?: ctx.filesDir, name)
        f.writeBytes(bytes)
        return f.absolutePath
    }

    private fun buildZip(): ByteArray {
        val log = ProbeLog.text()
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(entry: String, text: String) {
                zip.putNextEntry(ZipEntry(entry))
                zip.write(text.toByteArray())
                zip.closeEntry()
            }
            put("log.txt", log)
            put("meta.txt", meta())
            put("ringkas.txt", summary(log))
        }
        return out.toByteArray()
    }

    private fun meta(): String = buildString {
        appendLine("MicMask NPU Probe")
        appendLine("waktu=${SimpleDateFormat("yyyy-MM-dd HH:mm:ss Z", Locale.US).format(Date())}")
        appendLine("android=${Build.VERSION.RELEASE} (SDK ${Build.VERSION.SDK_INT})")
        appendLine("perangkat=${Build.MANUFACTURER} ${Build.MODEL}")
        appendLine("soc=${Build.SOC_MANUFACTURER} ${Build.SOC_MODEL} hw=${Build.HARDWARE}")
        appendLine("abi=${Build.SUPPORTED_ABIS.joinToString(",")}")
        appendLine("cores=${Runtime.getRuntime().availableProcessors()}")
    }

    /** Baris hasil penting: NPU gagal, cosine rendah, NaN, tahap menyimpang, ringkasan varian. */
    private fun summary(log: String): String {
        val keep = log.lineSequence().filter { l ->
            l.contains("NPU gagal") || l.contains("NaN=") && !l.contains("NaN=0 inf=0") ||
                l.contains("Tahap pertama yang menyimpang") || l.contains("NPU vs CPU") ||
                l.contains("=== Graf penuh") || l.contains("Model ") || l.contains("Verifikasi") ||
                l.contains("libDir") || l.contains("Akselerator")
        }
        return keep.joinToString("\n")
    }
}