package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.ui2.chrome.FoldContent
import com.taocrypt.micmask.tr

import com.taocrypt.micmask.ModelStore
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.heightIn
import androidx.compose.ui.state.ToggleableState
import top.yukonga.miuix.kmp.basic.Checkbox
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.io.File
import kotlin.math.roundToInt

/**
 * File voice conversion (sentence-level, migrated from the original feature): choose audio or record → whole-segment RVC conversion (supports timbre retrieval, silent-segment protection) → preview / set as pending send.
 * Uses the sentence-level trio (hubert + rmvpe + net_g), not a real-time streaming model.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun FilePage(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    val clip = remember { ClipPlayer() }
    DisposableEffect(Unit) { onDispose { clip.stop() } }
    LaunchedEffect(Unit) { vm.refreshModels(); if (!vm.state.value.modelsReady) vm.refreshRepo() }
    val impPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.importRecordings(uris) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            runCatching { ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
            vm.pickAudio(uri)
        }
    }
    var modelNoPick by remember { mutableStateOf(false) }
    val modelPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { if (it.isNotEmpty()) vm.importModelFiles(it) else modelNoPick = true }
    if (modelNoPick) NoPickDialog(tr("No model to import?"), com.taocrypt.micmask.repo.ResourcePage.RVC_VOICE) { modelNoPick = false }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.startRecording() else Toast.makeText(ctx, tr("No microphone permission, can't record"), Toast.LENGTH_LONG).show()
    }
    var recList by remember { mutableStateOf<List<File>?>(null) }
    var resList by remember { mutableStateOf<List<File>?>(null) }
    var expOpen by remember { mutableStateOf<File?>(null) }
    var delFileOpen by remember { mutableStateOf(false) }
    val wave by vm.srcWave.collectAsState()

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        // ---- Model ----
        SmallTitle(tr("Sentence model"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            st.modelItems.filterNot { it.name in ModelStore.DEFAULT_VOICE_NETG }.forEach { m ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(m.name + if (m.required) "" else tr(" (optional)"), fontSize = 14.sp)
                        Text(if (m.present) "%.1f MB".format(m.sizeBytes / 1048576.0) else tr("Missing"), fontSize = 12.sp,
                            color = if (m.present) Dim else Color(0xFFE5484D))
                    }
                }
            }
            ArrowPreference(title = when { st.loadingEngine -> tr("Loading…"); st.engineLoaded -> tr("Unload model"); else -> tr("Loading model") },
                summary = if (st.engineLoaded) tr("In memory, tap to free it") else if (st.modelsReady) tr("Stays in memory once loaded") else tr("Missing models, import first"),
                onClick = { if (st.engineLoaded) vm.unloadEngine() else if (st.modelsReady && !st.loadingEngine) vm.loadEngine() })
            ArrowPreference(title = if (st.importing) tr("Importing {0}/{1}", st.importDone, st.importTotal) else tr("Import models from phone"),
                summary = tr("zip or .onnx / .bin"), onClick = { if (!st.importing) modelPicker.launch(arrayOf("*/*")) })
            val delBytes = remember(st.modelItems) { vm.fileModelBytes() }
            if (delBytes > 0) ArrowPreference(title = tr("Delete file conversion models"),
                summary = tr("Synthesizer + index, about {0} MB; feature/pitch models shared with live mode are kept", "%.0f".format(delBytes / 1048576.0)),
                onClick = { delFileOpen = true })
            val idxMissing = st.modelItems.any { it.name == ModelStore.INDEX && !it.present }
            if (!st.modelsReady || idxMissing || st.dlId == "file") {
                val dl = st.dlId == "file"
                ArrowPreference(title = if (dl) tr("Downloading {0}%", (st.dlProgress * 100).toInt()) else tr("Download sentence model"),
                    summary = if (dl) st.dlName.ifBlank { tr("Preparing…") } else tr("About 75 MB (synthesizer + retrieval index); missing base files are downloaded too"),
                    onClick = { if (st.dlId == null) vm.downloadFileModel() })
            }
            if (st.engineLog.isNotBlank()) Text(st.engineLog, Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontSize = 11.sp, color = Dim)
        }
        // Promo slot model_download: shown below the model card while a sentence-level/basic model is downloading, collapses automatically when the download ends
        if (st.dlId == "file") BeaconSlotCard("model_download", st.liveOn, Modifier.fillMaxWidth().padding(Pad2).padding(top = 12.dp))

        // ---- Input ----
        SmallTitle(tr("Input"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            Column(Modifier.padding(16.dp)) {
                if (st.srcLoading != null) {
                    // Reading/decoding: large files take a few seconds, shown here otherwise it looks unresponsive
                    Text(st.srcLoading, fontWeight = FontWeight.Medium, maxLines = 1)
                    Text(if (st.stage == tr("Importing audio")) tr("Importing to recording history…") else tr("Reading and decoding; long audio takes a few seconds…"), fontSize = 12.sp, color = Dim)
                    Spacer(Modifier.height(8.dp))
                    if (st.stage == tr("Importing audio")) LinearProgressIndicator(progress = st.progress) else LinearProgressIndicator()
                } else {
                Text(st.srcName ?: tr("Not selected"), fontWeight = FontWeight.Medium)
                Text(st.srcInfo ?: tr("wav / mp3 / m4a / flac / ogg, up to {0} min, or record one", MainViewModel.MAX_FILE_SEC / 60), fontSize = 12.sp, color = Dim)
                wave?.takeIf { it.isNotEmpty() && st.srcName != null }?.let { WaveThumb(it) }
                }
                Spacer(Modifier.height(10.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(if (st.srcName == null) tr("Choose audio") else tr("Change"), onClick = { picker.launch(arrayOf("audio/*")) },
                        enabled = !st.busy && !st.recording, modifier = Modifier.weight(1f))
                    TextButton(if (st.recording) tr("Stop recording") else tr("Record"), onClick = {
                        when { st.recording -> vm.stopRecording(); vm.hasMicPermission() -> vm.startRecording()
                            else -> perm.launch(android.Manifest.permission.RECORD_AUDIO) }
                    }, enabled = !st.busy, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
                // round5: floating-window recording (reuses the quick-recording floating window: record microphone / other apps audio), returns here as the file to convert when done
                Spacer(Modifier.height(8.dp))
                QuickRecButton(vm, com.taocrypt.micmask.QuickRec.TARGET_FILE, Modifier.fillMaxWidth(), enabled = !st.busy && !st.recording, live = st.liveOn)
                if (st.recording) {
                    Spacer(Modifier.height(10.dp))
                    Text(tr("Recording %02d:%02d · %.1f kHz").format(st.recElapsedMs / 60000, st.recElapsedMs / 1000 % 60, st.recSampleRate / 1000f), fontSize = 13.sp)
                    LevelMeter(st.recLevel)
                    Text(when { st.recLevel > 0.95f -> tr("Too loud, may clip"); st.recLevel < 0.12f -> tr("Too quiet, move closer"); else -> tr("Level OK") },
                        fontSize = 12.sp, color = Dim)
                }
                if (!st.recording && st.recFile != null) {
                    Spacer(Modifier.height(6.dp))
                    TextButton(if (clip.isPlaying("rec")) tr("Stop") else tr("Play recording %.1f s").format(st.recSeconds),
                        onClick = { clip.toggle(ctx, "rec", st.recFile!!) }, modifier = Modifier.fillMaxWidth())
                }
            }
            if (st.recCount > 0) ArrowPreference(title = tr("Recording history"), summary = tr("{0} items", st.recCount), onClick = { recList = vm.listRecordings() })
            ArrowPreference(title = tr("Import to recording history"), summary = tr("Pick audio with the file picker, multiple allowed"), onClick = { impPicker.launch(arrayOf("audio/*")) })
        }

        // ---- Parameters ----
        SmallTitle(tr("Parameters"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            // Round 6: ±24 semitones, precision 0.1; tap the value to enter it directly
            var pitchInput by remember { mutableStateOf(false) }
            LabeledSlider(tr("Pitch shift"), tr("{0} semitones", fmtSigned(st.pitchShift)), tr("Male to female is usually +8 ~ +12"), st.pitchShift, -24f..24f, onValueClick = { pitchInput = true }) { vm.setPitch(snapTo(it, 0.1f)) }
            if (pitchInput) NumberInputDialog(tr("Pitch shift"), tr("semitones"), st.pitchShift, -24f, 24f, 0.1f, { pitchInput = false }) { vm.setPitch(it) }
            if (kotlin.math.abs(st.pitchShift) > 12f) Text(tr("Beyond ±12 semitones: pitch is outside the usual model range and may sound distorted or thin"), fontSize = 12.sp, color = MiuixTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 16.dp))
            SwitchPreference(checked = st.useIndex, onCheckedChange = { vm.setUseIndex(it) }, title = tr("Timbre retrieval"),
                summary = tr("Closer to the target voice, a bit slower; needs the index file"))
            if (st.useIndex) LabeledSlider(tr("Retrieval mix ratio"), "%.2f".format(st.indexRate), null, st.indexRate, 0f..1f) { vm.setIndexRate(it) }
            LabeledSlider(tr("Unvoiced protection"), "%.2f".format(st.protect), tr("Lower is closer to the retrieved timbre; too low may add noise in silent parts. Default 0.33"), st.protect, 0f..0.5f) { vm.setProtect(it) }
        }
        // ---- Advanced parameters (same style as the text-to-speech page: switch expands, off by default) ----
        var advOpen by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
        SmallTitle(tr("Advanced parameters"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            SwitchPreference(checked = advOpen, onCheckedChange = { advOpen = it }, title = tr("Show advanced parameters"),
                summary = tr("Speaker ID / chunk overlap / inference threads; keep defaults if unsure"))
            FoldContent(advOpen) {
                LabeledSlider(tr("Speaker ID"), "${st.sid}", tr("Keep 0 for single-speaker models"), st.sid.toFloat(), 0f..108f, 107) { vm.setSid(it.roundToInt()) }
                LabeledSlider(tr("Chunk overlap"), tr("{0} frames", st.overlap), tr("How smoothly long audio chunks are stitched"), st.overlap.toFloat(), 0f..256f, 15) { vm.setOverlap(it.roundToInt()) }
                LabeledSlider(tr("Inference threads"), if (st.threads == 0) tr("Auto") else "${st.threads}", tr("{0} cores on this device, 0 = auto; reload after changing", Runtime.getRuntime().availableProcessors()),
                    st.threads.toFloat(), 0f..8f, 7) { vm.setThreads(it.roundToInt()) }
            }
        }
        Text(tr("Reset parameters"), Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(10.dp))
            .clickable { vm.resetFileParams() }.padding(vertical = 6.dp, horizontal = 4.dp),
            fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)

        // ---- Conversion ----
        Spacer(Modifier.height(16.dp))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            Column(Modifier.padding(16.dp)) {
                TextButton(when { st.recording -> tr("Stop recording first"); st.srcLoading != null -> tr("Reading audio…"); st.busy -> tr("Converting…"); !st.engineLoaded -> tr("Load the model first"); st.srcName == null -> tr("Choose audio or record first"); else -> tr("Start Voice Changing") },
                    onClick = { vm.convert() }, enabled = st.srcName != null && st.engineLoaded && !st.busy && !st.recording,
                    modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
                if (st.busy && st.srcLoading == null) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = st.progress)
                    Text("${st.stage}  ${(st.progress * 100).roundToInt()}%", fontSize = 12.sp, color = Dim)
                    if (st.fileVcStarted) TextButton(tr("Cancel conversion"), onClick = { vm.cancelFileVc() }, modifier = Modifier.fillMaxWidth())
                }
            }
        }

        // ---- Result ----
        var addOpen by remember { mutableStateOf(false) }
        st.resultFile?.let { rf ->
            SmallTitle(tr("Result"))
            Card(Modifier.fillMaxWidth().padding(Pad2)) {
                Column(Modifier.padding(16.dp)) {
                    Text(tr("Length %.1f s · took %.1f s").format(st.resultSeconds, st.elapsedMs / 1000.0), fontWeight = FontWeight.Medium)
                    Text(st.resultDisplay ?: rf.name, fontSize = 11.sp, color = Dim)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(if (clip.isPlaying("res")) tr("Stop") else tr("Preview"), onClick = { clip.toggle(ctx, "res", rf) }, modifier = Modifier.weight(1f))
                        TextButton(tr("Export"), onClick = { expOpen = rf }, modifier = Modifier.weight(1f))
                        TextButton(tr("Add to Sound Pack"), onClick = { addOpen = true }, modifier = Modifier.weight(1f))
                        TextButton(if (st.speakerMode) tr("Set as pending") else tr("Send to mic"), onClick = { clip.stop(); vm.sendOrArm(rf) }, modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                    if (st.speakerMode) Text(tr("Shizuku not authorized: after setting as pending, play it via the floating ball on the Voice Changing page"), fontSize = 11.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))
                    if (addOpen) {
                        val groups = remember { vm.fxGroups() }
                        var g by remember { mutableStateOf(groups.firstOrNull { it != com.taocrypt.micmask.SoundBoard.PACK_FX } ?: tr("My sounds")) }
                        var nm by remember(rf) { mutableStateOf(rf.nameWithoutExtension.substringBefore("_micmask_").take(40)) }
                        WindowDialog(show = true, title = tr("Add to Sound Pack"), onDismissRequest = { addOpen = false }) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                if (groups.isNotEmpty()) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    groups.forEach { x ->
                                        val label = if (x == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else x
                                        TextButton(label, onClick = { g = x }, colors = if (g == x) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors())
                                    }
                                }
                                top.yukonga.miuix.kmp.basic.TextField(value = if (g == com.taocrypt.micmask.SoundBoard.PACK_FX) tr("Preset SFX") else g,
                                    onValueChange = { g = it.take(40) }, label = tr("Group name (enter a new name to create a group)"), singleLine = true)
                                top.yukonga.miuix.kmp.basic.TextField(value = nm, onValueChange = { nm = it.take(40) }, label = tr("Sound name"), singleLine = true)
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    TextButton(tr("Cancel"), onClick = { addOpen = false }, modifier = Modifier.weight(1f))
                                    TextButton(tr("Add"), onClick = {
                                        vm.addFileToGroup(rf, if (g == tr("Preset SFX")) com.taocrypt.micmask.SoundBoard.PACK_FX else g, nm); addOpen = false
                                    }, enabled = g.isNotBlank(), modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                                }
                            }
                        }
                    }
                }
            }
        }

        // alpha91: shown as soon as voice conversion starts (kept through conversion and after completion; BeaconHub picks once per position per launch)
        if (st.fileVcStarted || st.resultFile != null) BeaconSlotCard("file_result", st.liveOn, Modifier.fillMaxWidth().padding(Pad2).padding(top = 12.dp))

        val resCount = remember(st.resultFile, resList) { vm.listResults().size }
        if (resCount > 0) Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp)) {
            ArrowPreference(title = tr("Past results"), summary = tr("{0} items, keeps the latest {1}", resCount, MainViewModel.MAX_RESULTS), onClick = { resList = vm.listResults() })
        }
    }

    if (delFileOpen) {
        WindowDialog(show = true, title = tr("Delete file conversion models"), summary = tr("File conversion won't work until you download or import the models again."), onDismissRequest = { delFileOpen = false }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Cancel"), onClick = { delFileOpen = false }, modifier = Modifier.weight(1f))
                TextButton(tr("Delete"), onClick = { clip.stop(); vm.deleteFileModels(); delFileOpen = false }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }

    expOpen?.let { f ->
        WindowDialog(show = true, title = tr("Export"), summary = tr("Save to Music/MicMask, or share directly"), onDismissRequest = { expOpen = null }) {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("WAV (lossless, large)"), onClick = { vm.exportResult(f, m4a = false); expOpen = null }, modifier = Modifier.fillMaxWidth())
                TextButton(tr("M4A (AAC 128 kbps, ~5× smaller)"), onClick = { vm.exportResult(f, m4a = true); expOpen = null }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary())
                TextButton(tr("Share WAV"), onClick = { vm.shareResult(f); expOpen = null }, modifier = Modifier.fillMaxWidth())
                TextButton(tr("Cancel"), onClick = { expOpen = null }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    resList?.let { list ->
        var sel by remember(list) { mutableStateOf(setOf<File>()) }
        var picking by remember(list) { mutableStateOf(false) }
        WindowDialog(show = true, title = tr("Past results"), summary = if (picking) tr("{0} selected", sel.size) else tr("Tap to set as current result, long-press to multi-select"),
            onDismissRequest = { resList = null }) {
            Column {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    list.forEach { f ->
                        val on = f in sel
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (on) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f) else MiuixTheme.colorScheme.secondaryContainer)
                            .combinedClickable(
                                onClick = { if (picking) sel = if (on) sel - f else sel + f else { vm.useResult(f); resList = null } },
                                onLongClick = { picking = true; sel = sel + f })
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(f.nameWithoutExtension.substringBefore("_micmask_").ifBlank { f.nameWithoutExtension }, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text(java.text.SimpleDateFormat("MM-dd HH:mm", java.util.Locale.US).format(java.util.Date(f.lastModified())) + " · " + recInfo(f), fontSize = 12.sp, color = Dim)
                            }
                            if (picking) Checkbox(state = ToggleableState(on), onClick = { sel = if (on) sel - f else sel + f })
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (picking) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(tr("Cancel selection"), onClick = { picking = false; sel = emptySet() }, modifier = Modifier.weight(1f))
                        TextButton(tr("Delete {0}", sel.size), enabled = sel.isNotEmpty(), colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { vm.deleteResults(sel); val left = vm.listResults(); sel = emptySet(); picking = false
                                resList = if (left.isEmpty()) null else left },
                            modifier = Modifier.weight(1f))
                    }
                } else TextButton(tr("Close"), onClick = { resList = null }, modifier = Modifier.fillMaxWidth())
            }
        }
    }

    recList?.let { list ->
        var sel by remember(list) { mutableStateOf(setOf<File>()) }
        var picking by remember(list) { mutableStateOf(false) }
        WindowDialog(show = true, title = tr("Recording history"), summary = if (picking) tr("{0} selected", sel.size) else tr("Tap one to use as input, long-press to multi-select"),
            onDismissRequest = { recList = null }) {
            Column {
                Column(Modifier.heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
                    if (list.isEmpty()) Text(tr("No recordings yet"), color = Dim, modifier = Modifier.padding(vertical = 16.dp))
                    list.forEach { f ->
                        val on = f in sel
                        Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).clip(RoundedCornerShape(14.dp))
                            .background(if (on) MiuixTheme.colorScheme.primary.copy(alpha = 0.12f) else MiuixTheme.colorScheme.secondaryContainer)
                            .combinedClickable(
                                onClick = { if (picking) sel = if (on) sel - f else sel + f else { vm.useRecordingAsInput(f); recList = null } },
                                onLongClick = { picking = true; sel = sel + f })
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(recTitle(f), fontSize = 15.sp, fontWeight = FontWeight.Medium)
                                Text(recInfo(f), fontSize = 12.sp, color = Dim)
                            }
                            if (picking) Checkbox(state = ToggleableState(on), onClick = { sel = if (on) sel - f else sel + f })
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                if (picking) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(if (sel.size == list.size) tr("Select none") else tr("Select all"), onClick = { sel = if (sel.size == list.size) emptySet() else list.toSet() },
                            modifier = Modifier.weight(1f))
                        TextButton(tr("Delete {0}", sel.size), enabled = sel.isNotEmpty(), colors = ButtonDefaults.textButtonColorsPrimary(),
                            onClick = { vm.deleteRecordings(sel); val left = vm.listRecordings(); sel = emptySet(); picking = false
                                recList = if (left.isEmpty()) null else left },
                            modifier = Modifier.weight(1f))
                    }
                    Spacer(Modifier.height(8.dp))
                    TextButton(tr("Cancel selection"), onClick = { picking = false; sel = emptySet() }, modifier = Modifier.fillMaxWidth())
                } else Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Select to delete"), enabled = list.isNotEmpty(), onClick = { picking = true }, modifier = Modifier.weight(1f))
                    TextButton(tr("Close"), onClick = { recList = null }, modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

/** rec_1120_004419.wav → 11-20 00:44:19 */
private fun recTitle(f: File): String =
    Regex("^rec_(\\d{2})(\\d{2})_(\\d{2})(\\d{2})(\\d{2})").find(f.name)?.groupValues?.let { g -> "${g[1]}-${g[2]} ${g[3]}:${g[4]}:${g[5]}" } ?: f.nameWithoutExtension

/** Duration (reads the wav header) + size */
private fun recInfo(f: File): String {
    val sec = runCatching {
        java.io.RandomAccessFile(f, "r").use { r ->
            val h = ByteArray(44); r.readFully(h)
            val bb = java.nio.ByteBuffer.wrap(h).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            val byteRate = bb.getInt(28)
            if (byteRate > 0) (f.length() - 44).toFloat() / byteRate else null
        }
    }.getOrNull()
    val kb = f.length() / 1024f
    val size = if (kb >= 1024) "%.1f MB".format(kb / 1024) else "%.0f KB".format(kb)
    return (if (sec != null) tr("%.1f s · ").format(sec) else "") + size
}

/** Input waveform thumbnail (peak bars) */
@Composable
private fun WaveThumb(w: FloatArray) {
    val c = MiuixTheme.colorScheme.primary
    androidx.compose.foundation.Canvas(Modifier.fillMaxWidth().padding(top = 8.dp).height(40.dp)) {
        val n = w.size; val bw = size.width / n; val mid = size.height / 2
        for (i in 0 until n) {
            val h = maxOf(1f, w[i] * size.height * 0.95f)
            drawRect(c, topLeft = androidx.compose.ui.geometry.Offset(i * bw + bw * 0.15f, mid - h / 2),
                size = androidx.compose.ui.geometry.Size(bw * 0.7f, h))
        }
    }
}

@Composable
private fun LevelMeter(level: Float) {
    val pct = level.coerceIn(0f, 1f)
    val c = when { pct > 0.95f -> Color(0xFFE5484D); pct > 0.78f -> Color(0xFFE5A100); else -> MiuixTheme.colorScheme.primary }
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).height(8.dp).clip(RoundedCornerShape(4.dp)).background(MiuixTheme.colorScheme.secondaryContainer)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(pct.coerceAtLeast(0.02f)).clip(RoundedCornerShape(4.dp)).background(c))
    }
}
