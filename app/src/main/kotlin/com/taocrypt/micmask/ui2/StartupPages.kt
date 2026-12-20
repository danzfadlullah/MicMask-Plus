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
 * fork: 启动权限门 —— 未授权 Shizuku（且非 ROOT 可用）时全屏阻断，必须授权才能继续。
 * 取代旧版「无授权自动外放」；配合 Task 4b 删普通模式，这里是唯一的入口守卫。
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
                tr("需要先授权 Shizuku 或 ROOT"),
                fontSize = 22.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
            )
            Text(
                tr("变声要把声音送进其他应用的麦克风，必须先有 Shizuku（或 ROOT）权限。没有授权就没办法继续，授权后即可使用。"),
                Modifier.padding(top = 12.dp),
                fontSize = 14.sp,
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Text(
                tr("步骤：安装并启动 Shizuku（可用无线调试启动），回到这里点「授权 Shizuku」并允许。"),
                Modifier.padding(top = 10.dp),
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
            )
            Spacer(Modifier.height(24.dp))
            TextButton(
                tr("授权 Shizuku"),
                onClick = { vm.requestShizuku() },
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.textButtonColorsPrimary(),
            )
            TextButton(
                tr("重新检查"),
                onClick = { vm.refreshInjectState() },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
            TextButton(
                tr("下载 Shizuku"),
                onClick = {
                    openUrl(ctx, com.taocrypt.micmask.repo.ResourcePage.url(com.taocrypt.micmask.repo.ResourcePage.SHIZUKU))
                },
                modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
            )
        }
    }
}

/**
 * fork: 首次运行向导（全屏页，与主 UI 分离）—— 下载必需模型 → 自动测速并采用最优设置。
 * 模型已齐时直接从测速阶段开始（见 EssentialWizard.initialPhase）。
 * Teks dan aksi dipusatkan agar rapi di layar penuh; aman dari status bar via statusBarsPadding().
 */
@Composable
fun WizardPage(vm: MainViewModel, st: UiState) {
    val bz = BenchLocalizer
    val en = com.taocrypt.micmask.I18n.english
    val id = com.taocrypt.micmask.I18n.indonesian
    val title = when (st.wizardPhase) {
        2 -> tr("正在测速")
        3 -> tr("都设置好了")
        else -> tr("下载必需模型")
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
                            tr("正在下载 {0}", st.dlName),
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
                            tr("模型已就绪，可直接测速"),
                            Modifier.padding(bottom = 8.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Text(
                            if (com.taocrypt.micmask.CpuPin.mediaTek) tr("下载完成后会自动测速（约 3–6 分钟），会依次测试均衡、低延迟和高质量三组设置，测完直接采用你选的那组。")
                            else tr("下载完成后会自动测速（约 1–2 分钟），测完直接采用最优的档位、声码器和线程。"),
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
                            tr("跳过测速（用自动档）"),
                            onClick = { vm.skipWizardBench() },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    3 -> {
                        Text(
                            tr("必需模型已就绪，测速结果已应用。现在可以开始变声了。"),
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
                        if (st.liveBench.isNotEmpty()) Text(
                            bz.localize(st.liveBench, en, id),
                            Modifier.padding(top = 10.dp),
                            fontSize = 13.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        Spacer(Modifier.height(20.dp))
                        Text(
                            tr("选择预设"),
                            fontSize = 15.sp,
                            fontWeight = FontWeight.SemiBold,
                            textAlign = TextAlign.Center,
                        )
                        Row(
                            Modifier.fillMaxWidth().padding(top = 10.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            listOf(
                                0 to tr("均衡"),
                                1 to tr("低延迟"),
                                2 to tr("高质量"),
                            ).forEach { (idx, label) ->
                                val on = st.wizardPreset == idx
                                Box(
                                    Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(10.dp))
                                        .background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                                        .clickable { vm.applyWizardPreset(idx) },
                                    contentAlignment = Alignment.Center,
                                ) {
                                    Text(
                                        label, fontSize = 13.sp, maxLines = 1,
                                        color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer,
                                    )
                                }
                            }
                        }
                        Text(
                            when (st.wizardPreset) {
                                1 -> tr("低延迟预设：自动档位、关闭检索、积压 1.5 块优先压缩静音，怕卡顿和延迟高时选这个")
                                2 -> tr("高质量预设：自动档位、较高检索、积压 3 块保住完整句子，音质优先，延迟略高")
                                else -> tr("均衡预设：自动档位、适中检索与积压处理，兼顾延迟与音质")
                            },
                            Modifier.padding(top = 10.dp),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                        )
                        if (st.wizardPresetSummary.isNotEmpty()) Text(
                            st.wizardPresetSummary,
                            Modifier.padding(top = 8.dp),
                            fontSize = 12.sp,
                            textAlign = TextAlign.Center,
                            color = MiuixTheme.colorScheme.primary,
                        )
                        Spacer(Modifier.height(20.dp))
                        TextButton(
                            tr("完成"),
                            onClick = { vm.finishEssentialWizard() },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                    }
                    else -> {
                        Text(
                            tr("变声功能需要先下载几个基础模型（约 380 MB，建议用 Wi-Fi）。下好后会自动测速，选出最适合这台手机的设置，你不用自己调。"),
                            fontSize = 14.sp,
                            textAlign = TextAlign.Center,
                        )
                        Text(
                            tr("· HuBERT（内容特征）117 MB\n· RMVPE（音调）94 MB\n· ATRI 合成器（实时变声）80 MB\n· 句级合成器 + 检索索引 75 MB"),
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
                            tr("现在下载"),
                            onClick = { vm.downloadEssentialModels() },
                            modifier = Modifier.fillMaxWidth(),
                            colors = ButtonDefaults.textButtonColorsPrimary(),
                        )
                        TextButton(
                            tr("稍后再说"),
                            onClick = { vm.dismissEssentialWizard() },
                            modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                        )
                    }
                }
            }
        }
    }
}
