package com.taocrypt.micmask

import org.junit.Test
import java.io.File
import java.nio.file.Files

class LogPlainExportTest {
    @Test
    fun copiesLogFilesOnlyPreservingBytes() {
        val root = Files.createTempDirectory("lpe").toFile()
        try {
            val src = File(root, "src").apply { mkdirs() }
            val dst = File(root, "dst")
            val a = File(src, "micmask-20261219-100000.log")
            val b = File(src, "micmask-20261219-110000.log")
            val textA = "baris satu\n两行日志 🎙 Utf8 ok\n"
            a.writeText(textA)
            b.writeText("second session\n")
            File(src, "notes.txt").writeText("bukan log, harus diabaikan")
            val out = LogPlainExport.writePlainTextExport(src, dst)
            check(out.size == 2) { "harus 2 file: $out" }
            check(out.all { it.name.endsWith(".log") }) { "semua harus .log: $out" }
            check(File(dst, a.name).readBytes().contentEquals(a.readBytes())) { "bytes A harus identik" }
            check(File(dst, b.name).readText() == "second session\n") { "isi B harus sama" }
            check(!File(dst, "notes.txt").exists()) { "txt tidak boleh ikut" }
            println("LogPlainExport: copies .log only, byte-identical, passed.")
        } finally { root.deleteRecursively() }
    }

    @Test
    fun emptyOrMissingSourceReturnsEmpty() {
        val root = Files.createTempDirectory("lpe2").toFile()
        try {
            val src = File(root, "kosong").apply { mkdirs() }
            val dst = File(root, "dst2")
            check(LogPlainExport.writePlainTextExport(src, dst).isEmpty()) { "src kosong harus []" }
            check(LogPlainExport.writePlainTextExport(File(root, "tidak-ada"), dst).isEmpty()) { "src hilang harus []" }
            println("LogPlainExport: empty/missing source returns empty, passed.")
        } finally { root.deleteRecursively() }
    }
}
