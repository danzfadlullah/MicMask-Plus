package com.taocrypt.micmask.ui2

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.CoverModel
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.tr
import com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer
import androidx.compose.foundation.layout.PaddingValues
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.ceil
import kotlin.math.roundToInt

private val CoverPagePad = PaddingValues(horizontal = 12.dp)

private val CoverSummary @Composable get() = MiuixTheme.colorScheme.onSurfaceVariantSummary

/** fork: song cover page —— import a song → automatically separate vocals → change voice → mix with the accompaniment → export WAV/MP3 */
@Composable
fun CoverPage(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.pickCoverSong(it) }
    }
    val sepModelThere = remember(st.coverStage) { CoverModel.file(ctx).exists() }
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())) {
        ChromeTopSpacer()
        Card(Modifier.fillMaxWidth().padding(CoverPagePad)) {
            Column(Modifier.padding(14.dp)) {
                Text(tr("Choose a song (mp3/wav)"), fontSize = 15.sp, fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
                if (st.coverName.isNotEmpty()) {
                    Text("♪ ${st.coverName} · ${"%.0f".format(st.coverDurationSec)}s", Modifier.padding(top = 6.dp), fontSize = 13.sp, color = CoverSummary)
                }
                if (!sepModelThere) {
                    Text(tr("Separation model not downloaded yet — it downloads automatically when you start"), Modifier.padding(top = 6.dp), fontSize = 13.sp, color = CoverSummary)
                }
                if (st.coverImporting) {
                    Text(tr("Importing song..."), Modifier.padding(top = 8.dp), fontSize = 13.sp, color = CoverSummary)
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
                }
                TextButton(tr("Choose a song"), onClick = { picker.launch(arrayOf("audio/*")) },
                    enabled = !st.coverImporting,
                    modifier = Modifier.fillMaxWidth().padding(top = 10.dp),
                    colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary())
            }
        }
        if (st.coverWarnLow && st.coverEstSec > 0f) {
            Card(Modifier.fillMaxWidth().padding(CoverPagePad)) {
                Text(
                    tr("Estimated ~{0} min — this device may struggle", ceil(st.coverEstSec / 60.0).toInt().toString()),
                    Modifier.padding(14.dp), fontSize = 14.sp, color = MiuixTheme.colorScheme.error
                )
            }
        }
        Card(Modifier.fillMaxWidth().padding(CoverPagePad)) {
            Column(Modifier.padding(14.dp)) {
                Row {
                    Text(tr("Vocal volume"), Modifier.weight(1f), fontSize = 14.sp)
                    Text("%+.0f dB".format(st.coverVocGainDb), fontSize = 14.sp, color = CoverSummary)
                }
                Slider(
                    value = st.coverVocGainDb,
                    onValueChange = { vm.setCoverGains(it.roundToInt().toFloat(), st.coverInstGainDb) },
                    valueRange = -12f..12f,
                )
                Row(Modifier.padding(top = 10.dp)) {
                    Text(tr("Backing volume"), Modifier.weight(1f), fontSize = 14.sp)
                    Text("%+.0f dB".format(st.coverInstGainDb), fontSize = 14.sp, color = CoverSummary)
                }
                Slider(
                    value = st.coverInstGainDb,
                    onValueChange = { vm.setCoverGains(st.coverVocGainDb, it.roundToInt().toFloat()) },
                    valueRange = -12f..12f,
                )
            }
        }
        if (st.coverStage > 0 || st.coverDone) {
            Card(Modifier.fillMaxWidth().padding(CoverPagePad)) {
                Column(Modifier.padding(14.dp)) {
                    Text(tr("Separating vocals"), fontSize = 14.sp)
                    LinearProgressIndicator(progress = st.coverSepProgress, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                    if (st.coverEstSec > 0f) {
                        Text(tr("Estimated total ~{0} s", st.coverEstSec.toInt().toString()), Modifier.padding(top = 6.dp), fontSize = 13.sp, color = CoverSummary)
                    }
                    Text(tr("Converting voice"), Modifier.padding(top = 12.dp), fontSize = 14.sp)
                    LinearProgressIndicator(progress = st.progress, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                    Text(tr("Mixing with the backing track") + if (st.coverDone) " ✓" else "…", Modifier.padding(top = 12.dp), fontSize = 14.sp, color = CoverSummary)
                }
            }
        }
        if (st.coverError.isNotEmpty()) {
            Text(st.coverError, Modifier.padding(CoverPagePad), fontSize = 13.sp, color = MiuixTheme.colorScheme.error)
        }
        Card(Modifier.fillMaxWidth().padding(CoverPagePad)) {
            Column(Modifier.padding(14.dp)) {
                if (st.coverStage == 0 && !st.coverDone) {
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("Start making"),
                        onClick = { vm.startCover() },
                        enabled = st.coverReady && !st.coverImporting,
                        modifier = Modifier.fillMaxWidth(),
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary()
                    )
                } else if (st.coverStage > 0) {
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("Cancel"),
                        onClick = { vm.cancelCover() },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
                if (st.coverDone) {
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("Save MP3"),
                        onClick = { vm.exportCover(true) },
                        modifier = Modifier.fillMaxWidth(),
                        colors = top.yukonga.miuix.kmp.basic.ButtonDefaults.textButtonColorsPrimary()
                    )
                    top.yukonga.miuix.kmp.basic.TextButton(
                        tr("Save WAV (lossless)"),
                        onClick = { vm.exportCover(false) },
                        modifier = Modifier.fillMaxWidth().padding(top = 8.dp)
                    )
                }
            }
        }
    }
}
