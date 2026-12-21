package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.ui2.chrome.FoldContent
import com.taocrypt.micmask.ui2.chrome.FoldArrow
import androidx.compose.ui.graphics.luminance
import com.taocrypt.micmask.tr
import com.taocrypt.micmask.QqLinks

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.width
import androidx.compose.ui.res.painterResource
import top.yukonga.miuix.kmp.basic.Icon
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import com.taocrypt.micmask.BuildConfig
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.update.Updater
import androidx.compose.runtime.collectAsState
import top.yukonga.miuix.kmp.preference.SwitchPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.net.HttpURLConnection
import java.net.URL

/** 关于页的所有外链集中在这里，改地址只动这一处。 */
object AboutLinks {
    const val HOME = "https://github.com/Taocrypt/MicMask"
    const val RELEASES = "https://github.com/Taocrypt/MicMask/releases"
    const val ISSUES = "https://github.com/Taocrypt/MicMask/issues"
    /** 官网（GitHub Pages；round8：与资源下载页共用 ResourcePage.SITE） */
    const val SITE = com.taocrypt.micmask.repo.ResourcePage.SITE
    /** 官网模块下载独立页（site/module/index.html：完整阅读免责声明 + 倒计时后才能下载） */
    const val SITE_MODULE = "${SITE}module/"
    val RELEASE_TAG get() = "$RELEASES/tag/v${BuildConfig.VERSION_NAME}"
    const val QQ_GROUP = "https://qm.qq.com/q/WHDZb3bXws"
    const val QQ_GROUP_NAME = "MicMask用户交流群"
    const val QQ_GROUP_NO = "780988679"
    /** 直接拉起 QQ/TIM 的群资料卡（点「加入群聊」即可）；没装 QQ 时回退到网页链接。 */
    const val QQ_GROUP_APP = "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$QQ_GROUP_NO&card_type=group&source=qrcode"
    /**
     * 腾讯频道（QQ 群经常满人时的备用入口）的网页地址：点「加入频道」先用 `mqqapi://forward/url` 唤起 QQ 打开它
     * （与 QQ 网页「加入频道」按钮一致；`mqqguild://` 唤起实测白屏，不再使用），唤起失败再用浏览器打开。
     * 公告 / 推荐位等远程下发的 mqqguild / pd.qq.com 链接同样处理，见 [openQqWeb]。
     */
    const val QQ_CHANNEL = QqLinks.CHANNEL_WEB
    const val QQ_CHANNEL_NAME = "MicMask唯一"
    const val QQ_CHANNEL_NO = "MicMask001"
    /** 赞赏链接：爱发电「MicMask 赞助」方案下单页，留空则显示「即将开放」。 */
    const val DONATE_PLAN = "5a2e6d94e42011f18ad35254001e7c00"
    const val DONATE = "https://afdian.com/order/create?plan_id=$DONATE_PLAN&product_type=0"
    const val DONATE_HOME = "https://afdian.com/a/taocrypt"
    /** 赞赏墙名单（GitHub Action 定时从爱发电生成），按顺序尝试。 */
    val SPONSORS = listOf(
        "https://raw.githubusercontent.com/Taocrypt/MicMask/main/sponsors/sponsors.json",
        "https://cdn.jsdelivr.net/gh/Taocrypt/MicMask@main/sponsors/sponsors.json",
    )

