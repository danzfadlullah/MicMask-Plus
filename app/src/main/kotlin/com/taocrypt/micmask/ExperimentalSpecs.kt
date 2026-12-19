package com.taocrypt.micmask

/**
 * fork: 实验功能警告弹窗的说明数据（启用的 pros/cons 文案）。
 * titleZh 复用各开关已有的标题字符串；what/pros/cons 为 fork 新增文案，
 * 英文与印尼语写在 assets/i18n/en.json 与 id.json 中，由 ExperimentalSpecsTest 把关一致性。
 */
data class ExpWarnSpec(
    val key: String,
    val titleZh: String,
    val whatZh: String,
    val prosZh: List<String>,
    val consZh: List<String>,
)

object ExperimentalSpecs {
    val ALL: List<ExpWarnSpec> = listOf(
        ExpWarnSpec(
            "dn_in", "输入降噪",
            "开启后，送进模型的音频会先压掉持续的底噪（风扇、电流声），避免底噪被模型「唱」出来。",
            listOf("在系统降噪失效的录音方式下尤其有用", "嘈杂环境里声音更干净"),
            listOf("会多占一点处理资源", "声音可能变得有点薄"),
        ),
        ExpWarnSpec(
            "dn_out", "输出降噪",
            "对变声后的声音再降一次噪，去掉合成出来的嘶声。",
            listOf("成品更干净，不刺耳", "适合安静环境里听"),
            listOf("声音可能略发闷", "会多一点点延迟"),
        ),
        ExpWarnSpec(
            "vocoder_npu", "声码器",
            "把合成器的最后一段交给天玑 NPU。每个音色第一次会编译约 5 秒，并和原模型校验，不过关自动回退 CPU。",
            listOf("合成更快，CPU 更轻松", "可能降低延迟"),
            listOf("第一次使用要等一会儿", "少数音色的校验可能通不过而回退"),
        ),
        ExpWarnSpec(
            "hub_npu", "HuBERT / 音高用 NPU",
            "把内容特征（HuBERT）和音高（RMVPE）交给天玑 NPU。首次要在手机上生成并编译，约 10–40 秒，另占约 1.2 GB 存储。",
            listOf("特征提取快很多", "整体延迟可能明显下降"),
            listOf("占约 1.2 GB 存储", "个别机型可能不可用（会自动用 CPU）"),
        ),
        ExpWarnSpec(
            "formant_envelope", "包络（实验）",
            "只挪共振峰（声音的厚薄）、不动音高，处理对象包含清辅音。",
            listOf("音高保持不变", "可微调声音厚薄"),
            listOf("比默认算法更耗 CPU（约多 30 ms）", "效果因音色而异，可能不自然"),
        ),
        ExpWarnSpec(
            "phase_lock", "相位锁定",
            "让每段合成声音的首尾相位衔接上；切换时会重新加载模型（有几秒停顿）。",
            listOf("块与块之间的轻微「嗒嗒」声减少", "声音衔接更平滑"),
            listOf("切换时要重新加载模型", "效果有限，不是每台机都明显"),
        ),
        ExpWarnSpec(
            "first_speech", "首句缓冲保护（实验）",
            "静音后开口时，多留一点输出缓冲给第一句，避免首句被吞。",
            listOf("第一句不容易被吃掉", "即时生效，不用重载模型"),
            listOf("开口延迟略增加（最多约一个块长）", "在骁龙机型上才显示这个开关"),
        ),
        ExpWarnSpec(
            "fused_neon", "NEON 合并计算（实验）",
            "把合成声音的几步计算合并成一步；当前声码器没用到 NEON 时此项不生效。",
            listOf("可能更少卡顿、延迟略低", "切换即时生效"),
            listOf("实验功能，收益因设备而异", "一般不需要打开"),
        ),
        ExpWarnSpec(
            "sched_mode", "调度方式",
            "调度方式决定处理跟不上时怎么办；切换后会重新加载模型，并让原有测速结果失效。",
            listOf("PR #3 调度是天玑的优化路径", "27 版调度更接近旧版习惯"),
            listOf("选错可能更卡或延迟更高", "切换有几秒停顿"),
        ),
        ExpWarnSpec(
            "backlog", "输入积压处理",
            "处理跟不上、录音越积越多时如何应对；数值越大越能扛卡顿，但延迟越高。",
            listOf("3 块时最不容易断裂", "先压缩静音停顿，不会立刻丢语音"),
            listOf("延迟随数值增加（3 块约多 1.5 秒缓冲）", "数值越大越不跟手"),
        ),
        ExpWarnSpec(
            "pin_big", "推理绑大核（允许测速比较核心分配）",
            "把推理固定在性能大核上；改动后原有测速结果不再适用。",
            listOf("27 版调度下更稳定", "测速时可以比较几种核心分配"),
            listOf("更耗电、更容易发热", "改动会让旧测速结果失效"),
        ),
        ExpWarnSpec(
            "adpf", "性能提示收紧目标（ADPF）",
            "告诉系统每块推理要在块长的 60% 内完成，系统更少主动降频。",
            listOf("更不容易被降频，表现更稳", "即时生效"),
            listOf("更热、更耗电", "老机器上可能更容易触发温控"),
        ),
        ExpWarnSpec(
            "npu_grey", "NPU 校验不够时退 NEON",
            "NPU 声码器校验差一点没通过时，先试 NEON fp16（跟得上才用），不行再用 ORT。",
            listOf("多一个中间选项，不直接掉回 CPU 全图", "校验差一点的音色也能用上加速"),
            listOf("只对骁龙 NPU 有用", "会增加 CPU 负担"),
        ),
    )

    fun byKey(key: String): ExpWarnSpec? = ALL.firstOrNull { it.key == key }
}
