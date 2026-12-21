package com.taocrypt.micmask

import org.junit.Test

class PresetSfxNamesTest {
    @Test
    fun indonesianDisplayNames() {
        val cases = mapOf(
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
        for ((raw, id) in cases) {
            check(PresetSfxNames.displayName(raw, indonesian = true) == id) { "$raw -> harus $id" }
            check(PresetSfxNames.displayName(raw, indonesian = false) == raw) { "$raw non-id harus tetap asli" }
        }
        check(PresetSfxNames.displayName("nama saya sendiri", indonesian = true) == "nama saya sendiri") {
            "nama tak dikenal harus tetap"
        }
        println("PresetSfxNames: ${cases.size} preset terpetakan, passthrough aman, passed.")
    }
}