    /**
     * 参考项目按功能分组（用户 12-15 16:33 定序）：实时变声 → 声纹变声 → 文字转语音 → 音高提取与人声处理 →
     * 推理运行时 → 系统权限与注入 → 界面组件；组内顺序同样按用户给定。关于页摘要、参考项目页共用；README 致谢列表同分组同序。
     */
    val REF_GROUPS get() = listOf(
        tr("Live Voice Changing") to listOf(
            Triple("RVC WebUI", tr("Retrieval-based Voice Conversion"), "https://github.com/RVC-Project/Retrieval-based-Voice-Conversion-WebUI"),
            Triple("atri-vc", tr("Where this project started: real-time RVC on Android"), "https://github.com/spider996/atri-vc"),
            Triple("mobile-rvc", tr("Mobile real-time voice changer reference (status line, share import, file segmentation ideas); the native NEON fp16 vocoder kernels are ported from it (MIT)"), "https://github.com/nasuiyile/mobile-rvc"),
            Triple("RVC-Android", tr("Android RVC inference reference (performance ideas)"), "https://github.com/ouor/RVC-Android"),
        ),
        tr("Voiceprint voice changing") to listOf(
            Triple("MeanVC2", tr("Experimental voiceprint engine: zero-shot streaming voice conversion (ASLP-lab, code and weights Apache-2.0), models downloaded on demand"), "https://github.com/ASLP-lab/MeanVC2"),
            Triple("MeanVC2-ONNX", tr("ONNX export of MeanVC2 (kiarina, Apache-2.0); MicMask's MeanVC2 streaming inference and voiceprint extraction are ported line by line from its meanvc2_onnx"), "https://github.com/kiarina/meanvc2_onnx"),
            Triple("Vocos", tr("Vocoder used by MeanVC2 (Copyright (c) 2023 Charactr Inc., MIT)"), "https://github.com/gemelo-ai/vocos"),
            Triple("WavLM", tr("Speech representation model WavLM-Large used by the speaker encoder (Copyright (c) Microsoft Corporation, MIT)"), "https://github.com/microsoft/unilm/tree/master/wavlm"),
            Triple(tr("Speaker encoder (UniSpeech)"), tr("WavLM-Large + ECAPA-TDNN speaker verification model used to extract voices (Microsoft, CC BY-SA 3.0; exported to ONNX and int8-quantized by kiarina), downloaded on demand, not shipped in the APK"), "https://github.com/microsoft/UniSpeech/tree/main/downstreams/speaker_verification"),
        ),
        tr("Text to Speech") to listOf(
            Triple("GPT-SoVITS", tr("Text to Speech and tone reference"), "https://github.com/RVC-Boss/GPT-SoVITS"),
        ),
        tr("Pitch extraction and voice processing") to listOf(
            Triple("FCPE", tr("Optional fast pitch extraction model (MIT), converted to ONNX and quantized by MicMask, downloaded on demand"), "https://github.com/CNChTu/FCPE"),
            Triple("Alkove", tr("Optional voice focus (on-device target speaker extraction, Apache-2.0); native library ships in the APK, models download on demand"), "https://github.com/alkove-ai/alkove"),
        ),
        tr("Inference runtime") to listOf(
            Triple("LiteRT", tr("Google's on-device inference engine (Apache-2.0); the Dimensity NPU vocoder (in testing) uses it to run on the MediaTek NPU"), "https://github.com/google-ai-edge/LiteRT"),
            Triple("ONNX Runtime", tr("On-device inference engine"), "https://github.com/microsoft/onnxruntime"),
        ),
        tr("System permissions and injection") to listOf(
            Triple("Shizuku", tr("Shell permissions without root, for mic injection"), "https://github.com/RikkaApps/Shizuku"),
        ),
        // 组内顺序 Haze → Miuix → NetPilot（uiround3：随 OS3 动态背景删除移除 MiuixExample）
        tr("UI components") to listOf(
            Triple("Haze", tr("Background blur for soft glass, the blurred top bar and dropdown panels (Apache-2.0)"), "https://github.com/chrisbanes/haze"),
            Triple("Miuix", tr("UI component library; continuous-curvature corners use its miuix-squircle (Apache-2.0)"), "https://github.com/compose-miuix-ui/miuix"),
            Triple("NetPilot", tr("Design reference for the blurred top bar, glass back button, soft-glass bottom bar, wide-screen rail, dropdowns, spring button animation and turning off blur in battery saver (Apache-2.0)"), "https://github.com/katiusu/NetPilot"),
        ),
    )
    val REFS get() = REF_GROUPS.flatMap { it.second }
}

internal fun openUrl(ctx: Context, url0: String) {
    // QQ 频道 / 语音房（mqqguild:// 或 pd.qq.com 网页）：先唤起 QQ 打开网页，失败再用浏览器
    QqLinks.channelWeb(url0)?.let { openQqWeb(ctx, it); return }
    openBrowser(ctx, url0)
}

