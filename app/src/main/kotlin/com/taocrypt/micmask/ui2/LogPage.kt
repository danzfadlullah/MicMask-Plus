package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.ui2.chrome.foldContentSize
import com.taocrypt.micmask.tr

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.L
import com.taocrypt.micmask.MainViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.window.WindowDialog
import top.yukonga.miuix.kmp.theme.MiuixTheme

private data class Lv(val c: Char, val name: String, val color: Color)
private val LEVELS get() = listOf(
    Lv('E', tr("Error"), Color(0xFFE5484D)),
    Lv('W', tr("Warn"), Color(0xFFF5A524)),
    Lv('I', tr("Info"), Color(0xFF3B82F6)),
    Lv('D', tr("Debug"), Color(0xFF8B8B8B)),
    Lv('M', tr("Metrics"), Color(0xFF14B8A6)),
)
private fun lvColor(c: Char) = LEVELS.firstOrNull { it.c == c }?.color ?: Color.Gray

private fun copy(ctx: Context, text: String, what: String) {
    val cm = ctx.getSystemService(ClipboardManager::class.java)
    cm.setPrimaryClip(ClipData.newPlainText(tr("MicMask logs"), text))
    Toast.makeText(ctx, tr("Copied {0}", what), Toast.LENGTH_SHORT).show()
}

