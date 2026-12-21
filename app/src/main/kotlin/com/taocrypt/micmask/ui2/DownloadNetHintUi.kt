package com.taocrypt.micmask.ui2

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.ModelStore
import com.taocrypt.micmask.repo.DownloadNetHint
import com.taocrypt.micmask.repo.ResourcePage
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * round8：下载提示里的「去哪儿手动下载」改为官网资源下载页（ResourcePage，每类资源一张卡片，带锚点自动滚动高亮），不再让用户去腾讯频道搜 tag。
 * 入口 → 锚点见 [ResourcePage.anchors]（DownloadNetHint.TOPIC_* 先经 refine 细化）；[baseReady] = 本机已有 RVC 基础模型（HuBERT + RMVPE）。
 */
internal fun resourceName(anchor: String): String = when (anchor) {
    ResourcePage.RVC_BASE -> tr("RVC base models")
    ResourcePage.RVC_VOICE -> tr("RVC voice models")
    ResourcePage.MV2_BASE -> tr("MeanVC2 base models")
    ResourcePage.MV2_VOICE -> tr("MeanVC2 voices")
    ResourcePage.TTS_BASE -> tr("GPT-SoVITS base models")
    ResourcePage.TTS_VOICE -> tr("GPT-SoVITS voices")
    ResourcePage.SOUNDPACK -> tr("Sound Pack")
    ResourcePage.SHIZUKU -> tr("Shizuku (latest)")
    else -> anchor
}

internal fun resourceTip(topic: Int, baseReady: Boolean): String {
    val a = ResourcePage.anchors(topic, baseReady)
    return when {
        topic == DownloadNetHint.TOPIC_FCPE -> tr("Download \"RVC base models\" (includes the FCPE pitch model fcpe_q8.onnx) from the Downloads page on our website, then come back and import them with \"Import model\".")
        a == listOf(ResourcePage.RVC_BASE, ResourcePage.RVC_VOICE) -> tr("This phone doesn't have the RVC base models yet: on the Downloads page of our website, first download \"RVC base models\", then the \"RVC voice models\" you need, and import them back here with \"Import model\".")
        a == listOf(ResourcePage.TTS_BASE, ResourcePage.TTS_VOICE) -> tr("Download \"GPT-SoVITS base models\" (required for text-to-speech) and the \"GPT-SoVITS voices\" you need from the Downloads page on our website, then import them on the Text to Speech page with \"Import from phone\".")
        a == listOf(ResourcePage.RVC_BASE) -> tr("Download \"RVC base models\" (hubert_dyn8.onnx, rmvpe_q8.onnx, fcpe_q8.onnx; shared by AI Voice and File Conversion) from the Downloads page on our website, then import them with \"Import model\".")
        a == listOf(ResourcePage.RVC_VOICE) -> tr("Download \"RVC voice models\" from the Downloads page on our website, then import them with \"Import model\".")
        a == listOf(ResourcePage.MV2_BASE) -> tr("Download \"MeanVC2 base models\" (real-time pack + speaker encoder) from the Downloads page on our website, then import them in the app.")
        a == listOf(ResourcePage.TTS_BASE) -> tr("Download \"GPT-SoVITS base models\" from the Downloads page on our website, then import them on the Text to Speech page with \"Import from phone\".")
        a == listOf(ResourcePage.TTS_VOICE) -> tr("Download \"GPT-SoVITS voices\" from the Downloads page on our website, then import them on the Text to Speech page with \"Import from phone\".")
        a == listOf(ResourcePage.SOUNDPACK) -> tr("Download \"Sound packs\" from the Downloads page on our website, then import them with \"Import sound pack\".")
        else -> tr("Download what you need from the Downloads page on our website: RVC base / voice models (AI Voice, File Conversion), MeanVC2 base models / voices, GPT-SoVITS base models / voices (text-to-speech) and sound packs, then import them in the app.")
    }
}

