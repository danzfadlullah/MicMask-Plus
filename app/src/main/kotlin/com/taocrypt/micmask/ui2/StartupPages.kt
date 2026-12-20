package com.taocrypt.micmask.ui2

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.BenchLocalizer
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.tr
import com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme

/**
 * fork: 启动权限门 —— 未授权 Shizuku（且非 ROOT 可用）时全屏阻断，必须授权才能继续。
 * 取代旧版「无授权自动外放」；配合 Task 4b 删普通模式，这里是唯一的入口守卫。
 */
@Composable
fun PermGatePage(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
        ChromeTopSpacer()
        Text(tr("需要先授权 Shizuku 或 ROOT"), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Text(
            tr("变声要把声音送进其他应用的麦克风，必须先有 Shizuku（或 ROOT）权限。没有授权就没办法继续，授权后即可使用。"),
            Modifier.padding(top = 12.dp), fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        Text(
            tr("步骤：安装并启动 Shizuku（可用无线调试启动），回到这里点「授权 Shizuku」并允许。"),
            Modifier.padding(top = 10.dp), fontSize = 14.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
        )
        top.yukonga.miuix.kmp.basic.TextButton(
            tr("授权 Shizuku"), onClick = { vm.requestShizuku() },
            modifier = Modifier.fillMaxWidth().padding(top = 16.dp),
            colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary()
        )
        top.yukonga.miuix.kmp.basic.TextButton(
            tr("重新检查"), onClick = { vm.refreshInjectState() },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
        top.yukonga.miuix.kmp.basic.TextButton(
            tr("下载 Shizuku"), onClick = {
                openUrl(ctx, com.taocrypt.micmask.repo.ResourcePage.url(com.taocrypt.micmask.repo.ResourcePage.SHIZUKU))
            },
            modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
        )
    }
}

/**
 * fork: 首次运行向导（全屏页，与主 UI 分离）—— 下载必需模型 → 自动测速并采用最优设置。
 * 模型已齐时直接从测速阶段开始（见 EssentialWizard.initialPhase）。
 */
@Composable
fun WizardPage(vm: MainViewModel, st: UiState) {
    val bz = BenchLocalizer
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)
    ) {
        ChromeTopSpacer()
        Text(tr("下载必需模型"), fontSize = 20.sp, fontWeight = FontWeight.SemiBold)
        Column(Modifier.padding(top = 14.dp)) {
            when (st.wizardPhase) {
                1 -> {
                    Text(tr("正在下载 {0}", st.dlName), fontSize = 14.sp)
                    LinearProgressIndicator(progress = st.dlProgress, modifier = Modifier.fillMaxWidth().padding(top = 10.dp))
                }
                2 -> {
                    LaunchedEffect(st.wizardPhase) { vm.startWizardBenchIfNeeded() }
                    if (st.wizardModelsReady) Text(
                        tr("模型已就绪，可直接测速"),
                        Modifier.padding(bottom = 6.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    Text(tr("下载完成后会自动测速（约 1–2 分钟），测完直接采用最优的档位、声码器和线程。"), fontSize = 14.sp)
                    Text(
                        bz.localize(st.liveMsg, com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian),
                        Modifier.padding(top = 8.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("跳过测速（用自动档）"), onClick = { vm.skipWizardBench() },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
                3 -> {
                    Text(tr("都设置好了"), fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
                    Text(tr("必需模型已就绪，测速结果已应用。现在可以开始变声了。"), Modifier.padding(top = 8.dp), fontSize = 14.sp)
                    if (st.wizardError.isNotEmpty()) Text(
                        st.wizardError, Modifier.padding(top = 8.dp), fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.error
                    )
                    if (st.liveBench.isNotEmpty()) Text(
                        bz.localize(st.liveBench, com.taocrypt.micmask.I18n.english, com.taocrypt.micmask.I18n.indonesian),
                        Modifier.padding(top = 8.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("完成"), onClick = { vm.finishEssentialWizard() },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary()
                    )
                }
                else -> {
                    Text(tr("变声功能需要先下载几个基础模型（约 380 MB，建议用 Wi-Fi）。下好后会自动测速，选出最适合这台手机的设置，你不用自己调。"), fontSize = 14.sp)
                    Text(
                        tr("· HuBERT（内容特征）117 MB\n· RMVPE（音调）94 MB\n· ATRI 合成器（实时变声）80 MB\n· 句级合成器 + 检索索引 75 MB"),
                        Modifier.padding(top = 8.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary
                    )
                    if (st.wizardError.isNotEmpty()) Text(
                        st.wizardError, Modifier.padding(top = 8.dp), fontSize = 13.sp,
                        color = MiuixTheme.colorScheme.error
                    )
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("现在下载"), onClick = { vm.downloadEssentialModels() },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary()
                    )
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("稍后再说"), onClick = { vm.dismissEssentialWizard() },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
            }
        }
    }
}
