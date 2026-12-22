package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.QnnPack
import com.taocrypt.micmask.tr

import com.taocrypt.micmask.Prefs

import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.graphics.graphicsLayer
import kotlin.math.absoluteValue
import com.taocrypt.micmask.inject.FxChain
import android.app.Activity
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.graphics.drawable.toBitmap
import androidx.core.view.WindowCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.repo.ModelRepo
import com.taocrypt.micmask.ui2.glass.FloatingBottomBar
import com.taocrypt.micmask.ui2.glass.FloatingBottomBarItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import androidx.compose.foundation.gestures.scrollBy
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.Button
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.NavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarItem
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.ScrollBehavior
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.icon.MiuixIcons
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Share
import top.yukonga.miuix.kmp.icon.extended.Back
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Download
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Link
import top.yukonga.miuix.kmp.icon.extended.Mic
import top.yukonga.miuix.kmp.icon.extended.Music
import top.yukonga.miuix.kmp.icon.extended.Pause
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.icon.extended.Share
import top.yukonga.miuix.kmp.icon.extended.Refresh
import top.yukonga.miuix.kmp.icon.extended.Settings
import top.yukonga.miuix.kmp.icon.extended.Tune
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import com.taocrypt.micmask.ui2.chrome.ChromeNavDefaults
import com.taocrypt.micmask.ui2.chrome.ChromeNavItem
import com.taocrypt.micmask.ui2.chrome.ChromeStyle
import com.taocrypt.micmask.ui2.chrome.ChromeCaps
import com.taocrypt.micmask.ui2.chrome.ChromeTopBar
import com.taocrypt.micmask.ui2.chrome.GlassDropdownPreference
import com.taocrypt.micmask.ui2.chrome.LocalChrome
import com.taocrypt.micmask.ui2.chrome.LocalChromeHaze
import com.taocrypt.micmask.ui2.chrome.LocalChromeTopInset
import com.taocrypt.micmask.ui2.chrome.yieldEdgeToSystemBack
import com.taocrypt.micmask.ui2.chrome.FoldArrow
import com.taocrypt.micmask.ui2.chrome.FoldContent
import com.taocrypt.micmask.ui2.chrome.foldContentSize
import com.taocrypt.micmask.ui2.chrome.SoftGlassBottomBar
import com.taocrypt.micmask.ui2.chrome.SoftGlassRail
import com.taocrypt.micmask.ui2.chrome.isWideScreen
import com.taocrypt.micmask.ui2.chrome.rememberSpringPressIndication
import dev.chrisbanes.haze.hazeSource
import dev.chrisbanes.haze.rememberHazeState
import androidx.compose.foundation.LocalIndication
import androidx.compose.runtime.CompositionLocalProvider
import top.yukonga.miuix.kmp.theme.ColorSchemeMode
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.theme.ThemeController
import top.yukonga.miuix.kmp.theme.ThemePaletteStyle
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.window.WindowDialog
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

// ------------------------------------------------------------------ Appearance settings (stored in prefs "ui")

// Accent colour list KeyColors and theme-selection logic micMaskThemeController / OledTheme live in AppTheme.kt (shared by the App and the quick-record floating window)

private class UiPrefs(ctx: Context) {
    private val sp = ctx.getSharedPreferences("ui", 0)
    init {
        // uiround2 migration: the old "soft glow glass" (soft) and "liquid glass / Gaussian blur" (glass) toggles are merged into the "nav bar style" dropdown (navstyle).
        // Anyone who selected Gaussian blur (glass=false) or another old combination returns to the default (liquid glass when available, otherwise soft glow glass): only delete the old keys, do not write navstyle.
        if (sp.contains("glass") || sp.contains("soft")) {
            val g = sp.getBoolean("glass", true); val so = sp.getBoolean("soft", true)
            sp.edit().remove("glass").remove("soft").apply()
            runCatching { com.taocrypt.micmask.L.i("Appearance migration: old bottom bar settings soft=$so glass=$g (${if (!g) "Gaussian blur" else if (so) "soft glass" else "liquid glass"}) -> bottom bar style reset to default") }
        }
        // uiround3: "predictive back" (pback) and "OS3 dynamic background" (bgfx) are removed; clear old keys left by uiround2 test builds
        if (sp.contains("pback") || sp.contains("bgfx")) sp.edit().remove("pback").remove("bgfx").apply()
    }
    var mode by mutableIntStateOf(sp.getInt("mode", 0))          // 0 follow system 1 light 2 dark
    var monet by mutableStateOf(sp.getBoolean("monet", true))
    var key by mutableIntStateOf(sp.getInt("key", 0))
    var oled by mutableStateOf(sp.getBoolean("oled", false))     // Pure-black background in dark mode
    var topbar by mutableStateOf(sp.getBoolean("topbar", true))   // Blurred top bar + glass back button (on by default)
    var nav by mutableIntStateOf(sp.getInt("navstyle", -1))       // Nav bar style: -1 default (liquid glass when available) / 0 soft glow glass / 1 liquid glass
    var rail by mutableStateOf(sp.getBoolean("rail", true))       // Wide-screen side rail (on by default)
    var squircle by mutableStateOf(sp.getBoolean("squircle", true))   // Continuous-corner rounding (on by default)
    var saveBlur by mutableStateOf(sp.getBoolean("psblur", true))     // Disable blur / glass in battery-saver mode (on by default)
    fun save() = sp.edit().putInt("mode", mode).putBoolean("monet", monet).putInt("key", key).putBoolean("oled", oled)
        .putBoolean("topbar", topbar).putInt("navstyle", nav).putBoolean("rail", rail)
        .putBoolean("squircle", squircle).putBoolean("psblur", saveBlur).apply()
    /** Effective nav bar style (unset = default; liquid glass unavailable means soft glow glass only) */
    val navEff: Int get() = if (!ChromeCaps.liquidGlass) ChromeStyle.NAV_SOFT else if (nav < 0) ChromeStyle.defaultNav else nav
    fun chrome(powerSave: Boolean) = ChromeStyle(topBar = topbar, navStyle = navEff, rail = rail, blurOff = saveBlur && powerSave,
        squircle = squircle)
    fun controller(): ThemeController = micMaskThemeController(mode, monet, key)
}

