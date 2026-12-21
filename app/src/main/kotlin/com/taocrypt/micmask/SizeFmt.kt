package com.taocrypt.micmask

/** File-size display (P3): show "x.x MB" for >= 1 MB, "x KB" (at least 1 KB) below 1 MB, "0 KB" for 0. Pure logic, does not call tr() */
object SizeFmt {
    fun of(bytes: Long): String = when {
        bytes <= 0L -> "0 KB"
        bytes < 1024L * 1024 -> "${maxOf(1L, (bytes + 512) / 1024)} KB"
        else -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1048576.0)
    }
}