@Composable
fun LogPage(vm: MainViewModel) {
    val ctx = LocalContext.current
    var selfCheck by remember { mutableStateOf(false) }
    var exportAsk by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    fun doExport(title: String, problem: String, quick: Boolean, qq: String = "", kind: String = "") = doExportImpl(ctx, scope, title, problem, quick, qq, kind)
    fun quickExport() { exportAsk = false; doExport("", "", true) }
    var all by remember { mutableStateOf(L.entries()) }
    var levels by remember { mutableStateOf(setOf('E', 'W', 'I', 'D')) }   // Metrics are off by default, too many
    var cat by remember { mutableStateOf<String?>(null) }
    var q by remember { mutableStateOf("") }
    var paused by remember { mutableStateOf(false) }
    var expanded by remember { mutableStateOf(setOf<Long>()) }
    val listState = rememberLazyListState()

    // Live refresh: refetch only when there are new lines; freeze the view while paused
    LaunchedEffect(paused) {
        var v = -1L
        while (!paused) {
            if (L.version != v) { v = L.version; all = L.entries() }
            delay(400)
        }
    }
    val counts = remember(all) { all.groupingBy { it.level }.eachCount() }
    val cats = remember(all) { L.CATS.filter { c -> all.any { it.cat == c } } }
    val shown = remember(all, levels, cat, q) {
        all.filter { it.level in levels && (cat == null || it.cat == cat) &&
            (q.isBlank() || it.msg.contains(q, true) || it.thread.contains(q, true)) }
    }
    // Follow: auto-scroll to the latest when at the bottom, do not disturb when scrolled up
    val atBottom by remember { derivedStateOf {
        val info = listState.layoutInfo
        val last = info.visibleItemsInfo.lastOrNull()?.index ?: 0
        info.totalItemsCount == 0 || last >= info.totalItemsCount - 2
    } }
    var follow by remember { mutableStateOf(true) }
    LaunchedEffect(atBottom) { if (atBottom) follow = true }
    LaunchedEffect(listState.isScrollInProgress) { if (listState.isScrollInProgress && !atBottom) follow = false }
    LaunchedEffect(shown.size, follow) { if (follow && shown.isNotEmpty()) listState.scrollToItem(shown.size - 1) }

    val primary = MiuixTheme.colorScheme.primary
    val chipBg = MiuixTheme.colorScheme.secondaryContainer
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary

    Column(Modifier.fillMaxSize().navigationBarsPadding()) {
        // Search and filters fixed at the top, leaving room for the blurred top bar height (log list scrolls below it)
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        TextField(value = q, onValueChange = { q = it }, label = tr("Search text or thread"), singleLine = true,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp))
        // Levels: multi-select
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            LEVELS.forEach { l ->
                val on = l.c in levels
                Row(Modifier.clip(RoundedCornerShape(50)).background(if (on) l.color.copy(alpha = 0.18f) else chipBg)
                    .clickable { levels = if (on) levels - l.c else levels + l.c }
                    .padding(horizontal = 10.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(if (on) l.color else summary.copy(alpha = 0.4f)))
                    Spacer(Modifier.width(5.dp))
                    Text("${l.name} ${counts[l.c] ?: 0}", fontSize = 12.sp, color = if (on) l.color else summary,
                        fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal)
                }
            }
        }
        // Categories: single-select
        Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            (listOf<String?>(null) + cats).forEach { c ->
                val on = cat == c
                Text(c?.let { tr(it) } ?: tr("All"), fontSize = 12.sp, color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) primary else chipBg)
                        .clickable { cat = c }.padding(horizontal = 12.dp, vertical = 6.dp))
            }
        }
        Text(tr("{0} / {1} lines", shown.size, all.size) + (if (paused) tr(" · Paused") else tr(" · Live")) + tr(" · Tap to expand, long-press to copy"),
            fontSize = 11.sp, color = summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 2.dp))

        Box(Modifier.weight(1f).fillMaxWidth()) {
            LazyColumn(state = listState, modifier = Modifier.fillMaxSize()) {
                items(shown, key = { it.seq }) { e ->
                    val open = e.seq in expanded
                    Row(Modifier.fillMaxWidth()
                        .pointerInput(e.seq) {
                            detectTapGestures(
                                onTap = { expanded = if (open) expanded - e.seq else expanded + e.seq },
                                onLongPress = { copy(ctx, e.line(), tr("this line")) })
                        }
                        .padding(horizontal = 12.dp, vertical = 4.dp)) {
                        // uiround2: smooth transition of the color-bar length and row height when expanding/collapsing a whole log entry
                        val barH by androidx.compose.animation.core.animateDpAsState(if (open) 28.dp else 14.dp, label = "logBar")
                        Box(Modifier.padding(top = 3.dp).width(3.dp).height(barH).clip(RoundedCornerShape(2.dp)).background(lvColor(e.level)))
                        Column(Modifier.padding(start = 8.dp).foldContentSize()) {
                            Text("${e.time.substring(6)}  ${e.level}  ${tr(e.cat)} · ${e.thread}", fontSize = 10.sp, color = summary,
                                fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            Text(e.msg, fontSize = 12.sp, fontFamily = FontFamily.Monospace, lineHeight = 16.sp,
                                color = if (e.level == 'E' || e.level == 'W') lvColor(e.level) else MiuixTheme.colorScheme.onBackground,
                                maxLines = if (open) Int.MAX_VALUE else 3, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
            }
            if (!follow && shown.isNotEmpty()) {
                Text(tr("↓ Back to latest"), fontSize = 13.sp, color = MiuixTheme.colorScheme.onPrimary,
                    modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).clip(RoundedCornerShape(50)).background(primary)
                        .clickable { follow = true }.padding(horizontal = 14.dp, vertical = 8.dp))
            }
        }

        // Bottom actions
        Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp), horizontalArrangement = Arrangement.SpaceEvenly) {
            Action(if (paused) tr("Resume") else tr("Pause")) { paused = !paused }
            Action(tr("Copy")) { copy(ctx, shown.takeLast(2000).joinToString("\n") { it.line() }, tr("{0} items", minOf(shown.size, 2000))) }
            Action(tr("Share")) {
                val text = shown.takeLast(3000).joinToString("\n") { it.line() }
                runCatching {
                    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
                        .putExtra(Intent.EXTRA_SUBJECT, tr("MicMask logs")).putExtra(Intent.EXTRA_TEXT, text), tr("Share logs"))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }
            }
            // Tap: export after filling in the title and the specific problem encountered; long-press: export directly (no filling, not hinted in the UI or manual)
            Action(tr("Export"), onLongClick = { quickExport() }) { exportAsk = true }
            Action(tr("Clear")) { L.clearView(); expanded = emptySet() }
            Action(tr("Self-check")) { selfCheck = true }
        }
    }
    if (selfCheck) AdbSelfCheckDialog { selfCheck = false }
    if (exportAsk) ExportLogDialog(onDismiss = { exportAsk = false }) { title, problem, qq, kind ->
        exportAsk = false
        doExport(title, problem, false, qq, kind)
    }
}

