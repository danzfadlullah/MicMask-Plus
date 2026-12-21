package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.ui2.chrome.FoldContent
import com.taocrypt.micmask.tr

import android.content.Context
import android.media.MediaPlayer
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.runtime.getValue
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.RefFeatureStore
import com.taocrypt.micmask.TtsLibrary
import com.taocrypt.micmask.UiState
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.Slider
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Delete
import top.yukonga.miuix.kmp.icon.extended.Pause
import top.yukonga.miuix.kmp.icon.extended.Play
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.io.File
import kotlin.math.roundToInt

internal val Pad2 = PaddingValues(horizontal = 12.dp)
internal val Dim @Composable get() = MiuixTheme.colorScheme.onSurfaceVariantSummary

/** Single-instance preview player: only one sound plays at a time */
internal class ClipPlayer {
    var playingKey: String? by mutableStateOf(null)
        private set
    private var mp: MediaPlayer? = null
    fun toggle(ctx: Context, key: String, file: File) {
        if (playingKey == key) { stop(); return }
        stop()
        try {
            val p = MediaPlayer()
            p.setDataSource(file.absolutePath); p.prepare()
            p.setOnCompletionListener { if (playingKey == key) playingKey = null }
            p.start(); mp = p; playingKey = key
        } catch (t: Throwable) {
            Toast.makeText(ctx, tr("Playback failed: {0}", t.message), Toast.LENGTH_SHORT).show()
        }
    }
    fun isPlaying(key: String) = playingKey == key
    fun stop() { runCatching { mp?.release() }; mp = null; playingKey = null }
}

/** Slider with title, value, and description */
@Composable
internal fun LabeledSlider(title: String, value: String, hint: String?, v: Float, range: ClosedFloatingPointRange<Float>,
                           steps: Int = 0, enabled: Boolean = true, onValueClick: (() -> Unit)? = null, onChange: (Float) -> Unit) {
    Column(Modifier.padding(horizontal = 16.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(title, Modifier.weight(1f), fontSize = 15.sp)
            Text(value, fontSize = 13.sp, color = MiuixTheme.colorScheme.primary, modifier = if (onValueClick != null && enabled) Modifier.clickable { onValueClick() } else Modifier)
        }
        if (hint != null) Text(hint, fontSize = 12.sp, color = Dim)
        Spacer(Modifier.height(6.dp))
        Slider(value = v.coerceIn(range.start, range.endInclusive), onValueChange = onChange, valueRange = range, steps = steps, enabled = enabled)
    }
}

