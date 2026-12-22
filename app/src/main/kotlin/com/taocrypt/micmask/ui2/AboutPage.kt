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
import com.taocrypt.micmask.ui2.chrome.GlassDropdownPreference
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

/** All external links on the About page are concentrated here; change addresses only here. */
object AboutLinks {
    const val HOME = "https://github.com/danzfadlullah/MicMask-Plus"
    const val RELEASES = "https://github.com/danzfadlullah/MicMask-Plus/releases"
    const val ISSUES = "https://github.com/danzfadlullah/MicMask-Plus/issues"
    /** Official site (GitHub Pages; round8: shares ResourcePage.SITE with the resource download page) */
    const val SITE = com.taocrypt.micmask.repo.ResourcePage.SITE
    /** Standalone official-module download page (site/module/index.html: the full disclaimer must be read + countdown elapsed before download is allowed) */
    const val SITE_MODULE = "${SITE}module/"
    val RELEASE_TAG get() = "$RELEASES/tag/v${BuildConfig.VERSION_NAME}"
    const val QQ_GROUP = "https://qm.qq.com/q/WHDZb3bXws"
    const val QQ_GROUP_NAME = "MicMask User Group"
    const val QQ_GROUP_NO = "780988679"
    /** Directly launches the QQ/TIM group profile card (tap "Join group chat"); falls back to a web link if QQ is not installed. */
    const val QQ_GROUP_APP = "mqqapi://card/show_pslcard?src_type=internal&version=1&uin=$QQ_GROUP_NO&card_type=group&source=qrcode"
    /**
     * Web address of the Tencent Channel (backup entry when the QQ group is often full): tapping "Join channel" first uses `mqqapi://forward/url` to launch QQ to open it
     * (same as the QQ web "Join channel" button; `mqqguild://` launch tested to a white screen and is no longer used), and falls back to the browser if launching fails.
     * Remote mqqguild / pd.qq.com links in announcements / promo slots are handled the same way, see [openQqWeb].
     */
    const val QQ_CHANNEL = QqLinks.CHANNEL_WEB
    const val QQ_CHANNEL_NAME = "MicMask Official"
    const val QQ_CHANNEL_NO = "MicMask001"
    /** Sponsorship link: Afdian checkout page for the "MicMask sponsorship" plan; if empty, shows "Coming soon". */
    const val DONATE_PLAN = "5a2e6d94e42011f18ad35254001e7c00"
    const val DONATE = ""
    const val DONATE_HOME = ""
    /** Sponsor wall disabled in this personal fork */
    val SPONSORS: List<String> = emptyList()

