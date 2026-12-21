package com.taocrypt.micmask.ui2

import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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
import com.taocrypt.micmask.L
import com.taocrypt.micmask.LatFinding
import com.taocrypt.micmask.LatItem
import com.taocrypt.micmask.LatLevel
import com.taocrypt.micmask.LatOutput
import com.taocrypt.micmask.LatReason
import com.taocrypt.micmask.LatTip
import com.taocrypt.micmask.LatVerdict
import com.taocrypt.micmask.LatencyReport
import com.taocrypt.micmask.LatencySnapshot
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/** Toggle for the "Latency too high?" dialog: status-row button and feedback routing both open it from here (rendered at the V2App root) */
internal object LatencyHelpUi {
    val show = mutableStateOf(false)
    /** Callback fired once on close (for feedback routing: return to export after the self-check) */
    var onClosed: (() -> Unit)? = null
    fun open(after: (() -> Unit)? = null) { onClosed = after; show.value = true }
}

private fun tierLabel(t: Int) = when (t) { 3 -> tr("Pro 0.25s"); 1 -> tr("Standard 0.3s"); 2 -> tr("Power saving 0.5s"); else -> tr("Auto") }

@Composable
private fun levelText(l: LatLevel): Pair<String, Color> = when (l) {
    LatLevel.OK -> tr("OK") to Color(0xFF2E9E5B)
    LatLevel.WARN -> tr("Check") to Color(0xFFD08A00)
    LatLevel.BAD -> tr("High impact") to Color(0xFFE5484D)
    LatLevel.NA -> tr("Unavailable") to MiuixTheme.colorScheme.onSurfaceVariantSummary
}

private fun itemName(i: LatItem) = when (i) {
    LatItem.CHIP -> tr("Chip"); LatItem.THERMAL -> tr("Temperature"); LatItem.POWER -> tr("Battery & power saving"); LatItem.MEMORY -> tr("Memory")
    LatItem.CPU -> tr("CPU"); LatItem.RUNTIME -> tr("Runtime"); LatItem.OUTPUT -> tr("Output device"); LatItem.BACKGROUND -> tr("Foreground vs background")
}

private fun thermalName(t: Int) = when (t) { 0 -> tr("none"); 1 -> tr("light"); 2 -> tr("moderate"); 3 -> tr("severe"); 4 -> tr("critical"); else -> tr("emergency") }

