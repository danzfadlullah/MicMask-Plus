package com.taocrypt.micmask

/**
 * fork: display decision for the first-run wizard (pure logic).
 * The wizard always appears until the user finishes or skips it; when all models are ready it
 * starts directly at the benchmarking stage (initialPhase=2), and downloads first when they are
 * not (0). Reopening manually from Settings is not restricted by doneBefore (the caller opens it directly).
 */
object EssentialWizard {
    fun shouldShow(modelsReady: Boolean, doneBefore: Boolean): Boolean = !doneBefore

    fun initialPhase(modelsReady: Boolean): Int = if (modelsReady) 2 else 0
}
