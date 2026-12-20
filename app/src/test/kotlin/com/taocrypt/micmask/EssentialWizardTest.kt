package com.taocrypt.micmask

import org.junit.Test

class EssentialWizardTest {
    @Test
    fun shouldShowUntilDoneRegardlessOfReadiness() {
        check(EssentialWizard.shouldShow(modelsReady = false, doneBefore = false)) { "belum siap + belum pernah -> tampil" }
        check(EssentialWizard.shouldShow(modelsReady = true, doneBefore = false)) { "sudah siap + belum pernah -> tetap tampil (langsung benchmark)" }
        check(!EssentialWizard.shouldShow(modelsReady = false, doneBefore = true)) { "sudah pernah -> tidak tampil" }
        check(!EssentialWizard.shouldShow(modelsReady = true, doneBefore = true)) { "sudah pernah + siap -> tidak tampil" }
        println("EssentialWizard: shouldShow = !doneBefore, passed.")
    }

    @Test
    fun initialPhaseSkipsDownloadWhenReady() {
        check(EssentialWizard.initialPhase(modelsReady = true) == 2) { "model siap -> fase benchmark (2)" }
        check(EssentialWizard.initialPhase(modelsReady = false) == 0) { "model belum siap -> fase unduh (0)" }
        println("EssentialWizard: initialPhase ready->2, not-ready->0, passed.")
    }
}