/** One-line conclusion per item */
private fun conclusion(f: LatFinding, s: LatencySnapshot): String {
    val chip = listOfNotNull(s.socModel, s.hardware.takeIf { s.socModel == null }, s.board.takeIf { s.socModel == null })
        .filter { it.isNotBlank() }.distinct().joinToString(" / ").ifEmpty { "?" }
    return when (f.item) {
        LatItem.CHIP -> when (f.reasons.first()) {
            LatReason.CHIP_HIGH -> tr("{0}: Snapdragon 8 Gen 3 or newer", chip)
            LatReason.CHIP_MTK_HIGH -> tr("{0}: Dimensity 9400 or newer (NPU recommended)", chip)
            LatReason.CHIP_LOWER -> tr("{0}: below Snapdragon 8 Gen 3 class", chip)
            LatReason.CHIP_OTHER -> tr("{0}: below Dimensity 9400 class or another chip, latency may be higher", chip)
            LatReason.CHIP_UNKNOWN_OK -> tr("{0}: unknown model, RTF shows enough power", chip)
            LatReason.CHIP_UNKNOWN_SLOW -> tr("{0}: unknown model, RTF is high", chip)
            else -> tr("{0}: unknown model, judged by RTF while running", chip)
        }
        LatItem.THERMAL -> {
            val parts = listOfNotNull(
                s.thermalStatus.takeIf { it >= 0 }?.let { tr("Thermal {0}", thermalName(it)) },
                s.thermalHeadroom?.let { tr("Thermal headroom {0}", "%.2f".format(it)) },
                s.cpuTempC?.let { tr("CPU {0}°C", "%.0f".format(it)) },
                s.batteryTempC?.let { tr("battery {0}°C", "%.0f".format(it)) },
                s.freqCapRatio?.let { tr("Big-core cap {0}%", (it * 100).toInt()) })
            if (parts.isEmpty()) tr("Temperature unavailable") else parts.joinToString(" · ") + if (f.reasons.first() == LatReason.THERMAL_HOT) tr(", likely throttling") else ""
        }
        LatItem.POWER -> {
            val b = s.batteryPct?.let { tr("Battery {0}%", it) + if (s.charging == true) tr(" · charging") else "" }
            val r = f.reasons.map { when (it) {
                LatReason.POWER_SAVE -> tr("Power saving on"); LatReason.BATTERY_LOW -> tr("Low battery")
                LatReason.BATTERY_OPT_ON -> tr("Battery optimization on"); else -> tr("OK") } }
            listOfNotNull(b, r.joinToString("，")).joinToString(" · ")
        }
        LatItem.MEMORY -> if (s.availMemMb == null || s.totalMemMb == null) tr("Memory unavailable") else
            tr("Free {0} / {1} MB", s.availMemMb, s.totalMemMb) + (s.procPssMb?.let { tr(" · this app {0} MB", it) } ?: "") +
                if (f.reasons.first() == LatReason.MEM_LOW) tr(", heavy background use") else ""
        LatItem.CPU -> when (f.reasons.first()) {
            LatReason.CPU_PROC_ONLY -> if (s.procCpuPct == null) tr("CPU usage unavailable") else tr("This app {0}%; system-wide usage unavailable", "%.0f".format(s.procCpuPct))
            LatReason.CPU_BUSY -> tr("System {0}%, other apps are using the CPU", "%.0f".format(s.sysCpuPct ?: 0f))
            else -> tr("System {0}%", "%.0f".format(s.sysCpuPct ?: 0f))
        }
        LatItem.RUNTIME -> if (!s.live || s.rtf == null) tr("AI voice changer not running") else
            tr("{0} · block {1} ms · latency ≈{2} ms", tierLabel(s.tierSetting), s.blockMs, s.latencyMs ?: 0) + (if (s.backend.isNotEmpty()) " · ${s.backend}" else "")
        LatItem.OUTPUT -> when (f.reasons.first()) {
            LatReason.OUT_BT_SCO -> tr("Bluetooth headset (call mode), large extra delay")
            LatReason.OUT_BT -> tr("Bluetooth headset, adds about 100–300 ms")
            else -> when (s.output) { LatOutput.WIRED -> tr("Wired headphones"); LatOutput.USB -> tr("USB headset"); LatOutput.SPEAKER -> tr("Speaker"); else -> tr("Unavailable") }
        }
        LatItem.BACKGROUND -> when (f.reasons.first()) {
            LatReason.BG_NO_DATA -> tr("No data from other apps yet")
            else -> tr("In MicMask: {0} ms / in other apps: {1} ms", s.fg?.latencyMs ?: 0, s.bg?.latencyMs ?: 0) +
                if (f.reasons.first() == LatReason.BG_WORSE) tr(", much slower when switched away") else ""
        }
    }
}

private fun verdictText(r: LatencyReport, s: LatencySnapshot): String {
    val rtf = s.rtf?.let { "%.2f".format(it) } ?: ""
    return when (r.verdict) {
        LatVerdict.NO_DATA -> tr("Start the AI voice changer, then check again to see RTF and latency.")
        LatVerdict.BUFFER_BOUND -> tr("RTF {0}: enough power; latency comes mostly from block length and buffering.", rtf)
        LatVerdict.MARGINAL -> tr("RTF {0}: little headroom left.", rtf)
        LatVerdict.COMPUTE_BOUND -> if (s.recentDrops > 0) tr("RTF {0}, {1} recent dropped blocks: this phone is at its limit; a faster tier won't help.", rtf, s.recentDrops)
            else tr("RTF {0}: this phone is at its limit; a faster tier won't help.", rtf)
    }
}

