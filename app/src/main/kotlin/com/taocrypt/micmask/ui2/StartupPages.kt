package com.taocrypt.micmask.ui2

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.BenchLocalizer
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.tr
import kotlin.math.roundToInt
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * fork: startup permission gate — when Shizuku is not authorised (and ROOT is not usable), block fullscreen until authorised.
 * Replaces the old "play out loud automatically when unauthorised"; with normal mode removed in Task 4b, this is the sole entry guard.
 * Pakai statusBarsPadding() + navigationBarsPadding() karena halaman ini tidak memakai ChromeTopBar.
 */
@Composable
fun PermGatePage(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = 460.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                tr("Authorize Shizuku or ROOT first"),
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                tr("Voice changing sends your voice into other apps' microphones, which requires Shizuku (or ROOT) permission. Nothing can continue until it is granted; once granted you are good to go."),
                Modifier.padding(top = 12.dp),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                tr("Steps: install and start Shizuku (wireless debugging works), then come back here, tap Authorize Shizuku and allow it."),
                Modifier.padding(top = 10.dp),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(24.dp))
            TextButton(
                tr("Authorize Shizuku"),
                onClick = { vm.requestShizuku() },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
            TextButton(
                tr("Check again"),
                onClick = { vm.refreshInjectState() },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
            TextButton(
                tr("Download Shizuku"),
                onClick = {
                    openUrl(ctx, com.taocrypt.micmask.repo.ResourcePage.url(com.taocrypt.micmask.repo.ResourcePage.SHIZUKU))
                },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
    }
}

/**
 * fork: first-run wizard (fullscreen page, separate from the main UI) — download required models → auto-benchmark and adopt the best settings.
 * When all models are already present, start directly at the benchmark phase (see EssentialWizard.initialPhase).
 * Teks dan aksi dipusatkan agar rapi di layar penuh; aman dari status bar via statusBarsPadding().
 */
@Composable
fun WizardPage(vm: MainViewModel, st: UiState) {
    val bz = BenchLocalizer
    val en = com.taocrypt.micmask.I18n.english
    val id = com.taocrypt.micmask.I18n.indonesian
    val title = when (st.wizardPhase) {
        2 -> tr("Benchmarking device")
        3 -> tr("All set")
        else -> tr("Download essential models")
    }
    Column(
        Modifier
            .fillMaxSize()
            .statusBarsPadding()
            .navigationBarsPadding()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 24.dp, vertical = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Column(
            Modifier.fillMaxWidth().widthIn(max = 460.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                title,
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            if (st.wizardDeviceInfo.isNotEmpty()) {
                Text(
                    st.wizardDeviceInfo,
                    Modifier.padding(top = 8.dp),
                    fontSize = 12.sp,
                    textAlign = TextAlign.Center,
                    color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                )
            }
            Column(
                Modifier.fillMaxWidth().padding(top = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                when (st.wizardPhase) {
                    1 -> {
                        Text(
                            tr("Downloading {0}", st.dlName),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                        LinearProgressIndicator(
                            progress = st.dlProgress,
                            modifier = Modifier.fillMaxWidth().padding(top = 14.dp),
                        )
                        Text(
                            "${(st.dlProgress.coerceIn(0f, 1f) * 100f).roundToInt()}%",
                            Modifier.padding(top = 8.dp),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                    }
                    2 -> {
                        LaunchedEffect(st.wizardPhase) { vm.startWizardBenchIfNeeded() }
                        if (st.wizardModelsReady) Text(
                            tr("Models already downloaded, running the benchmark directly"),
                            Modifier.padding(bottom = 8.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            tr("After downloading, the ORT, NEON and NPU vocoder paths are tested automatically (about 1 minute). The recommended path is marked; you choose the rest yourself."),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                        val p = st.wizardBenchProgress
                        if (p >= 0f) {
                            LinearProgressIndicator(
                                progress = p.coerceIn(0f, 1f),
                                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            )
                            val pctText = "${(p.coerceIn(0f, 1f) * 100f).roundToInt()}%"
                            val stageText = st.wizardBenchStage.ifEmpty { bz.localize(st.liveMsg, en, id) }
                            Text(
                                "$pctText · $stageText",
                                Modifier.padding(top = 8.dp),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
                            )
                            Text(
                                st.wizardBenchStage.ifEmpty { bz.localize(st.liveMsg, en, id) },
                                Modifier.padding(top = 8.dp),
                                fontSize = 13.sp,
                                textAlign = TextAlign.Center,
                                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                            )
                        }
                        Spacer(Modifier.height(18.dp))
                        TextButton(
                            tr("Skip test"),
                            onClick = { vm.skipWizardBench() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    3 -> {
                        Text(
                            tr("Essential models are ready. Pick a vocoder path to start voice changing."),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                        if (st.wizardError.isNotEmpty()) Text(
                            st.wizardError,
                            Modifier.padding(top = 10.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(20.dp))
                        Text(
                            tr("Choose a path"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(1, 2, 3).forEach { code ->
                                val name = when (code) { 1 -> "ORT"; 2 -> "NEON"; else -> "NPU" }
                                val ms = when (code) {
                                    1 -> st.wizardPathMsOrt
                                    2 -> st.wizardPathMsNeon
                                    else -> st.wizardPathMsNpu
                                }
                                val on = st.wizardPathChoice == code
                                Box(
                                    Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(10.dp))
                                        .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                                        .clickable(enabled = ms >= 0) { vm.applyWizardPath(code) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        if (ms >= 0) "$name · ${ms}ms" else "$name · ${tr("Unavailable")}",
                                        fontSize = 13.sp, maxLines = 1,
                                        color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                        if (st.wizardRecommendedPath != 0) Text(
                            tr("Recommended: {0}", when (st.wizardRecommendedPath) { 1 -> "ORT"; 2 -> "NEON"; else -> "NPU" }),
                            Modifier.padding(top = 10.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        val anyPath = st.wizardPathMsOrt >= 0 || st.wizardPathMsNeon >= 0 || st.wizardPathMsNpu >= 0
                        if (anyPath && st.wizardPathChoice == 0) Text(
                            tr("Tap one of the paths above first, then press Done. The recommendation is only a suggestion."),
                            Modifier.padding(top = 8.dp),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        if (st.wizardPathNote.isNotEmpty()) Text(
                            st.wizardPathNote,
                            Modifier.padding(top = 8.dp),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(20.dp))
                        TextButton(
                            tr("Done"),
                            onClick = { vm.finishEssentialWizard() },
                            enabled = com.taocrypt.micmask.WizardPathProbe.canFinish(st.wizardPathChoice) { code ->
                                when (code) { 1 -> st.wizardPathMsOrt; 2 -> st.wizardPathMsNeon; else -> st.wizardPathMsNpu }
                            },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }

                    else -> {
                        Text(
                            tr("Voice changing needs a few base models first (~380 MB, Wi-Fi recommended). After downloading, the app auto-benchmarks and picks the best settings for this phone — no manual tweaking needed."),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            tr("· HuBERT (content features) 117 MB\n· RMVPE (pitch) 94 MB\n· ATRI synthesizer (live) 80 MB\n· Sentence synthesizer + index 75 MB"),
                            Modifier.padding(top = 12.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        if (st.wizardError.isNotEmpty()) Text(
                            st.wizardError,
                            Modifier.padding(top = 10.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.error,
                        )
                        Spacer(Modifier.height(20.dp))
                        TextButton(
                            tr("Download now"),
                            onClick = { vm.downloadEssentialModels() },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                        TextButton(
                            tr("Later"),
                            onClick = { vm.dismissEssentialWizard() },
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        )
                    }
                }
            }
        }
    }
}