private fun openBrowser(ctx: Context, url: String): Boolean {
    val ok = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    if (!ok) Toast.makeText(ctx, tr("No app can open this link"), Toast.LENGTH_SHORT).show()
    return ok
}

/**
 * 频道 / 语音房网页：先 `mqqapi://forward/url` 唤起 QQ（装了 QQ / TIM 时指定包名优先交给它），
 * 没有能接的应用或唤起抛异常（ActivityNotFound / Security）时用浏览器打开网页。返回是否打开了任何一个。
 */
internal fun openQqWeb(ctx: Context, web: String, quietFail: Boolean = false): Boolean {
    val app = QqLinks.forward(web, System.currentTimeMillis())
    val pm = ctx.packageManager
    fun intent(pkg: String?) = Intent(Intent.ACTION_VIEW, Uri.parse(app)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).apply { if (pkg != null) setPackage(pkg) }
    val installed = QqLinks.QQ_PACKAGES.filter { runCatching { pm.getPackageInfo(it, 0) }.isSuccess }
    for (pkg in installed + listOf<String?>(null)) {
        val i = intent(pkg)
        if (runCatching { i.resolveActivity(pm) }.getOrNull() == null) continue
        if (runCatching { ctx.startActivity(i) }.isSuccess) {
            com.taocrypt.micmask.L.i("加入频道：已唤起 QQ（${pkg ?: i.resolveActivity(pm)?.packageName ?: "?"}）→ $web")
            return true
        }
    }
    com.taocrypt.micmask.L.i("加入频道：唤起 QQ 失败（已装 ${installed.ifEmpty { listOf("无") }.joinToString()}），改用浏览器打开网页 → $web")
    if (quietFail) return runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    return openBrowser(ctx, web)
}

internal fun openQqGroup(ctx: Context) {
    val ok = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AboutLinks.QQ_GROUP_APP)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!ok) openUrl(ctx, AboutLinks.QQ_GROUP)
}

/** 打开腾讯频道：先唤起 QQ 打开频道网页，失败用浏览器打开网页；都打不开时复制频道号并提示。 */
internal fun openQqChannel(ctx: Context) {
    if (!openQqWeb(ctx, AboutLinks.QQ_CHANNEL, quietFail = true)) {
        runCatching {
            ctx.getSystemService(android.content.ClipboardManager::class.java)
                ?.setPrimaryClip(android.content.ClipData.newPlainText(tr("Channel ID"), AboutLinks.QQ_CHANNEL_NO))
        }
        Toast.makeText(ctx, tr("Channel ID {0} copied. Search for it in QQ to join", AboutLinks.QQ_CHANNEL_NO), Toast.LENGTH_LONG).show()
    }
}