private fun tipText(t: LatTip, s: LatencySnapshot) = when (t) {
    LatTip.APP_THROTTLED -> s.slowApp?.let {
        tr("Voice changing can't keep up while {0} records in the foreground (last time: dropped blocks {1}%, big cores about {2} MHz, peak share only {3}%); the system seems to throttle this app. Try: set Scheduling mode to \"Auto\", Input backlog handling to \"3 blocks\", and turn on performance mode in system settings; keep holding 1–2 s after you finish speaking",
            com.taocrypt.micmask.inject.MicInjector.appLabel(it.pkg), it.dropPct, it.bigMhz, it.freqPct)
    } ?: tr("An app is throttled by the system while recording in the foreground, so voice changing can't keep up")
    LatTip.THROTTLED -> tr("Phone is hot and throttling: cool it down and close background apps first, then check latency again")
    LatTip.FASTER_TIER -> tr("Use a faster tier: you have headroom, shorter blocks mean lower latency")
    LatTip.CHIP_UPGRADE -> tr("High latency here is mainly limited by the chip. The most effective fix is a more powerful phone (measured under 1000 ms on Snapdragon 8 Gen 3 or newer, and on Dimensity 9400 or newer with the NPU on).")
    LatTip.USE_LINK -> tr("Use Link: let a PC or another phone do the voice changing")
    LatTip.POWER_SAVE_OFF -> tr("Turn off power saving")
    LatTip.COOL_DOWN -> tr("Cool down: remove the case, don't play while charging, keep away from heat")
    LatTip.CHARGE -> tr("Plug in the charger")
    LatTip.CLEAR_BG -> tr("Close unused background apps")
    LatTip.BG_LOCK_RECENTS -> tr("Lock MicMask in recent apps")
    LatTip.BATTERY_OPT -> tr("Turn off battery optimization for MicMask")
    LatTip.BG_FLOAT -> tr("Keep the floating window on so the system is less likely to deprioritize MicMask")
    LatTip.BG_GAME_QUALITY -> tr("Lower game graphics and frame rate")
    LatTip.LIGHT_VOICE -> tr("Use a lighter voice, or turn off index and denoise")
    LatTip.WIRED -> tr("Use wired headphones")
}

