package com.taocrypt.micmask

import java.io.File

/**
 * fork: copy session log files (micmask-yyyyMMdd-HHmmss.log) verbatim as plain text to the target directory,
 * alongside the ZIP export, for reading without unzipping (MCP read_file / text tools).
 * Pure file logic (no Android dependency), byte-level copy, covered by [LogPlainExportTest].
 */
object LogPlainExport {
    /** Copy *.log files from srcDir to dstDir (same names) and return the files written (ascending by modification time). Returns an empty list if the source does not exist. */
    fun writePlainTextExport(srcDir: File, dstDir: File): List<File> {
        dstDir.mkdirs()
        val out = ArrayList<File>()
        srcDir.listFiles()
            ?.filter { it.isFile && it.name.endsWith(".log") }
            ?.sortedBy { it.lastModified() }
            ?.forEach { f ->
                val dst = File(dstDir, f.name)
                f.inputStream().use { inp -> dst.outputStream().use { inp.copyTo(it, 1 shl 20) } }
                out += dst
            }
        return out
    }
}