/** v2 UI: four tabs (Voice changer [AI voice / normal voice / virtual sound card, three segments] / Transmission / Voice / Settings) + secondary pages, floating liquid-glass nav bar */
@Composable
fun V2App(vm: MainViewModel) {
    val ctx = LocalContext.current
    val ui = remember { UiPrefs(ctx) }
    // uiround3: navigation state lives outside the theme (OledTheme): switching light/dark, pure black, or accent colour must not lose the current secondary page and tab even if the theme subtree changes
    // Secondary-page back stack (top = current page, empty = home). Opening a secondary page pushes it; both the top-left back and system back pop back to the page that opened it
    // (e.g. About → Feedback, back returns to About); entries that jump home to a tab (PageJump) clear it. See SubNav for the rules.
    var navStack by rememberSaveable(stateSaver = androidx.compose.runtime.saveable.listSaver<List<String>, String>(save = { it }, restore = { it })) {
        mutableStateOf(emptyList<String>())
    }
    // Section anchor to jump to when opening the user guide from the help dialog (null = from the beginning)
    var manualJump by rememberSaveable { mutableStateOf<String?>(null) }
    // Hoist the current home tab to the outer layer: MainTabs is rebuilt when re-entering from a secondary page, and this restores the previous tab
    var mainPage by rememberSaveable { mutableStateOf(0) }
    val controller = remember(ui.mode, ui.monet, ui.key) { ui.controller() }
    OledTheme(controller, ui.oled) {
    // Springy button presses (Miuix Button / TextButton / tappable cards read LocalIndication by default) + top bar / nav bar / side rail styles
    val pressInd = rememberSpringPressIndication(MiuixTheme.colorScheme.onBackground.copy(alpha = 0.08f))
    val powerSave = com.taocrypt.micmask.ui2.chrome.rememberPowerSave()
    val chrome = remember(ui.topbar, ui.nav, ui.rail, ui.squircle, ui.saveBlur, powerSave) { ui.chrome(powerSave) }
    CompositionLocalProvider(LocalIndication provides pressInd, LocalChrome provides chrome,
        com.taocrypt.micmask.ui2.chrome.LocalChromeSquircle provides chrome.squircle,
        top.yukonga.miuix.kmp.squircle.LocalSquircleEnabled provides chrome.squircle) {
        val isLight = MiuixTheme.colorScheme.background.luminance() >= 0.5f
        val window = (ctx as? Activity)?.window
        SideEffect {
            window?.let { w -> WindowCompat.getInsetsController(w, w.decorView).apply {
                isAppearanceLightStatusBars = isLight; isAppearanceLightNavigationBars = isLight } }
        }
        val st by vm.state.collectAsStateWithLifecycle()
        // Toasts are now shown centrally by MainViewModel (also in the background / floating window)
        LaunchedEffect(st.error) { st.error?.let { Toast.makeText(ctx, it, Toast.LENGTH_LONG).show(); vm.clearError() } }

        val sub: String? = navStack.lastOrNull()
        fun openSub(p: String) { navStack = SubNav.push(navStack, p) }
        // from: a secondary page's own back button passes its name; ignore a back tap on the outgoing page during the transition (no longer on top) to avoid popping two levels
        fun goBack(from: String? = null) {
            if (from != null && navStack.lastOrNull() != from) return
            if (navStack.lastOrNull() == "manual") manualJump = null
            navStack = SubNav.pop(navStack)
        }
        fun goHome() { if ("manual" in navStack) manualJump = null; navStack = emptyList() }
        val shared by com.taocrypt.micmask.SharedIn.uris.collectAsStateWithLifecycle()
        LaunchedEffect(shared) {
            if (shared.isEmpty()) return@LaunchedEffect
            val list = shared; com.taocrypt.micmask.SharedIn.uris.value = emptyList()
            val toSfx = com.taocrypt.micmask.SharedIn.toSfx; com.taocrypt.micmask.SharedIn.toSfx = false
            vm.handleShared(list, toSfx)?.let { if (it == "@sfx") { goHome(); PageJump.go(2) } else openSub(it) }
        }
        LaunchedEffect(sub) { com.taocrypt.micmask.L.i("Open page: ${sub ?: "Home"}") }
        // System back (gesture / back key) and each secondary page's top-left back share one goBack: pop to the page that opened it, empty stack returns home
        BackHandler(enabled = navStack.isNotEmpty()) { goBack() }

        LaunchedEffect(Unit) { vm.initFx() }
        // First-launch consent dialog: wait until import and update dialogs finish, then show (brief delay after launch so the startup update check can conclude first)
        val updShow by com.taocrypt.micmask.update.Updater.dialog.collectAsStateWithLifecycle()
        val updForced by com.taocrypt.micmask.update.Updater.forced.collectAsStateWithLifecycle()
        var consentNeed by remember { mutableStateOf(com.taocrypt.micmask.BeaconHub.consentNeeded(ctx)) }
        var settled by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { kotlinx.coroutines.delay(1500); settled = true }
        val otherDialog = st.importing || updShow || updForced != null
        // Blocking notice (service shutdown maintenance) takes priority over the consent dialog and other notices; do not interrupt voice changing — show after stopping (new voice changing cannot start meanwhile, see MainViewModel.toggleLive)
        val blockShown = BeaconBlockDialog(blocked = !settled || otherDialog || st.liveOn)
        // Sub-pages: slide in from the right + home recedes slightly and dims; reversed on back (imitating MIUI page transitions)
        AnimatedContent(
            targetState = navStack,
            transitionSpec = {
                // Push (go deeper) = forward animation, pop / return home = back animation
                val forward = targetState.size > initialState.size
                val dur = 380
                val ease = CubicBezierEasing(0.2f, 0.9f, 0.1f, 1f)
                if (forward) {
                    (slideInHorizontally(tween(dur, easing = ease)) { it } + fadeIn(tween(dur / 2))) togetherWith
                        (slideOutHorizontally(tween(dur, easing = ease)) { -it / 4 } + fadeOut(tween(dur, easing = ease), 0.6f))
                } else {
                    (slideInHorizontally(tween(dur, easing = ease)) { -it / 4 } + fadeIn(tween(dur, easing = ease), 0.6f)) togetherWith
                        (slideOutHorizontally(tween(dur, easing = ease)) { it } + fadeOut(tween(dur / 2)))
                }.apply { targetContentZIndex = if (forward) 1f else 0f }
            },
            label = "sub",
        ) { stack ->
            val page = stack.lastOrNull()
            Box(Modifier.fillMaxSize().background(MiuixTheme.colorScheme.background)) {
                if (!consentNeed && st.permBlocked) {
                    PermGatePage(vm, st)
                } else if (!consentNeed && st.essentialWizard && settled && !otherDialog && !blockShown && !st.importing) {
                    WizardPage(vm, st)
                } else when (page) {
                    "tts" -> SubPage(tr("Text to Speech"), { goBack(page) }, underScroll = true) { TtsPage(vm, st) }
                    "file" -> SubPage(tr("File Voice Changing"), { goBack(page) }, underScroll = true) { FilePage(vm, st) }
        "cover" -> SubPage(tr("Song cover"), { goBack(page) }, underScroll = true) { CoverPage(vm, st) }
                    "mv2extract" -> SubPage(tr("Extract voice"), { goBack(page) }, underScroll = true) { Mv2ExtractPage(vm, st) }
                    "whitelist" -> SubPage(tr("Target Apps"), { goBack(page) }, underScroll = true) { WhitelistPage(vm) }
                    "zygtargets" -> SubPage(tr("In-process audio target apps"), { goBack(page) }, underScroll = true) { WhitelistPage(vm, zyg = true, restart = st.zygRestart) }
                    "theme" -> SubPage(tr("Appearance"), { goBack(page) }, underScroll = true) { ThemePage(ui, vm) }
                    "about" -> SubPage(tr("About"), { goBack(page) }, underScroll = true) { AboutPage(vm, { openSub("logs") }, { openSub("mirrors") }, { openSub("disclaimer") }, { openSub("refs") }, { openSub("privacy") }, { openSub("feedback") }) }
                    "disclaimer" -> SubPage(tr("Disclaimer"), { goBack(page) }, underScroll = true) { DisclaimerPage() }
                    "refs" -> SubPage(tr("References"), { goBack(page) }, underScroll = true) { RefsPage() }
                    "mirrors" -> SubPage(tr("Download mirrors"), { goBack(page) }, underScroll = true) { com.taocrypt.micmask.update.MirrorPage() }
                    "logs" -> SubPage(tr("Logs"), { goBack(page) }, underScroll = true) { LogPage(vm) }
                    "mim3" -> SubPage(tr("Create Sound Pack"), { goBack(page) }, underScroll = true) { Mim3Page(vm, st) }
                    "feedback" -> SubPage(tr("Report a problem"), { goBack(page) }, underScroll = true) { FeedbackPage(st.aiTier, st.speakerMode) }
                    "privacy" -> SubPage(tr("Privacy notice"), { goBack(page) }, underScroll = true) { PrivacyPage() }
                    "manual" -> SubPage(tr("User guide"), { goBack(page) }, underScroll = true) { ManualPage(manualJump) }
                    else -> MainTabs(vm, st, ui, mainPage, { mainPage = it }) { openSub(it) }
                }
            }
        }
        com.taocrypt.micmask.update.UpdateDialog(st.liveOn)
        // round10: plain audio arriving via share / open-with → choose "File voice change / Import local audio / Add to sound-effect pack"
        if (st.shareAudioAsk.isNotEmpty()) {
            fun go(r: String?) { r?.let { if (it == "@sfx") { goHome(); PageJump.go(2) } else openSub(it) } }
            WindowDialog(show = true, title = tr("Import to MicMask"), summary = tr("Received {0} audio file(s). What do you want to do with them?", st.shareAudioAsk.size),
                onDismissRequest = { vm.shareAudioChoose(null) }) {
                top.yukonga.miuix.kmp.basic.TextButton(tr("File Voice Changing"), onClick = { go(vm.shareAudioChoose(true)) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("Import local audio"), onClick = { go(vm.shareAudioToLocal()) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Add to Sound Pack"), onClick = { go(vm.shareAudioChoose(false)) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Cancel"), onClick = { vm.shareAudioChoose(null) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        if (st.echoAsk) {
            WindowDialog(show = true, title = tr("Speaker echo warning"), onDismissRequest = { vm.echoHintDone(false) }) {
                Text(tr("When you both have your mics open, does the other person's voice get voice-changed again on your side and sent back out, sounding higher and higher?\n\nOn speaker, the other person's voice is picked up by your mic, voice-changed and sent back, creating an echo. Each round trip shifts the pitch again, so it keeps getting higher. Please use headphones, or turn off the monitor and raise the silence threshold.\n\nIf either of you uses headphones, the ever-higher loop is broken; both using headphones works best."), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.echoHintDone(false) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("Don't show again"), onClick = { vm.echoHintDone(true) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        // alpha.10: below Android 13 + Magisk Alpha, confirm once more before downloading the module
        var moduleRiskAsk by remember { mutableStateOf(false) }
        LaunchedEffect(st.shellNoRouteAsk) { if (st.shellNoRouteAsk) vm.refreshMagiskAlphaRisk() }
        if (moduleRiskAsk) {
            WindowDialog(show = true, title = tr("Before flashing the module"), onDismissRequest = { moduleRiskAsk = false }) {
                MagiskAlphaWarning()
                top.yukonga.miuix.kmp.basic.TextButton(tr("I understand the risk, continue"), onClick = {
                    moduleRiskAsk = false
                    runCatching { com.taocrypt.micmask.L.w("Module risk warning: user confirmed, continuing to open the module download page") }
                    openUrl(ctx, AboutLinks.SITE_MODULE)
                }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Cancel"), onClick = { moduleRiskAsk = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
            }
        }
        // alpha.32: this phone's system does not allow shell (Shizuku / adb) microphone injection
        if (st.shellNoRouteAsk) {
            WindowDialog(show = true, title = tr("This phone can't inject via Shizuku"), onDismissRequest = { vm.dismissShellNoRoute() }) {
                Text(tr("This phone's system doesn't give the shell (the service started by Shizuku / adb) the audio routing permission (MODIFY_AUDIO_ROUTING), so MicMask can't send the changed voice into other apps' microphones. Tapping Start again won't help.\n\nWhat you can do:\n· Rooted phone: flash the MicMask module and turn on \"System permission mode\" in Settings → Run mode (ROOT mode also drops the injection service to the shell identity, so ROOT mode alone usually won't work either).\n· Not rooted: use Normal Mode (plays through the speaker), or use Link to let a computer / another phone change your voice.\n\nThis result has been remembered: in the current mode, tapping Start will show this note directly instead of starting injection. It is checked again after you switch the run mode, update the app, or use Settings → Other → Reset sources."), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.dismissShellNoRoute() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("View guide"), onClick = {
                    vm.dismissShellNoRoute()
                    manualJump = Md.slug(com.taocrypt.micmask.inject.ShellRouteGate.MANUAL_HEADING)
                    openSub("manual")
                }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                if (vm.magiskAlphaRisk.value) MagiskAlphaWarning(Modifier.padding(top = 12.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Download module"), onClick = {
                    vm.dismissShellNoRoute()
                    if (vm.magiskAlphaRisk.value) moduleRiskAsk = true else openUrl(ctx, AboutLinks.SITE_MODULE)
                }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        // 2.1.4: module boot-hang self-recovery — the last boot was abnormal and the module was auto-downgraded / disabled
        st.moduleRescue?.let { r ->
            val why = when (r.reason) {
                "privapp-allowlist" -> tr("Incomplete system permission allowlist (privapp permissions)")
                "micmask-zygisk" -> tr("In-process audio (Zygisk) crashed")
                "zygisk-env" -> tr("Zygisk environment (conflicting or incompatible Zygisk implementation)")
                "system_server-crash" -> tr("System service crashed")
                "watchdog-loop" -> tr("System processes kept restarting during boot")
                else -> tr("Unknown (please export logs)")
            }
            WindowDialog(show = true, title = tr("Last boot failed, module scaled back automatically"), onDismissRequest = { vm.dismissModuleRescue() }) {
                Text((if (r.mode == "hard") tr("Booting still failed after its features were turned off, so the MicMask module has been disabled completely (shown as disabled in your root manager). The phone booted normally this time.")
                    else tr("The last boot did not finish (stuck on the boot screen for 45 seconds or more, or system processes kept restarting), so the MicMask module turned off \"system permission\" and \"in-process audio\" automatically. The phone booted normally this time.")) +
                    tr("\n\nTime: {0}\nLikely cause: {1}\n\nPlease export logs and send feedback first, then restore one item at a time: restore one, reboot, and only restore the other once the phone boots normally. If booting fails again after a restore, the module turns it off again automatically. Restoring needs ROOT permission and takes effect after a reboot.", r.time.ifEmpty { "-" }, why),
                    fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Export logs for feedback"), onClick = { vm.dismissModuleRescue(); openSub("logs") }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("Restore system permission only"), onClick = { vm.restoreModule(com.taocrypt.micmask.inject.ModuleRescueInfo.Kind.PRIV) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Restore in-process audio only"), onClick = { vm.restoreModule(com.taocrypt.micmask.inject.ModuleRescueInfo.Kind.ZYG) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Restore all"), onClick = { vm.restoreModule(com.taocrypt.micmask.inject.ModuleRescueInfo.Kind.ALL) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Keep off"), onClick = { vm.dismissModuleRescue() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        // alpha.32: a third-party Shizuku-compatible build is installed; its injection process exits immediately after starting (auto-start does not help either)
        if (st.shizukuCompatAsk) {
            WindowDialog(show = true, title = tr("This Shizuku isn't the official one"), onDismissRequest = { vm.dismissShizukuCompat() }) {
                Text(tr("This phone has a third-party Shizuku compatible build installed, not the official Shizuku by RikkaApps. It exits right after starting MicMask's injection process (the log shows \"ClassNotFoundException: moe.shizuku.api.BinderContainer\"), and MicMask's self-start fallback didn't work either, so tapping Start again won't help.\n\nWhat you can do: uninstall this compatible build, install the official Shizuku (by RikkaApps, from GitHub or Google Play), start it, then come back to MicMask and grant permission again.\n\nThis result has been remembered: in Shizuku mode, tapping Start will show this note directly instead of starting injection. It is checked again after you switch to the official Shizuku and grant permission again, switch the run mode, update the app, or use Settings → Other → Reset sources."), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.dismissShizukuCompat() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("View guide"), onClick = {
                    vm.dismissShizukuCompat()
                    manualJump = Md.slug(com.taocrypt.micmask.inject.ShizukuCompatGate.MANUAL_HEADING)
                    openSub("manual")
                }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        // latency-help: "Latency too high?" self-check dialog (opened from the status-row button / feedback routing)
        LatencyHelpDialog(vm, st) { goHome(); PageJump.go(1) }
        // dl-net-hint: slow / interrupted download network help; "Open model-repo settings" = jump to the Settings tab and expand "Model repos"
        // round5: "manual import" when a MeanVC2 download fails (the encoder goes through the license / owner-consent dialog first)
        // User 12-16 23:37: tapping manual import from "Missing base models" / "MeanVC2 real-time bundle incomplete" without picking a file → show "No model to import?" pointing to the resources download page
        var baseNoPick by remember { mutableStateOf("") }
        val mv2Picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) vm.mv2ImportFiles(uris) else baseNoPick = com.taocrypt.micmask.repo.ResourcePage.MV2_BASE
        }
        if (baseNoPick.isNotEmpty()) NoPickDialog(tr("No model to import?"), baseNoPick) { baseNoPick = "" }
        var mv2ConsentAsk by remember { mutableStateOf(false) }
        // User 12-16 23:36: add "Manual import" to the "Missing base models" dialog (pick HuBERT / RMVPE etc. directly, multi-select)
        val basePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.importModelFiles(uris) else baseNoPick = com.taocrypt.micmask.repo.ResourcePage.RVC_BASE }
        DownloadNetHintDialog(openRepo = {
            ctx.getSharedPreferences("ui", 0).edit().putBoolean("fold_repo", false).apply()
            SettingsJump.go("repo"); goHome(); PageJump.go(3)
        }, manualImport = { kind ->
            if (kind == com.taocrypt.micmask.repo.DownloadNetHint.IMPORT_MV2_SPEAKER && !vm.mvxConsented()) mv2ConsentAsk = true
            else mv2Picker.launch(arrayOf("*/*"))
        })
        if (vm.shizukuMissing.value) {
            WindowDialog(show = true, title = tr("Shizuku is not installed"), onDismissRequest = { vm.shizukuMissing.value = false }) {
                Text(tr("Shizuku injection mode needs Shizuku installed and its service started. You can download Shizuku from the Resources page on our website; after installing and starting it, come back here and tap \"Authorize Shizuku\". On a rooted phone you can also switch to Root mode."), fontSize = 14.sp)
                TextButton(tr("Open Downloads page"), onClick = {
                    vm.shizukuMissing.value = false
                    runCatching { com.taocrypt.micmask.L.i("Shizuku not installed: opening resource download page shizuku") }
                    openUrl(ctx, com.taocrypt.micmask.repo.ResourcePage.url(com.taocrypt.micmask.repo.ResourcePage.SHIZUKU))
                }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp), colors = ButtonDefaults.textButtonColorsPrimary())
                TextButton(tr("Got it"), onClick = { vm.shizukuMissing.value = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        if (mv2ConsentAsk) Mv2EncoderDialog(vm, vm.mvxEncoderReady(), onDismiss = { mv2ConsentAsk = false }, onImport = { mv2Picker.launch(arrayOf("*/*")) })
        if (st.monSpeakerAsk) {
            WindowDialog(show = true, title = tr("Turn on the monitor while on speaker?"), onDismissRequest = { vm.monSpeakerDone(false) }) {
                Text(tr("No headphones are connected. The monitor will play your changed voice from the speaker, where the mic picks it up again — this easily causes howling or echo that the other person will hear too. Headphones are recommended."), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Cancel"), onClick = { vm.monSpeakerDone(false) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("Turn on anyway"), onClick = { vm.monSpeakerDone(true) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        // alpha.11: discovered the MeanVC2 real-time bundle is incomplete before starting a voiceprint voice
        if (st.mv2MissDialog.isNotEmpty() && !st.importing) {
            WindowDialog(show = true, title = tr("MeanVC2 real-time kit incomplete"), onDismissRequest = { vm.dismissMv2Miss() }) {
                Text(redArg(tr("The selected voice is a voiceprint voice and needs the MeanVC2 real-time kit (about 74 MB). This phone is missing: {0}\n\nDownload it from the model repository (finished parts are kept), or get \"MeanVC2 base models\" from the Resources page on the website and import it manually (zip or model files).", RED_MARK), st.mv2MissDialog.joinToString(", ")), fontSize = 14.sp)
                // alpha.12: downloads now jump to the "Extract voice" page first (progress shown in that page's step row); manual import sits below the button on the resources page
                top.yukonga.miuix.kmp.basic.TextButton(tr("Download from repository"), onClick = { vm.dismissMv2Miss(); openSub("mv2extract"); vm.mv2ModelDownload() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                ResourcePageButtons(listOf(com.taocrypt.micmask.repo.ResourcePage.MV2_BASE), top = 8.dp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Manual import"), onClick = { vm.dismissMv2Miss(); mv2Picker.launch(arrayOf("*/*")) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.dismissMv2Miss() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        if (st.baseMissDialog && !st.importing) {
            WindowDialog(show = true, title = tr("Base models missing"), onDismissRequest = { vm.dismissBaseDialog() }) {
                // User 12-16 23:59: state exactly which item is missing
                val baseMiss = remember(st.baseMissDialog, st.modelItems) { vm.baseMissingFiles() }
                Text(redArg(tr("RVC voices need the base models HuBERT and RMVPE. This phone is missing: {0}\n\nFirst add the official model repository in \"Settings → Model repositories\", then download any voice on the AI Voice page; the base models download along with it. After that your imported voices will work.", RED_MARK),
                    baseMiss.joinToString(", ").ifEmpty { "HuBERT, RMVPE" }), fontSize = 14.sp)
                // round6: base models can also be downloaded manually and imported (round8: now the official resources page #rvc-base, auto-scrolls and highlights)
                Text(tr("You can also download \"RVC base models\" (HuBERT, RMVPE, etc.) from the Downloads page on our website, then tap \"Manual import\" and pick those files (multiple allowed)."), fontSize = 13.sp,
                    modifier = Modifier.padding(top = 8.dp))
                ResourcePageButtons(listOf(com.taocrypt.micmask.repo.ResourcePage.RVC_BASE), top = 12.dp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Manual import"), onClick = {
                    runCatching { com.taocrypt.micmask.L.i("Missing base model dialog: manual import") }
                    vm.dismissBaseDialog(); basePicker.launch(arrayOf("*/*"))
                }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.dismissBaseDialog() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
            }
        }
        // Per-voice config: the imported pack's config differs from this device's existing one — ask whether to overwrite or keep
        st.vcfgImportAsk.firstOrNull()?.takeIf { !st.importing }?.let { vid ->
            WindowDialog(show = true, title = tr("Imported voice includes settings"), onDismissRequest = { vm.vcfgImportAnswer(vid, false) }) {
                Text(tr("\"{0}\" already has its own settings on this phone. Replace them with the settings from the imported package, or keep the ones on this phone?", vm.voiceLabel(vid)), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Replace"), onClick = { vm.vcfgImportAnswer(vid, true) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
                top.yukonga.miuix.kmp.basic.TextButton(tr("Keep this phone's"), onClick = { vm.vcfgImportAnswer(vid, false) }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
        }
        if (st.importing && st.importTotal > 0) {
            WindowDialog(show = true, title = tr("Importing models"), summary = "${st.importDone}/${st.importTotal}  ${st.importName}") {
                LinearProgressIndicator(progress = st.importDone.toFloat() / st.importTotal.coerceAtLeast(1))
            }
        }
        BeaconConsentDialog(show = consentNeed && settled && !otherDialog && !blockShown) { consentNeed = false }
        // Dialog notices: not shown before consent, nor during voice changing
        BeaconNoticeDialogs(blocked = !settled || consentNeed || otherDialog || st.liveOn || blockShown)

    }
    }
}

private val tabSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 260f)

private data class Tab(val title: String, val icon: ImageVector)
// 2.1.1-alpha.11: the old tab 2 "Effects" (virtual sound card page) merged into segment 3 of the Voice changer page; the freed tab 2 becomes "Transmission"
private val Tabs get() = listOf(Tab(tr("Voice"), MiuixIcons.Mic), Tab(tr("Link"), MiuixIcons.Link), Tab(tr("Sounds"), MiuixIcons.Music), Tab(tr("Settings"), MiuixIcons.Settings))
private val TabTitles get() = listOf(tr("Voice"), tr("Link"), tr("Sounds"), tr("Settings"))

/** Request switching the home page to a tab ([page]: 0 voice changer 1 transmission 2 voice (sound-effect packs) 3 settings); increments the request number */
/**
 * User 12-16 23:15: "Open model-repo settings" → the Settings tab auto-scrolls to "Model repos", expands it, and flashes a highlight.
 * [go] records the target and increments [req]; after the settings list handles it, set [done] to req; when [flash] is non-empty, flash the matching group's background.
 */
/** User 12-17 00:43: highlight missing model names in red */
private const val RED_MARK = "\u0001"

/** [full] = tr(zh, RED_MARK); replace RED_MARK with [arg] in error colour, bold (appended uncoloured at the end when the translation has no placeholder) */
@Composable
private fun redArg(full: String, arg: String): androidx.compose.ui.text.AnnotatedString {
    val red = MiuixTheme.colorScheme.error
    return androidx.compose.ui.text.buildAnnotatedString {
        val k = full.indexOf(RED_MARK)
        if (k < 0) { append(full); return@buildAnnotatedString }
        append(full.substring(0, k))
        withStyle(androidx.compose.ui.text.SpanStyle(color = red, fontWeight = FontWeight.SemiBold)) { append(arg) }
        append(full.substring(k + RED_MARK.length))
    }
}

internal object SettingsJump {
    val req = androidx.compose.runtime.mutableIntStateOf(0)
    var done = 0
    var target = ""
    val flash = androidx.compose.runtime.mutableStateOf("")
    fun go(t: String) { target = t; req.intValue++ }
}

/** User 12-17 00:58: after "View" (from "Got N voices") jumps to Voice changer › AI voice, auto-scroll to the "Model repos" heading and highlight it */
internal object VoiceJump {
    val req = androidx.compose.runtime.mutableIntStateOf(0)
    var done = 0
    val flash = androidx.compose.runtime.mutableStateOf(false)
    fun go() { req.intValue++ }
}

internal object PageJump {
    val req = androidx.compose.runtime.mutableIntStateOf(0)
    @Volatile var page = 0
    var done = 0
    fun go(p: Int) { page = p; req.intValue++ }
}

@Composable
private fun MainTabs(vm: MainViewModel, st: UiState, ui: UiPrefs, page0: Int, onPage: (Int) -> Unit, open: (String) -> Unit) {
    val pager = rememberPagerState(initialPage = page0.coerceIn(0, Tabs.size - 1)) { Tabs.size }
    LaunchedEffect(pager) { snapshotFlow { pager.currentPage }.collect { onPage(it) } }
    // Model-repo preview: stop when leaving the "Voice changer › AI voice" page (switching tab, to normal voice / sound card, entering a sub-page, App backgrounded)
    LaunchedEffect(pager.currentPage, st.voiceTab) { if (pager.currentPage != 0 || st.voiceTab != 0) vm.stopVoicePreview() }
    val vpLife = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(vpLife) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e -> if (e == androidx.lifecycle.Lifecycle.Event.ON_STOP) vm.stopVoicePreview() }
        vpLife.lifecycle.addObserver(obs)
        onDispose { vpLife.lifecycle.removeObserver(obs); vm.stopVoicePreview() }
    }
    // External page-switch request (round 6: after importing shared audio into a sound-effect pack, jump to the packs page)
    val jump = PageJump.req.intValue
    LaunchedEffect(jump) { if (jump > PageJump.done) { PageJump.done = jump; pager.animateScrollToPage(PageJump.page.coerceIn(0, Tabs.size - 1), animationSpec = tabSpring) } }
    val scope = rememberCoroutineScope()
    // after-211: double-tap the current tab in the nav bar → scroll back to top and reset this page's temporarily expanded content to defaults (rebuilds this page's list; collapsed groups stored in settings keep the user's choice)
    val topReq = remember { androidx.compose.runtime.mutableStateListOf(*Array(Tabs.size) { 0 }) }
    val resetGen = remember { androidx.compose.runtime.mutableStateListOf(*Array(Tabs.size) { 0 }) }
    val lastTap = remember { longArrayOf(0L, -1L) }  // [time, page]
    val tabTap: (Int) -> Unit = { i ->
        val now = android.os.SystemClock.uptimeMillis()
        if (i == pager.currentPage && lastTap[1] == i.toLong() && now - lastTap[0] < 400L) { topReq[i]++; lastTap[0] = 0L }
        else { lastTap[0] = now; lastTap[1] = i.toLong(); if (i != pager.targetPage) scope.launch { pager.animateScrollToPage(i, animationSpec = tabSpring) } }
    }
    // Three nav-bar forms: wide-screen side rail (enabled in Appearance and wide enough) / soft glow glass (haze, all versions; automatic fallback when liquid glass is unavailable) / liquid glass (miuix-blur, Android 13+)
    val chrome = LocalChrome.current
    val wide = chrome.rail && isWideScreen()
    val soft = !wide && chrome.useSoftGlass
    val floating = !wide && !soft          // Floating liquid-glass nav bar
    val surface = MiuixTheme.colorScheme.surface
    val backdrop = rememberLayerBackdrop { drawRect(surface); drawContent() }
    val navHaze = rememberHazeState()
    // uiround2: with blur off in battery-saver mode, the nav bar / side rail / top bar / dropdown panels drop haze (fall back to translucent solid colour)
    val blur = !chrome.blurOff
    val navItems = Tabs.map { ChromeNavItem(it.icon, it.title) }
    Scaffold(
        contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0),
    ) { _ ->
        Box(Modifier.fillMaxSize().yieldEdgeToSystemBack()) {
            HorizontalPager(pager, Modifier.fillMaxSize()
                .then(if (wide) Modifier.padding(start = ChromeNavDefaults.RailReserved) else Modifier)
                .then(if (floating) Modifier.layerBackdrop(backdrop) else Modifier)
                .then(if (!floating && blur) Modifier.hazeSource(navHaze) else Modifier),
                beyondViewportPageCount = 1) { page ->
                val sb = MiuixScrollBehavior()
                val listState = androidx.compose.foundation.lazy.rememberLazyListState()
                val pageHaze = rememberHazeState()
                Scaffold(modifier = Modifier.graphicsLayer {
                        // While paging: the outgoing page shrinks and fades slightly, the incoming page reverses — less of a "hard cut" feel
                        val off = ((pager.currentPage - page) + pager.currentPageOffsetFraction).absoluteValue.coerceIn(0f, 1f)
                        alpha = 1f - off * 0.35f
                        val sc = 1f - off * 0.06f
                        scaleX = sc; scaleY = sc
                    }, topBar = {
                        if (chrome.topBar) ChromeTopBar(title = TabTitles[page], hazeState = if (blur) pageHaze else null, scrollBehavior = sb, large = true,
                            contentScrolled = { listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 0 })
                        else TopAppBar(title = TabTitles[page], scrollBehavior = sb)
                    },
                    contentWindowInsets = androidx.compose.foundation.layout.WindowInsets(0)) { pad ->
                    val bottom = if (wide) 24.dp else 100.dp
                    val req = topReq[page]
                    val done = remember { intArrayOf(req) }
                    LaunchedEffect(req) {
                        if (req != done[0]) { done[0] = req; listState.animateScrollToItem(0); resetGen[page]++ }
                    }
                    if (page == 0) {
                        val vj = VoiceJump.req.intValue
                        LaunchedEffect(vj) {
                            if (vj == VoiceJump.done) return@LaunchedEffect
                            VoiceJump.done = vj
                            kotlinx.coroutines.withTimeoutOrNull(1500) { snapshotFlow { pager.currentPage == 0 && !pager.isScrollInProgress }.first { it } }
                            kotlinx.coroutines.delay(150)
                            // Item count varies with the number of voices; no fixed index: find the "Model repos" heading by key, scroll down screen by screen if not visible (at most 40 times)
                            var found = false
                            for (i in 0 until 40) {
                                val hit = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "repo_title" }
                                if (hit != null) { runCatching { listState.animateScrollToItem(hit.index) }; found = true; break }
                                if (!listState.canScrollForward) break
                                val vp = listState.layoutInfo.viewportSize.height
                                runCatching { listState.scrollBy(vp * 0.8f) }
                                kotlinx.coroutines.delay(16)
                            }
                            runCatching { com.taocrypt.micmask.L.i("AI voice changing: located model repository found=$found") }
                            if (found) VoiceJump.flash.value = true
                        }
                    }
                    if (page == 3) {
                        val jr = SettingsJump.req.intValue
                        LaunchedEffect(jr) {
                            if (jr == SettingsJump.done) return@LaunchedEffect
                            SettingsJump.done = jr
                            val t = SettingsJump.target
                            val idx = SETTINGS_INDEX[t] ?: return@LaunchedEffect
                            // Wait until the Settings tab is reached (at most 1.5 s), then scroll to the group's top and highlight it
                            kotlinx.coroutines.withTimeoutOrNull(1500) { snapshotFlow { pager.currentPage == 3 && !pager.isScrollInProgress }.first { it } }
                            kotlinx.coroutines.delay(120)
                            runCatching { listState.animateScrollToItem(idx) }
                            SettingsJump.flash.value = t
                            runCatching { com.taocrypt.micmask.L.i("Settings bar: located $t") }
                        }
                    }
                    CompositionLocalProvider(LocalChromeHaze provides (if (!blur) null else if (chrome.topBar) pageHaze else if (!floating) navHaze else null)) {
                    androidx.compose.runtime.key(resetGen[page]) {
                    LazyColumn(
                        Modifier.fillMaxSize()
                            .then(if (chrome.topBar && blur) Modifier.hazeSource(pageHaze) else Modifier)
                            .overScrollVertical().nestedScroll(sb.nestedScrollConnection),
                        state = listState,
                        contentPadding = PaddingValues(top = pad.calculateTopPadding(), bottom = bottom),
                    ) {
                        when (page) {
                            0 -> voicePage(vm, st, open)
                            1 -> linkPage(vm, st)
                            2 -> soundBoardPage(vm, st, open)
                            else -> settingsPage(vm, st, open)
                        }
                    }
                    }
                    }
                }
            }
            if (wide) {
                SoftGlassRail(
                    items = navItems,
                    selectedIndex = { pager.targetPage },
                    onClick = { i -> tabTap(i) },
                    hazeState = if (blur) navHaze else null,
                    modifier = Modifier.align(Alignment.CenterStart).padding(start = ChromeNavDefaults.RailMargin),
                )
            } else if (soft) {
                SoftGlassBottomBar(
                    items = navItems,
                    selectedIndex = { pager.targetPage },
                    onClick = { i -> tabTap(i) },
                    hazeState = if (blur) navHaze else null,
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp)
                        .padding(horizontal = 24.dp),
                )
            } else {
                FloatingBottomBar(
                    modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 12.dp)
                        .clickable(remember { MutableInteractionSource() }, null) {},
                    // Use targetPage: when switching across two pages currentPage passes through the middle page, and the glass bar would call onSelected with it and stop the paging halfway
                    selectedIndex = { pager.targetPage },
                    onSelected = { i -> if (i != pager.targetPage) scope.launch { pager.animateScrollToPage(i, animationSpec = tabSpring) } },
                    backdrop = backdrop,
                    onReselect = { tabTap(pager.targetPage) },
                    tabsCount = Tabs.size,
                    // uiround2: removed the "Gaussian blur" option; liquid glass always uses lens refraction
                    isBlurEnabled = true,
                    isGaussianBlurEnabled = false,
                ) {
                    Tabs.forEachIndexed { i, t ->
                        FloatingBottomBarItem(onClick = { tabTap(i) },
                            modifier = Modifier.defaultMinSize(minWidth = 72.dp)) {
                            Icon(t.icon, t.title, tint = MiuixTheme.colorScheme.onSurface)
                            Text(t.title, fontSize = 11.sp, lineHeight = 14.sp, color = MiuixTheme.colorScheme.onSurface,
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Visible)
                        }
                    }
                }
            }
        }
    }
    // The AI / tone pages' LiveCard share ui state directly; no extra handling needed
}

/**
 * Secondary-page frame. With "blurred top bar" enabled in Appearance: transparent top bar + a progressive-blur backing strip that fades in after scrolling + a round glass back button;
 * content of [underScroll] pages extends under the top bar (ChromeTopSpacer at the head of the in-page scroll column reserves the bar's height), so the blur has content to show.
 */
@Composable
private fun SubPage(title: String, onBack: () -> Unit, underScroll: Boolean = false, content: @Composable () -> Unit) {
    if (!LocalChrome.current.topBar) {
        Scaffold(topBar = {
            SmallTopAppBar(title = title, navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.padding(start = 12.dp)) { Icon(MiuixIcons.Back, tr("Back")) }
            })
        }) { pad -> Box(Modifier.padding(top = pad.calculateTopPadding()).fillMaxSize()) { content() } }
        return
    }
    val haze0 = rememberHazeState()
    val haze = if (LocalChrome.current.blurOff) null else haze0
    // Each sub-page owns its own content scrolling; here the outer layer accumulates how far the child actually scrolled to judge whether content has left the top
    var scrolledPx by remember { mutableFloatStateOf(0f) }
    val watch = remember {
        object : androidx.compose.ui.input.nestedscroll.NestedScrollConnection {
            override fun onPostScroll(consumed: Offset, available: Offset, source: androidx.compose.ui.input.nestedscroll.NestedScrollSource): Offset {
                scrolledPx = (scrolledPx + consumed.y).coerceAtMost(0f)
                if (available.y > 0f) scrolledPx = 0f   // Pulling down while already at the very top = back at the top
                return Offset.Zero
            }
        }
    }
    Scaffold(topBar = {
        ChromeTopBar(title = title, hazeState = haze, scrollBehavior = null, large = false,
            contentScrolled = { scrolledPx < -1f }, onBack = onBack)
    }) { pad ->
        CompositionLocalProvider(LocalChromeHaze provides haze,
            LocalChromeTopInset provides (if (underScroll) pad.calculateTopPadding() else 0.dp)) {
            Box(Modifier.then(if (underScroll) Modifier else Modifier.padding(top = pad.calculateTopPadding())).fillMaxSize()
                .then(if (haze != null) Modifier.hazeSource(haze) else Modifier).nestedScroll(watch)) { content() }
        }
    }
}

private val PagePad = PaddingValues(horizontal = 12.dp)
private val Summary @Composable get() = MiuixTheme.colorScheme.onSurfaceVariantSummary

// ------------------------------------------------------------------ Main control card (shared by all three tabs)

/** mode: 0=AI 1=tone 2=sound card (the sound card temporarily reuses the pitch-shift chain; effects join in the next version) */
@Composable
private fun HeroCard(vm: MainViewModel, st: UiState, mode: Int) {
    val ai = mode == 0
    val mine = st.liveOn && st.liveMode == mode
    val otherMode = st.liveOn && !mine
    val primary = MiuixTheme.colorScheme.primary
    val onPrimary = MiuixTheme.colorScheme.onPrimary
    val cSpec = tween<androidx.compose.ui.graphics.Color>(420)
    val c1 by animateColorAsState(if (mine) primary else MiuixTheme.colorScheme.surfaceContainer, cSpec, label = "c1")
    val c2 by animateColorAsState(if (mine) primary.copy(alpha = 0.65f) else MiuixTheme.colorScheme.surfaceContainer, cSpec, label = "c2")
    val bg = Brush.linearGradient(listOf(c1, c2))
    val fg by animateColorAsState(if (mine) onPrimary else MiuixTheme.colorScheme.onSurface, cSpec, label = "fg")
    val fg2 by animateColorAsState(if (mine) onPrimary.copy(alpha = 0.8f) else Summary, cSpec, label = "fg2")
    Card(Modifier.fillMaxWidth().padding(PagePad).padding(top = 4.dp, bottom = 12.dp).animateContentSize(), insideMargin = PaddingValues(0.dp)) {
        Column(Modifier.background(bg).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(CircleShape).background(if (mine) onPrimary.copy(alpha = 0.2f) else primary.copy(alpha = 0.12f)),
                    contentAlignment = Alignment.Center) {
                    Icon(listOf(MiuixIcons.Mic, MiuixIcons.Tune, MiuixIcons.Music)[mode], null, tint = if (mine) onPrimary else primary)
                }
                Column(Modifier.weight(1f).padding(start = 14.dp)) {
                    Text(when { mine -> tr("Voice changing"); otherMode -> tr("Another mode is running"); else -> tr("Not running") },
                        fontWeight = FontWeight.Bold, fontSize = 20.sp, color = fg)
                    val target = vm.whitelist()
                    Text(if (st.speakerMode) tr("Shizuku not authorized yet") else if (vm.scopeAuto()) tr("Auto-detect recording apps · {0}", if (st.liveAec) tr("Call mode") else tr("Raw mic")) else if (target.isEmpty()) tr("No target apps · local preview only") else tr("Target: {0} apps · {1}", target.size, if (st.liveAec) tr("Call mode") else tr("Raw mic")),
                        fontSize = 13.sp, color = fg2)
                }
            }
            if (ai) Text(tr("Voice model {0}", if (st.liveVoice.isEmpty()) tr("Not installed") else vm.voiceLabel(st.liveVoice)) +
                (if (st.voicePending.isNotEmpty()) " · " + tr("Switching to {0}…", vm.voiceLabel(st.voicePending))
                 else if (st.liveBench.isNotEmpty()) " · ${com.taocrypt.micmask.BenchLocalizer.localize(st.liveBench, com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian)}" else ""), fontSize = 13.sp, color = fg2, maxLines = 2)
            // rt-overload: when the NPU vocoder check fails in the grey zone (summary carries the failed-check marker), show a separate hint line
            if (ai && st.voicePending.isEmpty() && st.liveBench.contains("NPU check")) Text(
                if (st.liveBench.contains("quality may drop")) tr("This voice failed the NPU vocoder check, so the CPU full-graph vocoder is used instead. Sound quality may drop. You can try setting the vocoder to NEON fp16 under Advanced")
                else tr("This voice failed the NPU vocoder check, so the NEON fp16 vocoder is used instead (higher CPU load). If it stutters, switch the tier to Power saving"),
                fontSize = 12.sp, color = fg2)
            if (otherMode) Text(tr("{0} is running. Stop it on its page first, then start here.", listOf(tr("AI Voice"), tr("Basic Voice"), tr("Virtual Sound Card")).getOrElse(st.liveMode) { "" }),
                fontSize = 12.sp, color = fg2)
            if (st.speakerMode && !st.liveOn && mode < 2) {
                Text(tr("Shizuku not authorized yet"),
                    fontSize = 12.sp, color = fg2)
                TextButton(tr("Authorize Shizuku (switch to live voice changing)"), onClick = { vm.setNormalMode(false) }, modifier = Modifier.fillMaxWidth())
                return@Column
            }
            if (mine && st.livePerf.isNotEmpty()) {
                // Performance status row: tap to expand per-stage timings (borrowed from mobile-rvc)
                var open by rememberSaveable { mutableStateOf(false) }
                // latency-help: with "Show latency numbers" off, show "Smooth / Slow"; long-press shows the numbers for 5 seconds
                var peek by remember { mutableStateOf(false) }
                LaunchedEffect(peek) { if (peek) { kotlinx.coroutines.delay(5000); peek = false } }
                val fluent = st.livePerfFluent
                val perfText = if (!st.showLatNum && !peek && fluent != null) (if (fluent) tr("Smooth") else tr("Slow")) else st.livePerf
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp))
                    .pointerInput(Unit) { detectTapGestures(onTap = { open = !open }, onLongPress = { peek = true }) }.padding(vertical = 2.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        // uiround3: uiround2's "text weight(fill=false) + arrow + Spacer weight" split the remaining width evenly between the two weights, so the text got only half and wrapped to two lines.
                        // Now text and arrow sit in one Row filling the remaining width: text on a single line (ellipsised if needed), arrow fixed at 16dp right after the text
                        Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                            Text(perfText, Modifier.weight(1f, fill = false), fontSize = 13.sp, color = fg, fontWeight = FontWeight.Medium,
                                maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
                            FoldArrow(open, fg, Modifier.padding(start = 2.dp), size = 16.dp)
                        }
                        Text(tr("Latency too high?"), fontSize = 12.sp, color = fg2, maxLines = 1,
                            modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable { LatencyHelpUi.open() }.padding(horizontal = 6.dp, vertical = 2.dp))
                    }
                    val warn = st.liveMsg.lines().filter { it.startsWith("⚠") }
                    warn.forEach { Text(it, fontSize = 12.sp, color = fg2) }
                    FoldContent(open) {
                        Text(com.taocrypt.micmask.BenchLocalizer.localize(st.livePerfDetail, com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian), fontSize = 12.sp, color = fg2)
                        Text(com.taocrypt.micmask.BenchLocalizer.localize(st.liveMsg.lines().first(), com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian), fontSize = 11.sp, color = fg2, maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
            } else if (st.liveMsg.isNotEmpty() && (mine || !st.liveOn)) Text(com.taocrypt.micmask.BenchLocalizer.localize(st.liveMsg, com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian), fontSize = 12.sp, color = fg2, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Button(
                onClick = { vm.startMode(mode) },
                enabled = !otherMode && !st.liveBenching,
                modifier = Modifier.fillMaxWidth(),
                colors = if (mine) ButtonDefaults.buttonColors(color = onPrimary) else ButtonDefaults.buttonColorsPrimary(),
            ) {
                Text(if (mine) tr("Stop") else tr("Start"), fontWeight = FontWeight.SemiBold, color = if (mine) primary else onPrimary)
            }
        }
    }
    // fork: normal mode (record-and-play) removed — ClipRecorder is no longer shown when unauthorised; the start button below prompts for authorisation
    // Hold to record a preview (release to play back, swipe up to cancel)
    HoldToRecord(vm, st, enabled = mine)
}

/** Record-and-play (speaker mode): hold to record, release to convert; swipe up to cancel */
@Composable
private fun ClipRecorder(vm: MainViewModel, st: UiState, mode: Int) {
    val ctx = LocalContext.current
    val primary = MiuixTheme.colorScheme.primary
    var cancel by remember { mutableStateOf(false) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) Toast.makeText(ctx, tr("Microphone permission is required to record"), Toast.LENGTH_LONG).show()
    }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val cancelPx = with(density) { 72.dp.toPx() }
    val enabled = !st.clipBusy
    val rec = st.recording
    val bgc by animateColorAsState(when { !enabled -> MiuixTheme.colorScheme.surfaceContainer; cancel -> Color(0xFFE5484D)
        rec -> primary; else -> primary.copy(alpha = 0.12f) }, label = "clipc")
    val fgc = if (rec || cancel) MiuixTheme.colorScheme.onPrimary else if (enabled) primary else Summary
    Box(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 12.dp).height(64.dp)
        .clip(RoundedCornerShape(32.dp)).background(bgc)
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                if (!vm.hasMicPermission()) { perm.launch(android.Manifest.permission.RECORD_AUDIO); return@awaitEachGesture }
                cancel = false; vm.clipStart()
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    cancel = (down.position.y - c.position.y) > cancelPx
                    if (!c.pressed) break
                    c.consume()
                }
                if (cancel) vm.clipCancel() else vm.clipStop(mode)
                cancel = false
            }
        }, contentAlignment = Alignment.Center) {
        Text(when {
            st.clipBusy -> "${st.clipStage} ${(st.clipProgress * 100).roundToInt()}%"
            cancel -> tr("Release to cancel")
            rec -> tr("Recording %d:%02d · release to convert, slide up to cancel").format(st.recElapsedMs / 60000, st.recElapsedMs / 1000 % 60)
            else -> tr("Hold to record a line")
        }, color = fgc, fontWeight = FontWeight.SemiBold)
    }
    if (st.clipBusy) LinearProgressIndicator(progress = st.clipProgress, modifier = Modifier.padding(PagePad).padding(bottom = 12.dp))
}

@Composable
private fun HoldToRecord(vm: MainViewModel, st: UiState, enabled: Boolean) {
    val primary = MiuixTheme.colorScheme.primary
    var pressed by remember { mutableStateOf(false) }
    var cancel by remember { mutableStateOf(false) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    val cancelPx = with(density) { 72.dp.toPx() }
    val scale by androidx.compose.animation.core.animateFloatAsState(if (pressed) 0.96f else 1f, label = "hold")
    val bgc by animateColorAsState(when { !enabled -> MiuixTheme.colorScheme.surfaceContainer; cancel -> androidx.compose.ui.graphics.Color(0xFFE5484D)
        pressed -> primary; else -> primary.copy(alpha = 0.12f) }, label = "holdc")
    val fgc = if (pressed || cancel) MiuixTheme.colorScheme.onPrimary else if (enabled) primary else Summary
    Box(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 12.dp).height(56.dp).graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(androidx.compose.foundation.shape.RoundedCornerShape(28.dp)).background(bgc)
        .pointerInput(enabled) {
            if (!enabled) return@pointerInput
            awaitEachGesture {
                val down = awaitFirstDown()
                pressed = true; cancel = false; vm.holdPreview(true)
                while (true) {
                    val ev = awaitPointerEvent()
                    val c = ev.changes.firstOrNull { it.id == down.id } ?: break
                    cancel = (down.position.y - c.position.y) > cancelPx
                    if (!c.pressed) break
                    c.consume()
                }
                vm.holdPreview(false, cancel); pressed = false; cancel = false
            }
        }, contentAlignment = Alignment.Center) {
        Text(when { !enabled -> tr("Start voice changing to hold-record a preview"); cancel -> tr("Release to cancel"); pressed -> tr("Recording {0}s · release to play back, slide up to cancel", st.previewLeft)
            st.previewPhase == 2 -> tr("Converting…"); st.previewPhase == 3 -> tr("Playing {0}s · hold to re-record", st.previewLeft); else -> tr("Hold to record preview") },
            color = fgc, fontWeight = FontWeight.SemiBold, maxLines = 2,
            textAlign = androidx.compose.ui.text.style.TextAlign.Center,
            modifier = Modifier.padding(horizontal = 16.dp))
    }
}

// ------------------------------------------------------------------ Card grid / list

internal class Tile(val text: String, val sel: Boolean, val accent: Boolean = false, val sub: String? = null,
                    val onLong: (() -> Unit)? = null, val action: (@Composable () -> Unit)? = null, val onClick: () -> Unit)

/** Title + grid/list toggle (remembered globally) */
@Composable
private fun SectionHead(title: String, vm: MainViewModel, st: UiState) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        SmallTitle(title, Modifier.weight(1f))
        Text(if (st.gridLayout) tr("▦ Grid") else tr("☰ List"), Modifier.padding(end = 24.dp).clip(RoundedCornerShape(10.dp))
            .clickable { vm.setGridLayout(!st.gridLayout) }.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
    }
}

@Composable
private fun TileCell(t: Tile, grid: Boolean, modifier: Modifier) {
    val primary = MiuixTheme.colorScheme.primary
    val bg by animateColorAsState(if (t.sel) primary else MiuixTheme.colorScheme.secondaryContainer, label = "tile")
    val fg = if (t.sel) MiuixTheme.colorScheme.onPrimary else if (t.accent) primary else MiuixTheme.colorScheme.onSecondaryContainer
    Box(modifier.clip(RoundedCornerShape(16.dp)).background(bg)
        .pointerInput(t.text, t.onLong, t.onClick) { detectTapGestures(onTap = { t.onClick() }, onLongPress = { t.onLong?.invoke() }) }) {
        if (grid) Column(Modifier.fillMaxWidth().defaultMinSize(minHeight = 64.dp).padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
            Text(t.text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (t.sub != null) Text(t.sub, fontSize = 11.sp, color = fg.copy(alpha = 0.7f), maxLines = 1)
            if (t.action != null) { Spacer(Modifier.height(4.dp)); t.action.invoke() }
        } else Row(Modifier.fillMaxWidth().defaultMinSize(minHeight = 48.dp).padding(start = 16.dp, end = 8.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(t.text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, color = fg, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (t.sub != null) Text(t.sub, fontSize = 12.sp, color = fg.copy(alpha = 0.7f))
            }
            t.action?.invoke()
        }
    }
}

/** Default multi-row multi-column cards (3 columns); list mode is one per row */
@Composable
private fun TileGroup(tiles: List<Tile>, grid: Boolean, cols: Int = 3) {
    Column(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 4.dp).animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (grid) tiles.chunked(cols).forEach { row ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                row.forEach { t -> TileCell(t, true, Modifier.weight(1f)) }
                repeat(cols - row.size) { Spacer(Modifier.weight(1f)) }
            }
        } else tiles.forEach { t -> TileCell(t, false, Modifier.fillMaxWidth()) }
    }
}

// ------------------------------------------------------------------ Preset row (built-in + saved + save/import)

@Composable
private fun PresetBar(vm: MainViewModel, st: UiState, mode: Int, builtins: List<String>, onBuiltin: (Int) -> Unit) {
    val selected = if (mode == 2) st.fxCardPreset else st.fxPreset
    val mine = st.userPresets[mode].orEmpty()
    var saving by remember { mutableStateOf(false) }
    var menu by remember { mutableStateOf<com.taocrypt.micmask.UserPreset?>(null) }
    val primary = MiuixTheme.colorScheme.primary
    @Composable fun Chip(text: String, sel: Boolean, accent: Boolean = false, onLong: (() -> Unit)? = null, onClick: () -> Unit) {
        val bg by animateColorAsState(if (sel) primary else MiuixTheme.colorScheme.secondaryContainer, label = "chip")
        Box(Modifier.clip(androidx.compose.foundation.shape.RoundedCornerShape(18.dp)).background(bg)
            .pointerInput(text, onLong) { detectTapGestures(onTap = { onClick() }, onLongPress = { onLong?.invoke() }) }
            .padding(horizontal = 16.dp, vertical = 9.dp)) {
            Text(text, fontSize = 14.sp, maxLines = 2, textAlign = androidx.compose.ui.text.style.TextAlign.Center, color = if (sel) MiuixTheme.colorScheme.onPrimary else if (accent) primary else MiuixTheme.colorScheme.onSecondaryContainer)
        }
    }
    val entries = buildList {
        builtins.forEachIndexed { i, n -> add(Tile(tr(n), selected == n) { onBuiltin(i) }) }
        mine.forEach { p -> add(Tile("★ " + p.name, selected == p.name, onLong = { menu = p }) { vm.applyUserPreset(p) }) }
        add(Tile(tr("Save"), false, accent = true) { saving = true })
        add(Tile(tr("Import"), false, accent = true) { vm.importPresetFromClipboard() })
    }
    TileGroup(entries, st.gridLayout)
    if (mine.isNotEmpty()) Text(tr("Long-press a ★ preset to share, rename or delete"), Modifier.padding(horizontal = 24.dp, vertical = 4.dp), fontSize = 11.sp, color = Summary)
    if (saving) {
        var text by remember { mutableStateOf(if (selected == "Custom" || selected in builtins) "" else selected) }
        WindowDialog(show = true, title = tr("Save as preset"), summary = tr("Save current {0}", if (mode == 1) tr("pitch and tone") else tr("all knobs and faders")), onDismissRequest = { saving = false }) {
            Column {
                TextField(value = text, onValueChange = { text = it.take(24) }, label = tr("Preset name"), singleLine = true)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Cancel"), onClick = { saving = false }, modifier = Modifier.weight(1f))
                    TextButton(tr("Save"), onClick = { vm.saveCurrentPreset(mode, text); saving = false }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
    menu?.let { p ->
        var text by remember(p) { mutableStateOf(p.name) }
        WindowDialog(show = true, title = p.name, onDismissRequest = { menu = null }) {
            Column {
                TextField(value = text, onValueChange = { text = it.take(24) }, label = tr("Name"), singleLine = true)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Delete"), onClick = { vm.deleteUserPreset(mode, p.name); menu = null }, modifier = Modifier.weight(1f))
                    TextButton(tr("Share"), onClick = { vm.sharePreset(p); menu = null }, modifier = Modifier.weight(1f))
                    TextButton(tr("Save"), onClick = { vm.renameUserPreset(mode, p.name, text); menu = null }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Voice changing (AI / tone dual mode)

private fun LazyListScope.voicePage(vm: MainViewModel, st: UiState, open: (String) -> Unit) {
    if (com.taocrypt.micmask.BeaconHub.banners.isNotEmpty()) item(key = "beacon_banners") { BeaconBanners() }
    // Promo banner: reuses the banner style, placed after the announcement banner, auto-labelled "Sponsored" before the title
    item(key = "slot_banner") { BeaconSlotBanner(st.liveOn) }
    item(key = "mode_switch") { ModeSwitch(vm, st) }
    when (st.voiceTab) { 0 -> aiPage(vm, st, open); 1 -> pitchPage(vm, st); else -> soundCardPage(vm, st) }
    item(key = "slot_home_bottom") { BeaconSlotCard("home_bottom", st.liveOn, Modifier.fillMaxWidth().padding(PagePad).padding(top = 12.dp)) }
}

@Composable
private fun ModeSwitch(vm: MainViewModel, st: UiState) {
    val primary = MiuixTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(PagePad).padding(top = 4.dp, bottom = 4.dp)
        .clip(androidx.compose.foundation.shape.RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.secondaryContainer).padding(4.dp)) {
        // Three segments: full English names do not fit, so use short forms
        (when { com.taocrypt.micmask.I18n.indonesian -> listOf("AI", "Dasar", "Virtual"); com.taocrypt.micmask.I18n.english -> listOf("AI", "Basic", "Sound Card"); else -> listOf(tr("AI Voice"), tr("Basic Voice"), tr("Virtual Sound Card")) }).forEachIndexed { i, n -> // fork: label tab Indonesia dipendekkan agar muat
            val sel = st.voiceTab == i
            val bg by animateColorAsState(if (sel) primary else androidx.compose.ui.graphics.Color.Transparent, tween(260), label = "seg$i")
            Box(Modifier.weight(1f).clip(androidx.compose.foundation.shape.RoundedCornerShape(12.dp)).background(bg)
                .clickable {
                    // after-211: tapping a segment only pages now; it no longer switches mode mid-run (previously AI↔normal/sound-card required stop+restart, occasionally mistaken for stopping);
                    // While the other mode runs, its page shows "the other mode is running" and greys out the start button; the running segment gets a small dot before its title
                    if (st.voiceTab != i) vm.setVoiceTab(i)
                }.padding(vertical = 10.dp), contentAlignment = Alignment.Center) {
                val fgSeg = if (sel) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (st.liveOn && st.liveMode == i) Box(Modifier.padding(end = 5.dp).size(6.dp).clip(CircleShape)
                        .background(if (sel) MiuixTheme.colorScheme.onPrimary else primary))
                    Text(n, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, maxLines = 1, softWrap = false, color = fgSeg)
                }
            }
        }
    }
}

@Composable
private fun GainBody(vm: MainViewModel, mode: Int, db: Float) {
            var input by remember { mutableStateOf(false) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Volume gain"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                // Round 6: −24 ~ +24 dB, 0.5 dB steps; tap the value to type it directly
                Text("${fmtSigned(db)} dB", color = Summary, modifier = Modifier.clickable { input = true })
                if (db != 0f) Text(tr("  Reset"), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable { vm.setGain(mode, 0f) })
            }
            Slider(value = db, onValueChange = { vm.setGain(mode, snapTo(it, 0.5f)) },
                valueRange = com.taocrypt.micmask.GAIN_MIN..com.taocrypt.micmask.GAIN_MAX)
            Text(tr("Raise it if the other side hears you too quietly; lower it if it sounds harsh or breaks up. Adjustable live while the voice changer is on. At high gain a limiter holds the peaks down instead of hard clipping. Tap the value to type it in."), fontSize = 12.sp, color = Summary)
            if (input) NumberInputDialog(tr("Volume gain"), "dB", db, com.taocrypt.micmask.GAIN_MIN, com.taocrypt.micmask.GAIN_MAX, 0.5f, { input = false }) { vm.setGain(mode, it) }
}

/**
 * after-211: AI voice-changing "post effects": apply a normal voice-changer timbre (without pitch) or virtual-sound-card effect on top of the AI output, with no separate parameters.
 * Switching while voice changing takes effect immediately; "Tune parameters" jumps to that page (page only, not the changing method).
 */
@Composable
private fun AiPostFxBody(vm: MainViewModel, st: UiState) {
    Text(tr("Post effect"), fontWeight = FontWeight.SemiBold)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(tr("none") to com.taocrypt.micmask.AiPostFx.NONE, tr("Basic Voice") to com.taocrypt.micmask.AiPostFx.NORMAL,
            tr("Virtual Sound Card") to com.taocrypt.micmask.AiPostFx.CARD).forEach { (t, v) ->
            val on = st.aiPostFx == v
            Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                .clickable { vm.setAiPostFx(v) }, contentAlignment = Alignment.Center) {
                Text(t, fontSize = 13.sp, maxLines = 1,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
    val src = st.aiPostFx
    if (src == com.taocrypt.micmask.AiPostFx.NONE) {
        Text(tr("Apply Basic Voice or Virtual Sound Card effects on top of the AI output."), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    } else {
        val preset = if (src == com.taocrypt.micmask.AiPostFx.CARD) st.fxCardPreset else st.fxPreset
        Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(if (src == com.taocrypt.micmask.AiPostFx.CARD) tr("Using Sound Card: {0}", tr(preset)) else tr("Using Basic timbre: {0}", tr(preset)),
                Modifier.weight(1f), fontSize = 13.sp)
            Text(tr("Adjust ›"), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary,
                modifier = Modifier.clickable { vm.setVoiceTab(src) })
        }
        Text(if (src == com.taocrypt.micmask.AiPostFx.NORMAL) tr("Timbre only, no pitch; changes apply immediately.")
            else tr("Knob and fader changes apply immediately."), fontSize = 12.sp, color = Summary)
        val g = com.taocrypt.micmask.AiPostFx.gateDb(src, st.fx.toFloatArray(), st.fxCard.toFloatArray())
        if (g != null) Text(tr("The selected source has its noise gate on ({0} dB) and may cut word endings.", fmtSigned(g)),
            fontSize = 12.sp, color = MiuixTheme.colorScheme.error, modifier = Modifier.padding(top = 2.dp))
    }
    Text(tr("Not used in Normal Mode or Link \"Change voice for others\"."), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 2.dp))
}

/**
 * AI real-time voice-changing "Advanced": collapsed by default.
 * 2026-12 rearranged: grouped by feature, ordered within groups by frequency of use (common groups first); experimental items move into the default-collapsed "Experimental features".
 * Layout only: every item's setting key, default, effect logic, and visibility conditions (NPU only on Snapdragon, experimental benchmarks only on non-Dimensity, etc.) are unchanged.
 */
@Composable
private fun AiAdvanced(vm: MainViewModel, st: UiState) {
    var open by rememberSaveable { mutableStateOf(false) }
    val expGuard = rememberExperimentalGuard()
    val expCtx = LocalContext.current
    Row(Modifier.fillMaxWidth().padding(top = 14.dp).clip(RoundedCornerShape(8.dp)).clickable { open = !open }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(tr("Advanced"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
        val custom = st.aiTier != 0 || st.aiGate != com.taocrypt.micmask.LiveRvc.GATE_DB || st.aiFeatTh != 3 || st.aiSynTh != 4 || vm.aiVocoder() != 0 || vm.aiHubNpu() || vm.indexCap() != com.taocrypt.micmask.IndexConvert.CAP_DEFAULT ||
            vm.aiSchedCustom()
        if (!open && custom) Text(tr("Customized  "), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
        Text(if (open) tr("Collapse") else tr("Expand"), fontSize = 13.sp, color = Summary)
        FoldArrow(open, Summary, Modifier.padding(start = 2.dp), size = 18.dp)
    }
    FoldContent(open) {
    expGuard.Host()
    // feat/meanvc2 P3: hide RVC-only items when the current voice is a voiceprint voice (MeanVC2)
    val mv2 = remember(st.liveVoice, st.liveVoices) { vm.liveVoiceMv2() }
    // ① Performance & latency: tiers are used most, threads next; core allocation / ADPF rarely touched
    AdvGroupTitle(tr("Performance & latency"), tr("Start here if audio breaks up, stutters, or you want less delay"))
    if (mv2) {
        Text(tr("Tier"), Modifier.padding(top = 8.dp), fontSize = 14.sp)
        Text(tr("Voiceprint voices always use the MeanVC2 120 ms model (one step every 120 ms); there are no tiers or threads to tune"), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    } else {
    Text(tr("Tier"), Modifier.padding(top = 8.dp), fontSize = 14.sp)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        // Display order: Auto / Advanced 0.25s / Standard 0.3s / Battery saver 0.5s; tier values 0 / 3 / 1 / 2 (3 was added later; old values unchanged)
        listOf(0 to tr("Auto"), 3 to tr("Pro 0.25s"), 1 to tr("Standard 0.3s"), 2 to tr("Power saving 0.5s")).forEach { (i, t) ->
            val on = st.aiTier == i
            Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                .clickable { vm.setAiTune(tier = i); vm.commitAiTune() }, contentAlignment = Alignment.Center) {
                Text(t, fontSize = 12.sp, maxLines = 1,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
    Text(when (st.aiTier) { 3 -> tr("About 0.1 s faster than Standard: runs the standard model every 0.25 s; compute up ~20%. Recommended for high-end flagships only; falls back to Standard 0.3s automatically if the phone can't keep up"); 1 -> tr("Audio drops out if the phone can't keep up, and it won't switch to a lighter tier automatically"); 2 -> tr("About 0.2 s more latency; compute down ~40%, runs cooler"); else -> tr("Picks the lowest stable latency tier by benchmark; steps down to power saving on frequent dropouts") },
        fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    }
    SwitchPreference(checked = st.showLatNum, onCheckedChange = { vm.setShowLatNum(it) }, title = tr("Show latency numbers"),
        summary = tr("When off, the status line only shows \"Smooth / Slow\"; long-press to see numbers"))

    if (!mv2) {
    val cores = Runtime.getRuntime().availableProcessors()
    Row(Modifier.padding(top = 14.dp)) { Text(tr("Feature threads"), Modifier.weight(1f), fontSize = 14.sp); Text("${st.aiFeatTh}", color = Summary) }
    Slider(value = st.aiFeatTh.toFloat(), onValueChange = { vm.setAiTune(feat = it.roundToInt()) }, valueRange = 1f..8f, steps = 6,
        onValueChangeFinished = { vm.commitAiTune() })
    Row(Modifier.padding(top = 8.dp)) { Text(tr("Synthesis threads"), Modifier.weight(1f), fontSize = 14.sp); Text("${st.aiSynTh}", color = Summary) }
    Slider(value = st.aiSynTh.toFloat(), onValueChange = { vm.setAiTune(syn = it.roundToInt()) }, valueRange = 1f..8f, steps = 6,
        onValueChangeFinished = { vm.commitAiTune() })
    Text(tr("The system reports {0} available cores on this device. With the default 3 / 4, threads are scaled down automatically for this device, so you usually don't need to change them. If you set them by hand: feature extraction and synthesis run at the same time, so keep their sum within the number of big cores; if unsure, tap Performance test to compare. Changing tier or threads reloads the models, with a few seconds of pause while voice changing", cores),
        fontSize = 12.sp, color = Summary)
    }
    // Since alpha.31 the big-core pinning / ADPF toggles live under "Experimental features → Scheduling diagnostics" (together with the scheduling mode and backlog handling; Snapdragon/Dimensity defaults differ)

    // ② Quality & timbre: the silence threshold and retrieval ratio are used most; the retrieval-count cap only affects later imports, so it comes last
    AdvGroupTitle(tr("Sound quality & timbre"), tr("How close to the voice model, clipped words and background noise; most can be changed while voice changing is on"))
    Row(Modifier.padding(top = 14.dp)) { Text(tr("Silence gate"), Modifier.weight(1f), fontSize = 14.sp); Text("${st.aiGate.roundToInt()} dB", color = Summary) }
    Slider(value = st.aiGate, onValueChange = { vm.setAiTune(gate = it.roundToInt().toFloat()) }, valueRange = -75f..com.taocrypt.micmask.LiveRvc.GATE_MAX, steps = 34,
        onValueChangeFinished = { vm.commitAiTune() })
    Text(tr("Sound below this isn't sent to the model (saves power, removes hiss). Higher values treat more speech as silence: lower it if words get cut off; raise it only in noisy places. Default −60"), fontSize = 12.sp, color = Summary)

    if (!mv2) {
    var idx by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiIndex()) }
    val hasIdx = remember(st.liveVoice, st.liveVoices) { vm.voiceHasIndex() }
    Row(Modifier.padding(top = 14.dp)) { Text(tr("Index ratio"), Modifier.weight(1f), fontSize = 14.sp)
        Text(if (idx <= 0.01f) tr("Off") else "%.2f".format(idx), color = Summary) }
    Slider(value = idx, onValueChange = { idx = (it * 20).roundToInt() / 20f; vm.setAiIndex(idx) }, valueRange = 0f..1f, steps = 19,
        onValueChangeFinished = { vm.commitAiTune() })
    Text(if (hasIdx) tr("Higher sounds more like the target voice with less accent/original-voice leakage, but articulation may blur. Default 0.3") else tr("This voice has no index: select the .index together with the .pth when importing"),
        fontSize = 12.sp, color = Summary)
    // Unvoiced-segment protection (RVC protect): with retrieval on, use fewer retrieved features for consonant / breath frames; 0.5 = off
    var prot by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiProtect()) }
    Row(Modifier.padding(top = 14.dp)) { Text(tr("Unvoiced protection"), Modifier.weight(1f), fontSize = 14.sp)
        Text(if (prot >= 0.5f) tr("Off") else "%.2f".format(prot), color = Summary) }
    Slider(value = prot, onValueChange = { prot = ((it * 100).roundToInt() / 100f).coerceIn(0f, 0.5f); vm.setAiProtect(prot) }, valueRange = 0f..0.5f, steps = 49,
        onValueChangeFinished = { vm.commitAiTune() })
    Text(tr("When index retrieval is on, unvoiced onsets, consonants and breaths use less of the retrieved features, so words stay crisp and breaths don't get a pitch. Lower means stronger protection, 0.5 turns it off; no effect when the index ratio is 0. Default 0.33"),
        fontSize = 12.sp, color = Summary)
    }
    var dnIn by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiDnIn()) }
    SwitchPreference(checked = dnIn, onCheckedChange = { want -> if (!want) { dnIn = false; vm.setAiDnIn(false) } else expGuard.guard(expCtx, "dn_in") { dnIn = true; vm.setAiDnIn(true) } }, title = tr("Input noise reduction"),
        summary = tr("Suppresses steady background noise (fans, hum) before it reaches the model, so it isn't \"sung\" back. Especially useful with accessibility capture, where system noise suppression doesn't apply. Experimental, off by default"))
    var dnOut by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiDnOut()) }
    SwitchPreference(checked = dnOut, onCheckedChange = { want -> if (!want) { dnOut = false; vm.setAiDnOut(false) } else expGuard.guard(expCtx, "dn_out") { dnOut = true; vm.setAiDnOut(true) } }, title = tr("Output noise reduction"),
        summary = tr("Runs noise reduction again on the converted voice to remove synthesized hiss. May sound slightly muffled. Experimental, off by default"))
    // How many retrieval vectors to keep when importing .index: 10k (default, same as before) / 30k / all (auto-limited by device memory)
    if (!mv2) {
    var icap by remember(vm.aiResetGen.intValue) { mutableIntStateOf(vm.indexCap()) }
    Text(tr("Index entry limit (on import)"), Modifier.padding(top = 14.dp), fontSize = 14.sp)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(10000 to tr("10k"), 30000 to tr("30k"), Int.MAX_VALUE to tr("All")).forEach { (v, t) ->
            val on = icap == v
            Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                .clickable { icap = v; vm.setIndexCap(v) }, contentAlignment = Alignment.Center) {
                Text(t, fontSize = 13.sp, maxLines = 1,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
    val capMax = remember { vm.indexCapMaxV2() }
    Text(tr("More entries sound closer to the target voice but use more memory (v2: about 30 MB per 10k entries). Re-import the .index for a change to take effect. Default 10k") +
        (if (icap == Int.MAX_VALUE) tr("; \"All\" is capped automatically by this phone's memory, up to about {0} entries (v2)", capMax / 1000 * 1000) else ""),
        fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    }

    // ③ Inference backends: vocoder / pitch algorithm; HuBERT NPU and the NPU components are still shown only on Snapdragon (npuArch != null)
    AdvGroupTitle(tr("Inference backend"), tr("What runs the vocoder, pitch and NPU acceleration; usually leave it on \"Auto\""))
    var voc by remember(st.liveBench, vm.aiResetGen.intValue) { mutableIntStateOf(vm.aiVocoder()) }
    var hubNpu by remember(st.liveBench, vm.aiResetGen.intValue) { mutableStateOf(vm.aiHubNpu()) }
    val neonOk = remember { vm.neonVocoderSupported() }
    val npuArch = remember { vm.npuArch() }
    val mtkNpu = remember { vm.mtkNpu() }
    var npuHave by remember { mutableStateOf(vm.npuInstalled()) }
    // Re-check on returning to the foreground: if a cleaner deleted the component directory, show "Not downloaded" instead of erroring at load time
    val npuLife = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(npuLife) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && npuArch != null && !vm.npuBusy()) npuHave = vm.npuInstalled()
        }
        npuLife.lifecycle.addObserver(obs)
        onDispose { npuLife.lifecycle.removeObserver(obs) }
    }
    if (mv2) Text(tr("Vocoder, pitch algorithm and NPU acceleration apply to RVC voices only, not voiceprint voices"), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    else {
    Text(tr("Vocoder"), Modifier.padding(top = 12.dp), fontSize = 14.sp)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        (listOf(tr("Auto"), "ORT", "NEON") + if (npuArch != null || mtkNpu) listOf("NPU") else emptyList()).forEachIndexed { i, t ->
            val on = voc == i
            Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                .clickable { if (i == 3) expGuard.guard(expCtx, "vocoder_npu") { voc = i; vm.setAiVocoder(i); vm.commitAiTune() } else { voc = i; vm.setAiVocoder(i); vm.commitAiTune() } }, contentAlignment = Alignment.Center) {
                Text(t, fontSize = 13.sp, maxLines = 1,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
    Text(when (voc) {
        1 -> tr("Whole model in ONNX Runtime (the original way)")
        2 -> if (!neonOk) tr("This CPU doesn't support fp16 math, so ORT will be used") else tr("The synthesizer's last stage runs in native fp16, closer to the original model's sound; the first use spends a few seconds preparing the model")
        3 -> if (mtkNpu) tr("Runs the last stage of the synthesizer on the Dimensity NPU (testing; only used when NPU is selected here); each voice compiles for about 5 s and is checked against the original model on first use, and falls back to CPU on errors")
            else if (npuHave) tr("Runs the last stage of the synthesizer on the Snapdragon NPU; each voice compiles for about 10 s on first use and falls back to CPU on errors") else tr("NPU component not downloaded yet, using the CPU for now")
        else -> tr("Benchmarks every option when loading and picks the fastest")
    }, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    F0Algo(vm)
    if (npuArch != null) {
        SwitchPreference(checked = hubNpu, onCheckedChange = { want -> if (!want) { hubNpu = false; vm.setAiHubNpu(false); vm.commitAiTune() } else expGuard.guard(expCtx, "hub_npu") { hubNpu = true; vm.setAiHubNpu(true); vm.commitAiTune() } }, title = tr("HuBERT / pitch on NPU"),
            summary = if (!npuHave) tr("NPU component not downloaded yet, using the CPU for now")
                else tr("Runs content features (HuBERT) and pitch (the convolution part of RMVPE) on the Snapdragon NPU (testing); first use builds and compiles the models on the phone, about 10–40 s, and takes about 400 MB more storage; stays on CPU if it is clearly slower than the CPU or fails the accuracy check"))
        NpuPack(vm, npuArch, npuHave) { npuHave = it }
    } else if (mtkNpu) {
        SwitchPreference(checked = hubNpu, onCheckedChange = { want -> if (!want) { hubNpu = false; vm.setAiHubNpu(false); vm.commitAiTune() } else expGuard.guard(expCtx, "hub_npu") { hubNpu = true; vm.setAiHubNpu(true); vm.commitAiTune() } }, title = tr("HuBERT / pitch on NPU"),
            summary = tr("Runs content features (HuBERT) and pitch (RMVPE) on the Dimensity NPU (testing); first use builds and compiles the models on the phone, about 10–40 s, and takes about 1.2 GB of extra storage; falls back to CPU if the check fails or on errors"))
    }
    }

    // ④ Experimental features: collapsed by default (expanded state kept via rememberSaveable, no new setting key)
    var expOpen by rememberSaveable { mutableStateOf(false) }
    val expCustom = remember(vm.aiResetGen.intValue, expOpen) {
        vm.aiRms() > 0.01f || kotlin.math.abs(vm.aiFormant()) >= 0.05f || vm.aiFormantAlgo() != 0 || vm.aiPhaseLock() || vm.aiFusedNeon() || vm.aiSchedCustom() ||
            (com.taocrypt.micmask.CpuPin.qualcomm && vm.aiFirstSpeechGuard())
    }
    AdvFoldTitle(tr("Experimental"), tr("Still being validated; usually leave as is. The scheduling diagnostics below have different defaults on Snapdragon and Dimensity"), expOpen, expCustom) { expOpen = !expOpen }
    FoldContent(expOpen) {
        if (!mv2) SchedDiag(vm, expGuard)
        var rms by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiRms()) }
        Row(Modifier.padding(top = 14.dp)) { Text(tr("Loudness follow"), Modifier.weight(1f), fontSize = 14.sp)
            Text(if (rms <= 0.01f) tr("Off") else "%.2f".format(rms), color = Summary) }
        Slider(value = rms, onValueChange = { rms = (it * 20).roundToInt() / 20f; vm.setAiRms(rms) }, valueRange = 0f..1f, steps = 19,
            onValueChangeFinished = { vm.commitAiTune() })
        Text(tr("Make the converted voice follow your own loudness, so soft speech stays soft. Higher follows more closely. Off by default"), fontSize = 12.sp, color = Summary)
        if (!mv2) {
        var fmt by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiFormant()) }
        // Slider rounds to 0.1
        fun setFmt(v: Float) { fmt = ((v * 10).roundToInt() / 10f).coerceIn(-6f, 6f); vm.setAiFormant(fmt) }
        Row(Modifier.padding(top = 14.dp)) { Text(tr("Formant"), Modifier.weight(1f), fontSize = 14.sp)
            Text(if (kotlin.math.abs(fmt) < 0.05f) tr("Off") else "%+.1f".format(fmt), color = Summary) }
        Slider(value = fmt, onValueChange = { setFmt(it) }, valueRange = -6f..6f,
            onValueChangeFinished = { vm.commitAiTune() })
        Text(tr("Keeps the pitch and only changes the timbre: right is thinner and brighter, left is thicker and deeper. Experimental, default 0"), fontSize = 12.sp, color = Summary)
        var fAlgo by remember(vm.aiResetGen.intValue) { mutableIntStateOf(vm.aiFormantAlgo()) }
        Text(tr("Formant method"), Modifier.padding(top = 10.dp), fontSize = 14.sp)
        SchedChips(listOf(0 to tr("PSOLA"), 1 to tr("Envelope (experimental)")), fAlgo) { pick -> if (pick == 1 && fAlgo != 1) expGuard.guard(expCtx, "formant_envelope") { fAlgo = 1; vm.setAiFormantAlgo(1) } else { fAlgo = pick; vm.setAiFormantAlgo(pick) } }
        Text(if (fAlgo == 1) tr("Experimental: moves only the formants, not the pitch, and also covers unvoiced consonants; uses more CPU and adds about 30 ms of latency") else tr("Default method: processes voiced parts only, uses almost no CPU and adds no latency"),
            fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
        var pl by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiPhaseLock()) }
        SwitchPreference(checked = pl, onCheckedChange = { want -> if (!want) { pl = false; vm.setAiPhaseLock(false) } else expGuard.guard(expCtx, "phase_lock") { pl = true; vm.setAiPhaseLock(true) } }, title = tr("Phase lock"),
            summary = tr("Keeps the phase continuous between synthesized blocks to reduce faint clicks at block boundaries. Experimental; switching reloads the model"))
        }
        // First-sentence buffer protection (PR #9, experimental, off by default; placed before NEON merged compute since the 2.1.4-alpha.5 draft): shown only on Snapdragon; never enabled via shell on non-Snapdragon
        if (com.taocrypt.micmask.CpuPin.qualcomm) {
            var fsg by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiFirstSpeechGuard()) }
            SwitchPreference(checked = fsg, onCheckedChange = { want -> if (!want) { fsg = false; vm.setAiFirstSpeechGuard(false) } else expGuard.guard(expCtx, "first_speech") { fsg = true; vm.setAiFirstSpeechGuard(true) } }, title = tr("First-phrase buffer guard (experimental)"),
                summary = tr("Try this if the first phrase after silence gets cut off: keeps a little more output buffered during silence for the first phrase. Adds a bit of delay when you start talking, at most about one block. Off by default, takes effect immediately"))
        }
        if (!mv2) {
        val neonSelected = com.taocrypt.micmask.rvcCanUseNeon(voc)
        var fused by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiFusedNeon()) }
        val status = when {
            !neonOk -> tr("Not available on this phone; it will keep using the regular method even if turned on.")
            !neonSelected -> tr("The current vocoder doesn't use it. To try it, switch the vocoder to Auto or NEON.")
            else -> tr("Takes effect when the vocoder uses NEON. The audio is checked first, and the regular method is restored if it doesn't match.")
        }
        SwitchPreference(checked = fused, enabled = true,
            onCheckedChange = { want ->
                if (!want) {
                    fused = false
                    vm.setAiFusedNeon(false)
                } else expGuard.guard(expCtx, "fused_neon") {
                    fused = true
                    vm.setAiFusedNeon(true)
                    if (neonOk && neonSelected) vm.commitAiTune()
                }
            },
            title = tr("Fused NEON processing (experimental)"),
            summary = tr("Experimental, off by default, usually not needed. Combines several voice synthesis steps into one, which may slightly reduce stutter and delay.") + " " + status)
        // alpha.31: the benchmark config is only used with PR #3 scheduling (the v27 scheduler ignores it), so hide it on the v27 path
        if (!com.taocrypt.micmask.CpuPin.mediaTek && vm.aiSchedPr3()) {
            Text(tr("Experimental: CPU/NEON calibration (not needed by default)"), Modifier.padding(top = 12.dp), fontSize = 14.sp)
            Text(tr("Tries several combinations of thread counts, core placement and vocoder on a built-in speech sample and picks the one with the least stutter. Runs only when you tap the button; the result applies only to the current voice and settings. Stop voice changing first. If it makes things worse, tap Clear current calibration to return to the automatic method"),
                fontSize = 12.sp, color = Summary)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Experimental CPU/NEON calibration"), onClick = { vm.calibrateVoice(false) }, enabled = !st.liveBenching && !st.benchTuning && !st.liveOn,
                    modifier = Modifier.weight(1f))
                TextButton(tr("Clear current calibration"), onClick = { vm.calibrateVoice(true) }, enabled = !st.liveBenching && !st.benchTuning && !st.liveOn,
                    modifier = Modifier.weight(1f))
            }
        }
        }
    }

    // Master switch for per-voice config (2.1.4-alpha.5 draft, off by default): placed above "Restore defaults"; the reset scope follows it
    SwitchPreference(checked = st.voiceCfgOn, onCheckedChange = { vm.setVoiceCfgEnabled(it) }, enabled = st.voicePending.isEmpty(),
        title = tr("Per-voice settings"),
        summary = if (st.voiceCfgOn) tr("Each voice remembers its own pitch, gain, formant, index ratio and so on, applied when you switch to it. Turning this off makes all voices share the current settings; saved per-voice settings are kept")
            else tr("Off: all voices share one set of pitch, gain, formant, index ratio and other settings. Turn on to let each voice remember its own, applied when you switch to it"))
    var resetAsk by remember { mutableStateOf(false) }
    Text(tr("Reset to defaults"), Modifier.padding(top = 12.dp).clip(RoundedCornerShape(8.dp)).clickable { resetAsk = true }.padding(vertical = 4.dp),
        fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)
    if (resetAsk) ResetAiDialog(vm, st) { resetAsk = false }
    }
}

/** Advanced page "Restore defaults" confirmation: global items reset as before; the current voice's timbre parameters return to factory values (pitch and gain untouched), other voices untouched; optionally also clear every voice's per-voice config */
@Composable
private fun ResetAiDialog(vm: MainViewModel, st: UiState, onDismiss: () -> Unit) {
    var clearAll by remember { mutableStateOf(false) }
    WindowDialog(show = true, title = tr("Reset to defaults"),
        summary = if (st.voiceCfgOn) tr("Advanced settings return to defaults; for the current voice \"{0}\", formant, index, protect, loudness, phase lock and pitch algorithm return to defaults, while pitch and gain stay as they are. Other voices' own settings are not affected.", vm.voiceLabel(st.liveVoice))
            else tr("Resets advanced settings; formant, index ratio, protect, loudness follow, phase lock and pitch algorithm go back to defaults (shared by all voices). Pitch and gain stay the same."),
        onDismissRequest = onDismiss) {
        Column {
            // Master switch off: leave per-voice configs alone, and offer no "Clear all"
            if (st.voiceCfgOn) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { clearAll = !clearAll }.padding(vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state = ToggleableState(clearAll), onClick = { clearAll = !clearAll })
                Spacer(Modifier.width(10.dp))
                Column(Modifier.weight(1f)) {
                    Text(tr("Also clear the saved settings of all voices"), fontSize = 14.sp)
                    Text(tr("The current voice gets its own settings again with the defaults; the \"Configured\" tag disappears from all other voices, which keep the previous voice's settings when you switch to them"), fontSize = 11.sp, color = Summary)
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("Reset to defaults"), onClick = { vm.resetAiTune(clearAll && st.voiceCfgOn); onDismiss() }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

/**
 * alpha.31 scheduling diagnostics (in Experimental features): scheduling mode, input backlog handling, big-core pinning, ADPF, NPU-overload fallback to NEON.
 * Defaults follow the "effective scheduling mode": Auto = Dimensity uses PR #3 scheduling, other devices (Snapdragon etc.) use the v27 scheduler
 */
@Composable
private fun SchedDiag(vm: MainViewModel, expGuard: ExperimentalGuard) {
    val ctx = LocalContext.current
    var gen by remember { mutableIntStateOf(0) }
    val g = gen + vm.aiResetGen.intValue
    val mode = remember(g) { vm.aiSchedMode() }
    val pr3 = remember(g) { vm.aiSchedPr3() }
    val backlog = remember(g) { vm.aiBacklog() }
    val mtk = com.taocrypt.micmask.CpuPin.mediaTek
    Text(tr("Scheduling diagnostics"), Modifier.padding(top = 12.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    Text(tr("For troubleshooting stutter, latency or slurred words. Default on this phone: {0}. Changing the scheduling mode reloads the model", if (mtk) tr("Dimensity, PR #3 scheduling (backlog 3 blocks, silence first)") else tr("non-Dimensity, alpha.27 scheduling (backlog not handled)")),
        fontSize = 12.sp, color = Summary)
    Text(tr("Scheduling mode"), Modifier.padding(top = 10.dp), fontSize = 14.sp)
    SchedChips(listOf(0 to tr("Auto"), 1 to tr("alpha.27 scheduling"), 2 to tr("PR #3 scheduling")), mode) { pick -> if (pick != mode) expGuard.guard(ctx, "sched_mode") { vm.setAiSchedMode(pick); gen++ } }
    Text(tr("In effect: {0}. alpha.27 scheduling = same as 2.1.1-alpha.27: pin to big cores, drop a block and fill silence when inference falls behind, no benchmark profile. PR #3 scheduling = Dimensity tuning: system scheduling, joint benchmark profile, backlog and start-up buffering",
        if (pr3) tr("PR #3 scheduling") else tr("alpha.27 scheduling")), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    Text(tr("Input backlog handling"), Modifier.padding(top = 10.dp), fontSize = 14.sp)
    SchedChips(listOf(0 to tr("Off"), 1 to tr("1.5 blocks"), 2 to tr("3 blocks")), backlog) { pick -> if (pick != backlog) expGuard.guard(ctx, "backlog") { vm.setAiBacklog(pick); gen++ } }
    Text(tr("What to do when inference falls behind and recorded audio piles up. Above 1.5 blocks, pauses between sentences are shortened first (silence only); only above the limit is the oldest speech dropped. Off = do nothing (alpha.27 behavior); latency may keep growing. Default for this path: {0}",
        if (com.taocrypt.micmask.RvcSched.defaultBacklog(pr3) == com.taocrypt.micmask.RvcBacklog.OFF) tr("Off") else tr("3 blocks")),
        fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    var pin by remember(g) { mutableStateOf(vm.aiPin()) }
    SwitchPreference(checked = pin, onCheckedChange = { want -> if (!want) { pin = false; vm.setAiPin(false); gen++ } else expGuard.guard(ctx, "pin_big") { pin = true; vm.setAiPin(true); gen++ } }, title = tr("Pin inference to big cores (allow comparing core layouts in benchmark)"),
        summary = tr("alpha.27 scheduling: when on, inference is pinned to the big cores (as in 2.1.1-alpha.27); when off, the system decides. PR #3 scheduling normally lets the system decide; during benchmarking, core layouts are compared only when this is on. On by default; changing it invalidates existing benchmark results"))
    var adpf by remember(g) { mutableStateOf(vm.aiAdpfTight()) }
    SwitchPreference(checked = adpf, onCheckedChange = { want -> if (!want) { adpf = false; vm.setAiAdpfTight(false); gen++ } else expGuard.guard(ctx, "adpf") { adpf = true; vm.setAiAdpfTight(true); gen++ } }, title = tr("Tighter performance hint target (ADPF)"),
        summary = tr("On: tell the system each block should finish within 60 percent of the block length, so it throttles less but runs hotter. Off: target is the whole block (alpha.27 behavior). Default for this path: {0}. Takes effect immediately", if (com.taocrypt.micmask.RvcSched.defaultAdpfTight(pr3)) tr("On") else tr("Off")))
    var grey by remember(g) { mutableStateOf(vm.aiNpuGrey()) }
    SwitchPreference(checked = grey, onCheckedChange = { want -> if (!want) { grey = false; vm.setAiNpuGrey(false); gen++ } else expGuard.guard(ctx, "npu_grey") { grey = true; vm.setAiNpuGrey(true); gen++ } }, title = tr("Fall back to NEON when NPU check falls short"),
        summary = tr("When the NPU vocoder check narrowly fails (15–20 dB), try NEON fp16 first (used only if it keeps up), otherwise ORT. Off = alpha.27 behavior (pick by benchmark). Only matters for Snapdragon NPU. Default for this path: {0}. Takes effect on next model load", if (com.taocrypt.micmask.RvcSched.defaultNpuGrey(pr3)) tr("On") else tr("Off")))
}

/** One row of option blocks in scheduling diagnostics */
@Composable
private fun SchedChips(items: List<Pair<Int, String>>, sel: Int, onPick: (Int) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items.forEach { (i, t) ->
            val on = sel == i
            Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                .clickable { onPick(i) }, contentAlignment = Alignment.Center) {
                Text(t, fontSize = 12.sp, maxLines = 1,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

/** Advanced-page group subheading + one-line description */
@Composable
private fun AdvGroupTitle(title: String, desc: String) {
    Box(Modifier.padding(top = 20.dp).fillMaxWidth().height(1.dp).background(MiuixTheme.colorScheme.dividerLine))
    Text(title, Modifier.padding(top = 12.dp), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
    Text(desc, Modifier.padding(top = 2.dp), fontSize = 12.sp, color = Summary)
}

/** Collapsible group heading on the Advanced page (Experimental features): show "Customised" when collapsed and modified */
@Composable
private fun AdvFoldTitle(title: String, desc: String, open: Boolean, custom: Boolean, toggle: () -> Unit) {
    Box(Modifier.padding(top = 20.dp).fillMaxWidth().height(1.dp).background(MiuixTheme.colorScheme.dividerLine))
    Row(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(8.dp)).clickable { toggle() }.padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f), fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
        if (!open && custom) Text(tr("Customized  "), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
        Text(if (open) tr("Collapse") else tr("Expand"), fontSize = 13.sp, color = Summary)
        FoldArrow(open, Summary, Modifier.padding(start = 2.dp), size = 18.dp)
    }
    Text(desc, fontSize = 12.sp, color = Summary)
}

/** Pitch algorithm (2.1.1-alpha.27): RMVPE (default) / FCPE (faster, smaller model, needs an extra ~15 MB download, timbre may differ slightly) */
@Composable
private fun F0Algo(vm: MainViewModel) {
    val prog by vm.fcpeProgress.collectAsStateWithLifecycle()
    val miss by vm.fcpeMiss.collectAsStateWithLifecycle()
    var fcpe by remember(vm.aiResetGen.intValue) { mutableStateOf(vm.aiF0Fcpe()) }
    var have by remember { mutableStateOf(vm.fcpeReady()) }
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    Text(tr("Pitch algorithm"), Modifier.padding(top = 12.dp), fontSize = 14.sp)
    Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf(false to "RMVPE", true to "FCPE").forEach { (v, t) ->
            val on = fcpe == v
            Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                .clickable {
                    // Models download only from added model repos: with none added, prompt to add one directly (still uses RMVPE)
                    if (v && !vm.fcpeReady()) { if (vm.hasRepo()) ask = true else vm.fcpeMiss.value = true; return@clickable }
                    fcpe = v; vm.setAiF0(v)
                }, contentAlignment = Alignment.Center) {
                Text(t, fontSize = 13.sp, maxLines = 1,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
    Text(when {
        busy -> prog ?: tr("Preparing download…")
        prog != null -> prog!!
        fcpe -> tr("FCPE: faster pitch extraction (about 1/4 of RMVPE), a smaller model and a quicker cold start. Its pitch differs slightly from RMVPE, so some voices may sound a little different; switch back to RMVPE if you don't like it. Switching takes effect immediately, even while changing voice")
        else -> tr("RMVPE: the default and most stable, the same one most RVC voices were trained with")
    }, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
    if (have && !busy) Text(tr("Delete FCPE model"), Modifier.padding(top = 4.dp).clip(RoundedCornerShape(6.dp)).clickable {
        vm.fcpeDelete(); have = false; fcpe = false
    }.padding(vertical = 4.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
    if (ask) {
        top.yukonga.miuix.kmp.window.WindowDialog(show = true, title = tr("Download FCPE pitch model"), onDismissRequest = { ask = false }) {
            Text(tr("FCPE needs an extra model download of about 15 MB from your added model repositories (MIT licensed, from CNChTu/FCPE, converted to ONNX and quantized by MicMask). It is verified after download and stays on this phone only."), fontSize = 14.sp)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                top.yukonga.miuix.kmp.basic.TextButton(tr("Cancel"), onClick = { ask = false }, modifier = Modifier.weight(1f))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Download"), onClick = {
                    ask = false; busy = true
                    vm.fcpeDownload { ok -> busy = false; have = ok; if (ok) { fcpe = true; vm.setAiF0(true) } }
                }, modifier = Modifier.weight(1f), colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
    // FCPE unavailable from any repo: same wording as "Missing base models"; still use RMVPE
    miss?.let { noRepo ->
        top.yukonga.miuix.kmp.window.WindowDialog(show = true, title = tr("FCPE model missing"), onDismissRequest = { vm.dismissFcpeMiss() }) {
            Text(if (noRepo) tr("Like the base models, the FCPE pitch model is downloaded from a model repository, and no repository has been added (or all are turned off) on this phone.\n\nGo to Settings → Model repositories, add the official repository first, then come back and choose FCPE. RMVPE is still in use for now.")
                 else tr("None of the added model repositories has the FCPE pitch model.\n\nGo to Settings → Model repositories, add the official repository (it provides FCPE), then come back and choose FCPE. RMVPE is still in use for now."), fontSize = 14.sp)
            top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.dismissFcpeMiss() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

/** Snapdragon NPU components: downloaded from the official Maven repository after accepting Qualcomm's licence; not hosted by this project */
@Composable
private fun NpuPack(vm: MainViewModel, arch: String, have: Boolean, setHave: (Boolean) -> Unit) {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val prog by vm.npuProgress.collectAsStateWithLifecycle()
    var busy by remember { mutableStateOf(false) }
    var ask by remember { mutableStateOf(false) }
    val mb = remember(arch) { QnnPack.downloadBytes(arch) shr 20 }
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(tr("NPU component"), fontSize = 14.sp)
            Text(when {
                busy -> prog ?: tr("Preparing download…")
                have -> tr("Installed (Qualcomm QNN {0}, {1})", QnnPack.VERSION, arch)
                prog != null -> prog!!
                else -> tr("About {0} MB, downloaded from the official Maven repository{1}", mb, if (QnnPack.verified(arch)) "" else tr("; not yet tested on this chip"))
            }, fontSize = 12.sp, color = Summary)
        }
        val label = when { busy -> tr("Cancel"); have -> tr("Delete"); else -> tr("Download") }
        Text(label, Modifier.clip(RoundedCornerShape(8.dp)).clickable {
            when {
                busy -> vm.npuCancel()
                have -> { vm.npuDelete(); setHave(false) }
                else -> ask = true
            }
        }.padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)
    }
    if (ask) {
        top.yukonga.miuix.kmp.window.WindowDialog(show = true, title = tr("Download NPU component"), onDismissRequest = { ask = false }) {
            Text(tr("NPU acceleration needs Qualcomm's QNN runtime ({0} MB). Qualcomm publishes it under its own license and it is not part of MicMask's open-source code. The app downloads the official package directly from Maven Central or a mirror of it, verifies every file, and keeps it only on this phone.", mb),
                fontSize = 14.sp)
            Text(tr("By continuing you agree to Qualcomm's license terms (including no reverse engineering)."), fontSize = 14.sp, modifier = Modifier.padding(top = 8.dp))
            Text(tr("View license"), Modifier.padding(top = 8.dp).clip(RoundedCornerShape(6.dp)).clickable { openUrl(ctx, QnnPack.LICENSE_URL) }.padding(vertical = 4.dp),
                fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                top.yukonga.miuix.kmp.basic.TextButton(tr("Cancel"), onClick = { ask = false }, modifier = Modifier.weight(1f))
                top.yukonga.miuix.kmp.basic.TextButton(tr("Agree and download"), onClick = {
                    ask = false; busy = true
                    vm.npuDownload { ok -> busy = false; setHave(ok) }
                }, modifier = Modifier.weight(1f), colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

// ------------------------------------------------------------------ AI voice changing

private fun LazyListScope.aiPage(vm: MainViewModel, st: UiState, open: (String) -> Unit) {
    item { AiHeader(vm, st) }
    item {
        Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 6.dp)) {
            Column(Modifier.padding(16.dp)) {
                var semisInput by remember { mutableStateOf(false) }
                Row { Text(tr("Pitch offset"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Text(tr("{0} semitones", fmtSigned(st.aiSemis)), color = Summary, modifier = Modifier.clickable { semisInput = true }) }
                // Round 6: ±24 semitones, 0.1 precision; tap the value to type it directly
                Slider(value = st.aiSemis.coerceIn(-24f, 24f), onValueChange = { vm.setAiSemis(snapTo(it, 0.1f)) }, valueRange = -24f..24f)
                if (kotlin.math.abs(st.aiSemis) > 12f) Text(tr("Beyond ±12 semitones: pitch is outside the usual model range and may sound distorted or thin"), fontSize = 12.sp, color = MiuixTheme.colorScheme.error)
                if (semisInput) NumberInputDialog(tr("Pitch offset"), tr("semitones"), st.aiSemis, -24f, 24f, 0.1f, { semisInput = false }) { vm.setAiSemis(it) }
                val semisMv2 = remember(st.liveVoice, st.liveVoices) { vm.liveVoiceMv2() }
                // P3: voiceprint voices are already mapped to the target range by MeanVC2, so no male→female preset; this only shifts the whole output
                if (semisMv2) Text(tr("MeanVC2 maps voiceprint voices to the target range automatically, so keep this at 0 normally; it shifts the whole output up or down"),
                    fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 4.dp))
                // One-tap presets: chosen by "your voice → timbre", then fine-tuned with the sliders
                if (!semisMv2) Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(tr("Male→Female") to 12f, tr("Same gender") to 0f, tr("Female→Male") to -12f).forEach { (t, v) ->
                        val on = st.aiSemis == v
                        Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp))
                            .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                            .clickable { vm.setAiSemis(v) }, contentAlignment = Alignment.Center) {
                            Text(t, fontSize = 13.sp, maxLines = 1,
                                color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
                        }
                    }
                }
                val n = st.aiSemis.roundToInt()
                if (!semisMv2 && kotlin.math.abs(st.aiSemis) <= 12f) Text(when {
                    n >= 10 -> tr("For a male voice using a female model. +12 if it sounds deep, back to +10 if too sharp")
                    n >= 4 -> tr("In between; for neutral voices or a boyish / deep female effect")
                    n > -4 -> tr("Pitch mostly unchanged; for a model of the same gender. Fine-tune ±1~3 if it sounds muffled or sharp")
                    n > -10 -> tr("Slightly lower; for higher male voices or a deeper effect")
                    else -> tr("For a female voice using a male model")
                }, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(18.dp))
                GainBody(vm, 0, st.aiGain)
                Spacer(Modifier.height(18.dp))
                AiPostFxBody(vm, st)
                AiAdvanced(vm, st)
            }
        }
    }
    item { SmallTitle(tr("Local voices")) }
    if (st.liveVoices.isEmpty()) item {
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            Text(tr("No voice models yet. Download from the repository below, or import a model zip."), Modifier.padding(16.dp), color = Summary)
        }
    }
    if (st.liveVoices.isNotEmpty()) item(key = "base-miss") {
        // alpha.11: hint by the current voice's engine (RVC voice → HuBERT / RMVPE; voiceprint voice → MeanVC2 real-time bundle)
        val mv2 = remember(st.liveVoice, st.liveVoices) { vm.liveVoiceMv2() }
        val miss = remember(st.liveVoice, st.liveVoices, st.dlId, st.importing, st.modelItems, mv2) { if (mv2) vm.mv2MissingFiles().isNotEmpty() else vm.baseMissing() }
        if (miss) Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp)) {
            Text(if (mv2) tr("The current voiceprint voice is missing the MeanVC2 real-time kit and can't be used yet: download or import it on the \"Extract voice model\" page, or get \"MeanVC2 base models\" from the Resources page on the website.")
                else tr("Base models (HuBERT / RMVPE) are missing, so voices can't be used yet: add the official repository in Settings → Model repositories, then download any voice."),
                Modifier.padding(16.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.error)
        }
    }
    if (st.liveVoices.isNotEmpty()) item(key = "voices") {
        // Collapse when there are many voices: over 8 shows only the first 6 (the selected voice always shows) + "Expand all"; see VoiceFold for the thresholds
        var expanded by rememberSaveable { mutableStateOf(false) }
        val all = st.liveVoices
        val shown = com.taocrypt.micmask.VoiceFold.visible(all, st.liveVoice, expanded)
        // uiround2: smooth height transition when expanding / collapsing all voices
        Column(Modifier.foldContentSize()) {
        ReorderList(shown, key = { it }, onMove = { a, b ->
            val (f, t) = com.taocrypt.micmask.VoiceFold.fullMove(all, shown, a, b)
            vm.moveVoice(f, t)
        }) { v, handle, _ -> VoiceItem(vm, st, v, handle) }
        }
        if (com.taocrypt.micmask.VoiceFold.folds(all.size)) {
            Text(if (expanded) tr("Collapse") else tr("Show all ({0} in total, {1} hidden)", all.size, all.size - shown.size),
                fontSize = 14.sp, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
                textAlign = androidx.compose.ui.text.style.TextAlign.Center,
                modifier = Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp).clip(RoundedCornerShape(12.dp))
                    .clickable { expanded = !expanded }.padding(vertical = 10.dp))
        }
    }
    item { ImportRow(vm, st) }
    item(key = "repo_title") {
        // Arriving via "View": flash the accent-coloured backing of the heading row three times + slight scale-up (same highlight as "Add repo")
        val hl = remember { androidx.compose.animation.core.Animatable(0f) }
        val pulse = remember { androidx.compose.animation.core.Animatable(1f) }
        val hlColor = MiuixTheme.colorScheme.primary
        val flashOn = VoiceJump.flash.value
        LaunchedEffect(flashOn) {
            if (!flashOn) return@LaunchedEffect
            kotlinx.coroutines.delay(200)
            repeat(3) {
                kotlinx.coroutines.coroutineScope {
                    launch { hl.animateTo(1f, androidx.compose.animation.core.tween(260)); hl.animateTo(0.2f, androidx.compose.animation.core.tween(340)) }
                    launch { pulse.animateTo(1.03f, androidx.compose.animation.core.tween(260)); pulse.animateTo(1f, androidx.compose.animation.core.tween(340)) }
                }
            }
            hl.animateTo(0f, androidx.compose.animation.core.tween(400))
            VoiceJump.flash.value = false
        }
        Row(Modifier.graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }
            .clip(RoundedCornerShape(16.dp)).background(hlColor.copy(alpha = 0.30f * hl.value)),
            verticalAlignment = Alignment.CenterVertically) {
            SmallTitle(tr("Model repository"), Modifier.weight(1f))
            IconButton(onClick = { vm.refreshRepo(com.taocrypt.micmask.repo.RepoRefreshGate.Kind.MANUAL) }, enabled = !st.repoLoading, modifier = Modifier.padding(end = 12.dp)) {
                Icon(MiuixIcons.Refresh, tr("Refresh"))
            }
        }
    }
    if (st.repoMsg.isNotEmpty() || st.repoLoading) item {
        Text(if (st.repoLoading) tr("Fetching…") else st.repoMsg, Modifier.padding(horizontal = 28.dp, vertical = 4.dp), fontSize = 13.sp, color = Summary)
    }
    if (st.repoModels.isNotEmpty()) item { RepoTabs(vm, st) }
    if (st.repoModels.any { it.preview.isNotEmpty() }) item(key = "repo_preview_bar") { RepoPreviewBar(vm, st) }
    val shown = repoFiltered(st).filter { it.gender == st.repoTab }
    if (st.repoModels.isNotEmpty() && shown.isEmpty()) item {
        Text(if (st.repoQuery.isNotBlank()) tr("Nothing found for \"{0}\"", st.repoQuery.trim()) else tr("No models in this category yet"), Modifier.padding(horizontal = 28.dp, vertical = 8.dp), fontSize = 13.sp, color = Summary)
    }
    // Promo slot repo_list (alpha92): show everything the user has not dismissed. Priority descending; ties randomised by weight (BeaconHub.slots);
    // Insert the 1st after the 3rd voice, then one every 5 voices; leftover slots append after the last voice in order;
    // With fewer than 3 voices (including 0), place all after the existing voices. Hidden while repos load / on error (including unconfigured).
    val repoSlots = if (st.liveOn || st.repoLoading || !st.repoOk) emptyList() else com.taocrypt.micmask.BeaconHub.slots("repo_list")
    var from = 0
    var at = 3
    var n = 0
    while (n < repoSlots.size && at <= shown.size) {
        val sl = repoSlots[n]
        items(shown.subList(from, at), key = { "r_${it.id}" }) { m -> RepoItem(vm, st, m) }
        item(key = "slot_repo_list_${sl.id}_$n") {
            BeaconSlotRepoItem(sl, "repo_list", st.liveOn, Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp))
        }
        from = at
        at += 5
        n++
    }
    items(shown.subList(from, shown.size), key = { "r_${it.id}" }) { m -> RepoItem(vm, st, m) }
    while (n < repoSlots.size) {
        val sl = repoSlots[n]
        item(key = "slot_repo_list_${sl.id}_$n") {
            BeaconSlotRepoItem(sl, "repo_list", st.liveOn, Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp))
        }
        n++
    }
    item { SmallTitle(tr("More")) }
    item {
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            ArrowPreference(title = tr("Extract voice"), summary = tr("Extract a voiceprint from a recording or audio file, based on MeanVC2"), onClick = { open("mv2extract") })
            ArrowPreference(title = tr("File Voice Changing"), summary = tr("Convert imported or recorded audio as a whole, powered by RVC"), onClick = { open("file") })
            ArrowPreference(title = tr("Song cover"), summary = tr("Import a song — vocals are separated, converted, then mixed back"), onClick = { open("cover") })
            ArrowPreference(title = tr("Text to Speech"), summary = tr("Turn text into speech, powered by GPT-SoVITS"), onClick = { open("tts") })
        }
    }
}

/** Repo models after the search term + repo filter (before categorisation) */
private fun repoFiltered(st: UiState): List<com.taocrypt.micmask.repo.ModelRepo.RModel> {
    val q = st.repoQuery.trim()
    return st.repoModels.filter { m ->
        (st.repoFilter.isEmpty() || m.repo == st.repoFilter) &&
            (q.isEmpty() || m.name.contains(q, true) || m.id.contains(q, true) || m.author.contains(q, true) || m.desc.contains(q, true))
    }
}

/** Model repos: search box, filter by repo (when there is more than one), Female / Male / Other categories (each with a count) */
@Composable
private fun RepoTabs(vm: MainViewModel, st: UiState) {
    TextField(value = st.repoQuery, onValueChange = { vm.setRepoQuery(it) }, label = tr("Search models"), singleLine = true,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp))
    val srcs = st.repoModels.map { it.repo }.distinct()
    if (srcs.size > 1) Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (u in listOf("") + srcs) {
            val sel = st.repoFilter == u
            val label = if (u.isEmpty()) tr("All repositories") else st.repos.firstOrNull { it.url == u }?.label ?: u.substringAfter("://")
            Text(label, Modifier.clip(RoundedCornerShape(12.dp))
                .background(if (sel) MiuixTheme.colorScheme.primary.copy(alpha = 0.15f) else MiuixTheme.colorScheme.surfaceContainer)
                .clickable { vm.setRepoFilter(u) }.padding(horizontal = 12.dp, vertical = 6.dp),
                fontSize = 13.sp, maxLines = 1, color = if (sel) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceContainer)
        }
    }
    val base = repoFiltered(st)
    Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((k, label) in listOf("male" to tr("Male"), "female" to tr("Female"), "anime" to tr("Anime"), "other" to tr("Other"))) {
            val sel = st.repoTab == k
            val n = base.count { it.gender == k }
            Text("$label $n", Modifier.weight(1f).clip(RoundedCornerShape(12.dp))
                .background(if (sel) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.surfaceContainer)
                .clickable { vm.setRepoTab(k) }.padding(vertical = 8.dp),
                textAlign = androidx.compose.ui.text.style.TextAlign.Center, fontSize = 14.sp,
                fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal,
                color = if (sel) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurfaceContainer)
        }
    }
}

/** Model-repo preview: pick "Male source / Female source" (remembered), play the original for comparison, note (shown only when the repo has a preview) */
@Composable
private fun RepoPreviewBar(vm: MainViewModel, st: UiState) {
    val VP = com.taocrypt.micmask.repo.VoicePreview
    val src = vm.prevSrc.value
    val ps = st.repoPreviewSource
    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("Preview source"), fontSize = 13.sp, color = Summary)
            for ((k, label) in listOf(VP.MALE to tr("Male source"), VP.FEMALE to tr("Female source"))) {
                val sel = src == k
                Text(label, Modifier.clip(RoundedCornerShape(12.dp))
                    .background(if (sel) MiuixTheme.colorScheme.primary.copy(alpha = 0.15f) else MiuixTheme.colorScheme.surfaceContainer)
                    .clickable { vm.setVpSrc(k) }.padding(horizontal = 12.dp, vertical = 6.dp),
                    fontSize = 13.sp, maxLines = 1, color = if (sel) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.onSurfaceContainer)
            }
            Spacer(Modifier.weight(1f))
            // Original comparison: play the selected source's recording before conversion
            if (ps?.clips?.containsKey(src) == true) {
                val tok = VP.token(null, src)
                val on = vm.prevPlaying.value == tok; val loading = vm.prevLoading.value == tok
                Text(when { loading -> tr("Downloading…"); on -> tr("■ Stop"); else -> tr("▶ Original") }, Modifier.clip(RoundedCornerShape(12.dp))
                    .background(MiuixTheme.colorScheme.primary.copy(alpha = 0.15f))
                    .clickable { vm.toggleVoicePreview(null, src) }.padding(horizontal = 12.dp, vertical = 6.dp),
                    fontSize = 13.sp, maxLines = 1, color = MiuixTheme.colorScheme.primary)
            }
        }
        if (ps != null && vm.prevPlaying.value == VP.token(null, src)) LinearProgressIndicator(progress = vm.prevProgress.floatValue, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
        Text(tr("Generated offline with default settings, may differ slightly from live; the number is the pitch (semitones). Plays locally only, not sent to the mic."),
            Modifier.padding(top = 4.dp), fontSize = 11.sp, color = Summary)
    }
}

@Composable
private fun AiHeader(vm: MainViewModel, st: UiState) {
    LaunchedEffect(Unit) { if (st.repoModels.isEmpty() && st.repoUrl.isNotBlank()) vm.refreshRepo() }
    HeroCard(vm, st, 0)
}

@Composable
private fun ImportRow(vm: MainViewModel, st: UiState) {
    var noPick by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.importModelFiles(uris) else noPick = true
    }
    if (noPick) NoPickDialog(tr("No model to import?"), com.taocrypt.micmask.repo.ResourcePage.RVC_VOICE) { noPick = false }
    Row(Modifier.fillMaxWidth().padding(PagePad).padding(top = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(tr("Import model"), onClick = { picker.launch(arrayOf("*/*")) }, modifier = Modifier.weight(1f))
        st.benchDialog?.takeIf { !st.essentialWizard }?.let { msg ->
            top.yukonga.miuix.kmp.window.WindowDialog(show = true, title = tr("Performance test results"), onDismissRequest = { vm.dismissBenchDialog() }) {
                Text(com.taocrypt.micmask.BenchLocalizer.localize(msg, com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Got it"), onClick = { vm.dismissBenchDialog() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
            }
        }
        TextButton(if (st.liveBenching) tr("Testing…") else if (st.benchTuning) tr("Trying threads…") else tr("Benchmark"), onClick = { vm.runLiveBench() },
            enabled = !st.liveBenching && !st.benchTuning && !st.liveOn, modifier = Modifier.weight(1f))
    }
    // Non-MediaTek devices: experimental benchmarks and config clearing live under "Advanced → Experimental" (sidefx fix); here only Dimensity devices (whose performance test is the joint benchmark) keep a clear button
    if (com.taocrypt.micmask.CpuPin.mediaTek && vm.aiSchedPr3()) Row(Modifier.fillMaxWidth().padding(PagePad).padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(tr("Clear current calibration"), onClick = { vm.calibrateVoice(true) }, enabled = !st.liveBenching && !st.benchTuning && !st.liveOn,
            modifier = Modifier.weight(1f))
    }

}

/** round10: action icons in the local model list (unified style: Material Outlined, 20dp icons, 44dp touch area, contentDescription kept) */
@Composable
private fun VoiceActionIcon(icon: androidx.compose.ui.graphics.vector.ImageVector, desc: String, tint: Color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            width: androidx.compose.ui.unit.Dp = 44.dp, onClick: () -> Unit) {
    // Buttons on the right of a voice card: 40dp wide (44dp tall, tappable); name up to 3 lines, subtitle one ellipsised line — long voice names cannot push the buttons out
    IconButton(onClick = onClick, modifier = Modifier.width(width).height(44.dp), minHeight = 44.dp, minWidth = width) {
        Icon(icon, contentDescription = desc, modifier = Modifier.size(20.dp), tint = tint)
    }
}

@Composable
private fun VoiceItem(vm: MainViewModel, st: UiState, v: String, handle: Modifier = Modifier) {
    var renaming by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var exporting by remember { mutableStateOf(false) }
    val sel = v == st.liveVoice
    val primary = MiuixTheme.colorScheme.primary
    Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp), onClick = { vm.setLiveVoice(v) },
        insideMargin = PaddingValues(0.dp)) {
        Row(Modifier.padding(start = 2.dp, end = 4.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val label = vm.voiceLabel(v)
            val pinned = v in st.voicePins
            // Drag handle: long-press (vibrates) then drag up/down to reorder
            Text("⋮⋮", handle.padding(horizontal = 8.dp, vertical = 10.dp), fontSize = 16.sp, color = Summary)
            Box(Modifier.size(42.dp).clip(CircleShape).background(if (sel) primary else primary.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
                Text(label.take(1), fontWeight = FontWeight.Bold, color = if (sel) MiuixTheme.colorScheme.onPrimary else primary)
            }
            Column(Modifier.weight(1f).padding(start = 10.dp, end = 4.dp)) {
                // Name takes the full row width, at most 3 lines (pin + three icons on the right already take most of the width, so a long name on one line would be ellipsised);
                // "Configured" no longer sits beside the name (the alpha.4 mini tag squeezed names into ellipses); merged into the subtitle row below
                Text(label, fontWeight = FontWeight.SemiBold, color = if (sel) primary else MiuixTheme.colorScheme.onSurface,
                    maxLines = 3, overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                val compat = remember(v, st.liveVoices) { vm.isCompatVoice(v) }
                val loading = v == st.voicePending
                if (loading) {
                    Text(tr("Switching · {0}", st.voiceStage.ifEmpty { tr("Preparing…") }), fontSize = 12.sp, color = primary)
                    Spacer(Modifier.height(6.dp))
                    top.yukonga.miuix.kmp.basic.LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(end = 8.dp))
                } else Row(verticalAlignment = Alignment.CenterVertically) {
                    // P3: engine mini tag (RVC / MeanVC2) at the front of the subtitle row; both engines share one scheme (accent text + light accent backing),
                    // only the selected (in-use) card gets a deeper backing, replacing the old "in use" text in the subtitle row
                    val isMv2 = remember(v, st.liveVoices) { vm.voiceIsMv2(v) }
                    Box(Modifier.padding(end = 6.dp).clip(RoundedCornerShape(4.dp))
                        .background(primary.copy(alpha = if (sel) 0.14f else 0.06f))
                        .padding(horizontal = 5.dp, vertical = 1.dp)) {
                        Text(if (isMv2) "MeanVC2" else "RVC", fontSize = 10.sp, maxLines = 1, color = primary)
                    }
                    // Size: below 1 MB show KB (voiceprint .emb files are only a few KB; previously shown as 0.0 MB via %.1f MB)
                    val size = remember(v, st.liveVoices) { com.taocrypt.micmask.SizeFmt.of(vm.voiceSizeBytes(v)) }
                    Text("${if (compat) tr("Compat · ") else ""}${if (v in st.voiceCfgs) tr("Configured · ") else ""}$size", fontSize = 12.sp, color = Summary,
                        modifier = Modifier.weight(1f, fill = false), maxLines = 1, softWrap = false,
                        overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                }
            }
            Text(if (pinned) tr("Unpin") else tr("Pin"), Modifier.clip(RoundedCornerShape(8.dp)).clickable { vm.togglePinVoice(v) }
                .padding(horizontal = 6.dp, vertical = 6.dp), fontSize = 13.sp, color = primary, maxLines = 1, softWrap = false)
            // round10: edit / share / delete uniformly use Material Icons Outlined, 20dp icons, 44dp touch areas, vertically centred on one row, evenly spaced at the right; delete uses the error colour
            VoiceActionIcon(Icons.Outlined.Edit, tr("Edit"), width = 40.dp) { renaming = true }
            VoiceActionIcon(Icons.Outlined.Share, tr("Share"), width = 40.dp) { exporting = true }
            VoiceActionIcon(Icons.Outlined.Delete, tr("Delete"), tint = MiuixTheme.colorScheme.error, width = 40.dp) { deleting = true }
        }
    }
    if (exporting) VoiceExportDialog(vm, v) { exporting = false }
    if (renaming) {
        var text by remember(v) { mutableStateOf(vm.voiceLabel(v)) }
        WindowDialog(show = true, title = tr("Edit voice name"), onDismissRequest = { renaming = false }) {
            Column {
                TextField(value = text, onValueChange = { text = it }, label = tr("Display name"), singleLine = true)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Cancel"), onClick = { renaming = false }, modifier = Modifier.weight(1f))
                    TextButton(tr("Save"), onClick = { vm.renameVoice(v, text); renaming = false }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
    if (deleting) {
        WindowDialog(show = true, title = tr("Delete voice"), summary = tr("Delete all model files of \"{0}\"?", vm.voiceLabel(v)), onDismissRequest = { deleting = false }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Cancel"), onClick = { deleting = false }, modifier = Modifier.weight(1f))
                TextButton(tr("Delete"), onClick = { vm.deleteVoice(v); deleting = false }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

/**
 * Export voice (phone15): save a zip that "Import model" can import directly (via SAF save or system share).
 * Warn about copyright before exporting; optionally include base models (HuBERT / RMVPE; plus FCPE when this voice uses FCPE). QNN libraries and on-device caches are not packed (see MainViewModel.voiceExportFiles).
 */
@Composable
private fun VoiceExportDialog(vm: MainViewModel, v: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var withBase by remember { mutableStateOf(false) }
    // Per-voice config: not included by default (since the 2.1.4-alpha.5 draft, not pre-ticked even with the master switch on); only attached when the user enables it manually; greyed out when this voice has no per-voice config
    // Master switch off: attach no config, and hide this item
    val cfgOn = remember { vm.vcfgEnabled() }
    val hasCfg = remember(v) { cfgOn && vm.vcfgHas(v) }
    var withCfg by remember { mutableStateOf(false) }
    val mb = remember(withBase) { vm.voiceExportBytes(v, withBase) / 1048576f }
    // round7: base-model size counts the files actually packed (includes FCPE when FCPE is selected)
    val baseFcpe = remember(v) { vm.voiceExportBase(v).names.contains(com.taocrypt.micmask.ModelStore.FCPE) }
    val baseMb = remember(v) { (vm.voiceExportBytes(v, true) - vm.voiceExportBytes(v, false)) / 1048576f }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        // Closing the dialog before launch unregisters this launcher with the dialog, so the picked location never returns: SAF creates an empty file but the export never starts (0 B zip)
        if (uri != null) vm.exportVoiceTo(v, uri, withBase, withCfg && hasCfg)
        onDismiss()
    }
    WindowDialog(show = true, title = tr("Export voice"),
        summary = tr("Do not share character or real-person voices without authorization. The exported zip can be imported on another phone via \"Import models\" (name and retrieval index included); local benchmarks and NPU caches are not packed."),
        onDismissRequest = onDismiss) {
        Column {
            Text(tr("\"{0}\" about {1} MB", vm.voiceLabel(v), "%.1f".format(mb)), fontSize = 14.sp)
            SwitchPreference(checked = withBase, onCheckedChange = { withBase = it }, title = tr("Include base models"),
                summary = if (baseFcpe) tr("HuBERT / RMVPE / FCPE (this voice uses the FCPE pitch algorithm), about {0} MB; only needed if the recipient doesn't have the base models yet", "%.0f".format(baseMb))
                    else tr("HuBERT / RMVPE (plus FCPE when the FCPE pitch algorithm is selected), about {0} MB; only needed if the recipient doesn't have the base models yet", "%.0f".format(baseMb)))
            if (cfgOn) SwitchPreference(checked = withCfg && hasCfg, onCheckedChange = { withCfg = it }, enabled = hasCfg, title = tr("Include this voice's settings"),
                summary = if (hasCfg) tr("Pitch, formant, index, protect, loudness, gain, pitch algorithm and phase lock; applied automatically when imported")
                    else tr("This voice has no settings of its own yet"))
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Save to file"), onClick = { saver.launch(vm.voiceExportName(v)) }, modifier = Modifier.weight(1f))
                TextButton(tr("Share"), onClick = {
                    onDismiss()
                    vm.exportVoiceForShare(v, withBase, withCfg && hasCfg) { f ->
                        if (f != null) runCatching {
                            val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                            val send = Intent(Intent.ACTION_SEND).setType("application/zip").putExtra(Intent.EXTRA_STREAM, uri)
                                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                            send.clipData = android.content.ClipData.newRawUri(f.name, uri)
                            ctx.startActivity(Intent.createChooser(send, tr("Share voice")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
                        }.onFailure { com.taocrypt.micmask.L.w("Export voice: failed to invoke share ${it.message}") }
                    }
                }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

// ------------------------------------------------------------------ Tone voice changing

// ------------------------------------------------------------------ Effect-chain parameters (the tone and sound-card pages share one chain, applying to all three modes)

private class FxCtl(val label: String, val idx: Int, val min: Float, val max: Float, val unit: String = "") {
    fun norm(v: Float) = ((v - min) / (max - min)).coerceIn(0f, 1f)
    fun denorm(n: Float) = min + (max - min) * n
    fun show(v: Float): String = when (unit) {
        "dB" -> "${if (v > 0) "+" else ""}${v.roundToInt()}dB"
        "Hz" -> if (v <= 25f) tr("Off") else "${v.roundToInt()}Hz"
        "ms" -> "${v.roundToInt()}ms"
        "gate" -> if (v <= -79f) tr("Off") else "${v.roundToInt()}dB"
        else -> "${(norm(v) * 100).roundToInt()}"
    }
}

private val ctlReverb = FxCtl("Reverb", FxChain.P_REVERB, 0f, 1f)
private val ctlRoom = FxCtl("Room", FxChain.P_ROOM, 0f, 1f)
private val ctlEcho = FxCtl("Echo", FxChain.P_ECHO, 0f, 1f)
private val ctlEchoMs = FxCtl("Delay", FxChain.P_ECHO_MS, 60f, 600f, "ms")
private val ctlEchoFb = FxCtl("Feedback", FxChain.P_ECHO_FB, 0f, 0.85f)
private val ctlChorus = FxCtl("Chorus", FxChain.P_CHORUS, 0f, 1f)
private val ctlComp = FxCtl("Compressor", FxChain.P_COMP, 0f, 1f)
private val ctlDrive = FxCtl("Exciter", FxChain.P_DRIVE, 0f, 1f)
private val ctlSub = FxCtl("Bass", FxChain.P_DUCK, 0f, 1f)
private val ctlGate = FxCtl("Noise Gate", FxChain.P_GATE, -80f, -30f, "gate")
private val ctlLowCut = FxCtl("Low Cut", FxChain.P_LOWCUT, 20f, 400f, "Hz")
private val ctlLow = FxCtl("Low", FxChain.P_LOW, -12f, 12f, "dB")
private val ctlMid = FxCtl("Mid", FxChain.P_MID, -12f, 12f, "dB")
private val ctlHigh = FxCtl("High", FxChain.P_HIGH, -12f, 12f, "dB")
private val ctlOut = FxCtl("Master Out", FxChain.P_OUT, -12f, 12f, "dB")
private val ctlPre = FxCtl("Preamp", FxChain.P_PREAMP, 0f, 36f, "dB")
private val ctlCrush = FxCtl("Crush", FxChain.P_CRUSH, 0f, 1f)

internal fun fx(vararg kv: Pair<Int, Float>): FloatArray = FxChain.neutral().also { a -> kv.forEach { (k, v) -> a[k] = v } }

internal class VoicePreset(val name: String, val semis: Float, val fx: FloatArray)
internal val pitchPresets = listOf(
    VoicePreset("Original", 0f, fx()),
    VoicePreset("Male→Female", 5f, fx(FxChain.P_HIGH to 3f, FxChain.P_LOW to -3f, FxChain.P_LOWCUT to 120f)),
    VoicePreset("Loli", 9f, fx(FxChain.P_HIGH to 5f, FxChain.P_LOW to -6f, FxChain.P_LOWCUT to 180f)),
    VoicePreset("Mature female", 3f, fx(FxChain.P_MID to 2f, FxChain.P_REVERB to 0.12f, FxChain.P_COMP to 0.3f)),
    VoicePreset("Female→Male", -5f, fx(FxChain.P_LOW to 4f, FxChain.P_HIGH to -2f)),
    VoicePreset("Uncle", -7f, fx(FxChain.P_LOW to 5f, FxChain.P_HIGH to -4f, FxChain.P_COMP to 0.4f)),
    VoicePreset("Monster", -12f, fx(FxChain.P_LOW to 6f, FxChain.P_DRIVE to 0.35f, FxChain.P_REVERB to 0.25f, FxChain.P_ROOM to 0.8f)),
    VoicePreset("Robot", 0f, fx(FxChain.P_CHORUS to 1f, FxChain.P_DRIVE to 0.25f, FxChain.P_ECHO to 0.3f, FxChain.P_ECHO_MS to 60f, FxChain.P_ECHO_FB to 0.6f)),
    VoicePreset("Telephone", 0f, fx(FxChain.P_LOWCUT to 400f, FxChain.P_HIGH to -12f, FxChain.P_MID to 6f, FxChain.P_DRIVE to 0.2f)),
)

internal val cardPresets = listOf(
    "Original" to fx(),
    "KTV" to fx(FxChain.P_REVERB to 0.45f, FxChain.P_ROOM to 0.65f, FxChain.P_ECHO to 0.18f, FxChain.P_ECHO_MS to 180f, FxChain.P_COMP to 0.35f, FxChain.P_HIGH to 2f),
    "Singing" to fx(FxChain.P_REVERB to 0.35f, FxChain.P_ROOM to 0.55f, FxChain.P_CHORUS to 0.25f, FxChain.P_COMP to 0.45f, FxChain.P_HIGH to 3f, FxChain.P_LOWCUT to 90f),
    "MC shout" to fx(FxChain.P_ECHO to 0.45f, FxChain.P_ECHO_MS to 320f, FxChain.P_ECHO_FB to 0.45f, FxChain.P_DRIVE to 0.3f, FxChain.P_COMP to 0.7f, FxChain.P_MID to 4f, FxChain.P_REVERB to 0.2f),
    "Blowout" to fx(FxChain.P_GATE to -80f, FxChain.P_LOWCUT to 260f, FxChain.P_LOW to 12f, FxChain.P_MID to 12f, FxChain.P_HIGH to 12f, FxChain.P_DRIVE to 0.603f, FxChain.P_COMP to 0.401f, FxChain.P_CHORUS to 0f, FxChain.P_ECHO to 0f, FxChain.P_ECHO_MS to 250f, FxChain.P_ECHO_FB to 0.85f, FxChain.P_REVERB to 0f, FxChain.P_ROOM to 0.5f, FxChain.P_OUT to 12f, FxChain.P_DUCK to 0.798f, FxChain.P_CRUSH to 1f, FxChain.P_PREAMP to 36f),
    "Streamer" to fx(FxChain.P_GATE to -50f, FxChain.P_LOWCUT to 80f, FxChain.P_COMP to 0.5f, FxChain.P_LOW to 2f, FxChain.P_HIGH to 2f, FxChain.P_REVERB to 0.08f),
    "Hall" to fx(FxChain.P_REVERB to 0.6f, FxChain.P_ROOM to 1f),
)

@Composable
private fun PresetRow(names: List<String>, selected: String, onPick: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(PagePad), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        names.forEachIndexed { i, n ->
            TextButton(n, onClick = { onPick(i) },
                colors = if (selected == n) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors())
        }
    }
}

@Composable
private fun FxSlider(vm: MainViewModel, st: UiState, c: FxCtl) {
    val v = st.fx[c.idx]
    Column(Modifier.padding(vertical = 6.dp)) {
        Row { Text(tr(c.label), Modifier.weight(1f), fontSize = 14.sp); Text(c.show(v), fontSize = 13.sp, color = Summary) }
        Slider(value = c.norm(v), onValueChange = { vm.setFx(1, c.idx, c.denorm(it)) })
    }
}

private fun LazyListScope.pitchPage(vm: MainViewModel, st: UiState) {
    item { HeroCard(vm, st, 1) }
    item { SectionHead(tr("Voice presets"), vm, st) }
    item {
        PresetBar(vm, st, 1, pitchPresets.map { it.name }) { i ->
            val p = pitchPresets[i]; vm.setPitchSemis(p.semis); vm.applyFxPreset(1, p.name, p.fx)
        }
    }
    item { SmallTitle(tr("Pitch & volume")) }
    item {
        Card(Modifier.fillMaxWidth().padding(PagePad).animateContentSize()) {
            Column(Modifier.padding(16.dp)) {
                var pitchInput by remember { mutableStateOf(false) }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Pitch"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                    Text(tr("{0} semitones", fmtSigned(st.pitchSemis)), color = Summary, modifier = Modifier.clickable { pitchInput = true })
                    // Reset to the current preset's pitch (built-in or custom preset); 0 when there is no matching preset
                    val baseSemis = pitchPresets.firstOrNull { it.name == st.fxPreset }?.semis
                        ?: st.userPresets[1].orEmpty().firstOrNull { it.name == st.fxPreset }?.semis ?: 0f
                    if (st.pitchSemis != baseSemis) Text(tr("  Reset"), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary,
                        modifier = Modifier.clickable { vm.setPitchSemis(baseSemis) })
                }
                // Round 6: ±24 semitones, 0.1 precision; beyond ±12 counts as a weird-voice effect (pitch-up adds an anti-aliasing low-pass)
                Slider(value = st.pitchSemis.coerceIn(-24f, 24f), onValueChange = { vm.setPitchSemis(snapTo(it, 0.1f)) }, valueRange = -24f..24f)
                if (kotlin.math.abs(st.pitchSemis) > 12f) Text(tr("Weird-voice effect: beyond ±12 semitones the sound distorts noticeably (anti-aliasing is applied automatically when shifting up)"), fontSize = 12.sp, color = MiuixTheme.colorScheme.primary)
                if (pitchInput) NumberInputDialog(tr("Pitch"), tr("semitones"), st.pitchSemis, -24f, 24f, 0.1f, { pitchInput = false }) { vm.setPitchSemis(it) }
                Spacer(Modifier.height(14.dp))
                GainBody(vm, 1, st.pitchGain)
            }
        }
    }
    item { SmallTitle(tr("Tone")) }
    item {
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
                FxSlider(vm, st, FxCtl(tr("Body (low)"), FxChain.P_LOW, -12f, 12f, "dB"))
                FxSlider(vm, st, FxCtl(tr("Clarity (mid)"), FxChain.P_MID, -12f, 12f, "dB"))
                FxSlider(vm, st, FxCtl(tr("Brightness (high)"), FxChain.P_HIGH, -12f, 12f, "dB"))
                FxSlider(vm, st, FxCtl(tr("De-muffle (low cut)"), FxChain.P_LOWCUT, 20f, 400f, "Hz"))
                FxSlider(vm, st, FxCtl(tr("Rasp (exciter)"), FxChain.P_DRIVE, 0f, 1f))
                FxSlider(vm, st, FxCtl(tr("Space (reverb)"), FxChain.P_REVERB, 0f, 1f))
                FxSlider(vm, st, FxCtl(tr("Noise suppression (gate)"), FxChain.P_GATE, -80f, -30f, "gate"))
                Text(tr("Current: {0}. Only affects Basic Voice and is independent of the sound card; AI Voice also uses this timbre (without pitch) when its Post effect is set to \"Basic Voice\".", tr(st.fxPreset)), fontSize = 12.sp, color = Summary)
            }
        }
    }
}

// ------------------------------------------------------------------ Virtual sound card

private fun LazyListScope.soundCardPage(vm: MainViewModel, st: UiState) {
    if (st.speakerMode && !st.liveOn) {
        item {
            Card(Modifier.fillMaxWidth().padding(PagePad).padding(top = 4.dp, bottom = 12.dp)) {
                Column(Modifier.padding(18.dp)) {
                    Text(tr("Virtual Sound Card requires Shizuku"), fontWeight = FontWeight.Bold, fontSize = 18.sp)
                    Text(tr("Speaker mode: without Shizuku, voice changing and sounds play through the speaker and sound card effects are unavailable. Authorize Shizuku to use them."),
                        fontSize = 13.sp, color = Summary)
                    Spacer(Modifier.height(10.dp))
                    TextButton(tr("Authorize Shizuku"), onClick = { vm.requestShizuku() }, modifier = Modifier.fillMaxWidth(),
                        colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
        return
    }
    item { HeroCard(vm, st, 2) }
    item { SoundCardRack(vm, st) }
    if (st.aiPostFx == com.taocrypt.micmask.AiPostFx.CARD) item(key = "card_ai_postfx") {
        Text(tr("AI Voice's Post effect is set to \"Virtual Sound Card\": these settings are also applied to the AI output, and changes take effect immediately during AI Voice."),
            Modifier.fillMaxWidth().padding(PagePad).padding(top = 6.dp), fontSize = 12.sp, color = Summary)
    }
}

@Composable
private fun KnobRow(vm: MainViewModel, st: UiState, ctls: List<FxCtl>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        ctls.forEach { c -> Knob(tr(c.label), c.norm(st.fxCard[c.idx]), size = if (ctls.size > 3) 56.dp else 64.dp, text = c.show(st.fxCard[c.idx]), reset = c.norm(FxChain.neutral()[c.idx])) { vm.setFx(2, c.idx, c.denorm(it)) } }
    }
}

@Composable
private fun SoundCardRack(vm: MainViewModel, st: UiState) {
    Column {
        SectionHead(tr("Scene presets"), vm, st)
        PresetBar(vm, st, 2, cardPresets.map { it.first }) { i -> vm.applyFxPreset(2, cardPresets[i].first, cardPresets[i].second) }
        SmallTitle(tr("Space"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                KnobRow(vm, st, listOf(ctlReverb, ctlRoom, ctlChorus))
                KnobRow(vm, st, listOf(ctlEcho, ctlEchoMs, ctlEchoFb))
            }
        }
        SmallTitle(tr("Dynamics"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            Column(Modifier.padding(vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                KnobRow(vm, st, listOf(ctlComp, ctlDrive, ctlSub, ctlPre))
                KnobRow(vm, st, listOf(ctlGate, ctlLowCut, ctlCrush))
            }
        }
        SmallTitle(tr("EQ / Bus"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            Row(Modifier.fillMaxWidth().padding(vertical = 16.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
                listOf(ctlLow, ctlMid, ctlHigh, ctlOut).forEach { c ->
                    Fader(tr(c.label), c.norm(st.fxCard[c.idx]), text = c.show(st.fxCard[c.idx]), reset = c.norm(FxChain.neutral()[c.idx])) { vm.setFx(2, c.idx, c.denorm(it)) }
                }
            }
        }
        Text(tr("Double-tap a knob or fader to reset. Monitor is in Settings; use headphones, the speaker will feed back."), Modifier.padding(horizontal = 24.dp, vertical = 8.dp), fontSize = 12.sp, color = Summary)
    }
}

// ------------------------------------------------------------------ Voice packs

private fun LazyListScope.soundBoardPage(vm: MainViewModel, st: UiState, open: (String) -> Unit) {
    item(key = "sfx_tabs") { SfxTabs(vm, st) }
    item(key = "sfx_head") { SfxHeader(vm, st, open) }
    val fx = st.sfxTab == 0
    val mine = st.sounds.filter { com.taocrypt.micmask.SoundBoard.isFx(it) == fx }
    item(key = "sfx_title_$fx") { SectionHead(if (fx) tr("Sound Pack") else tr("Local Audio"), vm, st) }
    st.sfxSel?.let { sel -> item(key = "sfx_selbar") { SfxSelBar(vm, st, sel, mine) } }
    if (mine.isEmpty()) item(key = "sfx_empty") {
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            Text(if (fx) tr("Sound pack is empty. Add mp3 sounds, import a .mim3 sound pack, or download from the repository below.") else tr("No local audio yet. Import music or recordings from your phone."), Modifier.padding(16.dp), color = Summary)
        }
    }
    mine.groupBy { it.pack }.forEach { (pack, list) ->
        if (fx) item(key = "sfx_pack_$pack") {
            val info = remember(pack, list.size) { vm.packInfo(pack) }
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Sub-heading: group name in bold small body-colour text + a left colour bar + count, distinct from the "Sound-effect packs" big title above
                Row(Modifier.weight(1f).padding(start = 28.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(width = 3.dp, height = 14.dp).clip(RoundedCornerShape(2.dp)).background(MiuixTheme.colorScheme.primary))
                    Text((if (pack == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else com.taocrypt.micmask.PresetSfxNames.displayName(pack, com.taocrypt.micmask.I18n.indonesian)), Modifier.padding(start = 8.dp),
                        fontSize = 14.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold, color = MiuixTheme.colorScheme.onBackground)
                    Text(tr(" {0} items", list.size) + (info?.author?.takeIf { it.isNotBlank() }?.let { " · by $it" } ?: ""), fontSize = 12.sp, color = Summary, maxLines = 1)
                }
                var askDel by remember(pack) { mutableStateOf(false) }
                // Preset effect groups: only user-added items can be deleted; hide "Delete" when everything is preset
                val delCount = list.count { !com.taocrypt.micmask.SoundBoard.isPreset(it) }
                if (delCount > 0) Text(tr("Delete"), Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = st.sfxBusy.isEmpty()) { askDel = true }
                    .padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 13.sp, color = Color(0xFFE5484D))
                if (askDel) WindowDialog(show = true, title = tr("Delete group"), summary = tr("All {1} sounds in \"{0}\" will be deleted. This can't be undone.", if (pack == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else pack, delCount) + if (delCount < list.size) tr("Preset SFX are kept.") else "",
                    onDismissRequest = { askDel = false }) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(tr("Cancel"), onClick = { askDel = false }, modifier = Modifier.weight(1f))
                        TextButton(tr("Delete"), onClick = { vm.deleteGroup(pack); askDel = false }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                }
                // round5: rename groups (preset effect groups cannot be renamed)
                var askRen by remember(pack) { mutableStateOf(false) }
                if (pack != com.taocrypt.micmask.SoundBoard.PACK_FX) Text(tr("Rename"), Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = st.sfxBusy.isEmpty()) { askRen = true }
                    .padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                if (askRen) {
                    var nn by remember(pack) { mutableStateOf(pack) }
                    WindowDialog(show = true, title = tr("Rename group"), summary = tr("After renaming, the sounds, the floating-window switch and exported sound packs all use the new name."), onDismissRequest = { askRen = false }) {
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            TextField(value = nn, onValueChange = { nn = it.take(40) }, label = tr("New group name"), singleLine = true)
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                TextButton(tr("Cancel"), onClick = { askRen = false }, modifier = Modifier.weight(1f))
                                TextButton(tr("Save"), onClick = { if (vm.renameGroup(pack, nn)) askRen = false }, enabled = nn.isNotBlank(),
                                    modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                            }
                        }
                    }
                }
                Text(tr("Export"), Modifier.clip(RoundedCornerShape(10.dp)).clickable(enabled = st.sfxBusy.isEmpty()) { vm.exportGroup(pack) }
                    .padding(horizontal = 8.dp, vertical = 4.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                // Toggle: when off, hidden in the floating window (still playable in the App)
                top.yukonga.miuix.kmp.basic.Switch(checked = pack !in st.packsOff, onCheckedChange = { vm.togglePack(pack, it) },
                    modifier = Modifier.padding(start = 4.dp, end = 24.dp))
            }
            if (pack in st.packsOff) Text(tr("Disabled, hidden in the floating window"), Modifier.padding(horizontal = 28.dp).padding(bottom = 4.dp), fontSize = 12.sp, color = Summary)
            info?.description?.takeIf { it.isNotBlank() }?.let { Text(it, Modifier.padding(horizontal = 28.dp).padding(bottom = 4.dp), fontSize = 12.sp, color = Summary) }
        }
        item(key = "sfx_grid_${pack}_${st.gridLayout}") { SoundTiles(vm, st, list) }
    }
    if (!fx) return
    item(key = "sfx_repo_title") {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SmallTitle(tr("Repository sounds"), Modifier.weight(1f))
            IconButton(onClick = { vm.refreshRepo(com.taocrypt.micmask.repo.RepoRefreshGate.Kind.MANUAL) }, enabled = !st.repoLoading, modifier = Modifier.padding(end = 12.dp)) { Icon(MiuixIcons.Refresh, tr("Refresh")) }
        }
    }
    if (st.repoSounds.isEmpty()) item(key = "sfx_repo_empty") {
        Text(if (st.repoLoading) tr("Fetching…") else if (st.repoUrl.isBlank()) tr("Set the repository URL in Settings first") else tr("No sounds in the repository yet (manifest sounds field)"),
            Modifier.padding(horizontal = 28.dp, vertical = 4.dp), fontSize = 13.sp, color = Summary)
    }
    items(st.repoSounds, key = { "sfxr_${it.id}" }) { r ->
        val have = st.sounds.any { it.id == r.id }
        Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp)) {
            Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(r.name, fontWeight = FontWeight.SemiBold)
                    Text(listOfNotNull(com.taocrypt.micmask.PresetSfxNames.displayName(r.pack, com.taocrypt.micmask.I18n.indonesian), if (r.size > 0) "%.1f MB".format(r.size / 1048576f) else null, if (have) tr("Downloaded") else null).joinToString(" · "),
                        fontSize = 12.sp, color = Summary)
                    // round6: download progress (percentage bar when the size is known, otherwise indeterminate progress with MB downloaded)
                    if (st.sfxDlId == r.id) {
                        Spacer(Modifier.height(6.dp))
                        if (st.sfxDlPct >= 0) LinearProgressIndicator(progress = st.sfxDlPct / 100f) else LinearProgressIndicator()
                        Text(st.sfxBusy, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                IconButton(onClick = { vm.downloadRepoSound(r) }, enabled = st.sfxBusy.isEmpty()) {
                    Icon(if (have) MiuixIcons.Refresh else MiuixIcons.Download, tr("Download"))
                }
            }
        }
    }
}

@Composable
private fun SfxTabs(vm: MainViewModel, st: UiState) {
    val primary = MiuixTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().padding(PagePad).padding(top = 4.dp, bottom = 4.dp)
        .clip(RoundedCornerShape(16.dp)).background(MiuixTheme.colorScheme.secondaryContainer).padding(4.dp)) {
        listOf(tr("Sound Pack"), tr("Local Audio")).forEachIndexed { i, n ->
            val sel = st.sfxTab == i
            val bg by animateColorAsState(if (sel) primary else Color.Transparent, tween(260), label = "sfxseg$i")
            Box(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(bg).clickable { vm.setSfxTab(i) }.padding(vertical = 10.dp),
                contentAlignment = Alignment.Center) {
                Text(n, fontWeight = FontWeight.SemiBold, fontSize = 15.sp,
                    color = if (sel) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
            }
        }
    }
}

@Composable
private fun SfxHeader(vm: MainViewModel, st: UiState, open: (String) -> Unit) {
    LaunchedEffect(Unit) { vm.refreshSounds(); if (st.repoSounds.isEmpty() && st.repoUrl.isNotBlank() && !st.repoLoading) vm.refreshRepo() }
    var fxNoPick by remember { mutableStateOf(false) }
    val fxPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.importSounds(uris, fx = true) else fxNoPick = true }
    if (fxNoPick) NoPickDialog(tr("No sound pack to import?"), com.taocrypt.micmask.repo.ResourcePage.SOUNDPACK) { fxNoPick = false }
    val localPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) vm.importSounds(uris, fx = false) }
    var pendingAdd by remember { mutableStateOf<List<android.net.Uri>>(emptyList()) }
    val addPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> if (uris.isNotEmpty()) pendingAdd = uris }
    if (pendingAdd.isNotEmpty()) {
        val groups = remember { vm.fxGroups() }
        var g by remember { mutableStateOf(groups.firstOrNull { it != com.taocrypt.micmask.SoundBoard.PACK_FX } ?: tr("My sounds")) }
        WindowDialog(show = true, title = tr("Add {0} sounds to group", pendingAdd.size), onDismissRequest = { pendingAdd = emptyList() }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (groups.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups.forEach { x ->
                        val label = if (x == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else x
                        TextButton(label, onClick = { g = x }, colors = if (g == x) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors())
                    }
                }
                TextField(value = if (g == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else g,
                    onValueChange = { g = it.take(40) }, label = tr("Group name (enter a new name to create a group)"), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Cancel"), onClick = { pendingAdd = emptyList() }, modifier = Modifier.weight(1f))
                    TextButton(tr("Add"), onClick = {
                        val target = if (g == tr("Preset SFX")) com.taocrypt.micmask.SoundBoard.PACK_FX else g
                        vm.importToGroup(pendingAdd, target); pendingAdd = emptyList()
                    }, enabled = g.isNotBlank(), modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
    val fx = st.sfxTab == 0
    Card(Modifier.fillMaxWidth().padding(PagePad).padding(top = 4.dp, bottom = 8.dp)) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val sending = st.sounds.firstOrNull { it.id == st.sfxPlaying }
            Text(when {
                sending != null -> tr("Sending to mic: {0}", sending.name)
                st.sfxPreview != null -> tr("Previewing (speaker): {0}", st.sounds.firstOrNull { it.id == st.sfxPreview }?.name.orEmpty())
                else -> tr("Tap a card to preview (speaker), tap \"Send to mic\" to play it to the other side")
            }, fontWeight = FontWeight.SemiBold)
            Text(tr("Send to mic is mixed after voice changing; when not voice changing, the mic channel opens automatically in Virtual Sound Card mode. Tapping a sound in the floating window also sends it to the mic."), fontSize = 12.sp, color = Summary)
            Row { Text(tr("Volume"), Modifier.weight(1f), fontSize = 14.sp); Text("${(st.sfxGain * 100).roundToInt()}%", fontSize = 13.sp, color = Summary) }
            Slider(value = st.sfxGain, onValueChange = { vm.setSfxGain((it * 20).roundToInt() / 20f) }, valueRange = 0f..1.5f)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Loop when sending to mic"), Modifier.weight(1f), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.Switch(checked = st.sfxLoop, onCheckedChange = { vm.setSfxLoop(it) })
            }
            // Also play out loud while sending audio (separate toggles for packs and local audio)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Play aloud while sending to mic"), Modifier.weight(1f), fontSize = 14.sp)
                top.yukonga.miuix.kmp.basic.Switch(checked = if (fx) st.sfxMonFx else st.sfxMonLocal, onCheckedChange = { vm.setSfxMonitor(fx, it) })
            }
            Text(tr("Also plays on this phone (speaker or current headphones) while sending, at media volume. The speaker may be picked up by the mic again; headphones recommended."), fontSize = 12.sp, color = Summary)
            if (fx) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Create Sound Pack"), onClick = { open("mim3") }, enabled = st.sfxBusy.isEmpty(), modifier = Modifier.weight(1f))
                TextButton(if (st.sfxBusy.isNotEmpty()) st.sfxBusy else tr("Import sound pack"), onClick = { fxPicker.launch(arrayOf("*/*")) },
                    enabled = st.sfxBusy.isEmpty(), modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (fx) TextButton(tr("Add sounds"), onClick = { addPicker.launch(arrayOf("audio/*")) }, enabled = st.sfxBusy.isEmpty(), modifier = Modifier.weight(1f))
                else TextButton(if (st.sfxBusy.isNotEmpty()) st.sfxBusy else tr("Import local audio"), onClick = { localPicker.launch(arrayOf("audio/*")) },
                    enabled = st.sfxBusy.isEmpty(), modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                TextButton(tr("Stop all"), onClick = { vm.stopPreview(); vm.stopSound() }, enabled = st.sfxPlaying != null || st.sfxPreview != null, modifier = Modifier.weight(1f))
            }
            // P3: floating-window quick recording; the result is handled as an import (packs → "Quick recordings" group; local audio → import local audio)
            QuickRecButton(vm, if (fx) com.taocrypt.micmask.QuickRec.TARGET_SFX else com.taocrypt.micmask.QuickRec.TARGET_LOCAL, Modifier.fillMaxWidth(),
                enabled = st.sfxBusy.isEmpty(), live = st.liveOn)
            Text(if (fx) tr("Sound packs are .mim3 files: \"Create Sound Pack\" packs audio from your phone into a .mim3, \"Import sound pack\" imports a .mim3 shared by others; \"Add sounds\" supports mp3 and other common formats with a group of your choice; \"Export\" next to each group title packs it for sharing.")
                else tr("Supports mp3, m4a, wav, ogg, flac and other common formats."), fontSize = 12.sp, color = Summary)
        }
    }
}

/** Multi-select action bar: count selected / select all / rename (when 1 selected) / delete / done */
@Composable
private fun SfxSelBar(vm: MainViewModel, st: UiState, sel: Set<String>, all: List<com.taocrypt.micmask.SoundBoard.Sound>) {
    var ask by remember { mutableStateOf(false) }
    var move by remember { mutableStateOf(false) }
    if (move) {
        val groups = remember { vm.fxGroups() }
        var g by remember { mutableStateOf("") }
        WindowDialog(show = true, title = tr("Move {0} sounds to a group", sel.size), summary = tr("Sounds with the same name in the target group get a number added; preset sounds are not moved."), onDismissRequest = { move = false }) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (groups.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    groups.forEach { x ->
                        val label = if (x == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else x
                        TextButton(label, onClick = { g = label }, colors = if (g == label) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors())
                    }
                }
                TextField(value = g, onValueChange = { g = it.take(40) }, label = tr("Group name (enter a new name to create a group)"), singleLine = true)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Cancel"), onClick = { move = false }, modifier = Modifier.weight(1f))
                    TextButton(tr("Move"), onClick = { vm.moveSelectedTo(g); move = false }, enabled = g.isNotBlank(), modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
    val ids = all.filterNot { com.taocrypt.micmask.SoundBoard.isPreset(it) }.map { it.id }.toSet()
    Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp)) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(tr("{0} selected", sel.size), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(start = 4.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(if (sel.containsAll(ids) && ids.isNotEmpty()) tr("Select none") else tr("Select all"),
                    onClick = { vm.sfxSelSet(if (sel.containsAll(ids)) emptySet() else ids) }, modifier = Modifier.weight(1f))
                TextButton(tr("Rename"), enabled = sel.size == 1, onClick = { vm.sfxRename(sel.first()) }, modifier = Modifier.weight(1f))
            }
            // round5: move to another group (sound-effect packs page only; local audio has no groups)
            if (st.sfxTab == 0) TextButton(tr("Move to group"), enabled = sel.isNotEmpty(), onClick = { move = true }, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Done"), onClick = { vm.sfxSelEnd() }, modifier = Modifier.weight(1f))
                TextButton(tr("Delete {0}", sel.size), enabled = sel.isNotEmpty(), onClick = { ask = true }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
    if (ask) WindowDialog(show = true, title = tr("Delete {0} sounds", sel.size), summary = tr("This can't be undone."), onDismissRequest = { ask = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(tr("Cancel"), onClick = { ask = false }, modifier = Modifier.weight(1f))
            TextButton(tr("Delete"), onClick = { vm.deleteSelectedSounds(); ask = false }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

@Composable
private fun SoundTiles(vm: MainViewModel, st: UiState, list: List<com.taocrypt.micmask.SoundBoard.Sound>) {
    var edit by remember { mutableStateOf<com.taocrypt.micmask.SoundBoard.Sound?>(null) }
    val primary = MiuixTheme.colorScheme.primary
    val sel = st.sfxSel
    val tiles = list.map { s ->
        val d = s.durMs / 1000
        val prev = st.sfxPreview == s.id
        val send = st.sfxPlaying == s.id
        if (sel != null) {
            val on = s.id in sel
            Tile((if (on) "✓ " else "") + com.taocrypt.micmask.PresetSfxNames.displayName(s.name, com.taocrypt.micmask.I18n.indonesian), on, sub = "%d:%02d".format(d / 60, d % 60), onLong = { vm.sfxSelToggle(s.id) }) { vm.sfxSelToggle(s.id) }
        } else
        Tile((if (prev) "▶ " else "") + com.taocrypt.micmask.PresetSfxNames.displayName(s.name, com.taocrypt.micmask.I18n.indonesian), prev, sub = if (send) tr("Sending") else "%d:%02d".format(d / 60, d % 60), onLong = { vm.sfxSelStart(s.id) },
            action = {
                Text(if (send) tr("■ Stop") else tr("Send to mic"), Modifier.clip(RoundedCornerShape(10.dp))
                    .background(if (send) Color(0xFFE5484D) else primary.copy(alpha = 0.15f))
                    .clickable { vm.playSound(s.id) }.padding(horizontal = 10.dp, vertical = 4.dp),
                    fontSize = 12.sp, color = if (send) Color.White else if (prev) MiuixTheme.colorScheme.onPrimary else primary)
            }) { vm.previewSound(s.id) }
    }
    TileGroup(tiles, st.gridLayout)
    if (sel == null && (st.gridLayout || list.isNotEmpty())) Text(tr("Long-press to multi-select (delete, rename, move to group)"), Modifier.padding(horizontal = 24.dp), fontSize = 11.sp, color = Summary)
    LaunchedEffect(st.sfxRename) { st.sfxRename?.let { id -> list.firstOrNull { it.id == id }?.let { edit = it; vm.sfxRenameDone() } } }
    edit?.let { s ->
        var text by remember(s.id) { mutableStateOf(s.name) }
        WindowDialog(show = true, title = tr("Edit sound"), onDismissRequest = { edit = null }) {
            Column {
                TextField(value = text, onValueChange = { text = it.take(40) }, label = tr("Name"), singleLine = true)
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Cancel"), onClick = { edit = null }, modifier = Modifier.weight(1f))
                    TextButton(tr("Save"), onClick = { vm.renameSound(s, text); edit = null }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Settings

/** Floating-window appearance: ball size/opacity, control-window size/opacity (the floating window listens for config changes and rebuilds immediately) */
@Composable
private fun FloatLookSettings() {
    val ctx = LocalContext.current
    val sp = remember { com.taocrypt.micmask.Prefs.main(ctx) }
    var ball by remember { mutableStateOf(sp.getInt("lf_ball_dp", 45).toFloat()) }
    var ballA by remember { mutableStateOf(sp.getFloat("lf_ball_alpha", 0.9f)) }
    var scale by remember { mutableStateOf(sp.getFloat("lf_panel_scale", 0.85f)) }
    var panelA by remember { mutableStateOf(sp.getFloat("lf_panel_alpha", 1f)) }
    Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        @Composable fun row(t: String, v: String, value: Float, range: ClosedFloatingPointRange<Float>, on: (Float) -> Unit, done: () -> Unit) {
            Row(Modifier.padding(top = 6.dp)) { Text(t, Modifier.weight(1f), fontSize = 14.sp); Text(v, fontSize = 13.sp, color = Summary) }
            Slider(value = value, onValueChange = on, valueRange = range, onValueChangeFinished = done)
        }
        row(tr("Floating ball size"), "${ball.roundToInt()} dp", ball, 32f..80f, { ball = it.roundToInt().toFloat() }) { sp.edit().putInt("lf_ball_dp", ball.roundToInt()).apply() }
        row(tr("Floating ball opacity"), "${(ballA * 100).roundToInt()}%", ballA, 0.2f..1f, { ballA = (it * 20).roundToInt() / 20f }) { sp.edit().putFloat("lf_ball_alpha", ballA).apply() }
        row(tr("Control panel content scale"), "${(scale * 100).roundToInt()}%", scale, 0.7f..1.5f, { scale = (it * 20).roundToInt() / 20f }) { sp.edit().putFloat("lf_panel_scale", scale).apply() }
        row(tr("Control panel opacity"), "${(panelA * 100).roundToInt()}%", panelA, 0.3f..1f, { panelA = (it * 20).roundToInt() / 20f }) { sp.edit().putFloat("lf_panel_alpha", panelA).apply() }
        var ah by remember { mutableStateOf(sp.getBoolean("lf_autohide", true)) }
        Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { Text(tr("Auto half-hide at edge when collapsed"), fontSize = 14.sp); Text(tr("After 3 seconds idle, the ball tucks half into the screen edge"), fontSize = 12.sp, color = Summary) }
            Switch(checked = ah, onCheckedChange = { ah = it; sp.edit().putBoolean("lf_autohide", it).apply() })
        }
        Text(tr("Tap a mode button to start, tap again to stop; drag the ball to dock it. Long-press and drag \"⤡\" at the panel's bottom-right to resize; double-tap \"⤡\" to reset the size."), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(vertical = 6.dp))
        Text(tr("Reset to defaults"), Modifier.clip(RoundedCornerShape(8.dp)).clickable {
            // Write once so the floating window rebuilds only once; window width/height are restored together
            sp.edit().remove("lf_ball_dp").remove("lf_ball_alpha").remove("lf_panel_scale").remove("lf_panel_alpha")
                .remove("lf_autohide").remove("lf_panel_w").remove("lf_panel_h").apply()
            ball = 45f; ballA = 0.9f; scale = 0.85f; panelA = 1f; ah = true
        }.padding(vertical = 4.dp), fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)
    }
}

/** Collapsible group heading (borrowed from mobile-rvc): shows a summary of current values beside the heading when collapsed; state stored in ui prefs fold_<key> */
@Composable
private fun FoldTitle(key: String, title: String, summary: String, folded: Boolean, onToggle: (Boolean) -> Unit) {
    val ctx = LocalContext.current
    Row(Modifier.fillMaxWidth().clickable {
            val f = !folded; ctx.getSharedPreferences("ui", 0).edit().putBoolean("fold_$key", f).apply(); onToggle(f)
        }.padding(horizontal = 28.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 14.sp, fontWeight = FontWeight.Medium, color = Summary)
        if (folded && summary.isNotEmpty()) Text(summary, Modifier.weight(1f).padding(start = 10.dp), fontSize = 12.sp, color = Summary,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        else Spacer(Modifier.weight(1f))
        FoldArrow(!folded, Summary, size = 18.dp)
    }
}

@Composable
private fun rememberFold(key: String): androidx.compose.runtime.MutableState<Boolean> {
    val ctx = LocalContext.current
    return remember { mutableStateOf(ctx.getSharedPreferences("ui", 0).getBoolean("fold_$key", false)) }
}

/**
 * Settings "Voiceprint": dropdown Off / Voiceprint gate (CAM++) / Voiceprint focus (Alkove), mutually exclusive, off by default; AI real-time voice changing only.
 * Gate: enrol a voiceprint (~10 s), threshold, delete; Focus: Timbre learns a voiceprint (~8 s), delete; when unregistered, runs on the nearest voice.
 */
@Composable
private fun VoiceprintCard(vm: MainViewModel, st: UiState, mode: Int, setMode: (Int) -> Unit) {
    val prog by vm.vpProgress.collectAsStateWithLifecycle()
    var gen by remember { mutableIntStateOf(0) }
    val data = remember(gen) { vm.vpData() }
    val model = remember(gen, prog) { vm.vpModelReady() }
    val fTime = remember(gen) { vm.focusPrintTime() }
    val fModel = remember(gen, prog) { vm.focusModelsReady() }
    var thr by remember { mutableFloatStateOf(vm.vpThr()) }
    var permFor by remember { mutableIntStateOf(1) }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (!ok) vm.toast(tr("Microphone permission is required to record"))
        else if (permFor == 2) vm.focusEnroll { gen++ } else vm.vpEnroll { gen++ }
    }
    val busy = prog != null
    val fmt = { t: Long -> java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault()).format(java.util.Date(t)) }
    GlassDropdownPreference(items = listOf(tr("Off"), tr("Voiceprint gate"), tr("Voice focus (Alkove)")), selectedIndex = mode, title = tr("Voiceprint mode"),
        summary = when (mode) {
            1 -> when {
                data == null -> tr("No voiceprint enrolled; takes effect after enrollment. Your own voice is changed normally; other people's speech is changed and then lowered by 20 dB (AI live voice changing)")
                !model -> tr("Turning it on downloads the voiceprint model (about 27 MB)")
                else -> tr("Your own voice is changed normally; other people's speech is changed and then lowered by 20 dB (AI live voice changing). Applied after the silence gate")
            }
            2 -> when {
                !fModel -> tr("Selecting this downloads the voice focus models (about 4.5 MB)")
                fTime == null -> tr("No voiceprint registered: runs on the closest voice, keeping the voice nearest and loudest at the mic. After registering, only your voice is kept (AI live voice)")
                else -> tr("Keeps only your voice, suppressing other speakers and background before voice changing (AI live voice)")
            }
            else -> tr("Off by default. Voiceprint gate: voices that don't sound like you are lowered by 20 dB; Voice focus: keeps only your voice out of the mix before changing it")
        },
        enabled = !busy,
        onSelectedIndexChange = { m -> if (m != mode) vm.setVpMode(m) { r -> setMode(r); gen++ } })
    if (busy && mode == 0) Text(prog ?: "", Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 12.sp, color = Summary)
    if (mode == 1) {
        // 2.1.1-alpha.6: enrolment also works during voice changing, via the real-time chain (same recording source / device / system processing as scoring, so scores are more accurate); when not voice changing, still record in-App with the built-in mic
        ArrowPreference(title = if (data == null) tr("Enroll voiceprint") else tr("Re-enroll voiceprint"),
            summary = prog ?: when {
                data == null && st.liveOn -> tr("Enroll during voice changing (recommended): talk at your normal volume for about {0} s; audio is taken straight from the live path", com.taocrypt.micmask.Voiceprint.ENROLL_S)
                data == null -> tr("In a quiet place, talk at your normal volume for about {0} s. Enrolling while voice changing is on gives more accurate scores", com.taocrypt.micmask.Voiceprint.ENROLL_S)
                data.source == com.taocrypt.micmask.Voiceprint.SRC_LIVE -> tr("Enrolled (during voice changing) · {0}", fmt(data.time))
                else -> tr("Enrolled (without voice changing) · {0}. Re-enroll while voice changing is on for more accurate scores", fmt(data.time))
            },
            onClick = {
                if (busy) vm.vpCancelEnroll()
                else if (!vm.hasMicPermission()) { permFor = 1; perm.launch(android.Manifest.permission.RECORD_AUDIO) }
                else vm.vpEnroll { gen++ }
            })
        Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
            Row { Text(tr("Pass threshold"), Modifier.weight(1f), fontSize = 14.sp)
                Text(tr("Pass {0} / lower {1}", "%.2f".format(thr), "%.2f".format(com.taocrypt.micmask.VpDecision.thresholds(thr).second)), color = Summary) }
            Slider(value = thr, onValueChange = { thr = (it * 20).roundToInt() / 20f; vm.setVpThr(thr) }, valueRange = 0.1f..0.7f, steps = 11,
                onValueChangeFinished = { vm.commitAiTune() })
            Text(tr("Similarity (average of the last two) above the pass threshold counts as you; below the lower threshold (pass − 0.07) counts as someone else, and the changed voice is lowered by 20 dB; in between, the previous decision is kept, and your voice keeps passing for 0.7 s after you stop. Lower it if your words get quieted, raise it if other voices leak in. Default {0}", "%.2f".format(com.taocrypt.micmask.SpeakerGate.DEFAULT_THR)), fontSize = 12.sp, color = Summary)
            // after-211: suggest a threshold from the measured similarity of the owner's own speech after enrolment; adopt with one tap; never auto-applied
            if (data != null) VpSuggestRow(vm, st, gen, thr) { thr = it }
        }
        if (data != null && !busy) ArrowPreference(title = tr("Delete voiceprint"), summary = tr("Delete the enrolled voiceprint and turn off the voiceprint gate"),
            onClick = { vm.vpDelete(); setMode(0); gen++ })
    }
    if (mode == 2) {
        ArrowPreference(title = if (fTime == null) tr("Register voiceprint (Alkove)") else tr("Re-register voiceprint (Alkove)"),
            summary = prog ?: if (fTime == null) tr("Optional. Speak continuously for about {0} s at your normal volume somewhere quiet; stops automatically once learned", com.taocrypt.micmask.AlkoveStore.ENROLL_S)
                else tr("Registered · {0}", fmt(fTime)),
            enabled = !st.liveOn,
            onClick = {
                if (busy) vm.vpCancelEnroll()
                else if (!vm.hasMicPermission()) { permFor = 2; perm.launch(android.Manifest.permission.RECORD_AUDIO) }
                else vm.focusEnroll { gen++ }
            })
        if (st.liveOn) Text(tr("Can't enroll while voice changing is on; stop it first"), Modifier.padding(horizontal = 16.dp), fontSize = 12.sp, color = Summary)
        if (fTime != null && !busy) ArrowPreference(title = tr("Delete voiceprint (Alkove)"), summary = tr("After deleting, runs on the closest voice"),
            onClick = { vm.focusDelete(); gen++ })
    }
}

/** Suggested voiceprint-gate threshold (after-211): while voice changing, poll the injection process every 5 s for the similarity of the owner's enrolled speech; once enough samples accumulate, show the suggested value and "Adopt" */
@Composable
private fun VpSuggestRow(vm: MainViewModel, st: UiState, gen: Int, thr: Float, apply: (Float) -> Unit) {
    var sug by remember(gen) { mutableStateOf(vm.vpSuggestion(refresh = false)) }
    LaunchedEffect(gen, st.liveOn) {
        while (st.liveOn) {
            sug = withContext(Dispatchers.IO) { vm.vpSuggestion(refresh = true) }
            kotlinx.coroutines.delay(5000)
        }
    }
    val s = sug
    Column(Modifier.padding(top = 8.dp)) {
        if (s == null) {
            if (st.liveOn) Text(tr("Suggested threshold: keep the voiceprint gate on and talk normally; a suggestion appears here after {0} similarity scores of your own voice", com.taocrypt.micmask.VpSuggest.MIN_SAMPLES), fontSize = 12.sp, color = Summary)
            return@Column
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(tr("Suggested pass threshold {0}", "%.2f".format(s.thr)), Modifier.weight(1f), fontSize = 14.sp)
            if (kotlin.math.abs(s.thr - thr) >= 0.001f)
                top.yukonga.miuix.kmp.basic.TextButton(tr("Apply"), onClick = { apply(s.thr); vm.vpApplySuggestion(s.thr) })
            else Text(tr("Applied"), color = Summary)
        }
        Text(tr("Based on {0} similarity scores measured while you spoke after enrollment (low percentile {1}, median {2}) minus a margin of {3}, limited to {4}–{5}. Your threshold changes only when you tap \"Apply\". If other people talked a lot during this time, the suggestion will be too low",
            s.n, "%.2f".format(s.low), "%.2f".format(s.median), "%.2f".format(com.taocrypt.micmask.VpSuggest.MARGIN),
            "%.2f".format(com.taocrypt.micmask.VpSuggest.LO), "%.2f".format(com.taocrypt.micmask.VpSuggest.HI)), fontSize = 12.sp, color = Summary)
        if (s.clamp < 0) Text(tr("Your own similarity scores are low and the suggestion hit the lower limit: re-enroll your voiceprint with voice changing on, in the environment you normally use"), fontSize = 12.sp, color = Summary)
    }
}

/** Position of each settings group in the LazyColumn (keep in sync when [settingsPage] adds/removes items) */
private val SETTINGS_INDEX = mapOf("repo" to 3)

private fun LazyListScope.settingsPage(vm: MainViewModel, st: UiState, open: (String) -> Unit) {
    item {
        var f by rememberFold("voice")
        val sum = listOf(if (vm.scopeAuto()) tr("Auto-detect") else tr("Manual, {0} apps", vm.whitelist().size),
            if (st.liveAec) tr("NS on") else tr("NS off"), if (st.liveMonitor) tr("Monitor on") else tr("Monitor off"),
            if (st.liveFloat) tr("Float on") else tr("Float off")).joinToString(" · ")
        Column {
        FoldTitle("voice", tr("Voice changing settings"), sum, f) { f = it }
        FoldContent(!f) { Card(Modifier.fillMaxWidth().padding(PagePad)) {
            val n = vm.whitelist().size
            var auto by remember { mutableStateOf(vm.scopeAuto()) }
            GlassDropdownPreference(items = listOf(tr("Auto-detect"), tr("Manual")), selectedIndex = if (auto) 0 else 1, title = tr("Scope"),
                summary = if (st.liveOn) tr("Can't change while voice changing; stop it first") else if (auto) tr("Any app that starts recording gets the changed voice; no need to pick apps") else tr("Only the target apps selected below"),
                enabled = !st.liveOn, onSelectedIndexChange = { auto = it == 0; vm.setScopeAuto(auto) })
            if (!auto) ArrowPreference(title = tr("Target Apps"), summary = if (st.liveOn) tr("Can't change while voice changing; stop it first") else if (n == 0) tr("None selected, local preview only") else tr("{0} apps selected", n),
                enabled = !st.liveOn, onClick = { if (st.liveOn) vm.toast(tr("Turn off voice changing before changing target apps")) else open("whitelist") })
            var mic by remember(vm.aiResetGen.intValue) { mutableIntStateOf(vm.aiMic()) }
            val micCtx = LocalContext.current
            // phone15: "Bluetooth headset" needs BLUETOOTH_CONNECT (API 31+): request on selection; do not switch if refused
            // 2.1.4-alpha.2 B1: explain once on first selecting "Bluetooth headset" (Bluetooth mic = call mode; video / music become mono)
            var btHint by remember { mutableStateOf(false) }
            val btPerm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
                if (ok) { mic = 3; vm.setAiMic(3); if (!vm.btMicHintSeen()) btHint = true }
                else android.widget.Toast.makeText(micCtx, tr("No Bluetooth permission; cannot use the Bluetooth headset mic"), android.widget.Toast.LENGTH_LONG).show()
            }
            GlassDropdownPreference(items = listOf(tr("Auto"), tr("Phone mic"), tr("Headset mic"), tr("Bluetooth headset")), selectedIndex = mic, title = tr("Input channel"),
                summary = when (mic) {
                    1 -> tr("Always use the phone mic"); 2 -> tr("Use the headset mic, phone mic if none")
                    3 -> tr("Use the Bluetooth headset mic (call quality, ~16 kHz); falls back automatically when disconnected") + vm.btInputNames().let { if (it.isEmpty()) tr(" (not connected)") else " ($it)" } +
                        tr(". The headset stays in call mode meanwhile, so videos / music play in mono at lower quality; the phone mic is recommended")
                    else -> tr("Use the headset mic when connected")
                },
                onSelectedIndexChange = {
                    if (it == 3 && !vm.btConnectGranted()) btPerm.launch(android.Manifest.permission.BLUETOOTH_CONNECT)
                    else { mic = it; vm.setAiMic(it); if (it == 3 && !vm.btMicHintSeen()) btHint = true }
                })
            if (mic == 3) {
                var lazy by remember { mutableStateOf(vm.btLazy()) }
                SwitchPreference(checked = lazy, onCheckedChange = { lazy = it; vm.setBtLazy(it) }, title = tr("Use only when needed"),
                    summary = if (lazy) tr("On: the Bluetooth call link is released 3 s after the target app stops recording, so videos / music return to stereo; when it starts recording, the phone mic fills in and switches to the Bluetooth mic after about 0.5–1.5 s")
                    else tr("Off: the Bluetooth call link is held while voice changing (no phone-mic audio at the start, but videos / music stay mono)"))
            }
            if (btHint) WindowDialog(show = true, title = tr("Bluetooth headset mic"), onDismissRequest = { btHint = false; vm.setBtMicHintSeen() }) {
                Text(tr("When the Bluetooth headset mic is used, the system switches the headset to call mode: videos and music play in mono with clearly lower quality (only about 16 kHz). This is a limit of the Bluetooth call profile, not a MicMask issue."), fontSize = 14.sp)
                Text(tr("Recommended: use the phone mic as input and the headset only for listening. If you must use the Bluetooth mic, turn on \"Use only when needed\" below so the call link is held only while the target app records."), fontSize = 13.sp,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 8.dp))
                TextButton(tr("Use phone mic"), onClick = { btHint = false; vm.setBtMicHintSeen(); mic = 1; vm.setAiMic(1) },
                    modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                TextButton(tr("Got it"), onClick = { btHint = false; vm.setBtMicHintSeen() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
            SwitchPreference(checked = st.liveAec, onCheckedChange = { if (it != st.liveAec) vm.toggleLiveAecAnywhere() }, title = tr("Noise Reduction mode"),
                summary = (if (st.liveAec) tr("On: echo cancellation + noise reduction") else tr("Off: raw microphone, best quality")) + if (st.liveOn) tr(" (switching restarts voice changing)") else "")
            var aecOn by remember { mutableStateOf(vm.aecMode() != 0) }
            SwitchPreference(checked = aecOn, onCheckedChange = { aecOn = it; vm.setAecMode(if (it) 1 else 0) }, title = tr("Echo cancellation"),
                summary = if (aecOn) tr("Experimental, on: removes echo of the monitor / recording preview leaking from the speaker into the mic; bypassed automatically when the call source's system echo canceller is actually active, or when the monitor is off. It cannot remove the other person's voice played by QQ or other apps on the speaker — please use headphones on speaker") else tr("Experimental, off by default. Try it when monitoring through the speaker"))
            SwitchPreference(checked = st.liveMonitor, onCheckedChange = { vm.requestLiveMonitor(it) }, title = tr("Live Monitor"),
                summary = tr("Send the changed voice to your headphones"))
            var cr by remember { mutableStateOf(vm.callRecycle()) }
            SwitchPreference(checked = cr, onCheckedChange = { cr = it; vm.setCallRecycle(it) }, title = tr("Call takeover"),
                summary = tr("Re-take over automatically if the other side hears nothing at call start"))
            var rc by remember { mutableStateOf(vm.recCompat()) }
            SwitchPreference(checked = rc, onCheckedChange = { rc = it; vm.setRecCompat(it) }, title = tr("Compatibility recording"),
                summary = tr("Auto-used if recording fails; on = always"))
            SwitchPreference(checked = st.liveFloat, onCheckedChange = { vm.setLiveFloat(it) }, title = tr("Floating Window"),
                summary = tr("Tap to expand · double-tap to open the app · long-press to close"))
            if (st.liveFloat) FloatLookSettings()
        } }
        }
    }
    item {
        var f by rememberFold("vp")
        var mode by remember { mutableIntStateOf(vm.vpMode()) }
        Column {
            FoldTitle("vp", tr("Voiceprint"), when (mode) { 1 -> tr("Voiceprint gate"); 2 -> tr("Voice focus"); else -> tr("Off") }, f) { f = it }
            FoldContent(!f) { Card(Modifier.fillMaxWidth().padding(PagePad)) { VoiceprintCard(vm, st, mode) { mode = it } } }
        }
    }
    item {
        var f by rememberFold("mode")
        Column {
            FoldTitle("mode", tr("Run mode"), (if (st.privMode) tr("System permission live") else if (st.speakerMode) tr("Normal mode (record & play)") else tr("Shizuku real-time")) +
                (if (st.zygMode && st.zygAvail && st.zygTargets.isNotEmpty()) tr(" · in-process audio") else ""), f) { f = it }
            FoldContent(!f) { PermModeCard(vm, st, open) }
        }
    }
    item {
        var f by rememberFold("repo")
        val flashOn = SettingsJump.flash.value == "repo"
        LaunchedEffect(flashOn) { if (flashOn) f = false }
        Column {
            FoldTitle("repo", tr("Model repository"), tr("{0}/{1} enabled", st.repos.count { it.on }, st.repos.size), f) { f = it }
            FoldContent(!f) { RepoSetting(vm, st) }
        }
    }
    item { SmallTitle(tr("Other")) }
    item {
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            ArrowPreference(title = tr("Appearance"), summary = tr("Light/dark, Monet colors, bottom bar style"), onClick = { open("theme") })
            ArrowPreference(title = tr("Logs"), summary = tr("View, filter and export logs"), onClick = { open("logs") })
            ArrowPreference(title = tr("Audio restore"), summary = tr("Tap if an app loses sound"), onClick = { vm.repairAudio() })
            ArrowPreference(title = tr("Stop injection"), summary = tr("Tap here if the voice changer won't stop"), onClick = { vm.forceStopInjectors() })
            var askReset by remember { mutableStateOf(false) }
            ArrowPreference(title = tr("Reset sources"), summary = tr("Tap if one app stays silent"), onClick = { askReset = true })
            if (askReset) WindowDialog(show = true, title = tr("Reset sources"), onDismissRequest = { askReset = false }) {
                Text(tr("Clears what this phone has learned about recording sources (which apps no source helps, and whether the call source gets taken over); it's re-detected next time you start voice changing. Reset?"), fontSize = 14.sp)
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(tr("Cancel"), onClick = { askReset = false }, modifier = Modifier.weight(1f))
                    TextButton(tr("Reset"), onClick = { askReset = false; vm.clearSwitchRecords() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
            ArrowPreference(title = tr("User guide"), summary = tr("Setup, modes, AI voice changing and FAQ"), onClick = { open("manual") })
            var bw by remember { mutableStateOf(vm.batteryWhitelisted()) }
            ArrowPreference(title = tr("Battery whitelist"), summary = if (bw) tr("Added. It only affects the app process (UI, floating window), not voice-changing inference in the shell injection process") else tr("Not added; tap to add. It only affects the app process (UI, floating window) and has no effect on voice-changing inference in the shell injection process; background stutter is usually not caused by it"),
                onClick = { vm.addBatteryWhitelist { bw = it } })
            BackupRestorePreference(vm, st)
            ArrowPreference(title = tr("About MicMask"), summary = tr("v{0} · Updates, feedback, sponsor", com.taocrypt.micmask.BuildConfig.VERSION_NAME), onClick = { open("about") })
        }
    }
}

@Composable
private fun RepoSetting(vm: MainViewModel, st: UiState) {
    // editing: null = hidden; "" = adding new; otherwise the repo URL being edited
    var editing by remember { mutableStateOf<String?>(null) }
    // Explain once after adding / switching to the official repo (URL containing Taocrypt/MicMask)
    var officialNote by remember { mutableStateOf(false) }
    // User 12-16 23:35: arriving via "Open model-repo settings", flash an outlined highlight only on the "Add repo" button (scroll the button into view first)
    val addBiv = remember { androidx.compose.foundation.relocation.BringIntoViewRequester() }
    val hl = remember { androidx.compose.animation.core.Animatable(0f) }
    val hlColor = MiuixTheme.colorScheme.primary
    val flashOn = SettingsJump.flash.value == "repo"
    // User feedback 12-16 23:56 that the effect was invisible: now wrap the button in an accent-coloured backing + scale pulse (not relying on the button's own drawing); flash is cleared here after playing (no longer timed by the outer layer, which could clear it just as the group expanded)
    val pulse = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(flashOn) {
        if (!flashOn) return@LaunchedEffect
        runCatching { com.taocrypt.micmask.L.i("Settings bar: highlighting Add repo button") }
        kotlinx.coroutines.delay(350)
        runCatching { addBiv.bringIntoView() }
        kotlinx.coroutines.delay(150)
        repeat(3) {
            kotlinx.coroutines.coroutineScope {
                launch { hl.animateTo(1f, androidx.compose.animation.core.tween(260)); hl.animateTo(0.2f, androidx.compose.animation.core.tween(340)) }
                launch { pulse.animateTo(1.06f, androidx.compose.animation.core.tween(260)); pulse.animateTo(1f, androidx.compose.animation.core.tween(340)) }
            }
        }
        hl.animateTo(0f, androidx.compose.animation.core.tween(400))
        SettingsJump.flash.value = ""
    }
    Card(Modifier.fillMaxWidth().padding(PagePad)) {
        Column(Modifier.padding(vertical = 8.dp)) {
            if (st.repos.isEmpty()) Text(tr("No model repositories yet. Repositories are community-maintained; only add ones you trust and have the right to use."),
                Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontSize = 13.sp, color = Summary)
            ReorderList(st.repos, key = { it.url }, onMove = { a, b -> vm.moveRepo(a, b) }) { r, handle, dragging ->
                Row(Modifier.fillMaxWidth()
                    .background(if (dragging) MiuixTheme.colorScheme.surfaceContainerHigh else Color.Transparent)
                    .clickable { editing = r.url }.padding(start = 4.dp, end = 12.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text("⋮⋮", handle.padding(horizontal = 10.dp, vertical = 10.dp), fontSize = 16.sp, color = Summary)
                    Column(Modifier.weight(1f)) {
                        Text(r.label, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis,
                            color = if (r.on) MiuixTheme.colorScheme.onSurface else Summary)
                        if (r.name.isNotBlank()) Text(r.url.substringAfter("://"), fontSize = 12.sp, color = Summary, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Switch(checked = r.on, onCheckedChange = { vm.toggleRepo(r.url, it) })
                }
            }
            Text(tr("Long-press ⋮⋮ until it vibrates, then drag to reorder; higher repositories take priority. Tap one to edit its name or delete it."), Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                fontSize = 12.sp, color = Summary)
            Row(Modifier.padding(horizontal = 16.dp, vertical = 4.dp), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(tr("Refresh all"), onClick = { vm.refreshRepo(com.taocrypt.micmask.repo.RepoRefreshGate.Kind.MANUAL) }, enabled = st.repos.any { it.on } && !st.repoLoading, modifier = Modifier.weight(1f))
                Box(Modifier.weight(1f).bringIntoViewRequester(addBiv)
                    .graphicsLayer { scaleX = pulse.value; scaleY = pulse.value }
                    .clip(RoundedCornerShape(18.dp)).background(hlColor.copy(alpha = 0.45f * hl.value)).padding(3.dp)) {
                    TextButton(tr("Add repository"), onClick = { editing = "" }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
            if (st.repoMsg.isNotBlank()) Text(st.repoMsg, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            // On successful fetch: prominently prompt to view voices in "Model repos" on the AI voice page, with a one-tap jump
            if (!st.repoLoading && st.repoDoneCount > 0) Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 2.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Got {0} voices. See them under \"Model repository\" in Voice → AI Voice", st.repoDoneCount), Modifier.weight(1f),
                    fontSize = 13.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
                Text(tr("View"), Modifier.clip(RoundedCornerShape(8.dp)).clickable { vm.setVoiceTab(0); VoiceJump.go(); PageJump.go(0) }
                    .padding(horizontal = 10.dp, vertical = 6.dp), fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.primary)
            }
        }
    }
    editing?.let { old ->
        val cur = st.repos.firstOrNull { it.url == old }
        var url by remember(old) { mutableStateOf(cur?.url.orEmpty()) }
        var name by remember(old) { mutableStateOf(cur?.name.orEmpty()) }
        // after-211: run the checklist before saving; on errors / irregularities stay in the dialog with a hint, allowing an edited URL or "Add anyway"
        var checking by remember(old) { mutableStateOf(false) }
        var chk by remember(old) { mutableStateOf<com.taocrypt.micmask.repo.ModelRepo.Check?>(null) }
        var chkFor by remember(old) { mutableStateOf("") }
        var fixedFrom by remember(old) { mutableStateOf("") }
        // Clipboard auto-fill hint (clipboard read once, only when adding)
        var clipNote by remember(old) { mutableStateOf("") }
        // Risk confirmation before saving a non-official repo: non-null = this URL is awaiting confirmation
        var riskFor by remember(old) { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        LaunchedEffect(old) {
            if (cur != null) return@LaunchedEffect
            when (val f = vm.repoClipFill()) {
                is com.taocrypt.micmask.repo.RepoShare.Fill.Filled -> { url = f.url; if (f.name.isNotEmpty()) name = f.name; clipNote = tr("Filled in from clipboard") }
                is com.taocrypt.micmask.repo.RepoShare.Fill.Exists -> clipNote = tr("The repository in your clipboard is already added")
                else -> {}
            }
        }
        fun saveAndNote(u: String) {
            vm.saveRepo(cur?.url, u, name)
            if (com.taocrypt.micmask.repo.OfficialRepo.isOfficial(u) && (cur == null || !com.taocrypt.micmask.repo.OfficialRepo.isOfficial(cur.url))) officialNote = true
            editing = null
        }
        // New or changed URL on a non-official repo: confirm the risk before saving
        fun confirmSave(u: String) {
            if (!com.taocrypt.micmask.repo.OfficialRepo.isOfficial(u) && (cur == null || u.trim() != cur.url)) riskFor = u else saveAndNote(u)
        }
        val risk = riskFor
        WindowDialog(show = true, title = if (risk != null) tr("Add unofficial repository") else if (cur == null) tr("Add model repository") else tr("Edit model repository"),
            summary = if (risk != null) null else tr("Repositories are community-maintained; only add ones you trust and have the right to use"),
            onDismissRequest = { if (riskFor != null) riskFor = null else editing = null }) {
            if (risk != null) Column {
                Text(tr("This repo is maintained by a third party and MicMask cannot review its content. It may contain unlicensed or copyrighted voices, or broken or harmful files. Only add repos you trust and have the right to use; you use it at your own risk."),
                    fontSize = 14.sp)
                TextButton(tr("I understand the risk, add it"), onClick = { riskFor = null; saveAndNote(risk) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
                TextButton(tr("Cancel"), onClick = { riskFor = null }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            } else Column {
                TextField(value = name, onValueChange = { name = it.take(20) }, label = tr("Name (optional)"), singleLine = true)
                Spacer(Modifier.height(8.dp))
                TextField(value = url, onValueChange = { url = it; chk = null; fixedFrom = ""; clipNote = "" }, label = tr("Repository URL or models.json link"), singleLine = true)
                if (clipNote.isNotEmpty()) Text(clipNote, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
                if (fixedFrom.isNotEmpty()) Text(tr("Address auto-corrected (was {0})", fixedFrom), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
                if (checking) Text(tr("Checking repository…"), fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
                chk?.let { c ->
                    val red = Color(0xFFE5484D)
                    if (c.error.isNotEmpty()) Text("✕ " + c.error, fontSize = 12.sp, color = red, modifier = Modifier.padding(top = 6.dp))
                    else {
                        Text("✓ " + c.summary, fontSize = 12.sp, color = Summary, modifier = Modifier.padding(top = 6.dp))
                        c.warnings.forEach { Text("⚠ " + it, fontSize = 12.sp, color = Color(0xFFE8A33D), modifier = Modifier.padding(top = 2.dp)) }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (cur != null) TextButton(tr("Delete"), onClick = { vm.removeRepo(old); editing = null }, modifier = Modifier.weight(1f))
                    else TextButton(tr("Cancel"), onClick = { editing = null }, modifier = Modifier.weight(1f))
                    // Current URL already checked and flagged → button becomes "Add anyway"/"Save anyway"; tapping again saves directly
                    val flagged = chk != null && chkFor == url.trim() && (chk!!.error.isNotEmpty() || chk!!.warnings.isNotEmpty())
                    TextButton(if (flagged) (if (cur == null) tr("Add anyway") else tr("Save anyway")) else tr("Save"), onClick = {
                        if (flagged) { confirmSave(url) }
                        // Only the remark name changed; do not re-check
                        else if (cur != null && url.trim() == cur.url) { vm.saveRepo(cur.url, url, name); editing = null }
                        else { checking = true; chk = null
                            // after-211: auto-fix a mistyped scheme, extra spaces, Chinese punctuation, etc. first, and write the fixed URL back into the input
                            val u = com.taocrypt.micmask.repo.ModelRepo.normalizeInput(url)
                            if (u != url.trim()) { fixedFrom = url.trim(); url = u }
                            scope.launch { val c = vm.checkRepo(cur?.url, u); checking = false; chk = c; chkFor = u
                                if (c.error.isEmpty() && c.warnings.isEmpty()) { confirmSave(u) } } }
                    }, enabled = url.isNotBlank() && !checking,
                        modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
                // Share / copy saved repos (using the saved remark name and URL)
                if (cur != null) Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Share"), onClick = { vm.shareRepo(cur) }, modifier = Modifier.weight(1f))
                    TextButton(tr("Copy"), onClick = { vm.copyRepo(cur) }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
    if (officialNote) WindowDialog(show = true, title = tr("About the official model repository"), onDismissRequest = { officialNote = false }) {
        Column {
            listOf(
                tr("Voice models in the official repository are community-maintained and provided for trial only, with no guarantee of voice quality. For better results, import your own voice models."),
                tr("This project does not provide any additional voice models, especially unauthorized or copyrighted ones. If you have a properly licensed voice, you are welcome to contribute it via a PR to the repository, or build your own repository following its conventions."),
                tr("MicMask is completely free and open source. See the repository README for the full disclaimer."),
            ).forEach { Text(it, fontSize = 13.sp, color = Summary, modifier = Modifier.padding(bottom = 8.dp)) }
            TextButton(tr("Got it"), onClick = { officialNote = false }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

@Composable
private fun ThemePage(ui: UiPrefs, vm: MainViewModel) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        SmallTitle(tr("Language"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            GlassDropdownPreference(items = listOf(tr("Follow system"), "简体中文", "English", "Bahasa Indonesia"),
                selectedIndex = com.taocrypt.micmask.I18n.lang.coerceIn(0, 3), title = tr("Interface language"),
                summary = tr("Logs are in English; status messages follow the interface language"),
                onSelectedIndexChange = { v ->
                    if (v != com.taocrypt.micmask.I18n.lang) {
                        com.taocrypt.micmask.I18n.set(ctx, v)
                        com.taocrypt.micmask.LiveService.refresh(ctx)
                        (ctx as? android.app.Activity)?.recreate()
                    }
                })
        }
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            ArrowPreference(title = tr("Re-run first-run guide"), summary = tr("Download essential models again and benchmark to pick the best settings for this device"), onClick = { vm.openEssentialWizard() })
        }
        SmallTitle(tr("Theme"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            GlassDropdownPreference(items = listOf(tr("Follow system"), tr("Light"), tr("Dark")), selectedIndex = ui.mode, title = tr("Light / dark"),
                onSelectedIndexChange = { ui.mode = it; ui.save() })
            SwitchPreference(checked = ui.oled, onCheckedChange = { ui.oled = it; ui.save() }, title = tr("Pure black background"),
                summary = tr("Pure black background in dark mode, saves power on OLED screens"), enabled = ui.mode != 1)
            SwitchPreference(checked = ui.monet, onCheckedChange = { ui.monet = it; ui.save() }, title = tr("Monet colors"),
                summary = tr("Generate a full palette from the wallpaper or the chosen key color"))
            if (ui.monet) GlassDropdownPreference(items = KeyColors.map { it.first }, selectedIndex = ui.key, title = tr("Key color"),
                onSelectedIndexChange = { ui.key = it; ui.save() })
        }
        SmallTitle(tr("Top bar"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            SwitchPreference(checked = ui.topbar, onCheckedChange = { ui.topbar = it; ui.save() }, title = tr("Blurred top bar"),
                summary = if (ChromeCaps.realBlur) tr("Transparent top bar with a progressive blur when content scrolls under it; sub-pages get a round glass back button in the top-left corner")
                else tr("Transparent top bar that fades in a translucent scrim when content scrolls under it (no live blur below Android 12); sub-pages get a round glass back button in the top-left corner"))
        }
        SmallTitle(tr("Bottom bar"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            // uiround2: "soft glow glass" and "liquid glass" merged into one dropdown, dropping the old "Gaussian blur"; without liquid glass, only soft glow glass is selectable
            val liquidOk = ChromeCaps.liquidGlass
            GlassDropdownPreference(items = listOf(tr("Soft glass"), tr("Liquid glass")), selectedIndex = ui.navEff, title = tr("Bottom bar style"),
                summary = if (!liquidOk) tr("This device is below Android 13, so liquid glass isn't available; only soft glass can be used")
                    else if (ui.navEff == ChromeStyle.NAV_LIQUID) tr("Liquid glass: floating bar with lens refraction (default)")
                    else tr("Soft glass: frosted floating bar, works on every Android version"),
                itemEnabled = { it == ChromeStyle.NAV_SOFT || liquidOk },
                onSelectedIndexChange = { ui.nav = it; ui.save() })
        }
        SmallTitle(tr("Side rail"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            SwitchPreference(checked = ui.rail, onCheckedChange = { ui.rail = it; ui.save() }, title = tr("Wide-screen side rail"),
                summary = tr("On wide screens (tablets, unfolded foldables, landscape), use a soft glass side rail on the left instead of the bottom bar"))
        }
        SmallTitle(tr("Shapes"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            SwitchPreference(checked = ui.squircle, onCheckedChange = { ui.squircle = it; ui.save() }, title = tr("Continuous-curvature corners"),
                summary = tr("Cards, buttons, dialogs, dropdown panels and more use continuous-curvature (squircle) corners for smoother transitions; off = regular rounded corners"))
        }
        SmallTitle(tr("Battery saver"))
        Card(Modifier.fillMaxWidth().padding(PagePad)) {
            val ps = com.taocrypt.micmask.ui2.chrome.rememberPowerSave()
            SwitchPreference(checked = ui.saveBlur, onCheckedChange = { ui.saveBlur = it; ui.save() }, title = tr("Turn off blur in battery saver"),
                summary = tr("When system battery saver is on, the top bar blur, bottom bar glass and dropdown panels switch to translucent solid colors") +
                    if (ps) tr(" (battery saver is on now)") else "")
        }
        Text(tr("Fallbacks: liquid glass needs Android 13 or later; older versions can only use soft glass. Soft glass, the blurred top bar and dropdown panels blur in real time on Android 12 and later, and use a translucent background below Android 12. Swipes that start in the system back-gesture area at the left and right edges of the home tabs don't switch tabs."),
            fontSize = 12.sp, color = Summary, modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp).navigationBarsPadding())
    }
}

@Composable
private fun RepoItem(vm: MainViewModel, st: UiState, m: ModelRepo.RModel) {
    val busy = st.dlId == m.id
    val installed = remember(st.liveVoices, m.id, st.dlId) { vm.repoInstalled(m) }
    // Installed but missing some synthesisers (e.g. only the 0.5 s tier): show "Missing N files"; the button completes only the missing ones
    val missing = remember(st.liveVoices, m.id, st.dlId) { vm.repoMissing(m) }
    Column {
    Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(m.name, fontWeight = FontWeight.SemiBold)
                    val meta = listOfNotNull(m.author.takeIf { it.isNotBlank() }?.let { tr("By {0}", it) },
                        if (m.totalSize > 0) "%.0f MB".format(m.totalSize / 1048576f) else null,
                        if (installed && missing > 0) tr("{0} file(s) missing", missing) else if (installed) tr("Installed") else null,
                        // Label the source when there are multiple repos
                        st.repos.takeIf { r -> r.count { it.on } > 1 }?.firstOrNull { it.url == m.repo }?.label).joinToString(" · ")
                    if (meta.isNotEmpty()) Text(meta, fontSize = 12.sp, color = Summary)
                }
                IconButton(onClick = { vm.downloadRepoModel(m, onlyMissing = missing > 0) }, enabled = st.dlId == null && !st.liveOn) {
                    Icon(if (installed && missing == 0) MiuixIcons.Refresh else MiuixIcons.Download,
                        if (missing > 0) tr("Download missing") else if (installed) tr("Re-download") else tr("Download"))
                }
            }
            if (m.desc.isNotBlank()) Text(m.desc, fontSize = 13.sp, color = Summary)
            if (m.license.isNotBlank()) Text(tr("License: {0}", m.license), fontSize = 12.sp, color = Summary)
            RepoPreviewRow(vm, m)
            if (busy) {
                Spacer(Modifier.height(8.dp))
                LinearProgressIndicator(progress = st.dlProgress, modifier = Modifier.padding(end = 8.dp))
                Text("%.0f%%  %s".format(st.dlProgress * 100, st.dlName), fontSize = 12.sp,
                    color = Summary)
            }
        }
    }
    // Promo slot model_download: shown below that voice's card while downloading; auto-collapses when done (busy=false)
    if (busy) BeaconSlotCard("model_download", st.liveOn, Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp))
    }
}


/** Preview button on a voice card: plays the converted version of the selected source (the other clip when missing), showing pitch; shows progress while playing, tap again to stop */
@Composable
private fun RepoPreviewRow(vm: MainViewModel, m: ModelRepo.RModel) {
    val VP = com.taocrypt.micmask.repo.VoicePreview
    val key = VP.pickKey(vm.prevSrc.value, m.preview.keys) ?: return
    val c = m.preview[key] ?: return
    val tok = VP.token(m.id, key)
    val on = vm.prevPlaying.value == tok
    val loading = vm.prevLoading.value == tok
    val primary = MiuixTheme.colorScheme.primary
    val label = (if (key == VP.MALE) tr("Male source {0}", VP.pitchText(c.pitch)) else tr("Female source {0}", VP.pitchText(c.pitch)))
    Row(Modifier.padding(top = 6.dp, end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(when { loading -> tr("Downloading…"); on -> tr("■ Stop"); else -> tr("▶ Preview") }, Modifier.clip(RoundedCornerShape(10.dp))
            .background(if (on) primary else primary.copy(alpha = 0.15f))
            .clickable { vm.toggleVoicePreview(m, key) }.padding(horizontal = 10.dp, vertical = 4.dp),
            fontSize = 12.sp, color = if (on) MiuixTheme.colorScheme.onPrimary else primary)
        Text(label + if (c.duration > 0) " · %.0f s".format(c.duration) else "", Modifier.padding(start = 8.dp).weight(1f), fontSize = 12.sp, color = Summary, maxLines = 1)
    }
    if (on) LinearProgressIndicator(progress = vm.prevProgress.floatValue, modifier = Modifier.padding(top = 6.dp, end = 8.dp))
}

/** Rotary knob: drag up/down to adjust, 270° travel */
@Composable
fun Knob(label: String, value: Float, size: Dp = 64.dp, text: String? = null, reset: Float? = null, onChange: (Float) -> Unit) {
    val track = MiuixTheme.colorScheme.secondaryContainer
    val accent = MiuixTheme.colorScheme.primary
    val body = MiuixTheme.colorScheme.surfaceContainerHigh
    val cur by androidx.compose.runtime.rememberUpdatedState(value)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val start = remember { value }
        val hap = rememberHaptics()
        Canvas(Modifier.size(size).pointerInput(Unit) {
            detectDragGestures { ch, drag -> ch.consume(); val nv = (cur - drag.y / 300f + drag.x / 600f).coerceIn(0f, 1f); hap.onValue(cur, nv, reset ?: start); onChange(nv) }
        }.pointerInput(Unit) { detectTapGestures(onDoubleTap = { hap.edge(); onChange(reset ?: start) }) }) {
            val r = this.size.minDimension / 2
            val sw = r * 0.14f
            drawArc(track, 135f, 270f, false, style = Stroke(sw, cap = StrokeCap.Round),
                topLeft = Offset(sw / 2, sw / 2), size = androidx.compose.ui.geometry.Size(r * 2 - sw, r * 2 - sw))
            drawArc(accent, 135f, 270f * value, false, style = Stroke(sw, cap = StrokeCap.Round),
                topLeft = Offset(sw / 2, sw / 2), size = androidx.compose.ui.geometry.Size(r * 2 - sw, r * 2 - sw))
            drawCircle(body, r * 0.68f)
            val a = ((135f + 270f * value) * PI / 180).toFloat()
            drawLine(accent, center + Offset(cos(a), sin(a)) * (r * 0.25f), center + Offset(cos(a), sin(a)) * (r * 0.6f),
                strokeWidth = sw * 0.7f, cap = StrokeCap.Round)
        }
        Text(label, fontSize = 12.sp)
        Text(text ?: "${(value * 100).roundToInt()}", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}

/** Tuning fader: vertical drag */
@Composable
fun Fader(label: String, value: Float, text: String? = null, reset: Float? = null, onChange: (Float) -> Unit) {
    val track = MiuixTheme.colorScheme.secondaryContainer
    val accent = MiuixTheme.colorScheme.primary
    val cap = MiuixTheme.colorScheme.onSurface
    val cur by androidx.compose.runtime.rememberUpdatedState(value)
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        val start = remember { value }
        val hap = rememberHaptics()
        Canvas(Modifier.width(44.dp).height(180.dp).pointerInput(Unit) {
            detectVerticalDragGestures { ch, dy -> ch.consume(); val nv = (cur - dy / size.height).coerceIn(0f, 1f); hap.onValue(cur, nv, reset ?: start); onChange(nv) }
        }.pointerInput(Unit) { detectTapGestures(onDoubleTap = { hap.edge(); onChange(reset ?: start) }) }) {
            val cx = size.width / 2
            val top = 12f; val bot = size.height - 12f
            drawLine(track, Offset(cx, top), Offset(cx, bot), strokeWidth = 8f, cap = StrokeCap.Round)
            val y = bot - (bot - top) * value
            drawLine(accent, Offset(cx, y), Offset(cx, bot), strokeWidth = 8f, cap = StrokeCap.Round)
            for (i in 0..10) { val ty = top + (bot - top) * i / 10f; drawLine(track, Offset(cx + 10f, ty), Offset(cx + 18f, ty), 2f) }
            drawRoundRect(cap, topLeft = Offset(cx - 18f, y - 10f), size = androidx.compose.ui.geometry.Size(36f, 20f),
                cornerRadius = androidx.compose.ui.geometry.CornerRadius(6f))
        }
        Text(label, fontSize = 12.sp)
        Text(text ?: "${(value * 100).roundToInt()}", fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
    }
}


// ------------------------------------------------------------------ Whitelist selection

/** round5: one row = one app under one user (main space / clone / work profile each get a row); [user] = userId, [kind] see CloneUids.userKind */
private class AppInfo(val pkg: String, val label: String, val icon: ImageBitmap?, val installed: Long, val system: Boolean, val game: Boolean = false,
                      val user: Int = 0, val kind: Int = 0) {
    val key: String get() = com.taocrypt.micmask.inject.TargetSpec.token(pkg, user)
}

/** Row title: no suffix for the main space; clones / work profiles / other users are tagged with the user id */
private fun appRowLabel(a: AppInfo): String = when (a.kind) {
    com.taocrypt.micmask.inject.CloneUids.KIND_MAIN -> a.label
    com.taocrypt.micmask.inject.CloneUids.KIND_CLONE -> tr("{0} (clone {1})", a.label, a.user)
    com.taocrypt.micmask.inject.CloneUids.KIND_WORK -> tr("{0} (work profile {1})", a.label, a.user)
    else -> tr("{0} (user {1})", a.label, a.user)
}

@Composable
private fun WhitelistPage(vm: MainViewModel, zyg: Boolean = false, restart: List<String> = emptyList()) {
    val ctx = LocalContext.current
    val prefs = remember { Prefs.main(ctx) }
    var all by remember { mutableStateOf<List<AppInfo>?>(null) }
    // zyg=true: whitelist for in-process audio feeding (the module's Zygisk part loads only in these apps), kept separate from AudioPolicy target apps
    var sel by remember { mutableStateOf(if (zyg) vm.zygTargets() else vm.whitelist()) }
    var q by remember { mutableStateOf("") }
    // Sort: 0=name (default) 1=install time (new→old); remembered under the new key wlSort2 (the old wlSort's 0/1 meanings were reversed; deprecated)
    var sort by remember { mutableStateOf(prefs.getInt("wlSort2", 0)) }
    var showSys by remember { mutableStateOf(prefs.getBoolean("wlSystem", false)) }
    // Direction: install time defaults new→old, name defaults A→Z; tapping the current item again flips it
    var desc by remember { mutableStateOf(prefs.getBoolean("wlDesc2", sort == 1)) }
    LaunchedEffect(Unit) {
        if (zyg) vm.checkZygRestart()
        all = withContext(Dispatchers.IO) {
            val pm = ctx.packageManager
            val me = com.taocrypt.micmask.inject.MicInjector.myUserId()
            val selPkgs = com.taocrypt.micmask.inject.TargetSpec.pkgs(sel)
            val launch = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
            val launchable = pm.queryIntentActivities(launch, PackageManager.MATCH_ALL).map { it.activityInfo.packageName }.toSet()
            fun row(ai: android.content.pm.ApplicationInfo, pkg: String, installed: Long, user: Int, kind: Int, mainUser: Boolean): AppInfo? {
                if (pkg == ctx.packageName) return null
                // round7 N12: system apps with uid < 10000 (system phone com.android.phone / incallui etc.) cannot be taken over by injection, so they are not listed (selected ones are kept so they can be unselected)
                if (com.taocrypt.micmask.inject.CloneUids.appId(ai.uid) < android.os.Process.FIRST_APPLICATION_UID && pkg !in selPkgs) return null
                // 2.1.4: in-process audio feeding does not list critical system processes (SystemUI, launcher, GMS, phone, Settings…, which the module loader also hard-refuses); selected ones are kept and marked red so they can be unselected
                if (zyg && pkg !in selPkgs && com.taocrypt.micmask.inject.ZygDeny.isCritical(pkg)) return null
                val sysFlag = (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 &&
                    (ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0
                // By default only user apps with a launcher icon are listed (for clones only the system flag is checked); ticking "System apps" lists everything, and selected entries are always kept
                return AppInfo(pkg, ai.loadLabel(pm).toString(),
                    runCatching { ai.loadIcon(pm).toBitmap(96, 96).asImageBitmap() }.getOrNull(),
                    installed, sysFlag || (mainUser && pkg !in launchable),
                    @Suppress("DEPRECATION") (ai.category == android.content.pm.ApplicationInfo.CATEGORY_GAME || (ai.flags and android.content.pm.ApplicationInfo.FLAG_IS_GAME) != 0),
                    user, kind)
            }
            val out = ArrayList<AppInfo>()
            pm.getInstalledPackages(0).forEach { pi -> val ai = pi.applicationInfo ?: return@forEach
                row(ai, pi.packageName, pi.firstInstallTime, me, com.taocrypt.micmask.inject.CloneUids.KIND_MAIN, true)?.let { out += it } }
            // round5: apps under other users (clones / work profiles etc.) each get a row (including apps installed only in a clone, not the main space)
            runCatching { vm.userApps() }.getOrDefault(emptyList()).forEach { u ->
                u.pkgs.forEach { pkg ->
                    val pi = runCatching { pm.getPackageInfo(pkg, PackageManager.MATCH_UNINSTALLED_PACKAGES) }.getOrNull() ?: return@forEach
                    val ai = pi.applicationInfo ?: return@forEach
                    row(ai, pkg, pi.firstInstallTime, u.id, u.kind, false)?.let { out += it }
                }
            }
            // Entries that are selected but no longer found on this device (e.g. a deleted clone): still list them so they can be unselected
            sel.mapNotNull { com.taocrypt.micmask.inject.TargetSpec.parseToken(it) }.filter { e -> e.user != null && out.none { it.pkg == e.pkg && it.user == e.user } }
                .forEach { e -> out += AppInfo(e.pkg, e.pkg, null, 0L, false, false, e.user!!,
                    com.taocrypt.micmask.inject.CloneUids.userKind(e.user!!, me, 0, null, null)) }
            out
        }
    }
    val collator = remember { java.text.Collator.getInstance(java.util.Locale.CHINA) }
    Column(Modifier.fillMaxSize()) {
        // Search and sort are pinned at the top, reserving the blurred top bar's height (the app list scrolls below them)
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        TextField(value = q, onValueChange = { q = it }, label = tr("Search apps"), singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp))
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            val primary = MiuixTheme.colorScheme.primary
            Row(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).background(MiuixTheme.colorScheme.secondaryContainer).padding(3.dp)) {
                listOf(tr("Name"), tr("Install time")).forEachIndexed { i, t ->
                    val on = sort == i
                    val bg by animateColorAsState(if (on) primary else Color.Transparent, label = "wlsort")
                    Box(Modifier.weight(1f).height(34.dp).clip(RoundedCornerShape(10.dp)).background(bg)
                        .clickable {
                            if (on) desc = !desc else { sort = i; desc = i == 1 }
                            prefs.edit().putInt("wlSort2", sort).putBoolean("wlDesc2", desc).apply()
                        },
                        contentAlignment = Alignment.Center) {
                        Text(if (on) t + if (desc) " ↓" else " ↑" else t, fontSize = 13.sp, maxLines = 1, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer)
                    }
                }
            }
            Row(Modifier.padding(start = 12.dp).clip(RoundedCornerShape(10.dp))
                .clickable { showSys = !showSys; prefs.edit().putBoolean("wlSystem", showSys).apply() }.padding(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state = ToggleableState(showSys), onClick = { showSys = !showSys; prefs.edit().putBoolean("wlSystem", showSys).apply() })
                Text(tr("System apps"), fontSize = 13.sp, modifier = Modifier.padding(start = 6.dp))
            }
        }
        val src = all
        if (src == null) Text(tr("Loading app list…"), Modifier.padding(24.dp))
        else {
            val asc: Comparator<AppInfo> = if (sort == 1) compareBy { it.installed }
                else Comparator { x, y -> collator.compare(x.label, y.label) }
            val byOrder = if (desc) asc.reversed() else asc
            // Selected entries first, the rest by the chosen ordering
            val isOn = { a: AppInfo -> com.taocrypt.micmask.inject.TargetSpec.isOn(sel, a.pkg, a.user) }
            // The main-space / clone rows of the same app are kept together (main space first)
            val list = src.filter { (showSys || !it.system || isOn(it)) &&
                    (q.isBlank() || it.label.contains(q, true) || it.pkg.contains(q, true)) }
                .sortedWith(compareBy<AppInfo> { !isOn(it) }.then(byOrder).thenBy { it.pkg }.thenBy { it.kind }.thenBy { it.user })
            val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.CHINA) }
            if (zyg) Text(tr("In-process audio is only loaded into the apps you tick (none by default). Apps already running must be restarted; game anti-cheat may detect code loaded into the process."),
                fontSize = 12.sp, color = Summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
            if (zyg) Text(tr("To avoid boot problems, key system apps (system UI, launchers, Google services, phone, settings and so on) are not listed, and the module never loads into them."),
                fontSize = 12.sp, color = Summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            // round10: after ticking / saving, detect targets already running (started before being whitelisted) → warn that a restart is needed, with a one-tap restart (root am force-stop)
            if (zyg && restart.isNotEmpty()) {
                val names = restart.joinToString(", ") { p -> src.firstOrNull { it.pkg == p && it.kind == com.taocrypt.micmask.inject.CloneUids.KIND_MAIN }?.label ?: src.firstOrNull { it.pkg == p }?.label ?: p }
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Restart these apps for it to take effect: {0}", names), fontSize = 12.sp, color = MiuixTheme.colorScheme.primary, modifier = Modifier.weight(1f))
                    TextButton(tr("Restart all"), onClick = { vm.restartZygTargets() }, modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (src.any { it.kind != com.taocrypt.micmask.inject.CloneUids.KIND_MAIN }) Text(tr("Apps in the main space and in each clone / work profile are listed separately"),
                fontSize = 12.sp, color = Summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))
            Text(tr("{0} apps", list.size) + if (sel.isNotEmpty()) tr(" · {0} selected, pinned on top", list.count(isOn)) else "", fontSize = 12.sp, color = Summary,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
            LazyColumn(Modifier.weight(1f)) {
                items(list, key = { it.key }) { a ->
                    val on = isOn(a)
                    val denied = zyg && com.taocrypt.micmask.inject.ZygDeny.isCritical(a.pkg)
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                        if (a.icon != null) Image(a.icon, null, Modifier.size(40.dp)) else Spacer(Modifier.size(40.dp))
                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                            Text(appRowLabel(a) + (if (a.system) tr(" · System") else "") + (if (zyg && a.game) tr(" · game (anti-cheat risk)") else ""), fontWeight = FontWeight.Medium)
                            if (denied) Text(tr("Key system app: the module will not load here, please untick it"), fontSize = 11.sp, color = Color(0xFFE53935))
                            Text("${a.pkg} · ${fmt.format(java.util.Date(a.installed))}", fontSize = 11.sp, color = Summary, maxLines = 1)
                        }
                        Checkbox(state = ToggleableState(on), onClick = cb@{
                            if (denied && !on) { vm.toast(tr("Key system app: the module will not load here, please untick it")); return@cb }
                            // round5: tick per user; on the first change, expand old plain package names into the per-user entries listed at that time
                            sel = com.taocrypt.micmask.inject.TargetSpec.toggle(sel, a.pkg, a.user, src.filter { it.pkg == a.pkg }.map { it.user })
                            if (zyg) {
                                vm.setZygTargets(sel)
                                // Games: in-process audio feeding loads code into the game's process; anti-cheat may detect it
                                if (!on && a.game) android.widget.Toast.makeText(ctx, tr("{0} is a game: in-process audio loads code into the game process and may be detected by anti-cheat. Use at your own discretion.", a.label), android.widget.Toast.LENGTH_LONG).show()
                                else if (!on) vm.toast(tr("Added; if the app is running, restart it for this to take effect"))
                            } else vm.setWhitelist(sel)
                        })
                    }
                }
            }
        }
    }
}


// ------------------------------------------------------------------ Making sound-effect packs

@Composable
private fun Mim3Page(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    var group by rememberSaveable { mutableStateOf("") }
    var author by rememberSaveable { mutableStateOf("") }
    var desc by rememberSaveable { mutableStateOf("") }
    var alsoImport by rememberSaveable { mutableStateOf(true) }
    val items = remember { androidx.compose.runtime.mutableStateListOf<com.taocrypt.micmask.SoundBoard.PackItem>() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        uris.forEach { u -> if (items.none { it.uri == u }) items += com.taocrypt.micmask.SoundBoard.PackItem(u, com.taocrypt.micmask.SoundBoard.safe(com.taocrypt.micmask.SoundBoard.displayName(ctx, u)), com.taocrypt.micmask.SoundBoard.audioExt(ctx, u)) }
    }
    LazyColumn(Modifier.fillMaxSize()) {
        item { com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer() }
        item { SmallTitle(tr("Pack info")) }
        item {
            Card(Modifier.fillMaxWidth().padding(PagePad)) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextField(value = group, onValueChange = { group = it.take(40) }, label = tr("Group name (shown after import)"), singleLine = true)
                    TextField(value = author, onValueChange = { author = it.take(40) }, label = tr("Creator"), singleLine = true)
                    TextField(value = desc, onValueChange = { desc = it.take(200) }, label = tr("Description (optional)"))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(tr("Also import on this device after packing"), Modifier.weight(1f), fontSize = 14.sp)
                        top.yukonga.miuix.kmp.basic.Switch(checked = alsoImport, onCheckedChange = { alsoImport = it })
                    }
                }
            }
        }
        item {
            Row(Modifier.padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SmallTitle(tr("Sounds: {0}", items.size), Modifier.weight(1f))
                TextButton(tr("Add audio"), onClick = { picker.launch(arrayOf("audio/*")) }, modifier = Modifier.padding(end = 12.dp))
            }
        }
        if (items.isEmpty()) item {
            Text(tr("Tap \"Add audio\" to select multiple mp3 files (ogg/m4a/wav/flac also work); files are packed as-is without transcoding."), Modifier.padding(horizontal = 28.dp, vertical = 4.dp), fontSize = 13.sp, color = Summary)
        }
        items(items.size, key = { items[it].uri.toString() }) { i ->
            val it0 = items[i]
            Card(Modifier.fillMaxWidth().padding(PagePad).padding(bottom = 8.dp)) {
                Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.weight(1f)) {
                        TextField(value = it0.name, onValueChange = { v -> val k = items.indexOfFirst { x -> x.uri == it0.uri }; if (k >= 0) items[k] = it0.copy(name = v.take(40)) },
                            label = tr("Name · .{0}", it0.ext), singleLine = true)
                    }
                    IconButton(onClick = { items.removeAll { x -> x.uri == it0.uri } }) { Icon(MiuixIcons.Delete, tr("Remove")) }
                }
            }
        }
        item {
            Column(Modifier.padding(PagePad).padding(vertical = 12.dp)) {
                TextButton(if (st.sfxBusy.isNotEmpty()) st.sfxBusy else tr("Pack as sound pack"),
                    onClick = { vm.buildMim3(group, author, desc, items.toList(), alsoImport) },
                    enabled = st.sfxBusy.isEmpty() && items.isNotEmpty() && group.isNotBlank(), modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary())
                Text(tr("Saved to Download/MicMask/<group name>.mim3, ready to send to others for import."),
                    Modifier.padding(horizontal = 12.dp, vertical = 8.dp), fontSize = 12.sp, color = Summary)
            }
        }
    }
}


/** Settings "Permission mode": Shizuku (real-time injection) / Normal (speaker playback) card buttons; the bottom description follows the selected mode */
@Composable
private fun PermModeCard(vm: MainViewModel, st: UiState, open: (String) -> Unit) {
    val primary = MiuixTheme.colorScheme.primary
    // After an authorisation change, refreshInjectState updates qqShizuku / speakerMode; use them as the key to re-read
    val permitted = remember(st.qqShizuku, st.speakerMode, st.forceNormal, st.rootMode, st.privMode) { com.taocrypt.micmask.inject.MicInjector.shizukuPermitted() }
    // Without Shizuku authorisation it actually works in normal mode, and the selected state also shows normal mode
    val effNormal = false // fork: normal mode removed
    Card(Modifier.fillMaxWidth().padding(PagePad)) {
        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                // 0=Shizuku 1=ROOT (fork: 2=normal removed)
                // fork: normal mode removed; only Shizuku / ROOT remain
                listOf(0 to tr("Shizuku Mode"), 1 to tr("ROOT mode")).forEach { (mode, name) ->
                    val isNormal = mode == 2
                    // While system-permission mode is active none of the three buttons is selected; tapping any exits system-permission mode (identical to the original logic when st.privMode=false)
                    val sel = !st.privMode && (if (isNormal) effNormal else !effNormal && st.rootMode == (mode == 1))
                    val selMode = !st.privMode && !isNormal && !st.forceNormal && st.rootMode == (mode == 1)
                    val bg by animateColorAsState(if (sel) primary else MiuixTheme.colorScheme.surfaceContainer, label = "perm")
                    val fg = if (sel) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSurface
                    Column(Modifier.weight(1f).clip(RoundedCornerShape(14.dp)).background(bg)
                        .clickable(enabled = !st.liveOn) { if (!sel || (!isNormal && !permitted)) vm.setPermMode(mode) }
                        .padding(vertical = 14.dp, horizontal = 6.dp),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(name, fontWeight = FontWeight.Bold, fontSize = 15.sp, color = fg, maxLines = 1)
                        Text(if (isNormal) tr("No permission needed") else if (selMode && permitted) tr("Authorized") else if (selMode) tr("Not authorized") else tr("Tap to switch"), fontSize = 12.sp, color = fg.copy(alpha = 0.75f))
                    }
                }
            }
            Text(when {
                st.liveOn -> tr("Can't switch while voice changing; stop it first.")
                st.privMode -> tr("System permission mode: MicMask is installed as a privileged system app (Magisk/KernelSU module) and holds the audio routing permission itself, so the injection service runs inside the app with no Shizuku or Root grant needed. For devices whose shell lacks MODIFY_AUDIO_ROUTING. Experimental.")
                effNormal -> tr("Normal Mode: no Shizuku. Voice changing and sounds play through the speaker; AI / Basic Voice work in record-and-play mode (record a line, then play it), and the Virtual Sound Card is unavailable. The other side may hear your real voice.") +
                    if (!st.forceNormal && !permitted) (if (st.rootMode) tr("\nRoot not granted. Tap \"ROOT mode\" above to request again.") else tr("\nShizuku is not authorized; tap \"Shizuku Mode\" above to request it.")) else ""
                st.rootMode -> tr("ROOT mode: no Shizuku needed. The injection service is started with su (dropped to the shell identity) and works the same as Shizuku mode. Experimental, not yet tested on Magisk.")
                else -> tr("Shizuku Mode: sends the changed voice straight into the target app's microphone, with live AI Voice, Basic Voice and Virtual Sound Card.")
            }, fontSize = 12.sp, color = Summary)
        }
        // Shown only when the App has been granted MODIFY_AUDIO_ROUTING (system-permission module flashed)
        if (st.privAvail) GlassDropdownPreference(items = listOf(tr("Off"), tr("On")), selectedIndex = if (st.privMode) 1 else 0, title = tr("System permission mode"),
            summary = if (st.liveOn) tr("Can't change while voice changing; stop it first") else if (st.privMode) tr("On: MicMask holds the audio routing permission itself; no Shizuku / Root needed") else tr("System permission detected; you can turn this on"),
            enabled = !st.liveOn, onSelectedIndexChange = { vm.setPrivMode(it == 1) })
        // In-process audio feeding (the module's Zygisk part): shown only when the module is detected or the user has enabled it before
        if (st.zygAvail || st.zygMode) {
            GlassDropdownPreference(items = listOf(tr("Off"), tr("On")), selectedIndex = if (st.zygMode) 1 else 0, title = tr("In-process audio (module)"),
                summary = when {
                    st.liveOn -> tr("Can't change while voice changing; stop it first")
                    !st.zygAvail -> tr("Unavailable: ") + com.taocrypt.micmask.inject.MicInjector.zygUnavailableWhy()
                    com.taocrypt.micmask.inject.MicInjector.zygModuleMismatch != null -> com.taocrypt.micmask.inject.MicInjector.zygModuleMismatch!!
                    st.zygMode && st.zygTargets.isEmpty() -> tr("On, but no target apps selected yet: AudioPolicy injection is used until you pick some")
                    st.zygMode -> tr("On: the changed voice goes straight into the selected apps' recording reads instead of AudioPolicy injection; falls back automatically when unavailable")
                    else -> tr("Module active, can be turned on")
                },
                enabled = !st.liveOn, onSelectedIndexChange = { vm.setZygMode(it == 1) })
            if (st.zygMode) ArrowPreference(title = tr("In-process audio target apps"),
                summary = if (st.liveOn) tr("Can't change while voice changing; stop it first") else if (st.zygTargets.isEmpty()) tr("None selected (empty by default)")
                    else if (st.zygRestart.isNotEmpty()) tr("{0} apps selected; {1} running and need a restart (open to restart them in one tap)", st.zygTargets.size, st.zygRestart.size)
                    else tr("{0} apps selected; running apps need a restart to take effect", st.zygTargets.size),
                enabled = !st.liveOn, onClick = { if (st.liveOn) vm.toast(tr("Turn off voice changing before changing target apps")) else open("zygtargets") })
        }
        // 2.1.4: module boot-hang self-recovery — shown after the module was auto-downgraded / disabled; opens the recovery dialog
        if (st.moduleMode == "soft" || st.moduleMode == "partial" || st.moduleMode == "hard")
            ArrowPreference(title = tr("Module rescue"), summary = when (st.moduleMode) {
                "hard" -> tr("Module fully disabled (last boot failed). Tap to restore")
                "partial" -> tr("Module partly restored, the other item is still off. Tap to view")
                else -> tr("Last boot failed: the module turned off system permission and in-process audio. Tap to restore")
            }, onClick = { vm.showModuleRescue() })
    }
}

/** alpha.10: prominent warning (red background) about boot hangs from flashing the module on below-Android-13 + Magisk Alpha */
@Composable
internal fun MagiskAlphaWarning(modifier: Modifier = Modifier) {
    val red = androidx.compose.ui.graphics.Color(0xFFE5484D)
    androidx.compose.foundation.layout.Column(modifier.fillMaxWidth()
        .background(red.copy(alpha = 0.12f), androidx.compose.foundation.shape.RoundedCornerShape(12.dp))
        .then(Modifier.border(1.5.dp, red, androidx.compose.foundation.shape.RoundedCornerShape(12.dp))).padding(12.dp)) {
        Text(tr("⚠ High risk: phone may get stuck at boot"), fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.Bold, color = red)
        Text(tr("This phone runs Android below 13 with Magisk Alpha. Nearly all recent reports of phones stuck at boot or in fastboot after flashing the MicMask module come from this combination.\n\nWe recommend switching to official Magisk or KernelSU before flashing. If you must flash it, back up your data first and make sure you know how to recover (hold Volume Down when the vendor logo appears to boot into the root manager's safe mode, then remove the MicMask module in the manager)."),
            fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
    }
}