/** 本机是否已有 RVC 基础模型（HuBERT + RMVPE），决定 AI 变声 / 文件变声入口给一个还是两个资源页按钮 */
internal fun rvcBaseReady(ctx: android.content.Context): Boolean =
    runCatching { ModelStore.locate(ctx, ModelStore.HUBERT) != null && ModelStore.locate(ctx, ModelStore.RMVPE) != null }.getOrDefault(false)

/** 「打开资源下载页」按钮：一个锚点一个按钮（两个时按钮写上资源名），区分不了入口时打开页面顶部 */
@Composable
internal fun ResourcePageButtons(anchors: List<String>, top: androidx.compose.ui.unit.Dp = 8.dp, onOpen: () -> Unit = {}) {
    val ctx = LocalContext.current
    if (anchors.size <= 1) {
        val a = anchors.firstOrNull()
        TextButton(tr("Open Downloads page"), onClick = {
            runCatching { com.taocrypt.micmask.L.i("下载提示：打开资源下载页 ${a ?: "(顶部)"}") }
            openUrl(ctx, ResourcePage.url(a)); onOpen()
        }, modifier = Modifier.fillMaxWidth().padding(top = top))
    } else anchors.forEachIndexed { i, a ->
        TextButton(tr("Open Downloads page: {0}", resourceName(a)), onClick = {
            runCatching { com.taocrypt.micmask.L.i("下载提示：打开资源下载页 $a") }
            openUrl(ctx, ResourcePage.url(a)); onOpen()
        }, modifier = Modifier.fillMaxWidth().padding(top = if (i == 0) top else 8.dp))
    }
}

/**
 * nopick（用户 12-16 13:34）：点「导入模型 / 导入音效包 / 选择音频」进了系统文件选择器却什么都没选就返回时，
 * 问一句是不是手上没有，并给一个跳官网资源页对应锚点的按钮（导入模型 → RVC 音色模型；音效包 → 音效包；提取音色选音频 → MeanVC2 音色模型）。
 */
@Composable
internal fun NoPickDialog(title: String, anchor: String, onDismiss: () -> Unit) {
    WindowDialog(show = true, title = title, onDismissRequest = onDismiss) {
        // 用户 12-16 23:06：加「去腾讯频道」按钮，说明可以去频道的「素材分享」板块找
        Text(tr("You can download \"{0}\" from the resources page on our website, or look in the \"Material Sharing\" section of our QQ Channel, then come back and pick it.", resourceName(anchor)), fontSize = 14.sp)
        ResourcePageButtons(listOf(anchor), top = 12.dp, onOpen = onDismiss)
        val ctx = LocalContext.current
        TextButton(tr("Open QQ Channel"), onClick = {
            runCatching { com.taocrypt.micmask.L.i("未选文件弹窗：去腾讯频道（$anchor）") }
            onDismiss(); openQqChannel(ctx)
        }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        // 用户 12-16 23:35：取消按钮着主色（与「知道了」一致）
        TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            colors = ButtonDefaults.textButtonColorsPrimary())
    }
}