/** "Latency too high?" dialog: plain-language explanation → common causes → on-device check → suggestions; "Still feels high" at the bottom */
@Composable
internal fun LatencyHelpDialog(vm: MainViewModel, st: UiState, openLink: () -> Unit) {
    var show by LatencyHelpUi.show
    if (!show) return
    val ctx = LocalContext.current
    val sum = MiuixTheme.colorScheme.onSurfaceVariantSummary
    var gen by remember { mutableIntStateOf(0) }
    var res by remember { mutableStateOf<Pair<LatencySnapshot, LatencyReport>?>(null) }
    var confirm by remember { mutableStateOf(false) }
    LaunchedEffect(gen) {
        res = null
        res = withContext(Dispatchers.IO) { runCatching { vm.latencyCheck() }.onFailure { L.w("Latency self-check failed: ${it.message}") }.getOrNull() }
    }
    fun close() { show = false; confirm = false; LatencyHelpUi.onClosed?.also { LatencyHelpUi.onClosed = null }?.invoke() }
    WindowDialog(show = true, title = if (confirm) tr("Still too high") else tr("Latency too high?"), onDismissRequest = { close() }) {
        if (confirm) {
            Text(tr("Latency only affects conversational timing, not the sound quality others hear. For gaming voice chat and most calls it's fine."), fontSize = 14.sp)
            Text(tr("The status line will show \"Smooth / Slow\" instead; long-press to see numbers. Restore it with \"Show latency numbers\" in AI advanced settings."), fontSize = 13.sp, color = sum, modifier = Modifier.padding(top = 8.dp))
            TextButton(tr("Show Smooth / Slow"), onClick = { vm.setShowLatNum(false); close() }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = ButtonDefaults.textButtonColorsPrimary())
            TextButton(tr("Back"), onClick = { confirm = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            return@WindowDialog
        }
        Column(Modifier.fillMaxWidth().heightIn(max = 520.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(tr("The AI voice changer runs entirely on your phone (nothing goes to the cloud), so it needs a powerful phone; a flagship is recommended. For heavy games, use Link to let a PC or another phone do the voice changing while this phone only sends and receives audio."), fontSize = 14.sp)
            TextButton(tr("Open Link"), onClick = { close(); openLink() }, modifier = Modifier.fillMaxWidth().padding(top = 4.dp))

            Text(tr("Common factors"), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
            listOf(
                tr("Chip: the biggest factor, sets how fast it can run"),
                tr("System scheduling: CPU time the system gives MicMask"),
                tr("Battery: power saving and low battery slow it down"),
                tr("Temperature: heat causes throttling"),
                tr("Background apps: other apps use memory and CPU"),
                tr("Switching to other apps: the system lowers MicMask's priority and games compete for CPU / GPU, so latency is usually higher"),
                tr("Bluetooth headsets: Bluetooth itself adds about 100–300 ms"),
            ).forEach { Text("· $it", fontSize = 13.sp, color = sum) }

            Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(tr("This phone"), Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
                if (res != null) Text(tr("Check again"), fontSize = 13.sp, color = MiuixTheme.colorScheme.primary,
                    modifier = Modifier.clickable { gen++ }.padding(4.dp))
            }
            val r = res
            if (r == null) Text(tr("Checking…"), fontSize = 13.sp, color = sum)
            else {
                val (s, rep) = r
                Text(verdictText(rep, s), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                rep.findings.forEach { f ->
                    val (lt, lc) = levelText(f.level)
                    Row(Modifier.fillMaxWidth().padding(top = 2.dp)) {
                        Text(itemName(f.item), fontSize = 13.sp, modifier = Modifier.weight(1f))
                        Text(lt, fontSize = 13.sp, color = lc)
                    }
                    Text(conclusion(f, s), fontSize = 12.sp, color = sum)
                }
                if (rep.tips.isNotEmpty()) {
                    Text(tr("Suggestions"), fontWeight = FontWeight.SemiBold, modifier = Modifier.padding(top = 8.dp))
                    rep.tips.forEachIndexed { i, t ->
                        Text("${i + 1}. ${tipText(t, s)}", fontSize = 13.sp)
                        when (t) {
                            LatTip.FASTER_TIER -> if (rep.fasterTier >= 0) TextButton(tr("Switch to {0}", tierLabel(rep.fasterTier)), onClick = {
                                L.i("Latency self-check: one-tap tier switch → ${rep.fasterTier}")
                                vm.setAiTune(tier = rep.fasterTier); vm.commitAiTune(); close()
                            }, modifier = Modifier.fillMaxWidth())
                            LatTip.USE_LINK -> TextButton(tr("Open Link"), onClick = { close(); openLink() }, modifier = Modifier.fillMaxWidth())
                            LatTip.APP_THROTTLED -> if (vm.aiSchedMode() != com.taocrypt.micmask.RvcSched.AUTO || vm.aiBacklog() != com.taocrypt.micmask.RvcBacklog.CAP_3)
                                TextButton(tr("Scheduling Auto, backlog 3 blocks"), onClick = {
                                    L.i("Latency self-check: one-tap apply (throttled) → scheduling auto, backlog 3 blocks")
                                    vm.setAiSchedMode(com.taocrypt.micmask.RvcSched.AUTO); vm.setAiBacklog(com.taocrypt.micmask.RvcBacklog.CAP_3); gen++
                                }, modifier = Modifier.fillMaxWidth())
                            LatTip.POWER_SAVE_OFF -> TextButton(tr("Power saving settings"), onClick = {
                                runCatching { ctx.startActivity(Intent(Settings.ACTION_BATTERY_SAVER_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            }, modifier = Modifier.fillMaxWidth())
                            LatTip.BATTERY_OPT -> if (s.ignoringBatteryOpt == false) TextButton(tr("Battery optimization settings"), onClick = { vm.addBatteryWhitelist { gen++ } }, modifier = Modifier.fillMaxWidth())
                            else -> {}
                        }
                    }
                }
            }
        }
        if (st.showLatNum) TextButton(tr("Still too high"), onClick = { confirm = true }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp))
        TextButton(tr("Close"), onClick = { close() }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), colors = ButtonDefaults.textButtonColorsPrimary())
    }
}
