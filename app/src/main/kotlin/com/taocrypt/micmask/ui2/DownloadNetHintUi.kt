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
 * round8: "Where to download manually" in the download hint now points to the official resource download page (ResourcePage, one card per resource type, anchor auto-scroll highlight), instead of telling users to search tags in the Tencent Channel.
 * Entry → anchor: see [ResourcePage.anchors] (DownloadNetHint.TOPIC_* are first refined via refine); [baseReady] = this device already has the basic RVC model (HuBERT + RMVPE).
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

/** Whether this device already has the basic RVC model (HuBERT + RMVPE), deciding whether AI voice conversion / file voice conversion entries get one or two resource page buttons */
internal fun rvcBaseReady(ctx: android.content.Context): Boolean =
    runCatching { ModelStore.locate(ctx, ModelStore.HUBERT) != null && ModelStore.locate(ctx, ModelStore.RMVPE) != null }.getOrDefault(false)

/** "Open resource download page" button: one button per anchor (with two, buttons name the resource), opens the top of the page when the entry cannot be distinguished */
@Composable
internal fun ResourcePageButtons(anchors: List<String>, top: androidx.compose.ui.unit.Dp = 8.dp, onOpen: () -> Unit = {}) {
    val ctx = LocalContext.current
    if (anchors.size <= 1) {
        val a = anchors.firstOrNull()
        TextButton(tr("Open Downloads page"), onClick = {
            runCatching { com.taocrypt.micmask.L.i("Download hint: opening resource download page ${a ?: "(top)"}") }
            openUrl(ctx, ResourcePage.url(a)); onOpen()
        }, modifier = Modifier.fillMaxWidth().padding(top = top))
    } else anchors.forEachIndexed { i, a ->
        TextButton(tr("Open Downloads page: {0}", resourceName(a)), onClick = {
            runCatching { com.taocrypt.micmask.L.i("Download hint: opening resource download page $a") }
            openUrl(ctx, ResourcePage.url(a)); onOpen()
        }, modifier = Modifier.fillMaxWidth().padding(top = if (i == 0) top else 8.dp))
    }
}

/**
 * nopick (user 12-16 13:34): when tapping "Import model / Import sound-effect pack / Choose audio" enters the system file picker but returns having selected nothing,
 * ask whether they simply do not have it on hand, and offer a button jumping to the corresponding anchor on the official resource page (import model → RVC voice model; sound-effect pack → sound-effect pack; extract voice by choosing audio → MeanVC2 voice model).
 */
@Composable
internal fun NoPickDialog(title: String, anchor: String, onDismiss: () -> Unit) {
    WindowDialog(show = true, title = title, onDismissRequest = onDismiss) {
        // User 12-16 23:06: added a "Go to Tencent Channel" button, noting that materials can be found in the channel "Material sharing" section
        Text(tr("You can download \"{0}\" from the resources page on our website, or look in the \"Material Sharing\" section of our QQ Channel, then come back and pick it.", resourceName(anchor)), fontSize = 14.sp)
        ResourcePageButtons(listOf(anchor), top = 12.dp, onOpen = onDismiss)
        val ctx = LocalContext.current
        TextButton(tr("Open QQ Channel"), onClick = {
            runCatching { com.taocrypt.micmask.L.i("No file selected dialog: going to Tencent channel ($anchor)") }
            onDismiss(); openQqChannel(ctx)
        }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        // User 12-16 23:35: cancel button tinted with the primary color (same as "Got it")
        TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
            colors = ButtonDefaults.textButtonColorsPrimary())
    }
}

/** dl-net-hint: network notes for slow / interrupted downloads (shown only once per download; the "Slow / interrupted download" feedback option also opens it). No backup repository / cloud drive addresses are written in the App (round8: manual downloads point to the official resource page) */
@Composable
internal fun DownloadNetHintDialog(openRepo: () -> Unit, manualImport: ((Int) -> Unit)? = null) {
    var show by DownloadNetHint.show
    if (!show) return
    val ctx = LocalContext.current
    val kind = DownloadNetHint.importKind.value
    val topic = DownloadNetHint.topic.value
    val baseReady = androidx.compose.runtime.remember(topic) { rvcBaseReady(ctx) }
    val anchors = ResourcePage.anchors(topic, baseReady)
    // round5: when the MeanVC2 real-time suite / speaker encoder download fails, use the MeanVC2 version (item 3 differs); round6: removed the "Manual import" button from "Slow or interrupted download?"
    val mv2 = kind != 0 && manualImport != null
    val sfx = topic == DownloadNetHint.TOPIC_SFX
    // round5: no model repository enabled / round6: an enabled repository has no official repository → do not download, prompt to go to Settings or the official resource download page (round8; from round9, MeanVC2 / encoder no longer offer "Manual import" either, decided by the user on 12-15 16:46)
    val noRepo = DownloadNetHint.noRepo.value
    val noOff = DownloadNetHint.noOfficial.value
    if (noRepo || noOff) {
        WindowDialog(show = true, title = if (noRepo) tr("No model repository enabled yet") else tr("Official model repository not enabled"), onDismissRequest = { show = false }) {
            if (noRepo) Text(tr("To download online, first add and enable the official repository in \"Settings › Model repository\"; the address is available in the QQ group or the Tencent channel."), fontSize = 14.sp)
            else Text(tr("None of the enabled model repositories is the official one. Third-party repositories are maintained by third parties and MicMask can't review their content; they may lack the base models and other files, so downloads may fail or not work. We recommend adding and enabling the official repository in \"Settings › Model repository\"; the address is available in the QQ group or the Tencent channel."), fontSize = 14.sp)
            Text(tr("You can also: ") + resourceTip(topic, baseReady), fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
            // round9 (user 12-15 16:46): after explaining "Download anyway", no longer remind (noOfficialAck is only valid within this run, consistent with the round6 rule)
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
    // round6 (item 9): file voice conversion / TTS model download failure (non-network) → explanation + go to the official resource download page to download manually (round8)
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
