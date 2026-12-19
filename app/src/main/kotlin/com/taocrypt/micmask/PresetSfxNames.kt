package com.taocrypt.micmask

/**
 * fork: nama tampilan preset efek suara bawaan dalam Bahasa Indonesia.
 * File data (assets/sfx file mp3, paket repo) tetap bernama asli — hanya label UI yang diterjemahkan,
 * dan hanya saat bahasa efektif adalah Indonesia.
 */
object PresetSfxNames {
    private val ID = mapOf(
        "大笑" to "Tawa terbahak",
        "鼓掌" to "Tepuk tangan",
        "欢呼" to "Sorai",
        "唏嘘" to "Desahan",
        "哇哦" to "Wow",
        "叮" to "Ding",
        "失败" to "Gagal",
        "冷笑话" to "Lelucon kering",
        "乌鸦" to "Gagak",
        "常用音效" to "Efek suara umum",
    )

    /** Nama untuk ditampilkan; non-Indonesia atau nama tak dikenal dikembalikan apa adanya */
    fun displayName(raw: String, indonesian: Boolean): String =
        if (indonesian) ID[raw] ?: raw else raw
}
