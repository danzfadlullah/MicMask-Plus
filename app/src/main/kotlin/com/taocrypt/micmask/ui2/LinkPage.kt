package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.ui2.chrome.FoldContent
import com.taocrypt.micmask.ui2.chrome.FoldArrow
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.taocrypt.micmask.MainViewModel
import com.taocrypt.micmask.UiState
import com.taocrypt.micmask.link.LinkHub
import com.taocrypt.micmask.link.LinkState
import com.taocrypt.micmask.link.MicYou
import com.taocrypt.micmask.link.MmLink
import com.taocrypt.micmask.link.MmNet
import com.taocrypt.micmask.link.SavedDevice
import com.taocrypt.micmask.link.LinkTailscale
import com.taocrypt.micmask.ts.TsLinkAdapter
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Copy
import top.yukonga.miuix.kmp.icon.extended.Edit
import top.yukonga.miuix.kmp.icon.extended.Paste
import top.yukonga.miuix.kmp.icon.extended.Phone
import top.yukonga.miuix.kmp.icon.extended.ScreenMirroring
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.preference.SwitchPreference
import com.taocrypt.micmask.ui2.chrome.GlassDropdownPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/*
 * "Link" page (rearranged from 2.1.1-alpha.13): three groups — Send / Receive / Advanced.
 *  - Body text 15–16 sp, descriptions 13–14 sp; long descriptions folded into the "Advanced › Instructions" dialog.
 *  - Status row: colored dot (gray not connected / orange connecting·reconnecting, blinking / green connected / red error) + labels (UDP/TCP · codec · latency · packet loss).
 *  - Devices: saved devices (identified by device ID, renameable/deletable) + nearby devices (mDNS), tap to connect directly, pairing-code field only pops up when missing; manual address entry as fallback.
 *  - Auto-connect (on by default): on App open, restore receiving and connect paired devices, reconnect with backoff after disconnects; logic in LinkHub.
 */

private val LinkPad = PaddingValues(horizontal = 12.dp)
private val Green = Color(0xFF2FB45A)
private val Amber = Color(0xFFF29A0C)

internal fun LazyListScope.linkPage(vm: MainViewModel, st: UiState) {
    // alpha.25: back to the alpha.17 layout — two cards, "Send" and "Receive", both can be on at once (removed alpha.19 four-way mode); "Voice conversion for the other party" moved to the advanced section
    item(key = "link_send_t") { SmallTitle(tr("Send")) }
    item(key = "link_send") { LinkSendCard(st) }
    item(key = "link_recv_t") { SmallTitle(tr("Receive")) }
    item(key = "link_recv") { LinkRecvCard(st) }
    item(key = "link_adv") { LinkAdvanced(st) }
    // Remote connection (Tailscale, experimental) only on the link page (moved from Settings in 2.1.1-alpha.17; round 6 removed the jump from Settings)
    item(key = "link_ts") { LinkTailscaleSection() }
    item(key = "link_end") { Spacer(Modifier.height(24.dp)) }
}

// ------------------------------------------------------------------ Widgets

private fun toast(ctx: Context, msg: String) = android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()

private fun copyText(ctx: Context, text: String, done: String) {
    runCatching {
        (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText("MicMask", text))
        toast(ctx, done)
    }
}

/** 6-digit pairing code on the clipboard (returns empty if none). Only read when the user opens the input field / taps Paste */
private fun clipCode(ctx: Context): String = runCatching {
    val c = (ctx.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).primaryClip
    LinkHub.findCode(c?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx))
}.getOrDefault("")

/** A label in the status row; icon is an optional leading vector icon (same color as the text), currently only used for the encryption status */
private data class Chip(val text: String, val icon: ImageVector? = null)

/** Encryption status label: "Encrypted" with a lock icon, others (such as "Not encrypted (… in tunnel)") with a warning icon; no emoji */
private fun cryptoChip(crypto: String): Chip =
    if (crypto == tr("Encrypted")) Chip(tr("Encrypted"), Icons.Outlined.Lock) else Chip(crypto, Icons.Outlined.WarningAmber)

/** Status: 0 idle / 1 in progress (blinking) / 2 normal / 3 error */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StatusLine(state: Int, text: String, chips: List<Chip> = emptyList(), detail: String = "") {
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val color = when (state) { 1 -> Amber; 2 -> Green; 3 -> MiuixTheme.colorScheme.error; else -> summary }
    val pulse = if (state == 1) rememberInfiniteTransition(label = "pulse").animateFloat(0.25f, 1f, infiniteRepeatable(tween(700), RepeatMode.Reverse), label = "a").value else 1f
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(color.copy(alpha = 0.12f)).padding(horizontal = 14.dp, vertical = 12.dp)
        .animateContentSize(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(10.dp).alpha(pulse).clip(CircleShape).background(color))
            Spacer(Modifier.width(10.dp))
            Text(text, fontSize = 15.sp, fontWeight = FontWeight.Medium, color = if (state == 3) color else MiuixTheme.colorScheme.onSurface)
        }
        if (chips.isNotEmpty()) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            chips.forEach { c ->
                val chipColor = MiuixTheme.colorScheme.onSurface
                val chipMod = Modifier.clip(RoundedCornerShape(8.dp)).background(MiuixTheme.colorScheme.surface.copy(alpha = 0.7f)).padding(horizontal = 8.dp, vertical = 3.dp)
                if (c.icon == null) Text(c.text, fontSize = 13.sp, color = chipColor, maxLines = 1, modifier = chipMod)
                else Row(chipMod, verticalAlignment = Alignment.CenterVertically) {
                    Icon(c.icon, contentDescription = null, modifier = Modifier.size(13.dp), tint = chipColor)
                    Spacer(Modifier.width(3.dp))
                    Text(c.text, fontSize = 13.sp, color = chipColor, maxLines = 1)
                }
            }
        }
        if (detail.isNotEmpty()) Text(detail, fontSize = 13.sp, color = summary)
    }
}

@Composable
private fun SectionLabel(text: String, modifier: Modifier = Modifier) =
    Text(text, modifier, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)

