package com.danzfadlullah.npuprobe

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File

/** Simpan log ke folder Download dan bagikan sebagai teks. */
object LogShare {
    fun saveToDownloads(ctx: Context): String {
        val stamp = java.text.SimpleDateFormat("MMdd_HHmmss", java.util.Locale.US).format(java.util.Date())
        val name = "npuprobe_$stamp.txt"
        val bytes = ProbeLog.text().toByteArray()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            runCatching {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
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

    fun share(ctx: Context) {
        val text = ProbeLog.text()
        val path = saveToDownloads(ctx)
        val i = Intent(Intent.ACTION_SEND).apply {
            type = "text/plain"
            putExtra(Intent.EXTRA_SUBJECT, "MicMask NPU Probe log")
            putExtra(Intent.EXTRA_TEXT, "Tersimpan: $path\n\n" + text.take(400_000))
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(Intent.createChooser(i, "Bagikan log")).also { _ -> }
    }

    fun uriOf(ctx: Context, f: File): Uri = Uri.fromFile(f)
}