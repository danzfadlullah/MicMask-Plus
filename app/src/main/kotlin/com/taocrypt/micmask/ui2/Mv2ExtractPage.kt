package com.taocrypt.micmask.ui2

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.MeanVc2Speaker
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * Voice-changer page "More → Extract voiceprint" (feat/meanvc2 P2): record 5–10 seconds or pick audio → 16 kHz mono, trim leading/trailing silence → speaker encoder produces a 256-dim voiceprint →
 * save it under a name as a voiceprint voice (<voice>_mv2.emb); selecting it in the voice list uses MeanVC2 real-time voice changing.
 * First-use dialog: encoder size (from the repo's hashes.json), CC BY-SA 3.0 attribution, and the "I obtained the voice owner's consent" checkbox must be ticked.
 * Extraction is not allowed while real-time voice changing is running (the encoder uses ~400 MB of memory and competes for CPU).
 */
@Composable
internal fun Mv2ExtractPage(vm: MainViewModel, st: UiState) {
    val stage by vm.mvxStage.collectAsStateWithLifecycle()
    val recMs by vm.mvxRecMs.collectAsStateWithLifecycle()
    val recDb by vm.mvxRecDb.collectAsStateWithLifecycle()
    val result by vm.mvxResult.collectAsStateWithLifecycle()
    val msg by vm.mvxMsg.collectAsStateWithLifecycle()
    val busy = stage != null
    val recording = recMs >= 0
    // Refresh after download / deletion
    val encReady = remember(stage, msg) { vm.mvxEncoderReady() }
    var ask by remember { mutableStateOf(!vm.mvxConsented() || !vm.mvxEncoderReady()) }
    var delAsk by remember { mutableStateOf(false) }
    var mdlDelAsk by remember { mutableStateOf(false) }
    var mdlTick by remember { mutableStateOf(0) }
    val live = st.liveOn
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) vm.mvxRecord() else vm.toast(tr("No microphone permission, can't record"))
    }
    var audioNoPick by remember { mutableStateOf(false) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri -> if (uri != null) vm.mvxPickFile(uri) else audioNoPick = true }
    if (audioNoPick) NoPickDialog(tr("No audio to extract a voice from?"), com.taocrypt.micmask.repo.ResourcePage.MV2_VOICE) { audioNoPick = false }
    // round5: manual import of the MeanVC2 model / speaker encoder (files or zip, multi-select; verified against the built-in size + sha256)
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris -> vm.mv2ImportFiles(uris) }
    /** Manual encoder import: go through the same license / owner-consent dialog first */
    var importAsk by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(top = 12.dp, bottom = 24.dp)) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(tr("Extract voice (MeanVC2, experimental)"), fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(4.dp))
                Text(tr("Record 5–10 s of the voice you want, or pick an audio file (wav / m4a / mp3, etc.). It is converted to 16 kHz mono with leading and trailing silence trimmed; at least 3 s of speech is needed. The voiceprint is saved as a voice; pick it on the voice page to use MeanVC2 for live voice changing. No training needed."),
                    fontSize = 12.sp, color = Dim)
                Text(tr("Only extract your own voice or a voice whose owner has consented. Do not use it to impersonate, defraud or infringe on others."), fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 4.dp))
                if (live) Text(tr("Real-time voice changing is on; stop it before extracting a voice"), fontSize = 13.sp, color = MiuixTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                Spacer(Modifier.height(10.dp))
                if (recording) {
                    Text(tr("Recorded {0} s · level {1} dB", "%.1f".format(recMs / 1000f), "%.0f".format(recDb)), fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = (recMs / (MeanVc2Speaker.REC_MAX_S * 1000f)).coerceIn(0f, 1f))
                    Spacer(Modifier.height(8.dp))
                    val canStop = recMs >= MeanVc2Speaker.REC_MIN_S * 1000
                    TextButton(if (canStop) tr("Stop recording") else tr("Record at least {0} s", MeanVc2Speaker.REC_MIN_S), onClick = { vm.mvxStopRecord() }, enabled = canStop,
                        modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
                } else {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(tr("Choose audio"), onClick = { if (!encReady || !vm.mvxConsented()) ask = true else picker.launch(arrayOf("audio/*")) },
                            enabled = !busy && !live, modifier = Modifier.weight(1f))
                        TextButton(tr("Record"), onClick = {
                            when {
                                !encReady || !vm.mvxConsented() -> ask = true
                                vm.hasMicPermission() -> vm.mvxRecord()
                                else -> perm.launch(android.Manifest.permission.RECORD_AUDIO)
                            }
                        }, enabled = !busy && !live, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                    // P3: floating-window quick recording (switch to another app and record what it is playing), then return automatically to extract
                    QuickRecButton(vm, com.taocrypt.micmask.QuickRec.TARGET_MV2, Modifier.fillMaxWidth().padding(top = 8.dp), enabled = !busy && !live,
                        precheck = { if (!encReady || !vm.mvxConsented()) { ask = true; false } else true })
                }
                if (busy && !recording) {
                    Spacer(Modifier.height(10.dp))
                    Text(stage ?: "", fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator()
                    Text(tr("Cancel"), Modifier.padding(top = 6.dp).clip(RoundedCornerShape(6.dp)).clickable { vm.mvxCancelJob() }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                }
                msg?.let { Text(it, fontSize = 13.sp, color = Dim, modifier = Modifier.padding(top = 8.dp)) }
            }
        }
        result?.let { r ->
            var name by remember(r) { mutableStateOf(tr("Voiceprint {0}", java.text.SimpleDateFormat("MMdd HHmm", java.util.Locale.ROOT).format(java.util.Date()))) }
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp)) {
                Column(Modifier.padding(16.dp)) {
                    Text(tr("Voice extracted"), fontWeight = FontWeight.Medium)
                    Text(tr("Source: {0} · speech {1} s · encoded {2} s", r.src, "%.1f".format(r.voicedMs / 1000f), "%.1f".format(r.usedMs / 1000f)),
                        fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 4.dp))
                    Spacer(Modifier.height(8.dp))
                    TextField(value = name, onValueChange = { name = it.take(40) }, label = tr("Voice name"), singleLine = true, modifier = Modifier.fillMaxWidth())
                    Spacer(Modifier.height(8.dp))
                    // P3 preview: convert the built-in ~6 s male voice with this voiceprint and play it (download the model first if missing); disabled during real-time voice changing
                    val prev by vm.mvxPreview.collectAsStateWithLifecycle()
                    TextButton(when (prev) { 1 -> tr("Generating preview…"); 2 -> tr("Stop preview"); else -> tr("Preview") }, onClick = { vm.mvxPreviewToggle() },
                        enabled = prev != 1 && !live && !busy, modifier = Modifier.fillMaxWidth())
                    if (live) Text(tr("Real-time voice changing is on; stop it to preview"), fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 4.dp))
                    else if (prev == 0) Text(tr("Converts a built-in male clip (about 6 s) with this voice; the first preview downloads the MeanVC2 models"), fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 4.dp))
                    Spacer(Modifier.height(8.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(tr("Start over"), onClick = { vm.mvxDiscard() }, modifier = Modifier.weight(1f))
                        TextButton(tr("Save as voice"), onClick = { vm.mvxSave(name) }, enabled = name.isNotBlank(),
                            modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
        }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(tr("Speaker encoder"), fontWeight = FontWeight.Medium)
                Text(if (encReady) tr("Downloaded ({0} MB). Loaded only while extracting and released right after", vm.mvxEncoderMb()) else tr("Not downloaded: it is downloaded from your added model repository before extracting"),
                    fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 4.dp))
                Text(tr("WavLM-Large + ECAPA-TDNN (Microsoft UniSpeech), CC BY-SA 3.0; ONNX export and int8 quantization by kiarina/MeanVC2-ONNX"),
                    fontSize = 11.sp, color = Dim, modifier = Modifier.padding(top = 2.dp))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (!encReady && !busy) Text(tr("Download speaker encoder"), Modifier.clip(RoundedCornerShape(6.dp)).clickable { ask = true }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                    if (!encReady && !busy && !live) Text(tr("Manual import"), Modifier.clip(RoundedCornerShape(6.dp)).clickable {
                        if (vm.mvxConsented()) importPicker.launch(arrayOf("*/*")) else importAsk = true }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                    if (encReady && !busy) Text(tr("Delete speaker encoder"), Modifier.clip(RoundedCornerShape(6.dp)).clickable { delAsk = true }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                }
            }
        }
        // MeanVC2 real-time bundle (~70 MB): download / delete (with confirmation). Previously under "Settings → Experimental: MeanVC2 benchmark"; moved here after the benchmark was removed
        val prevNow by vm.mvxPreview.collectAsStateWithLifecycle()
        val mdlReady = remember(stage, msg, prevNow, mdlTick) { vm.mv2ModelReady() }
        val mdlSize = remember(stage, msg, prevNow, mdlTick) { com.taocrypt.micmask.SizeFmt.of(vm.mv2ModelBytes()) }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp)) {
            Column(Modifier.padding(16.dp)) {
                Text(tr("MeanVC2 models"), fontWeight = FontWeight.Medium)
                Text(if (mdlReady) tr("Downloaded ({0}). Used for live voice changing and previews with MeanVC2 voices", mdlSize) else tr("Not downloaded: download from your added model repository before live voice changing or previewing with MeanVC2 voices"),
                    fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 4.dp))
                Row(Modifier.padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    if (!mdlReady && !busy) Text(tr("Download MeanVC2 models"), Modifier.clip(RoundedCornerShape(6.dp)).clickable { vm.mv2ModelDownload() }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                    if (!mdlReady && !busy && !live) Text(tr("Manual import"), Modifier.clip(RoundedCornerShape(6.dp)).clickable { importPicker.launch(arrayOf("*/*")) }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                    if (mdlReady && !busy && prevNow != 1) Text(tr("Delete MeanVC2 models"), Modifier.clip(RoundedCornerShape(6.dp)).clickable { mdlDelAsk = true }.padding(vertical = 4.dp),
                        fontSize = 13.sp, color = MiuixTheme.colorScheme.primary)
                }
            }
        }
    }
    if (ask && !busy) Mv2EncoderDialog(vm, encReady, onDismiss = { ask = false })
    if (importAsk && !busy) Mv2EncoderDialog(vm, encReady, onDismiss = { importAsk = false }, onImport = { importPicker.launch(arrayOf("*/*")) })
    // P3: confirm before deleting the encoder (extracting again requires re-downloading ~369 MB)
    if (delAsk) WindowDialog(show = true, title = tr("Delete the speaker encoder?"),
        summary = tr("Extracting a voice afterwards will need to download about {0} MB again. Saved voices are not affected.", vm.mvxEncoderMb().takeIf { it > 0 } ?: 369), onDismissRequest = { delAsk = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(tr("Cancel"), onClick = { delAsk = false }, modifier = Modifier.weight(1f))
            TextButton(tr("Delete"), onClick = { delAsk = false; vm.mvxDeleteEncoder(); vm.mvxDiscard() }, modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
    // Confirm before deleting the MeanVC2 model (after deletion, MeanVC2 voices' real-time changing / preview requires re-downloading)
    if (mdlDelAsk) WindowDialog(show = true, title = tr("Delete MeanVC2 models?"),
        summary = tr("After deleting, you'll need to download them again on this page (about {0}) before live voice changing or previewing with MeanVC2 voices. Saved voices are not affected.", com.taocrypt.micmask.SizeFmt.of(vm.mv2ModelBytes())),
        onDismissRequest = { mdlDelAsk = false }) {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(tr("Cancel"), onClick = { mdlDelAsk = false }, modifier = Modifier.weight(1f))
            TextButton(tr("Delete"), onClick = { mdlDelAsk = false; vm.mv2ModelDelete(); mdlTick++ }, modifier = Modifier.weight(1f),
                colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

/** First-use dialog: actual encoder size (hashes.json), license attribution (per the official repo's meanvc2/NOTICE and speaker/LICENSE), owner-consent checkbox */
@Composable
internal fun Mv2EncoderDialog(vm: MainViewModel, have: Boolean, onDismiss: () -> Unit, onImport: (() -> Unit)? = null) {
    var agree by remember { mutableStateOf(false) }
    var size by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(have) {
        // round5: manual import needs no repository; use the built-in official file size
        if (onImport != null && !have) size = tr("{0} MB ({1} bytes)", "%.0f".format(com.taocrypt.micmask.Mv2Import.SPEAKER.size / 1048576.0), "%,d".format(java.util.Locale.ROOT, com.taocrypt.micmask.Mv2Import.SPEAKER.size))
        else if (have) size = tr("{0} MB (downloaded)", vm.mvxEncoderMb())
        else {
            size = tr("Getting size…")
            vm.mvxSpeakerBytes { b, err ->
                size = if (b != null) tr("{0} MB ({1} bytes)", "%.0f".format(b / 1048576.0), "%,d".format(java.util.Locale.ROOT, b))
                    else tr("Size unknown ({0})", err ?: "?")
            }
        }
    }
    WindowDialog(show = true, title = tr("Extracting a voice needs the speaker encoder"), onDismissRequest = onDismiss) {
        Column {
            Text(if (onImport != null) tr("Manually import the speaker encoder speaker.int8.onnx: {0}. It is checked against the official file's size and sha256 on import, stays on this phone only, is loaded only while extracting and released right after, and can be deleted any time on this page.", size ?: "")
                else tr("The speaker encoder will be downloaded from your added model repository: {0}. It is verified after download, stays on this phone only, is loaded only while extracting and released right after, and can be deleted any time on this page.", size ?: ""), fontSize = 14.sp)
            Spacer(Modifier.height(8.dp))
            Text(tr("License and attribution: this encoder is released under CC BY-SA 3.0 (Creative Commons Attribution-ShareAlike 3.0 Unported), unlike the rest of MicMask. It is the WavLM-Large + ECAPA-TDNN speaker verification model published by Microsoft in microsoft/UniSpeech (wavlm_large_finetune.pth; WavLM-Large © Microsoft Corporation, MIT; WavLM model code from s3prl, Apache-2.0; ECAPA-TDNN code from ASLP-lab/MeanVC2), exported to ONNX and int8-quantized by kiarina in MeanVC2-ONNX (modified); the modified files are also released under CC BY-SA 3.0. No endorsement by the original authors is implied. Full license: https://creativecommons.org/licenses/by-sa/3.0/"),
                fontSize = 12.sp, color = Dim)
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(6.dp)).clickable { agree = !agree }.padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Checkbox(state = ToggleableState(agree), onClick = { agree = !agree })
                Text(tr("I confirm I will only extract my own voice or voices whose owners have consented"), fontSize = 14.sp, modifier = Modifier.padding(start = 8.dp))
            }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(if (onImport != null) tr("Agree and choose file") else if (have) tr("Agree") else tr("Agree and download"),
                    onClick = { if (onImport != null) { vm.mvxConsent(); onDismiss(); onImport() } else { vm.mvxAcceptAndDownload(); onDismiss() } }, enabled = agree,
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}