@Composable
private fun DeviceRow(phone: Boolean, title: String, sub: String, tag: String?, enabled: Boolean, active: Boolean, onClick: () -> Unit, onEdit: (() -> Unit)? = null) {
    val primary = MiuixTheme.colorScheme.primary
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp))
        .background(if (active) primary.copy(alpha = 0.14f) else MiuixTheme.colorScheme.secondaryContainer)
        .clickable(enabled = enabled, onClick = onClick)
        .padding(start = 14.dp, end = if (onEdit != null) 2.dp else 14.dp, top = 11.dp, bottom = 11.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(if (phone) MiuixIcons.Phone else MiuixIcons.ScreenMirroring, null, Modifier.size(24.dp), tint = if (active) primary else MiuixTheme.colorScheme.onSecondaryContainer)
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(title, fontSize = 16.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(sub, fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (tag != null) Text(tag, fontSize = 12.sp, color = Green, maxLines = 1,
            modifier = Modifier.padding(start = 6.dp).clip(RoundedCornerShape(8.dp)).background(Green.copy(alpha = 0.12f)).padding(horizontal = 7.dp, vertical = 2.dp))
        if (onEdit != null) IconButton(onClick = onEdit) { Icon(MiuixIcons.Edit, tr("Edit"), Modifier.size(20.dp), tint = MiuixTheme.colorScheme.onSurfaceVariantSummary) }
    }
}

private fun latencyChips(ls: LinkState): List<Chip> = buildList {
    if (ls.txTransport.isNotEmpty()) add(Chip(ls.txTransport))
    if (ls.txCodec.isNotEmpty() && ls.txCodec != "?") add(Chip(ls.txCodec))
    if (ls.txCrypto.isNotEmpty()) add(cryptoChip(ls.txCrypto))
    // Round 6: when there is an end-to-end measurement (voice-conversion-for-the-other-party timing / listen-stream round trip), show it preferentially
    val lat = if (ls.e2eMs >= 0) ls.e2eMs else if (ls.txPeerLatency >= 0) ls.txPeerLatency else if (ls.txRtt >= 0) ls.txRtt / 2 + 10 else -1
    add(Chip(if (lat >= 0) tr("End-to-end {0} ms", lat) else tr("Latency —")))
    if (ls.txPeerLoss >= 0f) add(Chip(tr("Loss {0}%", "%.1f".format(ls.txPeerLoss * 100))))
    if (ls.txKbps > 0) add(Chip("${ls.txKbps} kbps"))
}

private data class PendingConn(val host: String, val port: Int, val label: String, val id: String)

// ------------------------------------------------------------------ Send

@Composable
private fun LinkSendCard(st: UiState) {
    val ctx = LocalContext.current
    val ls by LinkHub.state.collectAsStateWithLifecycle()
    val sp = remember { com.taocrypt.micmask.Prefs.main(ctx) }
    var host by remember { mutableStateOf(sp.getString("link_host", "") ?: "") }
    var code by remember { mutableStateOf("") }
    var ask by remember { mutableStateOf<PendingConn?>(null) }
    var edit by remember { mutableStateOf<SavedDevice?>(null) }
    var pendingGo by remember { mutableStateOf<(() -> Unit)?>(null) }
    val mm = ls.proto == LinkHub.PROTO_MM
    val defPort = if (mm) MmLink.DEFAULT_PORT else MicYou.DEFAULT_PORT
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        if (ok) pendingGo?.invoke() else toast(ctx, tr("Microphone permission is required to send the raw microphone"))
        pendingGo = null
    }
    LaunchedEffect(Unit) { LinkHub.onForeground() }
    fun withMic(go: () -> Unit) {
        if (!com.taocrypt.micmask.inject.MicInjector.liveOn && !LinkHub.hasMic()) { pendingGo = go; perm.launch(android.Manifest.permission.RECORD_AUDIO) } else go()
    }
    val scanner = rememberQrScanner(onText = { t ->
        if (com.taocrypt.micmask.link.MmPairUri.parse(t) == null) toast(ctx, tr("Not a MicMask pairing QR code"))
        else withMic { LinkHub.connectScanned(t) }
    }, onDenied = { toast(ctx, tr("No camera permission: enter the address and pairing code below")) })
    fun connectTo(h: String, p: Int, label: String, id: String, known: String) {
        if (mm && known.length != 6) ask = PendingConn(h, p, label, id)
        else withMic { LinkHub.startSend(h, p, label, known, id) }
    }

    val tsu by LinkTailscale.state.collectAsStateWithLifecycle()
    Card(Modifier.fillMaxWidth().padding(LinkPad)) {
        // alpha.25: voice conversion for the other party is now automatic (only requested when this device "Receive" is on and the other party has "Voice conversion for the other party" on); only the status is shown here
        val vcReq = mm && ls.vcRemote
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            if (vcReq) Text(tr("The other device is changing your voice (your raw voice goes out; the changed voice coming back is injected into the target app here)") + if (ls.vcPeer.isNotEmpty()) "\n" + ls.vcPeer else "", fontSize = 14.sp, color = primary)
            if (ls.modeNote.isNotEmpty()) Text(ls.modeNote, fontSize = 13.sp, color = MiuixTheme.colorScheme.error)
            // Status
            when {
                ls.txPhase == 2 -> StatusLine(if (ls.vcRemote && ls.vcPeerMissing) 3 else 2, tr("Connected to {0}", ls.txTarget), latencyChips(ls),
                    listOfNotNull(if (ls.txSource.isNotEmpty()) tr("Source: {0}", ls.txSource) else null, ls.vcSegLine.ifEmpty { null },
                        if (ls.monSrc.isNotEmpty()) tr("Monitor: {0}{1}", ls.monSrc, if (ls.monMs >= 0) tr(" · {0} ms", ls.monMs) else "") else null,
                        ls.tunnelHint.ifEmpty { null }).joinToString("\n"))
                ls.txPhase == 1 || ls.txPhase == 3 -> StatusLine(1, ls.txStatus.ifEmpty { tr("Connecting…") })
                ls.txError && ls.txStatus.isNotEmpty() -> StatusLine(3, ls.txStatus)
                else -> StatusLine(0, if (ls.txStatus.isNotEmpty() && ls.txStatus != tr("Stopped")) ls.txStatus else tr("Not connected"),
                    detail = if (mm) tr("Send what the other party hears to a PC or another phone") else tr("Send to MicYou desktop or another phone (unencrypted)"))
            }

            // Saved devices
            val saved = ls.saved.filter { it.proto == ls.proto }
            if (saved.isNotEmpty()) {
                SectionLabel(tr("Saved devices"))
                saved.forEach { d ->
                    val online = ls.devices.any { x -> LinkHub.savedFor(x)?.key == d.key && LinkHub.deviceFits(x) }
                    val sub = buildList {
                        add(if (d.host.isNotEmpty()) "${d.host}${if (d.port != defPort) ":${d.port}" else ""}" else tr("Address unknown"))
                        if (!d.isTarget) add(tr("Connected to this phone"))
                        if (mm && d.isTarget && d.code.length != 6) add(tr("Code needed"))
                    }.joinToString(" · ")
                    DeviceRow(d.phone, d.label, sub, if (online) tr("Online") else null, enabled = !ls.txOn,
                        active = ls.txOn && ls.txTarget == d.label,
                        onClick = { connectTo(d.host, d.port, d.label, d.id, if (d.isTarget) d.code else "") }, onEdit = { edit = d })
                }
            }

            // Nearby devices
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(tr("Nearby devices"), Modifier.weight(1f))
                Text(if (ls.discovering) tr("Searching…") else tr("Search"), fontSize = 15.sp, color = if (ls.discovering || ls.txOn) summary else primary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = !ls.discovering && !ls.txOn) { LinkHub.discoverFor(20_000) }.padding(horizontal = 8.dp, vertical = 4.dp))
            }
            // Filter by mDNS capability bits: list devices able to receive or do voice conversion for the other party
            val nearby = ls.devices.filter { LinkHub.savedFor(it) == null && LinkHub.deviceFits(it) }
            if (nearby.isEmpty()) Text(when {
                ls.discovering -> if (mm) tr("Looking for MicMask PCs or phones with Receive on…") else tr("Looking for MicYou desktop or phones with Receive on…")
                ls.searchEmpty -> tr("Nothing found. Both devices must be on the same Wi-Fi or hotspot; across subnets or over EasyTier/Tailscale, enter the IP below")
                ls.txOn -> tr("Sending; stop to search for other devices")
                else -> tr("Tap Search to find devices on the same Wi-Fi")
            }, fontSize = 14.sp, color = summary)
            nearby.forEach { d ->
                val node = d.caps >= 0 && d.caps and MmLink.CAP_VC_NODE != 0
                DeviceRow(d.phone, d.name, "${d.host}:${d.port}" + (if (node) " · " + tr("can change voice for others") else ""), null, enabled = !ls.txOn, active = false,
                    onClick = { connectTo(d.host, d.port, d.name, "", LinkHub.codeFor(d)) })
            }

            // Remote connection (Tailscale, experimental): no multicast in the tailnet, mDNS cannot be found, so select from the node peers list instead
            if (mm && tsu.phase == LinkTailscale.RUNNING) {
                SectionLabel(tr("Devices in Tailscale"))
                val peers = tsu.peers.filter { it.ips.isNotEmpty() }
                if (peers.isEmpty()) Text(tr("No other devices in the tailnet yet: turn on \"Remote connection\" in MicMask on the other device and sign in to the same account"), fontSize = 14.sp, color = summary)
                peers.forEach { pe ->
                    val ip = pe.ips.firstOrNull { !it.contains(':') } ?: pe.ips.first()
                    val sv = ls.saved.firstOrNull { it.isTarget && it.host == ip && it.proto == LinkHub.PROTO_MM }
                    DeviceRow(!pe.os.contains("windows", true), sv?.label ?: pe.name, "$ip · ${pe.os.ifEmpty { "?" }}" + (if (pe.name.startsWith("micmask", true)) " · MicMask" else ""),
                        if (pe.online) tr("Online") else null, enabled = !ls.txOn && pe.online, active = ls.txOn && ls.txTarget == (sv?.label ?: pe.name),
                        onClick = { connectTo(ip, MmLink.DEFAULT_PORT, sv?.label ?: pe.name, sv?.id ?: "", sv?.code ?: "") })
                }
            }

            // Manual connection (own protocol can scan QR codes)
            Row(verticalAlignment = Alignment.CenterVertically) {
                SectionLabel(tr("Manual connection"), Modifier.weight(1f))
                if (mm) Text(tr("Scan"), fontSize = 15.sp, color = if (ls.txOn) summary else primary,
                    modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable(enabled = !ls.txOn) { scanner() }.padding(horizontal = 8.dp, vertical = 4.dp))
            }
            if (mm && !ls.txOn) Text(tr("Tap \"Scan\" and scan the QR code on the receiver's page to fill in the address and pairing code and remember the device"), fontSize = 13.sp, color = summary)
            TextField(value = host, onValueChange = { host = it.trim().take(64) }, label = tr("Other side's IP (USB: 127.0.0.1)"), singleLine = true,
                modifier = Modifier.fillMaxWidth(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            if (mm) Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(value = code, onValueChange = { v -> code = v.filter(Char::isDigit).take(6) }, label = tr("Pairing code (6 digits)"), singleLine = true,
                    modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                IconButton(onClick = { val c = clipCode(ctx); if (c.isNotEmpty()) { code = c; toast(ctx, tr("Pairing code pasted")) } else toast(ctx, tr("No 6-digit code on the clipboard")) }) {
                    Icon(MiuixIcons.Paste, tr("Paste"), Modifier.size(22.dp), tint = primary)
                }
            }
            val parsed = MmNet.parseHostPort(host, defPort)
            val reason = when {
                ls.txOn -> null
                host.isBlank() -> tr("Tap a device above, or enter the other side's IP")
                parsed == null -> tr("Invalid address, e.g. 192.168.1.8 or 10.144.144.2:47310")
                mm && code.length != 6 -> tr("Enter the 6-digit code shown on the receiver")
                else -> null
            }
            TextButton(when (ls.txPhase) { 1 -> tr("Cancel"); 3 -> tr("Stop reconnecting"); 2 -> tr("Stop sending"); else -> tr("Connect and send") },
                modifier = Modifier.fillMaxWidth(), enabled = ls.txOn || reason == null,
                colors = if (ls.txOn) ButtonDefaults.textButtonColors() else ButtonDefaults.textButtonColorsPrimary(),
                onClick = {
                    if (ls.txOn) LinkHub.stopSend()
                    else if (parsed != null) {
                        sp.edit().putString("link_host", host.trim()).apply()
                        withMic { LinkHub.startSend(parsed.first, parsed.second, "", code) }
                    }
                })
            if (reason != null && !(host.isBlank() && (saved.isNotEmpty() || nearby.isNotEmpty()))) Text(reason, Modifier.fillMaxWidth(), fontSize = 13.sp, color = summary, textAlign = TextAlign.Center)
        }
    }

    ask?.let { pc -> CodeDialog(pc, onDismiss = { ask = null }) { c -> ask = null; withMic { LinkHub.startSend(pc.host, pc.port, pc.label, c, pc.id) } } }
    edit?.let { d -> SavedEditDialog(d) { edit = null } }
}

