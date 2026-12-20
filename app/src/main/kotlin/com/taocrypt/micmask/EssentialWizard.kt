package com.taocrypt.micmask

/**
 * fork: 首次运行向导的显示判定（纯逻辑）。
 * 向导在用户完成/跳过前始终出现；模型已齐时直接从测速阶段开始（initialPhase=2），
 * 未齐时先下载（0）。从设置手动重开不受 doneBefore 限制（调用方直接打开）。
 */
object EssentialWizard {
    fun shouldShow(modelsReady: Boolean, doneBefore: Boolean): Boolean = !doneBefore

    fun initialPhase(modelsReady: Boolean): Int = if (modelsReady) 2 else 0
}
