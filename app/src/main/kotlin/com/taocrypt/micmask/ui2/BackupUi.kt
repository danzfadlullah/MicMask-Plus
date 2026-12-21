package com.taocrypt.micmask.ui2

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.L
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.backup.BackupCodec
import com.taocrypt.micmask.backup.BackupManager
import com.taocrypt.micmask.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

private fun sizeText(b: Long) = if (b >= 1048576) "%.1f MB".format(b / 1048576.0) else "${(b + 1023) / 1024} KB"

/** Settings → Other → "Backup & Restore" (below the battery whitelist): purely local, SAF chooses the location, a single zip, no models included */
@Composable
fun BackupRestorePreference(vm: MainViewModel, st: UiState) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var menu by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf<String?>(null) }
    var pending by remember { mutableStateOf<BackupCodec.Unpacked?>(null) }
    var restarted by remember { mutableStateOf(false) }

    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = tr("Backing up…")
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { BackupManager.backup(ctx, uri) } }
            busy = null
            r.onSuccess { d ->
                vm.toast(tr("Backup complete: {0} settings, {1} files, {2} in total", d.manifest.prefs.values.sum(), d.manifest.roots.values.sumOf { it.files }, sizeText(d.bytes)))
            }.onFailure {
                L.w("Backup & restore: backup failed ${it.javaClass.simpleName}")
                vm.toast(tr("Backup failed: {0}", it.message ?: it.javaClass.simpleName))
            }
        }
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        busy = tr("Reading backup…")
        scope.launch {
            val r = withContext(Dispatchers.IO) { runCatching { BackupManager.inspect(ctx, uri) } }
            busy = null
            r.onSuccess { pending = it }.onFailure {
                L.w("Backup & restore: failed to read backup ${it.javaClass.simpleName}")
                vm.toast(if (it is BackupCodec.BadBackup) tr("This is not a valid MicMask backup file") else tr("Failed to read backup: {0}", it.message ?: it.javaClass.simpleName))
            }
        }
    }

    ArrowPreference(title = tr("Backup & Restore"), summary = tr("Back up settings, presets, sound effects, voiceprints and more to a local file (models not included)"), onClick = { menu = true })

    if (menu) WindowDialog(show = true, title = tr("Backup & Restore"),
        summary = tr("Backs up everything you customized: settings, user presets, model repository addresses, voice aliases and order, sound effects, voiceprint enrollment and saved TTS clips. Models and voice files are not included, nor are logs, recordings or output. The file is saved only where you choose and is never uploaded."),
        onDismissRequest = { if (busy == null) menu = false }) {
        Column {
            busy?.let { Text(it, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(bottom = 8.dp)) }
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(tr("Back up to file"), enabled = busy == null, onClick = { saver.launch(BackupManager.defaultName()) }, modifier = Modifier.weight(1f))
                TextButton(tr("Restore from file"), enabled = busy == null, onClick = { opener.launch(arrayOf("application/zip", "application/x-zip-compressed", "application/octet-stream", "*/*")) }, modifier = Modifier.weight(1f))
            }
            TextButton(tr("Close"), enabled = busy == null, onClick = { menu = false }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }

    pending?.let { u ->
        val m = u.manifest
        val running = st.liveOn || com.taocrypt.micmask.inject.MicInjector.liveOn
        val c = m.counts
        WindowDialog(show = true, title = tr("Restore from backup"), onDismissRequest = { if (busy == null) { pending = null; BackupManager.discard(ctx) } }) {
            Column {
                val lines = buildList {
                    add(tr("Backup time: {0}", m.createdAt.ifBlank { "?" }))
                    add(tr("From version: {0}", m.appVersionName))
                    add(tr("Settings: {0} (including {1} user presets, {2} model repositories, {3} voice aliases)",
                        u.prefs.values.sumOf { it.size }, c["userPresets"] ?: 0, c["repos"] ?: 0, c["voiceAliases"] ?: 0))
                    add(tr("Sound effects: {0} files · Voiceprint: {1} files · Saved TTS clips: {2} files",
                        u.files["sounds"].orEmpty().size, u.files["voiceprint"].orEmpty().size, u.files["tts_library"].orEmpty().size))
                }
                Text(lines.joinToString("\n"), fontSize = 14.sp)
                if (BackupManager.fromNewer(m)) Text(tr("This backup comes from a newer version. Settings this version does not recognize will be ignored; everything else will be restored."),
                    fontSize = 13.sp, color = MiuixTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                if (running) Text(tr("Voice changing is running and will be stopped before restoring."), fontSize = 13.sp, color = MiuixTheme.colorScheme.error, modifier = Modifier.padding(top = 8.dp))
                Text(tr("Restoring overwrites the current settings, presets, sound effects, voiceprints and saved TTS clips on this device (downloaded models are not affected). The app must restart afterwards."),
                    fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, modifier = Modifier.padding(top = 8.dp))
                busy?.let { Text(it, fontSize = 13.sp, modifier = Modifier.padding(top = 8.dp)) }
                Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(tr("Cancel"), enabled = busy == null, onClick = { pending = null; BackupManager.discard(ctx) }, modifier = Modifier.weight(1f))
                    TextButton(tr("Restore"), enabled = busy == null, onClick = {
                        if (running) { L.i("Backup & restore: stopping voice change before restore"); vm.stopAll() }
                        busy = tr("Restoring…")
                        scope.launch {
                            val r = withContext(Dispatchers.IO) { runCatching { BackupManager.apply(ctx, u) } }
                            busy = null; pending = null
                            r.onSuccess { menu = false; restarted = true }.onFailure {
                                L.w("Backup & restore: restore failed ${it.javaClass.simpleName}")
                                BackupManager.discard(ctx)
                                vm.toast(tr("Restore failed: {0}. Some content may already have been written; please restore again", it.message ?: it.javaClass.simpleName))
                            }
                        }
                    }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }

    // Restore complete: must restart (settings in memory are still the old ones, continuing may write the old values back), no close option
    if (restarted) WindowDialog(show = true, title = tr("Restore complete"), summary = tr("Restart the app for the changes to take effect."), onDismissRequest = {}) {
        TextButton(tr("Restart now"), onClick = { BackupManager.restart(ctx) }, modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.textButtonColorsPrimary())
    }
}
