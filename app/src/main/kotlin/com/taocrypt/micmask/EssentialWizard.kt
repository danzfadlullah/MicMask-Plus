package com.taocrypt.micmask

/**
 * fork: 首次运行向导的显示判定（纯逻辑）。
 * 只在模型还没下齐、且用户从未完成/跳过过向导时出现；从设置里手动重开不受此限制。
 */
object EssentialWizard {
    fun shouldShow(modelsReady: Boolean, doneBefore: Boolean): Boolean = !modelsReady && !doneBefore
}