/** Package and launch the system share sheet; [quick] = long-press for direct export (nothing filled in) */
private fun doExportImpl(ctx: Context, scope: kotlinx.coroutines.CoroutineScope, title: String, problem: String, quick: Boolean, qq: String = "", kind: String = "") {
    scope.launch {
        val r = withContext(Dispatchers.IO) { runCatching { L.exportForShare(ctx, title, problem, quick, qq, kind) } }
        r.onSuccess { (f, saved) ->
            Toast.makeText(ctx, if (saved != null) tr("Exported to ") + saved else tr("Packed {0}", f.name), Toast.LENGTH_LONG).show()
            runCatching {
                val uri = androidx.core.content.FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
                val send = Intent(Intent.ACTION_SEND).setType("application/zip")
                    .putExtra(Intent.EXTRA_STREAM, uri)
                    .putExtra(Intent.EXTRA_SUBJECT, title.trim().ifEmpty { tr("MicMask logs") })
                    .putExtra(Intent.EXTRA_TEXT, problem.trim().take(2000))
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                send.clipData = ClipData.newRawUri(f.name, uri)
                ctx.startActivity(Intent.createChooser(send, tr("Share logs")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION))
            }.onFailure { L.w("Log export: failed to launch share ${it.message}") }
        }.onFailure { Toast.makeText(ctx, tr("Export failed: {0}", it.message), Toast.LENGTH_LONG).show() }
    }
}

/** Before exporting logs, fill in the title (as the filename), the specific problem encountered, and an optional QQ number (written into report.txt); confirm to package and launch the system share sheet */
@Composable
private fun ExportLogDialog(onDismiss: () -> Unit, onConfirm: (String, String, String, String) -> Unit) {
    var title by remember { mutableStateOf("") }
    // Feedback routing: problem type (optional), the selected issue type is recorded in the log
    var kind by remember { mutableStateOf("") }
    var problem by remember { mutableStateOf("") }
    var qq by remember { mutableStateOf("") }
    var tried by remember { mutableStateOf(false) }
    val chk = remember(title, problem) { com.taocrypt.micmask.LogExportCheck.check(title, problem) }
    val qqOk = com.taocrypt.micmask.LogExportCheck.qqValid(qq)
    WindowDialog(show = true, title = tr("Export logs"),
        summary = tr("The title becomes the file name; the problem details go into report.txt inside the archive (at least 20 characters). Logs contain no recordings."),
        onDismissRequest = onDismiss) {
        Column {
            Text(tr("Issue type (optional)"), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(start = 4.dp, bottom = 4.dp))
            Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("High latency" to tr("High latency"), "Slow / interrupted download" to tr("Slow / interrupted download"), "Dropouts / stutter" to tr("Dropouts / stutter"), "Others can't hear me" to tr("Others can't hear me"), "Other" to tr("Other")).forEach { (k, t) ->
                    val on = kind == k
                    Text(t, fontSize = 12.sp, maxLines = 1, color = if (on) MiuixTheme.colorScheme.onPrimary else MiuixTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp)).background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                            .clickable {
                                kind = if (on) "" else k
                                if (!on) L.i("Export log: issue type → $k")
                                if (!on && k == "Slow / interrupted download") com.taocrypt.micmask.repo.DownloadNetHint.open()
                            }.padding(horizontal = 10.dp, vertical = 6.dp))
                }
            }
            if (kind == "High latency") Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Run a latency check first; the result is attached to the log"), Modifier.weight(1f).padding(start = 4.dp), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                TextButton(tr("Latency check"), onClick = { LatencyHelpUi.open() })
            }
            if (kind == "Slow / interrupted download") Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("Usually a network issue, not the app; you can still export"), Modifier.weight(1f).padding(start = 4.dp), fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                TextButton(tr("See fixes"), onClick = { com.taocrypt.micmask.repo.DownloadNetHint.open() })
            }
            Spacer(Modifier.height(8.dp))
            TextField(value = title, onValueChange = { title = it.replace('\n', ' ').take(60) }, label = tr("Title (required)"),
                singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(tr("Please describe what happened or how to reproduce it in as much detail as you can (what you did, what happened, when it started), and consider leaving your QQ number so we can reach you; otherwise the report may be ignored."),
                fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 8.dp, bottom = 6.dp, start = 4.dp))
            TextField(value = problem, onValueChange = { problem = it.take(2000) }, label = tr("Problem details (required, at least 20 characters)"),
                minLines = 4, maxLines = 10, modifier = Modifier.fillMaxWidth())
            Spacer(Modifier.height(8.dp))
            TextField(value = qq, onValueChange = { v -> qq = v.filter { !it.isWhitespace() }.take(20) }, label = tr("QQ number (optional)"),
                singleLine = true, keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Number),
                modifier = Modifier.fillMaxWidth())
            val fn = L.safeExportName(title)
            Text(tr("File name: {0}", (fn ?: "micmask-logs-" + tr("Time")) + ".zip"), fontSize = 11.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary,
                modifier = Modifier.padding(top = 6.dp, start = 4.dp))
            val hint = when (chk.issue) {
                com.taocrypt.micmask.LogExportCheck.Issue.NONE -> if (!qqOk) tr("The QQ number should be 5–12 digits; clear it if you'd rather not leave one") else null
                com.taocrypt.micmask.LogExportCheck.Issue.TITLE_EMPTY -> tr("Please enter a title")
                com.taocrypt.micmask.LogExportCheck.Issue.REASON_SHORT -> tr("Problem details need at least {0} characters (now {1}; spaces and punctuation don't count)", com.taocrypt.micmask.LogExportCheck.MIN_REASON, chk.reasonCount)
                com.taocrypt.micmask.LogExportCheck.Issue.REASON_REPEAT -> tr("Please don't pad the problem details with repeated characters or sentences. Describe what happened and how to reproduce it")
            }
            // Only prompt after the specific problem has started to be written (or QQ number filled in) if "Export" was not tapped, avoiding a screen full of red text as soon as it opens
            if (hint != null && (tried || problem.isNotBlank() || qq.isNotBlank())) Text(hint, fontSize = 12.sp, color = MiuixTheme.colorScheme.error,
                modifier = Modifier.padding(top = 4.dp, start = 4.dp))
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("Export and share"), onClick = { tried = true; if (chk.ok && qqOk) onConfirm(title, problem, qq.trim(), kind) },
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