@Composable
private fun CodeDialog(pc: PendingConn, onDismiss: () -> Unit, onOk: (String) -> Unit) {
    val ctx = LocalContext.current
    var v by remember(pc) { mutableStateOf("") }
    var fromClip by remember(pc) { mutableStateOf(false) }
    LaunchedEffect(pc) { clipCode(ctx).takeIf { it.isNotEmpty() }?.let { v = it; fromClip = true } }
    WindowDialog(show = true, title = tr("Enter pairing code"), summary = tr("The 6 digits on {0}'s Receive screen; remembered after connecting", pc.label.ifEmpty { pc.host }), onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                TextField(value = v, onValueChange = { x -> v = x.filter(Char::isDigit).take(6); fromClip = false }, label = tr("Pairing code"), singleLine = true,
                    modifier = Modifier.weight(1f), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword))
                IconButton(onClick = { val c = clipCode(ctx); if (c.isNotEmpty()) { v = c; fromClip = true } else toast(ctx, tr("No 6-digit code on the clipboard")) }) {
                    Icon(MiuixIcons.Paste, tr("Paste"), Modifier.size(22.dp), tint = MiuixTheme.colorScheme.primary)
                }
            }
            if (fromClip) Text(tr("Filled in from clipboard"), fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("Connect"), onClick = { onOk(v) }, enabled = v.length == 6, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

@Composable
private fun SavedEditDialog(d: SavedDevice, onDismiss: () -> Unit) {
    var name by remember(d.key) { mutableStateOf(d.label) }
    WindowDialog(show = true, title = d.label, summary = listOfNotNull(d.host.takeIf { it.isNotEmpty() }?.let { "$it:${d.port}" }, d.name.takeIf { it.isNotEmpty() && it != d.label },
        d.id.takeIf { it.isNotEmpty() }?.let { "ID ${it.take(8)}" }).joinToString(" · "), onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextField(value = name, onValueChange = { name = it.take(24) }, label = tr("Display name"), singleLine = true, modifier = Modifier.fillMaxWidth())
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Delete"), onClick = { LinkHub.deleteSaved(d.key); onDismiss() }, modifier = Modifier.weight(1f))
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("Save"), onClick = { LinkHub.renameSaved(d.key, name); onDismiss() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

// ------------------------------------------------------------------ Receive


/** NIC type (without interface name), used for address-block titles */
private fun addrKind(a: MmNet.LocalAddr): String = when (a.kind) {
    "wifi" -> "Wi-Fi"; "hotspot" -> tr("Hotspot"); "usb" -> "USB"; "ethernet" -> tr("Ethernet"); "cellular" -> tr("Mobile data")
    "vpn" -> if (a.vpn.isNotEmpty()) "VPN · ${a.vpn}" else "VPN"
    else -> tr("Other")
} + if (a.v6) " · IPv6" else ""

/** One block of this device addresses: rounded light background, title row (type · interface name), address row (IP:port, monospace), copy button on the right; tapping the whole block also copies */
@Composable
private fun AddrBlock(a: MmNet.LocalAddr, port: Int) {
    val ctx = LocalContext.current
    val primary = MiuixTheme.colorScheme.primary
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val hostPort = if (a.v6) "[${a.ip}]:$port" else "${a.ip}:$port"
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(MiuixTheme.colorScheme.secondaryContainer)
        .clickable { copyText(ctx, a.ip, tr("Copied {0}", a.ip)) }
        .padding(start = 14.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(addrKind(a), fontSize = 13.sp, fontWeight = FontWeight.Medium, color = if (a.kind == "vpn") primary else MiuixTheme.colorScheme.onSecondaryContainer, maxLines = 1)
                if (a.iface.isNotEmpty()) Text("  ${a.iface}", fontSize = 12.sp, color = summary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Text(hostPort, fontSize = 15.sp, fontFamily = FontFamily.Monospace, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconButton(onClick = { copyText(ctx, a.ip, tr("Copied {0}", a.ip)) }) { Icon(MiuixIcons.Copy, tr("Copy"), Modifier.size(20.dp), tint = primary) }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun LinkRecvCard(st: UiState) {
    val ctx = LocalContext.current
    val ls by LinkHub.state.collectAsStateWithLifecycle()
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    val mm = ls.proto == LinkHub.PROTO_MM
    LaunchedEffect(Unit) { LinkHub.refreshIps() }
    Card(Modifier.fillMaxWidth().padding(LinkPad)) {
        SwitchPreference(checked = ls.rxWant, onCheckedChange = { LinkHub.setReceive(it) }, title = tr("Receive"),
            summary = if (st.speakerMode) tr("Normal mode can only play on the speaker, not inject into apps") else tr("Received audio replaces your mic in the target app"))
        // alpha.25: the "Voice conversion for the other party" switch is in the advanced section; when on, the listening end also runs, so only one status line is shown here
        if (mm && ls.vcNode) Text(when {
                ls.vcServing.isNotEmpty() -> tr("Changing voice for \"{0}\" · {1}", ls.vcServing, ls.vcNodeLine.ifEmpty { tr("Running") })
                ls.rxWant -> tr("\"Change voice for others\" is on (Advanced): waiting for a request")
                else -> tr("\"Change voice for others\" is on (Advanced): this phone is listening but won't inject what it receives; pairing code and addresses below")
            }, Modifier.padding(horizontal = 16.dp, vertical = 4.dp), fontSize = 14.sp, color = primary)
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            // rxUsb = USB receiving (port occupied by the desktop USB mapping; receives through this device send connection to 127.0.0.1), shown as "Receive on"
            val rxLive = ls.rxOn || ls.rxUsb
            if (rxLive && ls.rxWant) {
                if (ls.rxPeer != null) StatusLine(2, tr("Connected to {0}", ls.rxPeer!!), buildList {
                    if (ls.rxCrypto.isNotEmpty()) add(cryptoChip(ls.rxCrypto))
                    add(Chip(if (ls.rxLatency >= 0) tr("Latency {0} ms", ls.rxLatency) else tr("Latency —")))
                    add(Chip(tr("Lost {0}", ls.rxLost)))
                    add(Chip(tr("Buffer {0} ms", ls.rxBufMs)))
                    add(Chip(if (ls.rxInjecting) tr("injecting") else if (ls.rxPlayback) tr("on speaker") else tr("silent")))
                }, if (!ls.rxInjecting && !ls.rxPlayback) ls.rxStatus else "")
                else if (ls.rxUsb) StatusLine(1, tr("USB receive: waiting for audio from the PC…"), detail = ls.rxStatus)
                else StatusLine(1, tr("Waiting for a sender…"), detail = ls.rxStatus.takeIf { it.isNotEmpty() && !it.startsWith(tr("Waiting for a sender…")) } ?: "")
            } else if (!rxLive && ls.rxStatus.isNotEmpty() && ls.rxStatus != tr("Off")) StatusLine(3, ls.rxStatus)
            // 12-09: mDNS broadcast did not take effect / this device has a hotspot on → prompt to scan QR or manually enter this device IP on the computer (not shown once connected)
            if (rxLive && ls.rxPeer == null && ls.rxNetHint.isNotEmpty()) Text(ls.rxNetHint, fontSize = 14.sp, color = primary)
            if (rxLive && ls.rxWant && st.liveOn && !ls.rxInjecting) Text(tr("Voice changer is running: received audio plays on the speaker instead (switches back to injection after you stop the voice changer)"), fontSize = 14.sp, color = primary)
            if (rxLive && ls.rxWant && ls.txOn && ls.biDir) Text(tr("Two-way turns on this phone's mic; some apps may be muted by the system"), fontSize = 14.sp, color = primary)
            if (rxLive && ls.rxWant && ls.txOn) Text(tr("Also sending: while injecting received audio, sending uses the real microphone, so received audio is not sent back. When playing on the speaker, use headphones or the other side will hear an echo"), fontSize = 13.sp, color = summary)

            if (mm) Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                SectionLabel(tr("Pairing code"))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(ls.code.chunked(3).joinToString(" "), fontSize = 34.sp, fontWeight = FontWeight.Bold, color = primary, fontFamily = FontFamily.Monospace,
                        modifier = Modifier.clip(RoundedCornerShape(10.dp))
                            .combinedClickable(onClick = { copyText(ctx, ls.code, tr("Pairing code copied")) }, onLongClick = { copyText(ctx, ls.code, tr("Pairing code copied")) })
                            .padding(horizontal = 4.dp, vertical = 2.dp))
                    IconButton(onClick = { copyText(ctx, ls.code, tr("Pairing code copied")) }) { Icon(MiuixIcons.Copy, tr("Copy"), Modifier.size(22.dp), tint = primary) }
                    Spacer(Modifier.weight(1f))
                    Text(tr("Change"), fontSize = 15.sp, color = if (ls.rxPeer == null) primary else summary,
                        modifier = Modifier.clip(RoundedCornerShape(8.dp)).clickable {
                            if (ls.rxPeer == null) LinkHub.regenCode() else toast(ctx, tr("Can't change the code while a device is connected; disconnect it first"))
                        }.padding(horizontal = 8.dp, vertical = 6.dp))
                }
                Text(tr("Enter these 6 digits on the sender; tap to copy"), fontSize = 13.sp, color = summary)
                if (ls.rxOn) {
                    val qr = remember(ls.addrs, ls.code, ls.name) { LinkHub.pairUri() }
                    Spacer(Modifier.height(6.dp))
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        QrImage(qr, Modifier.size(176.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(tr("Or tap \"Scan\" on the sender and scan this QR code: it fills in this device's address and the pairing code, and remembers this device once connected"), Modifier.weight(1f), fontSize = 13.sp, color = summary)
                    }
                }
            }

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                SectionLabel(tr("This device's addresses"))
                if (ls.addrs.isEmpty()) Text(tr("No network: connect to Wi-Fi, a hotspot or a VPN"), fontSize = 14.sp, color = summary)
                val port = if (mm) MmLink.DEFAULT_PORT else MicYou.DEFAULT_PORT
                // One rounded block per address: NIC type + name on top, IP:port (monospace) below, copy on the right
                ls.addrs.forEach { a -> AddrBlock(a, port) }
                Text(if (mm) tr("Port {0} (TCP/UDP) · Name \"{1}\" · Tap an address to copy", MmLink.DEFAULT_PORT, ls.name)
                     else tr("Port {0} (TCP) / {1} (UDP) · Name \"{2}\"", MicYou.DEFAULT_PORT, MicYou.DEFAULT_PORT + 1, ls.name), fontSize = 13.sp, color = summary)
            }
        }
    }
}

// ------------------------------------------------------------------ Remote connection (Tailscale, experimental)

@Composable
private fun LinkTailscaleSection() {
    val ts by LinkTailscale.state.collectAsStateWithLifecycle()
    // round10: collapsed by default every time the page is entered (expanded state is not kept across pages)
    var open by remember { mutableStateOf(false) }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Column {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            SmallTitle(tr("Remote connection"), Modifier.weight(1f))
            if (!open) Text((if (!ts.enabled) tr("Off") else if (ts.phase == LinkTailscale.RUNNING) tr("Online") else tr("On")) + "  ", fontSize = 13.sp, color = summary, maxLines = 1)
            Text(if (open) tr("Collapse") else tr("Expand"), fontSize = 13.sp, color = summary)
            FoldArrow(open, summary, Modifier.padding(start = 2.dp, end = 24.dp), size = 18.dp)
        }
        FoldContent(open) { TailscaleSetting() }
        FoldContent(!open && ts.notice.isNotEmpty()) { Text(ts.notice, Modifier.padding(horizontal = 28.dp), fontSize = 13.sp, color = MiuixTheme.colorScheme.error) }
    }
}

// ------------------------------------------------------------------ Advanced

@Composable
private fun LinkAdvanced(st: UiState) {
    val ls by LinkHub.state.collectAsStateWithLifecycle()
    // round10: collapsed by default every time the page is entered (expanded state is not kept across pages)
    var open by remember { mutableStateOf(false) }
    var help by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var codec by remember { mutableStateOf(LinkHub.codecPref()) }
    val busy = ls.txOn || ls.rxOn
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Column {
        Row(Modifier.fillMaxWidth().clickable { open = !open }, verticalAlignment = Alignment.CenterVertically) {
            SmallTitle(tr("Advanced"), Modifier.weight(1f))
            if (!open) Text(listOfNotNull(if (ls.auto) tr("Auto-connect on") else tr("Auto-connect off"), if (ls.proto == LinkHub.PROTO_MM) "MicMask" else "MicYou",
                if (ls.vcNode && ls.proto == LinkHub.PROTO_MM) tr("Voice for others on") else null).joinToString(" · ") + "  ",
                fontSize = 13.sp, color = summary, maxLines = 1)
            Text(if (open) tr("Collapse") else tr("Expand"), fontSize = 13.sp, color = summary)
            FoldArrow(open, summary, Modifier.padding(start = 2.dp, end = 24.dp), size = 18.dp)
        }
        FoldContent(open) { Card(Modifier.fillMaxWidth().padding(LinkPad)) {
            SwitchPreference(checked = ls.auto, onCheckedChange = { LinkHub.setAuto(it) }, title = tr("Auto-connect"),
                summary = tr("Resume Receive and connect to paired devices when the app opens; reconnect after drops"))
            ArrowPreference(title = tr("Device name"), summary = ls.name, onClick = { rename = true })
            GlassDropdownPreference(items = listOf(tr("MicMask Link (encrypted, recommended)"), tr("MicYou compatible")), selectedIndex = ls.proto, title = tr("Transport protocol"),
                summary = if (busy) tr("Stop sending/receiving before switching") else if (ls.proto == LinkHub.PROTO_MM) tr("With MicMask desktop or another MicMask, encrypted") else tr("With MicYou desktop, unencrypted, PCM only"),
                enabled = !busy, onSelectedIndexChange = { LinkHub.setProto(it) })
            if (ls.proto == LinkHub.PROTO_MM) GlassDropdownPreference(items = listOf(tr("Opus (less data, loss-resilient)"), tr("PCM (USB / hotspot)")), selectedIndex = codec, title = tr("Codec preference"),
                summary = (if (codec == 0) tr("About 45 kbps, recovers lost packets") else tr("About 800 kbps, uncompressed, lost packets are skipped")) + tr(". When this device receives, the sender uses this codec; when this device sends, it uses the receiver's setting (e.g. Receive codec in MicMask for PC), not this one") +
                    tr(". Changes are sent to connected devices right away"),
                onSelectedIndexChange = { codec = it; LinkHub.setCodecPref(it) })
            if (ls.proto == LinkHub.PROTO_MM) {
                GlassDropdownPreference(items = listOf(tr("Off"), tr("Auto (peer's return first, raw voice otherwise)"), tr("Peer's return only")), selectedIndex = ls.monMode, title = tr("Link monitor"),
                    summary = tr("The monitor plays what finally goes into the target app: while receiving & injecting, the received sound (e.g. what a PC voice changer sends back); when only sending with voice changing on here, this phone's changed voice; when only sending without voice changing, the other side sends back what it receives (low bitrate), or your raw voice if nothing comes back (labeled as raw). Use headphones") +
                        if (ls.monSrc.isNotEmpty()) "\n" + tr("Now: {0}{1}", ls.monSrc, if (ls.monMs >= 0) tr(" · latency {0} ms", ls.monMs) else "") else "",
                    onSelectedIndexChange = { LinkHub.setMonMode(it) })
                if (ls.monMode != 0) GlassDropdownPreference(items = listOf(tr("Original"), "+6 dB", "+12 dB", "+18 dB"), selectedIndex = ls.monGain, title = tr("Monitor volume"),
                    summary = tr("Turn up if the audio sent back is too quiet. Only affects what you hear in the monitor, not what goes into the target app or to the other side; a soft limiter prevents clipping"),
                    onSelectedIndexChange = { LinkHub.setMonGain(it) })
            }
            // Protocol revision 2 (B9b): stereo sending (off by default; alpha.10 removed "Experimental" and moved it below link monitor-back / monitor-back volume)
            if (ls.proto == LinkHub.PROTO_MM) SwitchPreference(checked = ls.stereoTx, onCheckedChange = { LinkHub.setStereoTx(it) }, title = tr("Stereo send"),
                summary = tr("Sends two channels only when sending the raw mic (voice changer off) and the other side supports stereo (new PC version). Good for recording music or ambience; older versions and phones automatically get mono. Many phone mics are mono, so turning this on may not give a stereo effect"))
            val ctxA = LocalContext.current
            // round8: when returning from the system authorization page (ON_RESUME), re-check; open directly if already allowed, no need to tap again
            var overlayPending by remember { mutableStateOf(false) }
            val lifeOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
            androidx.compose.runtime.DisposableEffect(lifeOwner) {
                val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
                    if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME && overlayPending) {
                        overlayPending = false
                        if (com.taocrypt.micmask.link.OverlayPerm.granted(ctxA, "returned from authorization page")) { LinkHub.setOverlay(true); com.taocrypt.micmask.link.LinkOverlayService.sync(ctxA) }
                        else toast(ctxA, tr("Overlay permission still not detected: allow MicMask to \"Display over other apps\" in system settings"))
                    }
                }
                lifeOwner.lifecycle.addObserver(obs)
                onDispose { lifeOwner.lifecycle.removeObserver(obs) }
            }
            SwitchPreference(checked = ls.overlay, onCheckedChange = { on ->
                if (on && !com.taocrypt.micmask.link.OverlayPerm.granted(ctxA, "open performance overlay")) {
                    toast(ctxA, tr("Allow MicMask to display over other apps, then turn this on again"))
                    overlayPending = true
                    runCatching { ctxA.startActivity(android.content.Intent(android.provider.Settings.ACTION_MANAGE_OVERLAY_PERMISSION, android.net.Uri.parse("package:" + ctxA.packageName)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { com.taocrypt.micmask.L.w("Failed to open overlay permission page: ${it.message}") }
                } else { LinkHub.setOverlay(on); com.taocrypt.micmask.link.LinkOverlayService.sync(ctxA) }
            }, title = tr("Performance overlay"), summary = tr("A small pill just below the status bar: end-to-end latency, jitter / buffer, loss, bitrate, peer inference time, CPU. Tap to switch full / compact; long-press, then drag to move"))
            // round10: unencrypted-in-tunnel is placed last (order: auto-connect → local name → transport protocol → codec preference → link monitor-back → stereo sending → performance floating window → unencrypted-in-tunnel)
            if (ls.proto == LinkHub.PROTO_MM) {
                var warnPlain by remember { mutableStateOf(false) }
                SwitchPreference(checked = ls.plainOn, onCheckedChange = { if (it) warnPlain = true else LinkHub.setPlain(false) }, title = tr("No encryption inside tunnels"),
                    summary = tr("Only for connections inside a VPN tunnel such as Tailscale / WireGuard / ZeroTier / EasyTier (the tunnel is already encrypted); skips audio encryption. LAN and direct internet connections are always encrypted. Both sides must turn it on; applies from the next connection"))
                if (warnPlain) WindowDialog(show = true, title = tr("No encryption inside tunnels"), onDismissRequest = { warnPlain = false }) {
                    Text(tr("When on, audio on connections inside a VPN tunnel is no longer encrypted by MicMask and is protected only by the tunnel (e.g. Tailscale's WireGuard); pairing-code authentication and control messages stay encrypted.\n\nLAN, hotspot and direct internet connections do not go through a tunnel and stay encrypted — that cannot be turned off. Turn it on?"), fontSize = 14.sp)
                    Row(Modifier.fillMaxWidth().padding(top = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(tr("Cancel"), onClick = { warnPlain = false }, modifier = Modifier.weight(1f))
                        TextButton(tr("Open"), onClick = { warnPlain = false; LinkHub.setPlain(true) }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                    }
                }
            }
            // Protocol revision 2 (E8): allow paired devices to switch this device voice (off by default)
            if (ls.proto == LinkHub.PROTO_MM) SwitchPreference(checked = ls.voiceRemote, onCheckedChange = { LinkHub.setVoiceRemote(it) }, title = tr("Let paired devices switch this phone's voice"),
                summary = tr("When on, a PC connected with the pairing code can see this phone's voice list and switch the current voice (encrypted connections only; this phone shows a notice every time). Off by default"))
            // alpha.25: "Voice conversion for the other party" moved from mode selection to the advanced section, independent of "Send" and "Receive"
            if (ls.proto == LinkHub.PROTO_MM) {
                var load by remember { mutableStateOf("") }
                LaunchedEffect(ls.vcNode) { while (ls.vcNode) { load = LinkHub.loadText(); kotlinx.coroutines.delay(2000) } }
                SwitchPreference(checked = ls.vcNode, onCheckedChange = { LinkHub.setVcNode(it) }, title = tr("Change voice for others"),
                    summary = when {
                        !ls.vcNode -> tr("Use this phone as an inference node: when a connected device (another phone or a PC) asks, change its voice with the current voice here and send it back. It only changes their voice; their sound is not injected here (turn on \"Receive\" for that)")
                        ls.vcServing.isNotEmpty() -> tr("Changing voice for \"{0}\" · {1}", ls.vcServing, ls.vcNodeLine.ifEmpty { load })
                        else -> tr("Waiting for a request") + (if (ls.vcNodeLine.isNotEmpty()) " · " + ls.vcNodeLine else "") + (if (load.isNotEmpty()) " · $load" else "")
                    } + if (ls.vcNode && st.liveOn) "\n" + tr("⚠ Voice changing is also running here: two inference jobs compete for CPU and may stutter") else "")
                if (ls.vcNode) {
                    // Round 6: pre-inference processing (reuse this device denoise / silence threshold / voiceprint threshold)
                    GlassDropdownPreference(items = listOf(tr("Follow this phone's setting"), tr("On"), tr("Off")), selectedIndex = ls.vcNodeDn, title = tr("Denoise peer's voice"),
                        summary = tr("Denoise before inference (this phone's input denoiser) so the peer's background noise is not voice-changed"), onSelectedIndexChange = { LinkHub.setVcNodeCfg(dn = it) })
                    SwitchPreference(checked = ls.vcNodeGate, onCheckedChange = { LinkHub.setVcNodeCfg(gate = it) }, title = tr("Skip inference when the peer is silent"),
                        summary = tr("Uses this phone's silence gate: blocks where the peer is not talking return silence directly, saving compute and keeping noise from being \"sung\""))
                    SwitchPreference(checked = ls.vcNodeVp, onCheckedChange = { LinkHub.setVcNodeCfg(vp = it) }, title = tr("Use the peer's voiceprint to filter others"),
                        summary = tr("If the peer has the voiceprint gate on, its voiceprint is sent here and checked before inference (needs the voiceprint model on this phone)"))
                }
                SwitchPreference(checked = ls.vcAuto, onCheckedChange = { LinkHub.setVcAuto(it) }, title = tr("Ask the other side to change my voice"),
                    summary = tr("While \"Receive\" is on here, connecting to a device with \"Change voice for others\" on asks it to change your voice: your raw voice goes out and the changed voice coming back is injected here. Turn off for plain send/receive only"))
            }
            ArrowPreference(title = tr("How to use"), summary = tr("PC, USB, across networks (EasyTier / Tailscale)"), onClick = { help = true })
        } }
    }
    if (rename) DeviceNameDialog { rename = false }
    if (help) WindowDialog(show = true, title = tr("How to use"), onDismissRequest = { help = false }) {
        // Long description: body goes into a height-limited scroll area (no fixed height, at most 55% of screen height), "Got it" fixed below so it is not cropped by the dialog
        val maxH = (androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp * 0.55f).dp
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Text(modifier = Modifier.fillMaxWidth().heightIn(max = maxH).verticalScroll(rememberScrollState()), text = (if (ls.proto == LinkHub.PROTO_MM) listOf(
                tr("· Encrypted: the pairing code derives the keys (SPAKE2 + AES-GCM); without the code nobody can connect or listen."),
                tr("· PC: install MicMask desktop and turn on Receive, then tap it here and enter the code shown on the PC. Over USB: click \"One-click USB connect\" in MicMask desktop (or run adb reverse tcp:47310 tcp:47310), then in Send enter 127.0.0.1. Over USB this phone's Receive port is taken by the mapping, so audio from the PC comes back on this Send connection (two-way on one connection); just keep Receive on."),
                tr("· Phone to phone: turn on \"Receive\" on one (injection needs Shizuku / root / system permission mode) and tap it under \"Send\" on the other; the same 5 GHz Wi-Fi or one phone's hotspot works best."),
                tr("· Across networks: after joining both devices with EasyTier, Tailscale or ZeroTier, enter the other side's address marked VPN (search doesn't cross subnets). Timeouts usually mean the PC firewall blocks TCP/UDP 47310; Windows often treats virtual adapters as Public networks."),
                tr("· Auto-connect: devices you've connected to are remembered by device ID (even if the IP changes), connected when the app opens, and reconnected after drops."),
                tr("· Remote connection: at the bottom of the Link page (collapsed by default). When the two devices are not on the same network, turn it on, download the plugin, sign in to the same Tailscale account, then pick the other device from the list."),
                tr("· Scan: once the receiver turns on \"Receive\", its page shows a QR code. Tap \"Scan\" on the sender to connect without typing the address or pairing code."),
                tr("· Send and receive together: \"Send\" and \"Receive\" can both be on. What is sent is picked automatically: while receiving & injecting, the real mic (received sound is never sent back); otherwise the changed voice if voice changing is on here; else your raw voice. While voice changing runs, received sound plays on the speaker instead."),
                tr("· Change voice for others (Advanced): this phone acts as an inference node, changing a connected device's voice and sending it back; it does not inject their sound. While \"Receive\" is on, connecting to a device with \"Change voice for others\" on automatically asks it to change your voice (can be turned off in Advanced)."),
                tr("· Voice changer software on a PC (RVC etc.): on the phone turn on \"Send\" and \"Receive\" and connect to the PC; on the PC turn on \"Receive\" and \"Send\", set \"Play to\" as the software's input and route the software's output back into the PC's \"Input\". The phone sends raw voice, the software processes it and sends it back, and the phone injects it into the target app."),
                tr("· Monitor: plays what finally goes into the target app — while receiving & injecting you hear the sound that came back and was injected; when only sending, this phone's changed voice."),
                tr("· Choppy across networks: when UDP can't get through, audio goes over TCP with more delay and dropouts, and the receive buffer grows automatically. Allowing UDP 47310 in the Windows firewall usually lets it switch to UDP."),
            ) else listOf(
                tr("· Not encrypted: use only on your own Wi-Fi or hotspot; on public networks others could capture the audio."),
                tr("· PC: install and open the MicYou desktop app, then pick it or enter the PC's IP. For USB, run adb reverse tcp:8554 tcp:8554 on the PC and enter 127.0.0.1."),
                tr("· Phone to phone: turn on \"Receive\" on one (injection needs Shizuku/root/system permission mode) and pick it under \"Send\" on the other; the same 5 GHz Wi-Fi or one phone's hotspot works best."),
                tr("· PC → phone is not supported yet (the MicYou desktop app only receives); planned for a later version. Receive only supports PCM, so the MicYou Android app (Opus) cannot send to it yet."),
            )).joinToString("\n\n"), fontSize = 14.sp, lineHeight = 21.sp)
            TextButton(tr("Got it"), onClick = { help = false }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
        }
    }
}

/* phone15: Settings › Other › Device name entry removed; renaming is now only in the link page "Advanced › Local name" (same dialog, unchanged functionality) */

@Composable
private fun DeviceNameDialog(onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    val ls by LinkHub.state.collectAsStateWithLifecycle()
    var v by remember { mutableStateOf(ls.name) }
    val clean = LinkHub.sanitizeName(v)
    WindowDialog(show = true, title = tr("Device name"), summary = tr("The name others see when searching and connecting, up to 24 characters"), onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(value = v, onValueChange = { v = it.take(32) }, label = tr("Device name"), singleLine = true, modifier = Modifier.fillMaxWidth())
            Text(if (clean.isEmpty()) tr("Leave empty to use the default \"{0}\"", LinkHub.defaultDeviceName()) else if (clean != v.trim()) tr("Will show as \"{0}\" (unsupported symbols removed)", clean) else tr("Letters, digits, spaces and _ . - are allowed"),
                fontSize = 13.sp, color = MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Reset to defaults"), onClick = { LinkHub.setDeviceName(""); toast(ctx, tr("Default name restored")); onDismiss() }, modifier = Modifier.weight(1f))
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("Save"), onClick = {
                    val n = LinkHub.setDeviceName(clean)
                    toast(ctx, if (ls.rxOn && ls.rxPeer != null) tr("Saved; takes effect next time Receive starts") else tr("Device name changed to \"{0}\"", n)); onDismiss()
                }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}



// ------------------------------------------------------------------ Link › Remote connection (Tailscale, experimental) (round 5, same as desktop version; moved from Settings to the link page in alpha.17)

/** Settings page: toggle → first-time notes (terms / privacy / trademark) → download plugin (progress) → browser login → show tailnet address; log out and delete the plugin */
@Composable
internal fun TailscaleSetting() {
    val ctx = LocalContext.current
    val ts by LinkTailscale.state.collectAsStateWithLifecycle()
    var asking by remember { mutableStateOf(false) }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    val primary = MiuixTheme.colorScheme.primary
    fun open(u: String) = runCatching { ctx.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(u)).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)) }
        .onFailure { toast(ctx, tr("No browser available")) }
    Card(Modifier.fillMaxWidth().padding(LinkPad)) {
        SwitchPreference(checked = ts.enabled || asking, onCheckedChange = { on ->
            if (on) { if (!LinkTailscale.supported()) toast(ctx, tr("This phone isn't 64-bit arm64; the plugin has no build for it")) else if (LinkTailscale.consented) LinkTailscale.enable() else asking = true }
            else { asking = false; LinkTailscale.disable() }
        }, title = tr("Connect remotely via Tailscale"),
            summary = tr("Link audio between devices on different networks (4G ↔ home Wi-Fi). Requires downloading a plugin (not bundled) and signing in to a Tailscale account or your own Headscale; on the same Wi-Fi the direct link is still used."))
        Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if (asking) {
                Text(tr("Before you turn it on"), fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
                listOf(
                    tr("· The plugin is downloaded from the GitHub release page (size per the manifest, shown while downloading; mirrors are speed-tested automatically) and loaded only after its SHA-256 matches the manifest. Nothing is downloaded or contacted unless you turn this on."),
                    tr("· The control server (Tailscale Inc. or your Headscale) learns your account, device name, OS, tailnet address, public address and online status. Audio is end-to-end encrypted (WireGuard plus MicMask's own encryption); relays can't see it either."),
                    tr("· Telemetry is off by default: no logs are uploaded to log.tailscale.com. The node runs inside the app process; the remote connection drops when the app is frozen or closed by the system."),
                    tr("· Using Tailscale's hosted service means you agree to its Terms of Service and Privacy Policy. Tailscale is a trademark of Tailscale Inc.; this feature is not an official Tailscale product."),
                ).forEach { Text(it, fontSize = 13.sp, color = summary) }
                Row(horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Text(tr("Terms of Service"), fontSize = 14.sp, color = primary, modifier = Modifier.clickable { open(LinkTailscale.TERMS) })
                    Text(tr("Privacy Policy"), fontSize = 14.sp, color = primary, modifier = Modifier.clickable { open(LinkTailscale.PRIVACY) })
                }
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    TextButton(tr("Cancel"), onClick = { asking = false }, modifier = Modifier.weight(1f))
                    TextButton(tr("Agree and turn on"), onClick = { asking = false; LinkTailscale.setConsented(true); LinkTailscale.enable() }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
            if (ts.enabled) {
                val c = when (ts.phase) { LinkTailscale.ERROR -> MiuixTheme.colorScheme.error; LinkTailscale.RUNNING -> primary; else -> summary }
                Text(when (ts.phase) {
                    LinkTailscale.RUNNING -> tr("Online · tailnet {0}", ts.tailnet.ifEmpty { "?" })
                    LinkTailscale.ERROR -> tr("Error: {0}", ts.message)
                    else -> ts.message.ifEmpty { tr("Preparing…") }
                }, fontSize = 14.sp, color = c)
                if (ts.phase == LinkTailscale.DOWNLOADING && ts.progress >= 0f) Text(tr("Downloaded {0}%", (ts.progress * 100).toInt()), fontSize = 13.sp, color = summary)
                ts.loginUrl?.let { u ->
                    TextButton(tr("Log in in browser"), onClick = { open(u) }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
                    Text(tr("This turns \"Online\" automatically after you sign in. You can also copy the URL and sign in on another device (tap here to copy)"), fontSize = 13.sp, color = summary,
                        modifier = Modifier.clickable { copyText(ctx, u, tr("Sign-in URL copied")) })
                }
                if (ts.phase == LinkTailscale.RUNNING) {
                    ts.ips.forEach { ip -> Text("$ip  ·  Tailscale", fontSize = 13.sp, color = summary, fontFamily = FontFamily.Monospace, modifier = Modifier.clickable { copyText(ctx, ip, tr("Address copied")) }) }
                    if (ts.selfName.isNotEmpty()) Text(ts.selfName, fontSize = 13.sp, color = summary, fontFamily = FontFamily.Monospace)
                    Text(tr("Tailnet addresses are added to \"This device's addresses\" and the QR code on the Link page; when sending, pick a device under \"Devices in Tailscale\"."), fontSize = 13.sp, color = summary)
                    if (ts.health.isNotEmpty()) Text(tr("Note: {0}", ts.health.joinToString("；")), fontSize = 13.sp, color = summary)
                }
                if (ts.phase == LinkTailscale.ERROR || ts.phase == LinkTailscale.NOT_PUBLISHED)
                    Text(tr("Retry"), fontSize = 14.sp, color = primary, modifier = Modifier.clickable { LinkTailscale.enable() })
                if (ts.phase == LinkTailscale.PAUSED)
                    Text(tr("Start"), fontSize = 14.sp, color = primary, modifier = Modifier.clickable { LinkTailscale.enable() })
            }
            if (ts.notice.isNotEmpty()) Text(ts.notice, fontSize = 13.sp, color = MiuixTheme.colorScheme.error)
            var ctl by remember { mutableStateOf(LinkTailscale.controlUrl) }
            TextField(value = ctl, onValueChange = { ctl = it.trim().take(200) }, label = tr("Control server (empty = Tailscale; for your own Headscale enter https://…)"), singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
            if (ctl != LinkTailscale.controlUrl) Text(tr("Save (takes effect after turning the switch off and on)"), fontSize = 14.sp, color = primary, modifier = Modifier.clickable { LinkTailscale.setControlUrl(ctl); toast(ctx, tr("Saved")) })
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (ts.pluginVersion.isNotEmpty()) Text(tr("Plugin {0} · telemetry upload: off", ts.pluginVersion), fontSize = 13.sp, color = summary)
                Spacer(Modifier.weight(1f))
                Text(tr("Log out and remove plugin"), fontSize = 14.sp, color = primary, modifier = Modifier.clickable { LinkTailscale.logoutAndRemove(); asking = false })
            }
        }
    }
}
