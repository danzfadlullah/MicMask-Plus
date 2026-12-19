package com.taocrypt.micmask

import java.io.File

/**
 * fork: 把会话日志文件（micmask-yyyyMMdd-HHmmss.log）以纯文本原样复制到目标目录，
 * 与 ZIP 导出并存，方便免解压直接阅读（MCP read_file / 文本工具）。
 * 纯文件逻辑（无 Android 依赖），字节级复制，由 [LogPlainExportTest] 覆盖。
 */
object LogPlainExport {
    /** 把 srcDir 里的 *.log 复制到 dstDir（同名），返回写出的文件（按修改时间升序）。源不存在时返回空列表。 */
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
