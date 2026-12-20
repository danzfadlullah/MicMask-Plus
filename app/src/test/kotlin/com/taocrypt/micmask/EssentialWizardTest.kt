package com.taocrypt.micmask

import org.junit.Test

class EssentialWizardTest {
    @Test
    fun shouldShowOnlyWhenNotReadyAndNotDone() {
        check(EssentialWizard.shouldShow(modelsReady = false, doneBefore = false)) { "belum siap + belum pernah -> tampil" }
        check(!EssentialWizard.shouldShow(modelsReady = true, doneBefore = false)) { "sudah siap -> tidak tampil" }
        check(!EssentialWizard.shouldShow(modelsReady = false, doneBefore = true)) { "sudah pernah -> tidak tampil" }
        check(!EssentialWizard.shouldShow(modelsReady = true, doneBefore = true)) { "keduanya -> tidak tampil" }
        println("EssentialWizard: shouldShow truth table passed.")
    }
}
