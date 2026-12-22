package com.taocrypt.micmask.update

import com.taocrypt.micmask.tr

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.preference.ArrowPreference
import com.taocrypt.micmask.ui2.chrome.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

private fun mb(b: Long) = "%.1f MB".format(b / 1048576.0)
private fun speed(bps: Double) = if (bps >= 1048576) "%.1f MB/s".format(bps / 1048576) else "%.0f KB/s".format(bps / 1024)

/** Simple rendering of release notes (CHANGELOG section): ### headings bolded, - list items become bullets */
@Composable
private fun Notes(md: String) {
    val text = buildAnnotatedString {
        md.lines().forEachIndexed { i, raw ->
            val l = raw.trimEnd()
            if (i > 0) append('\n')
            when {
                l.startsWith("#") -> withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(l.trimStart('#').trim()) }
                l.trimStart().startsWith("- ") || l.trimStart().startsWith("* ") -> append("• " + l.trimStart().drop(2).replace("**", "").replace("`", ""))
                else -> append(l.replace("**", "").replace("`", ""))
            }
        }
    }
    Text(text, fontSize = 13.sp, lineHeight = 19.sp)
}

/** Global update dialog: mounted once in V2App, visibility controlled by Updater.dialog. At the bottom is the "update" recommendation slot (a one-line text link; hidden during forced updates and voice conversion) */
@Composable
fun UpdateDialog(liveOn: Boolean = false) {
    val ctx = LocalContext.current
    val show by Updater.dialog.collectAsState()
    val st by Updater.state.collectAsState()
    val forcedRel by Updater.forced.collectAsState()
    val r = when (val s = st) {
        is Updater.State.Newer -> s.r
        is Updater.State.Downloading -> s.r
        is Updater.State.Downloaded -> s.r
        else -> forcedRel  // Forced update: the dialog must not disappear even after a download failure
    }
    // Notification permission (Android 13+): if not granted, show progress only inside the app; downloading is unaffected
    val notifPerm = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestPermission()) { _ -> r?.let { Updater.download(ctx, it) } }
    val startDl: (Updater.Release) -> Unit = { rel ->
        if (android.os.Build.VERSION.SDK_INT >= 33 && androidx.core.content.ContextCompat.checkSelfPermission(ctx,
                android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED)
            notifPerm.launch(android.Manifest.permission.POST_NOTIFICATIONS)
        else Updater.download(ctx, rel)
    }
    if (r == null || !(show || forcedRel != null)) return
    val forced = r.forces()
    val close = { if (!forced) Updater.dialog.value = false }
    WindowDialog(show = true, title = tr("New version {0}", r.tag),
        summary = if (forced) tr("This version is no longer supported; update to keep using the app")
        else if (!r.buildStamp.isNullOrBlank()) tr("Current v{0} · Build {1}", com.taocrypt.micmask.BuildConfig.VERSION_NAME, r.buildStamp)
        else tr("Current v{0}", com.taocrypt.micmask.BuildConfig.VERSION_NAME),
        onDismissRequest = { close() }) {
        Column {
            if (r.notes.isNotBlank()) {
                Column(Modifier.fillMaxWidth().heightIn(max = 320.dp).verticalScroll(rememberScrollState())) { Notes(r.notes) }
                Spacer(Modifier.height(12.dp))
            }
            when (val s = st) {
                is Updater.State.Downloading -> {
                    val p = if (s.total > 0) s.got.toFloat() / s.total else 0f
                    LinearProgressIndicator(progress = p)
                    Spacer(Modifier.height(6.dp))
                    Text(if (s.got == 0L) s.source else "${mb(s.got)} / ${mb(s.total)} · ${speed(s.bps)} · ${s.source}",
                        fontSize = 12.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TextButton(tr("Cancel download"), onClick = { Updater.cancelDownload(ctx) }, modifier = Modifier.weight(1f))
                        if (!forced) TextButton(tr("Download in background"), onClick = { close() }, modifier = Modifier.weight(1f))
                    }
                }
                is Updater.State.Downloaded -> Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (!forced) TextButton(tr("Later"), onClick = { close() }, modifier = Modifier.weight(1f))
                    TextButton(tr("Install"), onClick = { Updater.install(ctx, s.file) }, modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.textButtonColorsPrimary())
                }
                else -> Column {
                    (st as? Updater.State.Fail)?.let {
                        Text(tr("Download failed: {0}", it.msg), fontSize = 12.sp, color = MiuixTheme.colorScheme.error)
                        Spacer(Modifier.height(8.dp))
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (!forced) TextButton(tr("Skip this version"), onClick = { Updater.skip(ctx, r) }, modifier = Modifier.weight(1f))
                        TextButton(if (st is Updater.State.Fail) tr("Retry") else tr("Update"), onClick = { startDl(r) }, modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
            if (!forced) com.taocrypt.micmask.ui2.BeaconSlotLink("update", liveOn, Modifier.fillMaxWidth().padding(top = 10.dp))
        }
    }
}

/** Download mirror settings page */
@Composable
fun MirrorPage() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(Updater.mode(ctx)) }
    var list by remember { mutableStateOf(Updater.userMirrors(ctx)) }
    var input by remember { mutableStateOf("") }
    var err by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<Updater.Speed>>(emptyList()) }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    fun save(l: List<String>) { list = l; Updater.setUserMirrors(ctx, l) }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        SmallTitle(tr("Download method"))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            GlassDropdownPreference(items = listOf(tr("Auto (benchmark mirrors when GitHub is unreachable)"), tr("Always connect to GitHub directly")), selectedIndex = mode, title = tr("Mirror"),
                onSelectedIndexChange = { mode = it; Updater.setMode(ctx, it) })
        }
        Text(tr("Custom mirrors are tried first in order, then direct; built-in mirrors are used only if all fail. Mirror format: https://example.com (becomes mirror/https://github.com/…)"),
            fontSize = 11.sp, color = summary, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))

        SmallTitle(tr("Custom mirrors"))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            list.forEachIndexed { i, m ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("${i + 1}. $m", fontSize = 14.sp, modifier = Modifier.weight(1f))
                    if (i > 0) TextButton(tr("Move up"), onClick = { save(list.toMutableList().apply { add(i - 1, removeAt(i)) }) })
                    TextButton(tr("Delete"), onClick = { save(list.filterIndexed { j, _ -> j != i }) })
                }
            }
            Column(Modifier.padding(12.dp)) {
                TextField(value = input, onValueChange = { input = it; err = null }, label = tr("Add mirror, e.g. https://gh-proxy.com"), singleLine = true)
                err?.let { Text(it, fontSize = 12.sp, color = MiuixTheme.colorScheme.error, modifier = Modifier.padding(top = 4.dp)) }
                Spacer(Modifier.height(8.dp))
                TextButton(tr("Add"), modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary(), onClick = {
                    val m = Updater.normalizeMirror(input)
                    when {
                        m == null -> err = tr("Invalid URL, expected http(s)://domain[/path]")
                        m in list -> err = tr("Already added")
                        else -> { save(list + m); input = "" }
                    }
                })
            }
        }

        SmallTitle(tr("Speed test"))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            ArrowPreference(title = if (testing) tr("Testing speed…") else tr("Test all download sources"), summary = tr("Direct, custom mirrors and built-in mirrors"),
                enabled = !testing, onClick = {
                    testing = true
                    scope.launch { results = Updater.speedTestAll(ctx).sortedByDescending { if (it.ok) it.bps else -1.0 }; testing = false }
                })
            results.forEach { r ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp)) {
                    Text(r.base ?: tr("GitHub direct"), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    Text(if (r.ok) speed(r.bps) else tr("Unavailable"), fontSize = 13.sp,
                        color = if (r.ok) MiuixTheme.colorScheme.primary else summary)
                }
            }
            if (results.isNotEmpty()) Spacer(Modifier.height(8.dp))
        }
    }
}