/** adb self-check command usable without Shizuku installed (borrowed from mobile-rvc): run it on a computer and send the output to the developer */
val ADB_SELF_CHECK: String get() = listOf(
    "adb shell getprop ro.product.model",
    "adb shell getprop ro.build.version.release",
    "adb shell getprop ro.soc.model",
    "adb shell dumpsys package com.taocrypt.micmask | grep -E \"versionName|versionCode\"",
    "adb shell dumpsys package moe.shizuku.privileged.api | grep versionName",
    "adb shell \"ps -A | grep -iE 'shizuku|micmask'\"",
    "adb shell appops get com.taocrypt.micmask RECORD_AUDIO",
    "adb shell dumpsys audio | grep -iE \"mix|policy|record\" | head -n 60",
    "adb shell \"dumpsys media.audio_policy | grep -iE 'mix|input' | head -n 60\"",
    "adb logcat -d -s MicMask:V AudioRecord:W AudioPolicyService:W | tail -n 300",
).joinToString("\n")

@Composable
private fun AdbSelfCheckDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    WindowDialog(show = true, title = tr("adb self-check commands"),
        summary = tr("Connect to a computer with USB debugging on, run these in a terminal and send the output with your logs to the developer. Shizuku not needed."),
        onDismissRequest = onDismiss) {
        Column {
            Text(ADB_SELF_CHECK, fontSize = 11.sp, fontFamily = FontFamily.Monospace,
                modifier = Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).background(Color(0x14808080))
                    .horizontalScroll(rememberScrollState()).padding(10.dp))
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Close"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("Copy all"), onClick = { copy(ctx, ADB_SELF_CHECK, tr("self-check commands")); onDismiss() },
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

@Composable
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
private fun Action(t: String, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Text(t, fontSize = 14.sp, color = MiuixTheme.colorScheme.primary, fontWeight = FontWeight.Medium,
        modifier = Modifier.clip(RoundedCornerShape(10.dp))
            .then(if (onLongClick == null) Modifier.clickable(onClick = onClick)
                else Modifier.combinedClickable(onClick = onClick, onLongClick = onLongClick))
            .padding(horizontal = 12.dp, vertical = 8.dp))
}
