package com.taocrypt.micmask.ui2

import android.app.Activity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.taocrypt.micmask.FloatingPlayService
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.QuickRec
import com.taocrypt.micmask.QuickRecService
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * "Floating-window recording" button (feat/meanvc2 P3, reusable): pick a recording source (microphone / audio another app is playing) → complete permissions (microphone, floating window, screen-capture consent) →
 * open the [QuickRecService] floating window. After recording, MainViewModel handles it per [target] (extract voice / add sound effect / import local audio).
 * If [precheck] returns false, do not open (e.g. the encoder is not downloaded yet; the caller shows its own prompt); during real-time voice changing ([live]) the microphone cannot be recorded (busy with injection).
 */
@Composable
internal fun QuickRecButton(vm: MainViewModel, target: String, modifier: Modifier = Modifier, enabled: Boolean = true, live: Boolean = false,
                            precheck: () -> Boolean = { true }) {
    val ctx = LocalContext.current
    var choose by remember { mutableStateOf(false) }
    var pendingSrc by remember { mutableIntStateOf(0) }
    val capture = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        if (r.resultCode == Activity.RESULT_OK && r.data != null) QuickRecService.start(ctx, target, 1, r.resultCode, r.data)
        else vm.toast(tr("Recording permission was declined; can't record other apps' audio"))
    }
    fun go(src: Int) {
        if (!FloatingPlayService.canDraw(ctx, "quick recording")) {
            vm.toast(tr("Grant \"Display over other apps\" first, then tap Floating recorder again"))
            runCatching { ctx.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctx.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
            return
        }
        if (src == 1) runCatching { capture.launch(QuickRec.captureIntent(ctx)) }.onFailure { vm.toast(tr("Could not open the recording permission prompt: {0}", it.message ?: "")) }
        else QuickRecService.start(ctx, target, 0)
    }
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) go(pendingSrc) else vm.toast(tr("No microphone permission, can't record"))
    }
    fun pick(src: Int) {
        choose = false
        if (src == 0 && live) { vm.toast(tr("Real-time voice changing is using the microphone; stop it first, or record other apps' audio instead")); return }
        pendingSrc = src
        // Recording another app's audio also requires RECORD_AUDIO
        if (vm.hasMicPermission()) go(src) else perm.launch(android.Manifest.permission.RECORD_AUDIO)
    }
    TextButton(tr("Floating recorder"), onClick = {
        if (QuickRecService.running) { vm.toast(tr("The quick recording window is already open")); return@TextButton }
        if (precheck()) { if (QuickRec.playbackSupported) choose = true else pick(0) }
    }, enabled = enabled, modifier = modifier)
    if (choose) WindowDialog(show = true, title = tr("Floating quick recorder"),
        summary = tr("Opens a small draggable window so you can keep recording in other apps; tap \"Done\" to come back here. Recording other apps' audio needs the \"screen recording\" permission (audio only, no video); some apps block capture and will record as silence."),
        onDismissRequest = { choose = false }) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(tr("Record microphone"), onClick = { pick(0) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
            TextButton(tr("Record audio other apps are playing"), onClick = { pick(1) }, modifier = Modifier.fillMaxWidth())
            TextButton(tr("Cancel"), onClick = { choose = false }, modifier = Modifier.fillMaxWidth())
        }
    }
}
