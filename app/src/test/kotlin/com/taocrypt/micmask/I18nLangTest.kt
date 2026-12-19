package com.taocrypt.micmask

import org.junit.Test

class I18nLangTest {
    @Test
    fun resolveFollowSystem() {
        check(I18n.resolveLangIndex(0, "id") == 3) { "sistem id harus Indonesia (3)" }
        check(I18n.resolveLangIndex(0, "in") == 3) { "kode lama in harus Indonesia (3)" }
        check(I18n.resolveLangIndex(0, "zh") == 1) { "sistem zh harus Mandarin (1)" }
        check(I18n.resolveLangIndex(0, "en") == 2) { "sistem en harus English (2)" }
        check(I18n.resolveLangIndex(0, "xx") == 2) { "sistem lain harus English (2)" }
        check(I18n.resolveLangIndex(0, "") == 2) { "sistem kosong harus English (2)" }
        println("I18nLang: follow-system resolution passed.")
    }

    @Test
    fun resolveExplicitWins() {
        check(I18n.resolveLangIndex(1, "id") == 1) { "pilihan Mandarin harus menang atas sistem id" }
        check(I18n.resolveLangIndex(2, "id") == 2) { "pilihan English harus menang atas sistem id" }
        check(I18n.resolveLangIndex(3, "zh") == 3) { "pilihan Indonesia harus menang atas sistem zh" }
        check(I18n.resolveLangIndex(3, "id") == 3) { "pilihan Indonesia + sistem id = 3" }
        check(I18n.resolveLangIndex(99, "id") == 3) { "nilai tak dikenal = ikut sistem" }
        println("I18nLang: explicit choice wins passed.")
    }
}