@Composable
fun AboutPage(vm: MainViewModel, openLogs: () -> Unit, openMirrors: () -> Unit = {}, openDisclaimer: () -> Unit = {}, openRefs: () -> Unit = {}, openPrivacy: () -> Unit = {}, openFeedback: () -> Unit = {}) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val upd by Updater.state.collectAsState()
    var auto by remember { mutableStateOf(Updater.autoCheck(ctx)) }
    val icon = remember {
        runCatching { ctx.packageManager.getApplicationIcon(ctx.packageName).toBitmap(288, 288).asImageBitmap() }.getOrNull()
    }
    LaunchedEffect(Unit) { if (upd is Updater.State.Idle || upd is Updater.State.Fail) Updater.check(ctx, silent = true) }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val pad = PaddingValues(horizontal = 12.dp)
    var stars by remember { mutableStateOf(com.taocrypt.micmask.Prefs.main(ctx).getInt("gh_stars", -1).takeIf { it >= 0 }) }
    LaunchedEffect(Unit) { fetchStars()?.let { stars = it; com.taocrypt.micmask.Prefs.main(ctx).edit().putInt("gh_stars", it).apply() } }
    var boom by remember { mutableStateOf(0) }   // 彩蛋：点图标放烟花
    if (boom > 0) Fireworks(boom) { boom = 0 }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        // ---- 头部 ----
        Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) Image(icon, null, Modifier.size(88.dp).clip(RoundedCornerShape(22.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { boom++ })
            Spacer(Modifier.height(12.dp))
            Text("MicMask", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(tr("Real-time voice changer for Android · straight into game and call mics"), fontSize = 13.sp, color = summary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // 三个胶囊同款：图标 + 文字；底色跟随莫奈取色，压成低饱和的浅色/深色调
                val cs = MiuixTheme.colorScheme
                val dark = cs.background.luminance() < 0.5f
                val logo = androidx.compose.ui.graphics.lerp(androidx.compose.ui.graphics.Color(0xFF8E6CE0), cs.primary, 0.35f)
                val gray = androidx.compose.ui.graphics.lerp(cs.onSurface, cs.primary, 0.2f)
                fun tone(c: androidx.compose.ui.graphics.Color) =
                    androidx.compose.ui.graphics.lerp(cs.surface, c, if (dark) 0.22f else 0.14f) to
                        androidx.compose.ui.graphics.lerp(c, if (dark) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Black, if (dark) 0.25f else 0.15f)
                val (vb, vf) = tone(cs.primary); val (gb, gf) = tone(gray); val (wb, wf) = tone(logo)
                Pill(com.taocrypt.micmask.R.drawable.ic_tag, "v${BuildConfig.VERSION_NAME}", vb, vf) { openUrl(ctx, AboutLinks.RELEASE_TAG) }
                Pill(com.taocrypt.micmask.R.drawable.ic_github, stars?.let { "★ $it" } ?: "GitHub", gb, gf) { openUrl(ctx, AboutLinks.HOME) }
                Pill(com.taocrypt.micmask.R.drawable.ic_globe, "Website", wb, wf) { openUrl(ctx, AboutLinks.SITE) }
            }
        }

        // ---- 版本信息（更新 + 设备信息，设备信息默认折叠） ----
        SmallTitle(tr("Version info"))
        Card(Modifier.fillMaxWidth().padding(pad)) {
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "-"
            Collapsible("Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL} · $abi") {
                InfoRow(tr("System"), "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                InfoRow(tr("Device"), "${Build.MANUFACTURER} ${Build.MODEL}")
                InfoRow(tr("Architecture"), abi)
                InfoRow(tr("Version"), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                InfoRow(tr("Build"), (if (Regex("alpha|beta|rc", RegexOption.IGNORE_CASE).containsMatchIn(BuildConfig.VERSION_NAME)) tr("Beta") else tr("Release")) +
                    if (BuildConfig.DEBUG) " · debug" else "")
                InfoRow(tr("Package"), ctx.packageName)
            }
        }

        // ---- 反馈 ----
        SmallTitle(tr("Community & feedback"))
        Card(Modifier.fillMaxWidth().padding(pad)) {
            ArrowPreference(title = tr("Join the community"), summary = tr("Join the MicMask user QQ group"), onClick = { openQqGroup(ctx) })
            ArrowPreference(title = tr("Join the QQ Channel"), summary = tr("Group full? Join channel {0}", AboutLinks.QQ_CHANNEL_NO), onClick = { openQqChannel(ctx) })
            ArrowPreference(title = tr("Report a problem"), summary = if (com.taocrypt.micmask.BeaconHub.enabled) tr("Describe the problem, optionally with logs and screenshots")
                else tr("QQ group {0} · QQ Channel {1} · GitHub Issues", AboutLinks.QQ_GROUP_NO, AboutLinks.QQ_CHANNEL_NO), onClick = openFeedback)
        }
        val liveOn = vm.state.collectAsState().value.liveOn
        BeaconSlotCard("about", liveOn, Modifier.fillMaxWidth().padding(pad).padding(top = 12.dp))

        // ---- 赞赏 ----
        SmallTitle(tr("Support development"))
        var donateDlg by remember { mutableStateOf(false) }
        SponsorWall {
            val ready = AboutLinks.DONATE.isNotBlank()
            ArrowPreference(title = tr("Sponsor"), summary = when {
                !ready -> tr("Coming soon, thanks for your interest")
                com.taocrypt.micmask.BeaconHub.isSponsor -> tr("Thanks for your support! Promotions are hidden")
                com.taocrypt.micmask.BeaconHub.enabled -> tr("Afdian · ¥5/month, no promotions while sponsoring")
                else -> tr("Afdian · ¥5/month, buy the author a milk tea")
            }, enabled = ready, onClick = {
                if (!ready) Unit
                else if (com.taocrypt.micmask.BeaconHub.enabled) donateDlg = true
                else openUrl(ctx, AboutLinks.DONATE)
            })
        }
        SponsorDialog(donateDlg) { donateDlg = false }

        // ---- 其他：匿名统计、隐私说明、免责声明、参考项目 ----
        SmallTitle(tr("Other"))
        Card(Modifier.fillMaxWidth().padding(pad)) {
            val hub = com.taocrypt.micmask.BeaconHub
            if (hub.enabled) SwitchPreference(checked = hub.analytics, onCheckedChange = { hub.setAnalytics(it) }, title = tr("Anonymous statistics"),
                summary = if (hub.analytics) tr("On: reports version, device model, feature usage and crashes; no recordings") else tr("Off: only basic stats (launches, announcement and recommendation views/clicks)"))
            ArrowPreference(title = tr("Privacy notice"), summary = if (hub.enabled) tr("What is and isn't collected") else tr("Statistics are not enabled in this build"), onClick = openPrivacy)
            ArrowPreference(title = tr("Disclaimer"), summary = tr("Copyright, usage guidelines and privacy"), onClick = openDisclaimer)
            ArrowPreference(title = tr("References"), summary = AboutLinks.REFS.joinToString(" · ") { it.first }, onClick = openRefs)
        }
        Text("© 2026 Taocrypt · Made with AI & ❤️",
            fontSize = 11.sp, color = summary, textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 20.dp))
    }
}

@Composable
private fun InfoRow(k: String, v: String) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 7.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(k, fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
        Text(v, fontSize = 14.sp, textAlign = TextAlign.End, modifier = Modifier.padding(start = 16.dp))
    }
}

