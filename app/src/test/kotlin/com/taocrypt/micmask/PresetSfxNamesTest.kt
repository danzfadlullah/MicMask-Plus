package com.taocrypt.micmask

import org.junit.Test

class PresetSfxNamesTest {
    @Test
    fun indonesianDisplayNames() {
        val cases = mapOf(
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
