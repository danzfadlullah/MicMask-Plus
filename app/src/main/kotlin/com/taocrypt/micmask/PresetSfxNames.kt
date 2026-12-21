package com.taocrypt.micmask

/**
 * fork: nama tampilan preset efek suara bawaan dalam Bahasa Indonesia.
 * File data (assets/sfx file mp3, paket repo) tetap bernama asli — hanya label UI yang diterjemahkan,
 * dan hanya saat bahasa efektif adalah Indonesia.
 */
object PresetSfxNames {
    private val ID = mapOf(
        "Laugh" to "Tawa terbahak",
        "Applause" to "Tepuk tangan",
        "Cheer" to "Sorai",
        "Sigh" to "Desahan",
        "Wow" to "Wow",
        "Ding" to "Ding",
        "Fail" to "Gagal",
        "DryJoke" to "Lelucon kering",
        "Crow" to "Gagak",
        "Common SFX" to "Efek suara umum",
    )

    /** Nama untuk ditampilkan; non-Indonesia atau nama tak dikenal dikembalikan apa adanya */
    fun displayName(raw: String, indonesian: Boolean): String =
        if (indonesian) ID[raw] ?: raw else raw
}