/** 折叠卡片内容：头部一行摘要 + 展开/收起箭头，默认收起（uiround2：改用公共 FoldContent / FoldArrow） */
@Composable
internal fun Collapsible(summary: String, content: @Composable () -> Unit) {
    var open by rememberSaveable { mutableStateOf(false) }
    Column {
        Row(Modifier.fillMaxWidth().clickable { open = !open }.padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Text(if (open) tr("Collapse") else summary, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.weight(1f))
            FoldArrow(open, MiuixTheme.colorScheme.onSurfaceVariantSummary, Modifier.padding(start = 8.dp))
        }
        FoldContent(open) { Column(Modifier.padding(bottom = 8.dp)) { content() } }
    }
}

/** GitHub star 数（匿名 API，失败返回 null，界面用缓存） */
private suspend fun fetchStars(): Int? = withContext(Dispatchers.IO) {
    runCatching {
        val c = (URL("https://api.github.com/repos/Taocrypt/MicMask").openConnection() as HttpURLConnection).apply {
            connectTimeout = 6000; readTimeout = 6000
            setRequestProperty("Accept", "application/vnd.github+json")
            setRequestProperty("User-Agent", "MicMask/${BuildConfig.VERSION_NAME}")
        }
        if (c.responseCode != 200) null else JSONObject(c.inputStream.bufferedReader().readText()).optInt("stargazers_count", -1).takeIf { it >= 0 }
    }.getOrNull()
}

@Composable
private fun Pill(icon: Int, text: String, bg: androidx.compose.ui.graphics.Color, fg: androidx.compose.ui.graphics.Color, onClick: (() -> Unit)? = null) {
    Row(Modifier.clip(RoundedCornerShape(50)).background(bg).then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).padding(horizontal = 10.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(painterResource(icon), null, Modifier.size(14.dp), tint = fg)
        Spacer(Modifier.width(4.dp))
        Text(text, fontSize = 12.sp, color = fg)
    }
}