/** dl-net-hint：下载慢 / 中断的网络说明（同一次下载只弹一次；反馈分流选「下载慢 / 中断」也打开它）。App 内不写备用仓库 / 网盘地址（round8：手动下载指向官网资源页） */
@Composable
internal fun DownloadNetHintDialog(openRepo: () -> Unit, manualImport: ((Int) -> Unit)? = null) {
    var show by DownloadNetHint.show
    if (!show) return
    val ctx = LocalContext.current
    val kind = DownloadNetHint.importKind.value
    val topic = DownloadNetHint.topic.value
    val baseReady = androidx.compose.runtime.remember(topic) { rvcBaseReady(ctx) }
    val anchors = ResourcePage.anchors(topic, baseReady)
    // round5：MeanVC2 实时套装 / 说话人编码器下载失败时用 MeanVC2 版（第 3 条不同）；round6：去掉「下载慢或中断？」里的「手动导入」按钮
    val mv2 = kind != 0 && manualImport != null
    val sfx = topic == DownloadNetHint.TOPIC_SFX
    // round5：没有启用模型仓库 / round6：启用的仓库里没有官方仓库 → 不下载，提示去设置或官网资源下载页（round8；round9 起 MeanVC2 / 编码器也不再给「手动导入」，用户 12-15 16:46 定）
    val noRepo = DownloadNetHint.noRepo.value
    val noOff = DownloadNetHint.noOfficial.value
    if (noRepo || noOff) {
        WindowDialog(show = true, title = if (noRepo) tr("No model repository enabled yet") else tr("Official model repository not enabled"), onDismissRequest = { show = false }) {
            if (noRepo) Text(tr("To download online, first add and enable the official repository in \"Settings › Model repository\"; the address is available in the QQ group or the Tencent channel."), fontSize = 14.sp)
            else Text(tr("None of the enabled model repositories is the official one. Third-party repositories are maintained by third parties and MicMask can't review their content; they may lack the base models and other files, so downloads may fail or not work. We recommend adding and enabling the official repository in \"Settings › Model repository\"; the address is available in the QQ group or the Tencent channel."), fontSize = 14.sp)
            Text(tr("You can also: ") + resourceTip(topic, baseReady), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            // round9（用户 12-15 16:46）：说明「仍然下载」后不再提醒（noOfficialAck 只在本次运行内有效，与 round6 规则一致）
            if (noOff) Text(tr("After you tap \"Download anyway\", you won't be reminded again until you close and reopen the app."), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            TextButton(tr("Open model repository settings"), onClick = { show = false; openRepo() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            ResourcePageButtons(anchors)
            if (noOff) TextButton(tr("Download anyway"), onClick = { show = false; val p = DownloadNetHint.proceed; DownloadNetHint.proceed = null; p?.invoke() },
                modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            TextButton(tr("Got it"), onClick = { show = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                colors = ButtonDefaults.textButtonColorsPrimary())
        }
        return
    }
    // round6（第 9 项）：文件变声 / TTS 模型下载失败（非网络）→ 说明 + 去官网资源下载页手动下载（round8）
    val fail = DownloadNetHint.failMsg.value
    if (fail.isNotEmpty()) {
        WindowDialog(show = true, title = tr("Model download failed"), onDismissRequest = { show = false }) {
            Text(fail, fontSize = 14.sp)
            Text(tr("Check whether the official repository is enabled in \"Settings › Model repository\"; you can also: ") + resourceTip(topic, baseReady), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            TextButton(tr("Open model repository settings"), onClick = { show = false; openRepo() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
            ResourcePageButtons(anchors)
            TextButton(tr("Got it"), onClick = { show = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                colors = ButtonDefaults.textButtonColorsPrimary())
        }
        return
    }
    WindowDialog(show = true, title = tr("Slow or interrupted download?"), onDismissRequest = { show = false }) {
        Text(tr("This is usually a network issue, not the app. Try:"), fontSize = 14.sp)
        listOf(
            if (sfx) tr("1. Switch to a backup repository: add or switch it in model repository settings; addresses are available in the QQ group or QQ Channel (sound pack items also come from the model repository)")
            else tr("1. Use a backup repository: add or switch it in model repository settings; get the address from the QQ group or QQ Channel"),
            tr("2. Switch networks, e.g. to mobile data (many users report it's faster)"),
            "3. " + resourceTip(topic, baseReady),
        ).forEach { Text(it, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp)) }
        TextButton(tr("Open model repository settings"), onClick = { show = false; openRepo() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        ResourcePageButtons(anchors)
        TextButton(tr("Got it"), onClick = { show = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            colors = ButtonDefaults.textButtonColorsPrimary())
    }
}