/** Text-to-speech (GPT-SoVITS) page */
@Composable
internal fun TtsPage(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    val clip = remember { ClipPlayer() }
    DisposableEffect(Unit) { onDispose { clip.stop() } }
    LaunchedEffect(Unit) { vm.refreshTtsModels(); vm.refreshLibrary(); if (st.repoTtsSize == 0L && st.repoUrl.isNotBlank()) vm.refreshRepo() }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { vm.importTtsFiles(it) }
    var delOpen by remember { mutableStateOf(false) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        // ---- Model status ----
        val dl = st.dlId == "tts"
        if (!st.ttsReady || dl) {
            SmallTitle(tr("Models"))
            Card(Modifier.fillMaxWidth().padding(Pad2)) {
                Column(Modifier.padding(16.dp)) {
                    Text(tr("Synthesis model not ready"), fontWeight = FontWeight.SemiBold)
                    val miss = st.ttsMissing.size + (RefFeatureStore.EMOTIONS.size - st.ttsRefsReady.size)
                    Text(tr("{0} files missing. Download from the model repository in one tap (only missing ones), or import a model zip / files.", miss), fontSize = 13.sp, color = Dim)
                    if (dl) {
                        Spacer(Modifier.height(10.dp))
                        LinearProgressIndicator(progress = st.dlProgress)
                        Text("%.0f%%  %s".format(st.dlProgress * 100, st.dlName), fontSize = 12.sp, color = Dim)
                    }
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(
                            when { dl -> tr("Downloading…"); st.repoTtsSize > 0 -> tr("Download from repository (%.0f MB)").format(st.repoTtsSize / 1048576f); st.repoLoading -> tr("Reading repository…"); else -> tr("Download from repository") },
                            onClick = { vm.downloadTts() }, enabled = st.dlId == null && !st.repoLoading,
                            modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                        TextButton(if (st.importing) tr("Importing {0}…", st.importDone) else tr("Import from phone"), onClick = { picker.launch(arrayOf("*/*")) },
                            enabled = !st.importing && st.dlId == null, modifier = Modifier.weight(1f))
                    }
                }
            }
            // Promo slot model_download: shown below the progress card while the TTS model downloads; auto-collapses when done
            if (dl) BeaconSlotCard("model_download", st.liveOn, Modifier.fillMaxWidth().padding(Pad2).padding(top = 12.dp))
        }

        // ---- Text ----
        SmallTitle(tr("Text to read"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            Column(Modifier.padding(horizontal = 16.dp, vertical = 14.dp)) {
                val onSurface = MiuixTheme.colorScheme.onSurface
                androidx.compose.foundation.text.BasicTextField(
                    value = st.ttsText, onValueChange = { vm.setTtsText(it) },
                    textStyle = androidx.compose.ui.text.TextStyle(fontSize = 16.sp, lineHeight = 24.sp, color = onSurface),
                    cursorBrush = androidx.compose.ui.graphics.SolidColor(MiuixTheme.colorScheme.primary),
                    minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth(),
                    decorationBox = { inner ->
                        Box {
                            if (st.ttsText.isEmpty()) Text(tr("Type the text to read here…"), fontSize = 16.sp, color = Dim)
                            inner()
                        }
                    })
                Row(Modifier.fillMaxWidth().padding(top = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(tr("Chinese only; English and digits are ignored"), Modifier.weight(1f), fontSize = 12.sp, color = Dim)
                    if (st.ttsText.isNotEmpty()) Text(tr("Clear"), Modifier.clip(RoundedCornerShape(10.dp)).clickable { vm.setTtsText("") }
                        .padding(horizontal = 8.dp, vertical = 2.dp), fontSize = 12.sp, color = MiuixTheme.colorScheme.primary)
                    Text(tr("{0} chars", st.ttsText.count { !it.isWhitespace() }), Modifier.padding(start = 8.dp), fontSize = 12.sp, color = Dim)
                }
            }
        }

        // ---- Tone / speed ----
        SmallTitle(tr("Tone"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            Column(Modifier.padding(vertical = 12.dp)) {
                val emos = RefFeatureStore.EMOTIONS
                // Segmented choice: four equal-width cells, no truncation; cells without reference audio are greyed out and unselectable
                val primary = MiuixTheme.colorScheme.primary
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp).clip(RoundedCornerShape(14.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer).padding(3.dp)) {
                    emos.forEach { e ->
                        val ok = e in st.ttsRefsReady
                        val sel = e == st.ttsEmotion
                        val bg by androidx.compose.animation.animateColorAsState(if (sel) primary else Color.Transparent, label = "emo")
                        Box(Modifier.weight(1f).height(38.dp).clip(RoundedCornerShape(11.dp)).background(bg)
                            .clickable(enabled = ok && !sel) { vm.setTtsEmotion(e) }, contentAlignment = Alignment.Center) {
                            Text(RefFeatureStore.LABELS[e]?.let { tr(it) } ?: e, fontSize = 14.sp, maxLines = 1,
                                fontWeight = if (sel) FontWeight.SemiBold else FontWeight.Normal,
                                color = when { sel -> MiuixTheme.colorScheme.onPrimary; ok -> MiuixTheme.colorScheme.onSecondaryContainer; else -> Dim.copy(alpha = 0.5f) })
                        }
                    }
                }
                if (emos.any { it !in st.ttsRefsReady }) Text(tr("Grayed-out tones lack reference audio; available after downloading or importing the TTS model"),
                    Modifier.padding(horizontal = 16.dp).padding(top = 6.dp), fontSize = 11.sp, color = Dim)
                Text(tr("Each tone has a reference clip; synthesis mimics its rise, fall and rhythm. The voice stays the same."),
                    Modifier.padding(horizontal = 16.dp, vertical = 8.dp), fontSize = 12.sp, color = Dim)
                LabeledSlider(tr("Speed"), "%.2fx".format(st.ttsSpeed), null, st.ttsSpeed, 0.5f..2f, 29) { vm.setTtsSpeed(it) }
            }
        }

        // ---- Advanced parameters ----
        SmallTitle(tr("Advanced parameters"))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            SwitchPreference(checked = st.ttsAdvanced, onCheckedChange = { vm.setTtsAdvanced(it) }, title = tr("Show advanced parameters"),
                summary = tr("Keep defaults if unsure; they are the most stable"))
            FoldContent(st.ttsAdvanced) {
                LabeledSlider(tr("Sampling temperature"), "%.2f".format(st.ttsTemperature), tr("Lower is steadier but flatter; higher is more expressive but may go off-key"),
                    st.ttsTemperature, 0.1f..2f, 37) { vm.setTtsTemperature(it) }
                LabeledSlider("Top-K", "${st.ttsTopK}", tr("Each step picks only from the K most likely tokens"), st.ttsTopK.toFloat(), 1f..50f, 48) { vm.setTtsTopK(it.roundToInt()) }
                LabeledSlider("Top-P", "%.2f".format(st.ttsTopP), tr("Controls randomness together with Top-K"), st.ttsTopP, 0.1f..1f, 17) { vm.setTtsTopP(it) }
                LabeledSlider(tr("Repetition penalty"), "%.2f".format(st.ttsRepetition), tr("Higher reduces dragged or repeated syllables"), st.ttsRepetition, 1f..2f, 19) { vm.setTtsRepetition(it) }
            }
        }
        Text(tr("Reset parameters"), Modifier.padding(horizontal = 16.dp).clip(RoundedCornerShape(10.dp))
            .clickable { vm.resetTtsParams() }.padding(vertical = 6.dp, horizontal = 4.dp),
            fontSize = 14.sp, color = MiuixTheme.colorScheme.primary)

        // ---- Synthesis ----
        Spacer(Modifier.height(16.dp))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            Column(Modifier.padding(16.dp)) {
                TextButton(
                    when { st.ttsBusy -> tr("Synthesizing…"); !st.ttsReady -> tr("Synthesis model not ready"); st.ttsText.isBlank() -> tr("Enter some text first"); else -> tr("Synthesize") },
                    onClick = { vm.synthesizeTts() }, enabled = !st.ttsBusy && st.ttsReady && st.ttsText.isNotBlank(),
                    modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
                if (st.ttsBusy) {
                    Spacer(Modifier.height(10.dp))
                    LinearProgressIndicator(progress = st.ttsProgress)
                    Text("${st.ttsStage}  ${(st.ttsProgress * 100).roundToInt()}%", fontSize = 12.sp, color = Dim)
                } else Text(tr("Runs fully on the phone; each sentence takes tens of seconds."), Modifier.padding(top = 6.dp), fontSize = 12.sp, color = Dim)
            }
        }

        // ---- Result ----
        st.ttsResultFile?.let { f ->
            SmallTitle(tr("Synthesis result"))
            Card(Modifier.fillMaxWidth().padding(Pad2)) {
                Column(Modifier.padding(16.dp)) {
                    Text(tr("%s · %.2f s · took %.1f s").format(RefFeatureStore.LABELS[st.ttsEmotion]?.let { tr(it) } ?: st.ttsEmotion,
                        st.ttsResultSeconds, st.ttsElapsedMs / 1000.0), fontWeight = FontWeight.Medium)
                    Text(tr("Added to favorites"), fontSize = 12.sp, color = Dim)
                    Spacer(Modifier.height(10.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(if (clip.isPlaying("res")) tr("Stop") else tr("Preview"), onClick = { clip.toggle(ctx, "res", f) }, modifier = Modifier.weight(1f))
                        TextButton(tr("Send to mic"), onClick = { clip.stop(); vm.sendFileToMic(f, st.ttsText) }, modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
        }

        if (st.ttsResultFile != null) BeaconSlotCard("file_result", st.liveOn, Modifier.fillMaxWidth().padding(Pad2).padding(top = 12.dp))

        // ---- Common voices ----
        SmallTitle(tr("Favorite voices  {0}/{1}", st.library.size, TtsLibrary.MAX))
        Card(Modifier.fillMaxWidth().padding(Pad2)) {
            if (st.library.isEmpty()) Text(tr("Synthesized clips appear here. Frequently used ones are kept; rarely used ones are cleared automatically."),
                Modifier.padding(16.dp), fontSize = 13.sp, color = Dim)
            st.library.forEach { e ->
                val key = "lib:" + e.file.name
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(e.preview, fontSize = 14.sp, maxLines = 2)
                        Text(tr("%s · %.1f s · used %d times").format(RefFeatureStore.LABELS[e.emotion]?.let { tr(it) } ?: e.emotion, e.seconds, e.count),
                            fontSize = 11.sp, color = Dim)
                    }
                    IconButton(onClick = {
                        val was = clip.isPlaying(key); clip.toggle(ctx, key, e.file); if (!was) vm.touchLibrary(e)
                    }) { Icon(if (clip.isPlaying(key)) MiuixIcons.Pause else MiuixIcons.Play, tr("Preview")) }
                    TextButton(tr("Send to mic"), onClick = { clip.stop(); vm.touchLibrary(e); vm.sendFileToMic(e.file, e.preview) },
                        colors = ButtonDefaults.textButtonColorsPrimary())
                    IconButton(onClick = { vm.deleteLibrary(e) }) { Icon(MiuixIcons.Delete, tr("Delete"), tint = Color(0xFFE5484D)) }
                }
            }
        }

        // ---- Model management ----
        val delBytes = remember(st.ttsModelItems, st.ttsReady) { vm.ttsModelBytes() }
        if (delBytes > 0 && !dl) {
            SmallTitle(tr("Models"))
            Card(Modifier.fillMaxWidth().padding(Pad2)) {
                ArrowPreference(title = tr("Delete TTS models"),
                    summary = tr("About {0} MB; saved clips are kept", "%.0f".format(delBytes / 1048576.0)), onClick = { delOpen = true })
            }
        }
    }
    if (delOpen) {
        top.yukonga.miuix.kmp.window.WindowDialog(show = true, title = tr("Delete TTS models"), summary = tr("Text-to-speech won't work until you download or import the models again."), onDismissRequest = { delOpen = false }) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Cancel"), onClick = { delOpen = false }, modifier = Modifier.weight(1f))
                TextButton(tr("Delete"), onClick = { clip.stop(); vm.deleteTtsModels(); delOpen = false }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}