    /**
     * Reference projects grouped by feature (ordered by the user on 12-15 16:33): live voice conversion → voiceprint voice conversion → text-to-speech → pitch extraction and vocal processing →
     * inference runtime → system permissions and injection → UI components; order within groups also as given by the user. Shared by the About page summary and the reference projects page; the README acknowledgements list uses the same grouping and order.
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
        // Within-group order Haze → Miuix → NetPilot (uiround3: MiuixExample removed along with the OS3 dynamic background deletion)
        tr("UI components") to listOf(
            Triple("Haze", tr("Background blur for soft glass, the blurred top bar and dropdown panels (Apache-2.0)"), "https://github.com/chrisbanes/haze"),
            Triple("Miuix", tr("UI component library; continuous-curvature corners use its miuix-squircle (Apache-2.0)"), "https://github.com/compose-miuix-ui/miuix"),
            Triple("NetPilot", tr("Design reference for the blurred top bar, glass back button, soft-glass bottom bar, wide-screen rail, dropdowns, spring button animation and turning off blur in battery saver (Apache-2.0)"), "https://github.com/katiusu/NetPilot"),
        ),
    )
    val REFS get() = REF_GROUPS.flatMap { it.second }
}

internal fun openUrl(ctx: Context, url0: String) {
    // QQ Channel / voice rooms (mqqguild:// or pd.qq.com web page): first launch QQ to open the web page, fall back to the browser on failure
    QqLinks.channelWeb(url0)?.let { openQqWeb(ctx, it); return }
    openBrowser(ctx, url0)
}

private fun openBrowser(ctx: Context, url: String): Boolean {
    val ok = runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    if (!ok) Toast.makeText(ctx, tr("No app can open this link"), Toast.LENGTH_SHORT).show()
    return ok
}

/**
 * Channel / voice-room web page: first launch QQ via `mqqapi://forward/url` (when QQ / TIM is installed, specifying the package name hands it over preferentially),
 * use the browser to open the web page when no app can handle it or launching throws (ActivityNotFound / Security). Returns whether anything was opened.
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
            com.taocrypt.micmask.L.i("Join channel: QQ launched (${pkg ?: i.resolveActivity(pm)?.packageName ?: "?"}) → $web")
            return true
        }
    }
    com.taocrypt.micmask.L.i("Join channel: failed to launch QQ (installed ${installed.ifEmpty { listOf("none") }.joinToString()}), opening webpage in browser instead → $web")
    if (quietFail) return runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(web)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    return openBrowser(ctx, web)
}

internal fun openQqGroup(ctx: Context) {
    val ok = runCatching {
        ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(AboutLinks.QQ_GROUP_APP)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!ok) openUrl(ctx, AboutLinks.QQ_GROUP)
}

/** Open the Tencent Channel: first launch QQ to open the channel web page, fall back to the browser; if neither opens, copy the channel number and show a hint. */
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
    var devChannel by remember { mutableStateOf(Updater.betaChannel(ctx)) }
    val icon = remember {
        runCatching { ctx.packageManager.getApplicationIcon(ctx.packageName).toBitmap(288, 288).asImageBitmap() }.getOrNull()
    }
    LaunchedEffect(Unit) { if (upd is Updater.State.Idle || upd is Updater.State.Fail) Updater.check(ctx, silent = true) }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val pad = PaddingValues(horizontal = 12.dp)
    var stars by remember { mutableStateOf(com.taocrypt.micmask.Prefs.main(ctx).getInt("gh_stars", -1).takeIf { it >= 0 }) }
    LaunchedEffect(Unit) { fetchStars()?.let { stars = it; com.taocrypt.micmask.Prefs.main(ctx).edit().putInt("gh_stars", it).apply() } }
    var boom by remember { mutableStateOf(0) }   // Easter egg: tap the icon to launch fireworks
    if (boom > 0) Fireworks(boom) { boom = 0 }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        // ---- Header ----
        Column(Modifier.fillMaxWidth().padding(top = 24.dp, bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            if (icon != null) Image(icon, null, Modifier.size(88.dp).clip(RoundedCornerShape(22.dp))
                .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { boom++ })
            Spacer(Modifier.height(12.dp))
            Text("MicMask Plus", fontSize = 24.sp, fontWeight = FontWeight.Bold)
            Text(tr("Real-time voice changer for Android · straight into game and call mics"), fontSize = 13.sp, color = summary, textAlign = TextAlign.Center)
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                // All three capsules share the same style: icon + text; background follows Monet color extraction, pressed into a low-saturation light/dark tone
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

        // ---- Version info (updates + device info, device info collapsed by default) ----
        SmallTitle(tr("Version info"))
        Card(Modifier.fillMaxWidth().padding(pad)) {
            val updSummary = when (val s = upd) {
                is Updater.State.Idle -> tr("Current v{0}", BuildConfig.VERSION_NAME)
                is Updater.State.Checking -> tr("Checking for updates…")
                is Updater.State.Latest -> tr("Up to date ({0})", s.tag)
                is Updater.State.Newer -> tr("Update available: {0}", s.r.tag)
                is Updater.State.Downloading -> tr("Downloading {0}…", s.r.tag)
                is Updater.State.Downloaded -> tr("Ready to install: {0}", s.r.tag)
                is Updater.State.Fail -> tr("Check failed: {0}", s.msg)
            }
            ArrowPreference(
                title = tr("Check for updates"),
                summary = updSummary,
                onClick = {
                    when (upd) {
                        is Updater.State.Newer, is Updater.State.Downloading, is Updater.State.Downloaded -> Updater.dialog.value = true
                        is Updater.State.Checking -> Unit
                        else -> Updater.check(ctx, silent = false)
                    }
                }
            )
            GlassDropdownPreference(
                items = listOf(tr("Stable (tagged releases)"), tr("Dev (rolling builds)")),
                selectedIndex = if (devChannel) 1 else 0,
                title = tr("Update channel"),
                onSelectedIndexChange = {
                    val on = it == 1
                    devChannel = on
                    Updater.setBetaChannel(ctx, on)
                }
            )
            SwitchPreference(
                checked = auto,
                onCheckedChange = { auto = it; Updater.setAutoCheck(ctx, it) },
                title = tr("Auto-check on launch"),
                summary = tr("Notify when a new update is published on the selected channel")
            )
            ArrowPreference(
                title = tr("Download mirrors"),
                summary = tr("Direct GitHub or custom mirrors for updates"),
                onClick = openMirrors
            )
            val abi = Build.SUPPORTED_ABIS.firstOrNull() ?: "-"
            Collapsible("Android ${Build.VERSION.RELEASE} · ${Build.MANUFACTURER} ${Build.MODEL} · $abi") {
                InfoRow(tr("System"), "Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                InfoRow(tr("Device"), "${Build.MANUFACTURER} ${Build.MODEL}")
                InfoRow(tr("Architecture"), abi)
                InfoRow(tr("Version"), "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                InfoRow(tr("Build"), (if (devChannel) tr("Dev") else tr("Stable")) +
                    if (BuildConfig.DEBUG) " · debug" else "")
                InfoRow(tr("Build stamp"), BuildConfig.BUILD_STAMP)
                InfoRow(tr("Package"), ctx.packageName)
            }
        }

        // ---- Feedback ----
        SmallTitle(tr("Community & feedback"))
        Card(Modifier.fillMaxWidth().padding(pad)) {
            ArrowPreference(title = tr("Report a problem"), summary = tr("GitHub Issues (danzfadlullah/MicMask-Plus)"), onClick = { openUrl(ctx, AboutLinks.ISSUES) })
        }
        val liveOn = vm.state.collectAsState().value.liveOn
        BeaconSlotCard("about", liveOn, Modifier.fillMaxWidth().padding(pad).padding(top = 12.dp))

        // ---- Other: anonymous statistics, privacy notes, disclaimer, reference projects ----
        SmallTitle(tr("Other"))
        Card(Modifier.fillMaxWidth().padding(pad)) {
            val hub = com.taocrypt.micmask.BeaconHub
            if (hub.enabled) SwitchPreference(checked = hub.analytics, onCheckedChange = { hub.setAnalytics(it) }, title = tr("Anonymous statistics"),
                summary = if (hub.analytics) tr("On: reports version, device model, feature usage and crashes; no recordings") else tr("Off: only basic stats (launches, announcement and recommendation views/clicks)"))
            ArrowPreference(title = tr("Privacy notice"), summary = if (hub.enabled) tr("What is and isn't collected") else tr("Statistics are not enabled in this build"), onClick = openPrivacy)
            ArrowPreference(title = tr("Disclaimer"), summary = tr("Copyright, usage guidelines and privacy"), onClick = openDisclaimer)
            ArrowPreference(title = tr("References"), summary = AboutLinks.REFS.joinToString(" · ") { it.first }, onClick = openRefs)
        }
        Text("© 2026 MicMask Plus · Fork of Taocrypt/MicMask (GPL-3.0)",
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

/** Collapsible card content: one-line summary in the header + expand/collapse arrow, collapsed by default (uiround2: now uses the shared FoldContent / FoldArrow) */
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

/** GitHub star count (anonymous API, returns null on failure, UI uses the cache) */
private suspend fun fetchStars(): Int? = withContext(Dispatchers.IO) {
    runCatching {
        val c = (URL("https://api.github.com/repos/danzfadlullah/MicMask-Plus").openConnection() as HttpURLConnection).apply {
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
