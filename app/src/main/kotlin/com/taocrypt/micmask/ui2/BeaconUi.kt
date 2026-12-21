package com.taocrypt.micmask.ui2

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLinkStyles
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.beacon.Notice
import com.taocrypt.beacon.Slot
import com.taocrypt.micmask.BeaconHub
import com.taocrypt.micmask.BuildConfig
import com.taocrypt.micmask.L
import com.taocrypt.micmask.tr
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.Checkbox
import top.yukonga.miuix.kmp.basic.Icon
import top.yukonga.miuix.kmp.basic.IconButton
import top.yukonga.miuix.kmp.basic.LinearProgressIndicator
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Close
import top.yukonga.miuix.kmp.preference.ArrowPreference
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import java.net.HttpURLConnection
import java.net.URL

/*
 * Beacon-related UI: first-launch consent dialog, dialog announcements, banner, promo slot cards, feedback page, privacy notes page.
 * When BeaconHub.enabled=false (source / local build): the consent dialog only keeps the disclaimer, announcements/banner/promo slots are not shown, and the feedback page is replaced with QQ group, Tencent Channel, and GitHub Issues.
 */


// ------------------------------------------------------------------ Explanatory text (shared by the consent dialog and privacy page)

/** Information collection notes: title to body text */
internal fun privacySections(): List<Pair<String, String>> = listOf(
    tr("Basic stats (on while you use the app)") to tr("• App launches (to count active users)\n• Views and clicks of announcements and recommendations\n• App version, system language, a random install ID\nNo device model, OS version or feature usage."),
    tr("Anonymous analytics (optional) also collects") to tr("• App version, phone model and OS version, processor (SoC) model and core count\n• Feature usage events, such as starting/stopping AI voice changing (ai_start / ai_stop), switching voices, applying presets, file conversion and text-to-speech, with numbers like duration, tier, inference time and load (used to pick default tiers per device)\n• On a crash, the exception class name and a few stack frames of this app\n• A randomly generated install ID (not linked to your identity; changes when you reinstall)"),
    tr("Never collected") to tr("• Recordings, audio content or your converted voice\n• Voice models or the text you enter for text-to-speech\n• Accounts, phone number, contacts, SMS, precise location or other personal information"),
    tr("Other network use") to tr("Fetching announcements and recommendations sends the version, system language and install ID. When you submit feedback, what you write, your contact info, and any logs and screenshots you choose to attach are uploaded. When you sponsor via Afdian from inside the app, the order link includes the install ID to link your sponsorship and turn off promotions; it is never shown on the sponsor wall."),
    tr("You can always") to tr("Turn off anonymous analytics in About → Other. \"Allow anonymous analytics\" is checked by default in the consent dialog; uncheck it to keep only basic stats."),
)

/** Disclaimer key points (full text: see About → Disclaimer) */
internal fun disclaimerPoints(): String = tr("• MicMask is for entertainment and learning only\n• Do not use it for fraud, impersonation, harassment, infringing others' voice or likeness rights, or any other illegal purpose\n• Third-party voice models, sounds and assets belong to their original authors/rights holders; make sure you are authorized before use\n• You bear all consequences of using this software; the author and contributors accept no liability")

// ------------------------------------------------------------------ Simple markdown: # heading, - list, **bold**, [text](link)

private val inlineMd = Regex("""\*\*(.+?)\*\*|\[([^\]]+)]\((https?://[^)\s]+)\)""")

@Composable
private fun md(src: String): AnnotatedString {
    val link = TextLinkStyles(SpanStyle(color = MiuixTheme.colorScheme.primary))
    return remember(src, link) {
        buildAnnotatedString {
            src.lines().forEachIndexed { i, raw ->
                if (i > 0) append('\n')
                var l = raw.trimEnd()
                val head = l.startsWith("#")
                when {
                    head -> l = l.trimStart('#').trim()
                    l.trimStart().startsWith("- ") || l.trimStart().startsWith("* ") -> l = "• " + l.trimStart().drop(2)
                }
                val start = length
                var pos = 0
                for (m in inlineMd.findAll(l)) {
                    append(l.substring(pos, m.range.first))
                    val bold = m.groups[1]?.value
                    if (bold != null) withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(bold) }
                    else withLink(LinkAnnotation.Url(m.groupValues[3], link)) { append(m.groupValues[2]) }
                    pos = m.range.last + 1
                }
                append(l.substring(pos))
                if (head) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, length)
            }
        }
    }
}

// ------------------------------------------------------------------ First-launch consent dialog

/**
 * Consent dialog shown on first launch (or after CONSENT_VERSION is bumped). [show] is controlled by V2App: it becomes true only after the import dialog and update dialog have both finished.
 * "Agree and continue" → acceptConsent(checked state); "Disagree" → exit the App.
 */
@Composable
fun BeaconConsentDialog(show: Boolean, onDone: () -> Unit) {
    if (!show) return
    val ctx = LocalContext.current
    val beacon = BeaconHub.enabled
    var stats by remember { mutableStateOf(true) }  // Checked by default on first launch (alpha94), can be unchecked
    WindowDialog(show = true, title = if (beacon) tr("Please read before use") else tr("Disclaimer"),
        onDismissRequest = {}) {
        Column {
            Column(Modifier.fillMaxWidth().heightIn(max = 380.dp).verticalScroll(rememberScrollState())) {
                if (beacon) {
                    Text(tr("Data collection"), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                    privacySections().forEach { (t, b) ->
                        Text(t, fontWeight = FontWeight.Medium, fontSize = 13.sp, modifier = Modifier.padding(top = 6.dp))
                        Text(b, fontSize = 13.sp, lineHeight = 19.sp, color = Dim)
                    }
                    Spacer(Modifier.height(14.dp))
                    Text(tr("Disclaimer"), fontWeight = FontWeight.Bold, fontSize = 15.sp)
                    Spacer(Modifier.height(6.dp))
                }
                Text(disclaimerPoints(), fontSize = 13.sp, lineHeight = 19.sp)
                Text(tr("Full text: Settings → About MicMask → Disclaimer."), fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 8.dp))
            }
            if (beacon) {
                Spacer(Modifier.height(12.dp))
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable { stats = !stats }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state = ToggleableState(stats), onClick = { stats = !stats })
                    Spacer(Modifier.width(10.dp))
                    Column(Modifier.weight(1f)) {
                        Text(tr("Allow anonymous statistics"), fontSize = 14.sp)
                        Text(tr("Optional, helps improve compatibility; the app works fine if you uncheck it, keeping only basic stats"), fontSize = 11.sp, color = Dim)
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Disagree"), onClick = { (ctx as? Activity)?.finishAffinity() }, modifier = Modifier.weight(1f))
                TextButton(tr("Agree and continue"), onClick = { BeaconHub.acceptConsent(ctx, stats && beacon); onDone() },
                    modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

// ------------------------------------------------------------------ dialog announcements

/** Announcement type label: normal is not shown; important = important announcement / risk = risk alert / event = event notice (colors match the SDK built-in dialog) */
@Composable
private fun NoticeKindTag(n: Notice, modifier: Modifier = Modifier) {
    val (label, color) = when (n.kind) {
        "important" -> tr("Important") to Color(0xFF2F6FEB)
        "risk" -> tr("Risk alert") to Color(0xFFD1242F)
        "event" -> tr("Event") to Color(0xFFBF8700)
        else -> return
    }
    Text(label, fontSize = 11.sp, fontWeight = FontWeight.Medium, color = color,
        modifier = modifier.background(color.copy(alpha = 0.12f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
}

/**
 * Announcement header image: only takes up space once loaded successfully, width fills the available space, keeps the original aspect ratio (clamped between [minRatio]:1 ~ 3:1), rounded-corner crop.
 * Do not also add heightIn: when it conflicts with aspectRatio the image is drawn beyond its own bounds, covering the title and body (the alpha93 banner problem).
 */
@Composable
private fun NoticeHeaderImage(n: Notice, modifier: Modifier = Modifier, minRatio: Float = 1f) {
    val img = rememberBeaconImage(n.image, header = true) ?: return
    val ratio = (img.width.toFloat() / img.height.coerceAtLeast(1)).coerceIn(minRatio, 3f)
    Box(modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(12.dp))) {
        Image(img, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

/** Dialog body: type label + header image + Markdown body (scrollable) */
@Composable
private fun NoticeBody(n: Notice) {
    Column(Modifier.fillMaxWidth().heightIn(max = 420.dp).verticalScroll(rememberScrollState())) {
        if (n.kind in KINDS) { NoticeKindTag(n); Spacer(Modifier.height(10.dp)) }
        NoticeHeaderImage(n, Modifier.padding(bottom = 12.dp))
        if (n.body.isNotBlank()) Text(md(n.body), fontSize = 14.sp, lineHeight = 21.sp)
    }
    Spacer(Modifier.height(12.dp))
}

private val KINDS = setOf("important", "risk", "event")

/**
 * dialog announcements pop up one by one (forced-read ack first); do not pop up when [blocked] (voice conversion in progress, consent/update/import dialog in progress, blocking announcement showing).
 * - Normal: dismissible; tapping a button also dismisses.
 * - force=ack forced read: cannot be dismissed by tapping outside / back; the first button (defaults to "I have read it") becomes tappable only after the ackSeconds countdown ends,
 *   tapping it calls markNoticeAcked (same rev will not pop up again; a backend content change requires confirmation again) and opens its link; other buttons only open their link without dismissing.
 *   During voice conversion, like normal announcements, wait until it stops before popping up (do not interrupt a call); if interrupted and shown again later, the countdown restarts.
 */
@Composable
fun BeaconNoticeDialogs(blocked: Boolean) {
    val ctx = LocalContext.current
    val n = BeaconHub.dialogQueue.firstOrNull()
    if (blocked || n == null) return
    LaunchedEffect(n.id) { BeaconHub.noticeShown(n) }
    val ack = n.force == "ack"
    // "No longer prompt": only for normal announcements that pop up repeatedly (daily / every_launch); when checked, recorded on dismissal so the same version will not pop up again
    val canMute = !ack && n.frequency != "once"
    var mute by remember(n.id) { mutableStateOf(false) }
    val close = {
        if (canMute && mute) BeaconHub.noticeMuted(n)
        if (BeaconHub.dialogQueue.isNotEmpty()) BeaconHub.dialogQueue.removeAt(0); Unit
    }
    var left by remember(n.id) { mutableStateOf(if (ack) n.ackSeconds.coerceIn(0, 60) else 0) }
    if (ack) LaunchedEffect(n.id) { while (left > 0) { kotlinx.coroutines.delay(1000); left-- } }
    WindowDialog(show = true, title = n.title.ifBlank { tr("Announcement") }, onDismissRequest = { if (!ack) close() }) {
        Column {
            NoticeBody(n)
            if (ack) {
                val first = n.buttons.firstOrNull()
                val okText = first?.text?.ifBlank { null } ?: tr("I have read it")
                n.buttons.drop(1).take(2).forEach { b ->
                    TextButton(b.text.ifBlank { tr("Open") }, onClick = { BeaconHub.noticeClick(n, b.text); b.url?.let { openUrl(ctx, it) } },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
                }
                TextButton(if (left > 0) "$okText（$left）" else okText, enabled = left <= 0, onClick = {
                    BeaconHub.noticeAcked(n)
                    first?.let { b -> BeaconHub.noticeClick(n, b.text); b.url?.let { openUrl(ctx, it) } }
                    close()
                }, modifier = Modifier.fillMaxWidth(), colors = ButtonDefaults.textButtonColorsPrimary())
            } else {
                if (canMute) Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp)).clickable { mute = !mute }.padding(vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(state = ToggleableState(mute), onClick = { mute = !mute })
                    Spacer(Modifier.width(8.dp))
                    Text(tr("Don't show again"), fontSize = 14.sp, color = Dim)
                }
                NoticeButtons(n, primaryLast = true) { close() }
                if (n.buttons.isEmpty()) TextButton(tr("Got it"), onClick = { close() }, modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}

/**
 * Blocking announcement (force=block, e.g. service shutdown maintenance): covers the whole App while in effect, back / tapping outside cannot dismiss it;
 * buttons only open links (the dialog stays), "Recheck" re-fetches the config (automatically disappears when taken offline/expired on the backend), "Exit" ends the App.
 * [blocked]: during voice conversion (do not interrupt an ongoing call, pop up immediately after it stops; toggleLive rejects starting new voice conversion in the meantime), defer while import/update dialogs are showing.
 */
@Composable
fun BeaconBlockDialog(blocked: Boolean): Boolean {
    val n = BeaconHub.blockingNotice() ?: return false
    if (blocked) return false
    val ctx = LocalContext.current
    LaunchedEffect(n.id) { BeaconHub.noticeShown(n) }
    WindowDialog(show = true, title = n.title.ifBlank { tr("Temporarily unavailable") }, onDismissRequest = {}) {
        Column {
            NoticeBody(n)
            n.buttons.filter { it.url != null }.take(2).forEach { b ->
                TextButton(b.text.ifBlank { tr("Open") }, onClick = { BeaconHub.noticeClick(n, b.text); openUrl(ctx, b.url!!) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                TextButton(tr("Check again"), onClick = { BeaconHub.fetch() }, modifier = Modifier.weight(1f))
                TextButton(tr("Exit"), onClick = { (ctx as? Activity)?.finishAffinity() }, modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
    return true
}

@Composable
private fun NoticeButtons(n: Notice, primaryLast: Boolean, after: () -> Unit) {
    val ctx = LocalContext.current
    val btns = n.buttons.take(3)
    if (btns.isEmpty()) return
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        btns.forEachIndexed { i, b ->
            TextButton(b.text.ifBlank { tr("Open") }, onClick = {
                BeaconHub.noticeClick(n, b.text)
                b.url?.let { openUrl(ctx, it) }
                after()
            }, modifier = Modifier.weight(1f),
                colors = if (primaryLast && i == btns.lastIndex) ButtonDefaults.textButtonColorsPrimary() else ButtonDefaults.textButtonColors())
        }
    }
}

// ------------------------------------------------------------------ Banner

/** Banner announcement at the top of the voice conversion page (style=banner and not forced), dismissible (not shown again within this launch); with a type, a label is added before the title, with a header image it is shown above the body */
@Composable
fun BeaconBanners() {
    if (!BeaconHub.enabled) return
    BeaconHub.banners.toList().forEach { n ->
        LaunchedEffect(n.id) { BeaconHub.noticeShown(n) }
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp)) {
            Column(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 12.dp, end = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (n.kind in KINDS) { NoticeKindTag(n); Spacer(Modifier.width(8.dp)) }
                    Text(n.title.ifBlank { tr("Announcement") }, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f),
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    IconButton(onClick = { BeaconHub.banners.remove(n) }) {
                        Icon(MiuixIcons.Close, tr("Close"), tint = Dim, modifier = Modifier.size(18.dp))
                    }
                }
                NoticeHeaderImage(n, Modifier.padding(end = 12.dp, bottom = 8.dp), minRatio = 2.2f)  // Banner compressed into a wide strip
                if (n.body.isNotBlank()) Text(md(n.body), fontSize = 13.sp, lineHeight = 19.sp, color = Dim, modifier = Modifier.padding(end = 12.dp))
                if (n.buttons.isNotEmpty()) {
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.padding(end = 12.dp)) { NoticeButtons(n, primaryLast = true) { BeaconHub.banners.remove(n) } }
                }
            }
        }
    }
}

/**
 * Promo slot banner (alpha97): same appearance as a banner announcement, fixed "Promo" label before the title, slot.image as header image, subtitle as body;
 * tapping the card opens the link, dismissing only hides this item until 24:00 today; hidden during voice conversion.
 */
@Composable
fun BeaconSlotBanner(liveOn: Boolean) {
    val s = rememberSlot("banner", liveOn) ?: return
    val ctx = LocalContext.current
    val img = rememberBeaconImage(s.image, header = true)
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(bottom = 12.dp), onClick = { BeaconHub.openSlot(ctx, s) }) {
        Column(Modifier.padding(start = 16.dp, top = 8.dp, bottom = 12.dp, end = 4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                val c = Color(0xFF8250DF)
                Text(tr("Ad"), fontSize = 11.sp, fontWeight = FontWeight.Medium, color = c,
                    modifier = Modifier.background(c.copy(alpha = 0.12f), RoundedCornerShape(6.dp)).padding(horizontal = 7.dp, vertical = 2.dp))
                Spacer(Modifier.width(8.dp))
                Text(s.title, fontWeight = FontWeight.Medium, fontSize = 15.sp, modifier = Modifier.weight(1f),
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                IconButton(onClick = { BeaconHub.dismissSlotItem(s, "banner") }) {
                    Icon(MiuixIcons.Close, tr("Close ad"), tint = Dim, modifier = Modifier.size(18.dp))
                }
            }
            img?.let {
                val ratio = (it.width.toFloat() / it.height.coerceAtLeast(1)).coerceIn(2.2f, 3f)
                Box(Modifier.padding(end = 12.dp, bottom = 8.dp).fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(12.dp))) {
                    Image(it, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                }
            }
            if (s.subtitle.isNotBlank()) Text(s.subtitle, fontSize = 13.sp, lineHeight = 19.sp, color = Dim, modifier = Modifier.padding(end = 12.dp))
        }
    }
}

// ------------------------------------------------------------------ Promo slots

/**
 * Shared image cache for promo slot icons / announcement header images: LruCache measured in bytes (at most maxMemory/16), failed addresses are not retried within this launch.
 * Images come from backend uploads (/v1/img/<app>/<sha256>.<ext>, single image ≤5MB) or any https address.
 */
private val imgCache = object : android.util.LruCache<String, ImageBitmap>(((Runtime.getRuntime().maxMemory() / 1024) / 16).toInt()) {
    override fun sizeOf(key: String, value: ImageBitmap) = (value.width * value.height * (if (value.config == androidx.compose.ui.graphics.ImageBitmapConfig.Rgb565) 2 else 4)) / 1024
}
private val imgFailed = HashSet<String>()

private fun httpGet(url: String, limit: Int): ByteArray? = runCatching {
    val c = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000; readTimeout = 15000; instanceFollowRedirects = true
        setRequestProperty("User-Agent", "MicMask/${BuildConfig.VERSION_NAME}")
    }
    try {
        if (c.responseCode != 200) null else c.inputStream.use { input ->
            // Limit length while reading; give up directly when over the limit (do not read a huge file entirely into memory)
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16384); var total = 0
            while (true) { val n = input.read(buf); if (n < 0) break; total += n; if (total > limit) return@use null; out.write(buf, 0, n) }
            out.toByteArray()
        }
    } finally { c.disconnect() }
}.getOrNull()

/**
 * Following SponsorWall approach: first read the size, then downsample by powers of 2 to no smaller than [minSide] (short side) / [maxW] (width);
 * [opaque]=true uses RGB_565 to save memory (small icons), header images keep ARGB (PNG transparency).
 */
private suspend fun loadBeaconImage(url: String, minSide: Int, maxW: Int, opaque: Boolean): ImageBitmap? {
    if (!url.startsWith("https://") && !url.startsWith("http://")) return null
    val key = "$minSide|$maxW|$url"
    imgCache.get(key)?.let { return it }
    synchronized(imgFailed) { if (key in imgFailed) return null }
    val bmp = withContext(Dispatchers.IO) {
        httpGet(url, 5 shl 20)?.let { b ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            if (o.outWidth <= 0 || o.outHeight <= 0) return@let null
            var s = 1
            while (o.outWidth / (s * 2) >= maxW || (o.outWidth / (s * 2) >= minSide && o.outHeight / (s * 2) >= minSide)) s *= 2
            BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply {
                inSampleSize = s; inPreferredConfig = if (opaque) Bitmap.Config.RGB_565 else Bitmap.Config.ARGB_8888
            })?.asImageBitmap()
        }
    }
    if (bmp != null) imgCache.put(key, bmp) else synchronized(imgFailed) { imgFailed += key }
    return bmp
}

/** Promo slot icon: short side downsampled to ~160px */
private suspend fun loadSlotImage(url: String): ImageBitmap? = loadBeaconImage(url, 160, 4096, true)

@Composable
private fun rememberBeaconImage(url: String?, header: Boolean): ImageBitmap? {
    if (url.isNullOrBlank()) return null
    val w = LocalContext.current.resources.displayMetrics.widthPixels.coerceIn(480, 1080)
    val key = if (header) "4096|$w|$url" else "160|4096|$url"
    var img by remember(url, header) { mutableStateOf(imgCache.get(key)) }
    LaunchedEffect(url, header) { if (img == null) img = if (header) loadBeaconImage(url, 4096, w, false) else loadSlotImage(url) }
    return img
}

/**
 * Common promo slot rules (shared by all three styles): hidden during voice conversion ([liveOn]); not shown when the SDK is off, the slot has been dismissed, or there is no content;
 * impression and dismissal frequency control lives in [BeaconHub.slot] / [BeaconHub.slotViewed] / [BeaconHub.dismissSlotItem].
 * Do not place in the floating window, persistent notification, Shizuku authorization/permission guidance, or splash/interstitial screens.
 */
@Composable
private fun rememberSlot(position: String, liveOn: Boolean): Slot? {
    if (liveOn) return null
    val s = BeaconHub.slot(position) ?: return null
    LaunchedEffect(s.id, position) { BeaconHub.slotViewed(s, position) }
    return s
}

@Composable
private fun PromoTag(modifier: Modifier = Modifier) {
    Text(tr("Ad"), fontSize = 10.sp, color = Dim,
        modifier = modifier.background(MiuixTheme.colorScheme.surfaceContainerHigh, RoundedCornerShape(6.dp))
            .padding(horizontal = 6.dp, vertical = 1.dp))
}

@Composable
private fun SlotClose(s: Slot, position: String) = SlotClose { BeaconHub.dismissSlotItem(s, position) }

@Composable
private fun SlotClose(onClose: () -> Unit) {
    Box(Modifier.size(28.dp).clip(RoundedCornerShape(14.dp)).clickable { onClose() }, contentAlignment = Alignment.Center) {
        Icon(MiuixIcons.Close, tr("Close ad"), Modifier.size(16.dp), tint = Dim)
    }
}

@Composable
private fun slotImage(s: Slot): ImageBitmap? = rememberBeaconImage(s.image, header = false)

/**
 * Self-operated promo slot card. position: home_bottom / file_result / about / model_download.
 */
@Composable
fun BeaconSlotCard(position: String, liveOn: Boolean, modifier: Modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
    val s = rememberSlot(position, liveOn) ?: return
    val ctx = LocalContext.current
    val img = slotImage(s)
    Card(modifier, onClick = { BeaconHub.openSlot(ctx, s) }) {
        Box(Modifier.fillMaxWidth()) {
            Row(Modifier.fillMaxWidth().padding(14.dp), verticalAlignment = Alignment.CenterVertically) {
                img?.let {
                    Image(it, null, Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)), contentScale = ContentScale.Crop)
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f).padding(end = 64.dp)) {
                    Text(s.title, fontWeight = FontWeight.Medium, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (s.subtitle.isNotBlank()) Text(s.subtitle, fontSize = 12.sp, color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            Row(Modifier.align(Alignment.TopEnd).padding(top = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                PromoTag()
                SlotClose(s, position)
            }
        }
    }
}

/** Promo slot in the voice repository list (repo_list): same appearance as a repository voice item, with a "Promo" label beside the title and a dismiss button on the right */
@Composable
fun BeaconSlotRepoItem(position: String, liveOn: Boolean, modifier: Modifier) {
    val s = rememberSlot(position, liveOn) ?: return
    SlotRepoItemBody(s, modifier) { BeaconHub.dismissSlotItem(s, position) }
}

/** One item among multiple slots (alpha91 repo_list): impressions deduplicated by date|id|position, dismissing hides only this item today */
@Composable
fun BeaconSlotRepoItem(s: Slot, position: String, liveOn: Boolean, modifier: Modifier) {
    if (liveOn) return
    LaunchedEffect(s.id, position) { BeaconHub.slotViewed(s, position) }
    SlotRepoItemBody(s, modifier) { BeaconHub.dismissSlotItem(s, position) }
}

@Composable
private fun SlotRepoItemBody(s: Slot, modifier: Modifier, onClose: () -> Unit) {
    val ctx = LocalContext.current
    val img = slotImage(s)
    Card(modifier, onClick = { BeaconHub.openSlot(ctx, s) }) {
        Row(Modifier.padding(start = 16.dp, end = 8.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            img?.let {
                Image(it, null, Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop)
                Spacer(Modifier.width(12.dp))
            }
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(s.title, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f, fill = false))
                    Spacer(Modifier.width(6.dp))
                    PromoTag()
                }
                if (s.subtitle.isNotBlank()) Text(s.subtitle, fontSize = 13.sp, color = Dim, maxLines = 2, overflow = TextOverflow.Ellipsis)
            }
            SlotClose(onClose)
        }
    }
}

/** One-line text link (update: bottom of the update dialog) */
@Composable
fun BeaconSlotLink(position: String, liveOn: Boolean, modifier: Modifier = Modifier.fillMaxWidth()) {
    val s = rememberSlot(position, liveOn) ?: return
    val ctx = LocalContext.current
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        PromoTag()
        Spacer(Modifier.width(6.dp))
        Text(s.title, fontSize = 12.sp, color = MiuixTheme.colorScheme.primary, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).clip(RoundedCornerShape(6.dp)).clickable { BeaconHub.openSlot(ctx, s) }.padding(vertical = 4.dp))
        SlotClose(s, position)
    }
}

// ------------------------------------------------------------------ Sponsorship

/**
 * Tapping "Sponsor/support" pops up: choose a tier to jump to Afdian (the link automatically carries this device ID, the user fills in nothing),
 * or "Already sponsored? Enter order number" to bind the device after web payment / device change / reinstall.
 * Only pops up when Beacon is enabled; local builds open Afdian directly.
 */
@Composable
fun SponsorDialog(show: Boolean, onDismiss: () -> Unit) {
    if (!show) return
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val plans = remember { cachedPlans(ctx) }
    var bindMode by remember { mutableStateOf(false) }
    var orderNo by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var msg by remember { mutableStateOf<String?>(null) }
    val until = BeaconHub.sponsorUntil
    val fmt = remember { java.text.SimpleDateFormat("yyyy-MM-dd", java.util.Locale.US) }
    WindowDialog(show = true, title = tr("Sponsor"), onDismissRequest = onDismiss) {
        Column {
            if (until > System.currentTimeMillis()) Text(tr("Thanks for your support! Promotions on this device are hidden until {0}.", fmt.format(java.util.Date(until))),
                fontSize = 14.sp, color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(bottom = 8.dp))
            BeaconHub.deviceId?.let { id ->
                Row(Modifier.fillMaxWidth().padding(bottom = 10.dp).clip(androidx.compose.foundation.shape.RoundedCornerShape(10.dp))
                    .background(MiuixTheme.colorScheme.secondaryContainer)
                    .clickable {
                        ctx.getSystemService(android.content.ClipboardManager::class.java)
                            ?.setPrimaryClip(android.content.ClipData.newPlainText(tr("Device ID"), id))
                        android.widget.Toast.makeText(ctx, tr("Device ID copied"), android.widget.Toast.LENGTH_SHORT).show()
                    }.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(tr("Device ID"), fontSize = 12.sp, color = Dim)
                        Text(id, fontSize = 13.sp, fontFamily = androidx.compose.ui.text.font.FontFamily.Monospace, maxLines = 1,
                            overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                    }
                    Text(tr("Copy"), fontSize = 14.sp, color = MiuixTheme.colorScheme.primary, modifier = Modifier.padding(start = 8.dp))
                }
            }
            if (!bindMode) {
                Text(tr("Paying from here links this device automatically: your name goes on the sponsor wall, and promotions in all my apps are turned off while your sponsorship lasts (restart the app after paying). Write any message you like; no code needed."),
                    fontSize = 14.sp, lineHeight = 21.sp, color = Dim)
                Spacer(Modifier.height(12.dp))
                val list = plans.ifEmpty { listOf(SponsorPlan(AboutLinks.DONATE_PLAN, tr("Monthly sponsorship"), 5.0, "")) }
                list.forEach { p ->
                    TextButton(if (p.price > 0) "${p.title} · ¥${java.text.DecimalFormat("0.##").format(p.price)}" else p.title,
                        onClick = { onDismiss(); openUrl(ctx, BeaconHub.donateUrl(p.id)) },
                        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp), colors = ButtonDefaults.textButtonColorsPrimary())
                }
                TextButton(tr("Custom amount"), onClick = { onDismiss(); openUrl(ctx, BeaconHub.donateUrl(null)) },
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp))
                TextButton(tr("Already sponsored? Enter order number"), onClick = { bindMode = true; msg = null }, modifier = Modifier.fillMaxWidth())
            } else {
                Text(tr("If you paid on the web, switched phones or reinstalled, copy the order number from \"My orders\" on Afdian and paste it here. Each sponsor can link up to 3 devices; a new one replaces the oldest."),
                    fontSize = 14.sp, lineHeight = 21.sp, color = Dim)
                Spacer(Modifier.height(12.dp))
                TextField(value = orderNo, onValueChange = { v -> orderNo = v.filter { it.isLetterOrDigit() }.take(40) }, label = tr("Afdian order number"),
                    singleLine = true, modifier = Modifier.fillMaxWidth())
                msg?.let { Text(it, fontSize = 13.sp, color = Dim, modifier = Modifier.padding(top = 8.dp)) }
                Spacer(Modifier.height(12.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    TextButton(tr("Back"), onClick = { bindMode = false; msg = null }, modifier = Modifier.weight(1f))
                    TextButton(if (busy) tr("Linking…") else tr("Link this device"), enabled = !busy && orderNo.length >= 10, onClick = {
                        busy = true; msg = null
                        scope.launch {
                            val r = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) { BeaconHub.bindSponsor(orderNo) }
                            busy = false
                            msg = when (r.code) {
                                "ok" -> tr("Linked. Promotions are hidden until {0}.", fmt.format(java.util.Date(r.until))) +
                                    (if (r.evicted > 0) tr(" (Each sponsor can link up to {0} devices; the oldest linked device was replaced.)", r.maxDevices) else "")
                                "not_found" -> tr("Order not found. Check the number; if you just paid, try again in a minute or two.")
                                "limit" -> if (r.nextAt > 0) tr("This sponsorship has used up its order-number links (max 3 per 30 days). Try again after {0}, or contact the author in the group.", fmt.format(java.util.Date(r.nextAt)))
                                    else tr("This sponsorship has used up its order-number links (max 3 per 30 days). Please try again later or contact the author in the group.")
                                "expired" -> tr("This sponsorship has expired.")
                                "rate_limited" -> tr("Too many attempts. Please try again in an hour.")
                                "network" -> tr("Network error. Please try again later.")
                                else -> tr("Can't link right now ({0}). Please try again later.", r.code)
                            }
                        }
                    }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
                }
            }
        }
    }
}

// ------------------------------------------------------------------ Privacy notes page

@Composable
fun PrivacyPage() {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        if (!BeaconHub.enabled) {
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp).padding(top = 12.dp)) {
                Text(tr("This build has no statistics/feedback backend (source or local build); no statistics are uploaded."), fontSize = 14.sp, lineHeight = 22.sp,
                    modifier = Modifier.padding(16.dp))
            }
        }
        privacySections().forEach { (t, b) ->
            SmallTitle(t)
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                Text(b, fontSize = 14.sp, lineHeight = 22.sp, modifier = Modifier.padding(16.dp))
            }
        }
        Text(tr("Voice changing, recording and model inference all run on your device; recordings and models are never uploaded."), fontSize = 12.sp, color = Dim,
            modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
    }
}

// ------------------------------------------------------------------ Feedback page

private const val MB = 1L shl 20
private const val MAX_FILE = 8 * MB
private const val MAX_TOTAL = 12 * MB
private const val MAX_SHOTS = 3

private data class Shot(val uri: Uri, val name: String, val size: Long)

private fun fmtSize(b: Long) = if (b >= MB) "%.1f MB".format(b / MB.toDouble()) else "${(b + 1023) / 1024} KB"

@Composable
fun FeedbackPage(liveTier: Int, speakerMode: Boolean) {
    val ctx = LocalContext.current
    if (!BeaconHub.enabled) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding()) {
            com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
            SmallTitle(tr("Feedback channels"))
            Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                ArrowPreference(title = tr("Join the community"), summary = tr("QQ group {0}", AboutLinks.QQ_GROUP_NO), onClick = { openQqGroup(ctx) })
                ArrowPreference(title = tr("Join the QQ Channel"), summary = tr("Group full? Join channel {0}", AboutLinks.QQ_CHANNEL_NO), onClick = { openQqChannel(ctx) })
                ArrowPreference(title = tr("Report an issue"), summary = tr("GitHub Issues; attach logs for faster diagnosis"), onClick = { openUrl(ctx, AboutLinks.ISSUES) })
            }
            Text(tr("In-app feedback is not enabled in this build (source or local build); please use the channels above. Logs can be exported in Settings → Logs."), fontSize = 12.sp, color = Dim,
                modifier = Modifier.padding(horizontal = 24.dp, vertical = 16.dp))
        }
        return
    }
    val scope = rememberCoroutineScope()
    var content by remember { mutableStateOf("") }
    var contact by remember { mutableStateOf("") }
    var withLog by remember { mutableStateOf(true) }
    var shots by remember { mutableStateOf(listOf<Shot>()) }
    var busy by remember { mutableStateOf(false) }
    var stage by remember { mutableStateOf("") }
    val toast = { m: String -> Toast.makeText(ctx, m, Toast.LENGTH_LONG).show() }
    // round9 (user 12-15 16:48): when the feedback API returns 405, show a dialog guiding to the Tencent Channel "bug feedback" section
    var fb405 by remember { mutableStateOf(false) }
    if (fb405) WindowDialog(show = true, title = tr("Feedback not sent"), onDismissRequest = { fb405 = false }) {
        Column {
            Text(tr("The feedback service can't accept submissions right now (405). Please report it in the \"Bug reports\" section of our Tencent QQ Channel, and attach your logs (export them on the Logs page) to help us pin it down."), fontSize = 14.sp)
            TextButton(tr("Open QQ Channel"), onClick = { fb405 = false; openQqChannel(ctx) }, modifier = Modifier.fillMaxWidth().padding(top = 12.dp),
                colors = ButtonDefaults.textButtonColorsPrimary())
            TextButton(tr("Got it"), onClick = { fb405 = false }, modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX_SHOTS)) { uris ->
        val add = ArrayList<Shot>()
        for (u in uris) {
            if (shots.size + add.size >= MAX_SHOTS) { toast(tr("Up to {0} screenshots", MAX_SHOTS)); break }
            if (shots.any { it.uri == u } || add.any { it.uri == u }) continue
            var name = u.lastPathSegment ?: "image"; var size = -1L
            runCatching {
                ctx.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                    if (c.moveToFirst()) { c.getString(0)?.let { name = it }; if (!c.isNull(1)) size = c.getLong(1) }
                }
            }
            if (size < 0) size = runCatching { ctx.contentResolver.openAssetFileDescriptor(u, "r")?.use { it.length } }.getOrNull() ?: -1L
            when {
                size > MAX_FILE -> toast(tr("{0} is over 8 MB and was not added", name))
                shots.sumOf { it.size } + add.sumOf { it.size } + size.coerceAtLeast(0) > MAX_TOTAL -> toast(tr("Screenshots would exceed 12 MB in total; {0} was not added", name))
                else -> add += Shot(u, name, size.coerceAtLeast(0))
            }
        }
        shots = shots + add
    }

    val len = content.trim().length
    val canSend = !busy && len in 2..2000
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(bottom = 24.dp)) {
        com.taocrypt.micmask.ui2.chrome.ChromeTopSpacer()
        SmallTitle(tr("Description"))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Column(Modifier.padding(12.dp)) {
                TextField(value = content, onValueChange = { content = it.take(2000) }, label = tr("What went wrong? How to reproduce it? (2–2000 characters)"),
                    minLines = 5, maxLines = 12, enabled = !busy, modifier = Modifier.fillMaxWidth())
                Text("$len/2000", fontSize = 11.sp, color = if (len in 2..2000 || len == 0) Dim else MiuixTheme.colorScheme.error,
                    modifier = Modifier.align(Alignment.End).padding(top = 4.dp, end = 4.dp))
                Spacer(Modifier.height(8.dp))
                TextField(value = contact, onValueChange = { contact = it.take(100) }, label = tr("Contact (optional, QQ / email)"),
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
            }
        }
        SmallTitle(tr("Attachments"))
        Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
            Row(Modifier.fillMaxWidth().clickable(enabled = !busy) { withLog = !withLog }.padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f)) {
                    Text(tr("Attach logs"), fontSize = 15.sp)
                    Text(tr("App logs and this process's system log, no recordings; helps locate the problem"), fontSize = 11.sp, color = Dim)
                }
                Checkbox(state = ToggleableState(withLog), onClick = { if (!busy) withLog = !withLog })
            }
            shots.forEach { s ->
                Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(s.name, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(fmtSize(s.size), fontSize = 11.sp, color = Dim)
                    }
                    IconButton(onClick = { shots = shots - s }, enabled = !busy) { Icon(MiuixIcons.Close, tr("Remove"), tint = Dim, modifier = Modifier.size(18.dp)) }
                }
            }
            if (shots.size < MAX_SHOTS) TextButton(tr("Add screenshots ({0}/{1})", shots.size, MAX_SHOTS), enabled = !busy,
                onClick = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp))
            Text(tr("Each attachment up to 8 MB, 12 MB in total; oversized logs are trimmed to the most recent part."), fontSize = 11.sp, color = Dim,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
        Spacer(Modifier.height(16.dp))
        if (busy) {
            Column(Modifier.padding(horizontal = 24.dp)) {
                LinearProgressIndicator(progress = null)
                Text(stage, fontSize = 12.sp, color = Dim, modifier = Modifier.padding(top = 6.dp))
            }
            Spacer(Modifier.height(12.dp))
        }
        TextButton(if (busy) tr("Submitting…") else tr("Submit feedback"), enabled = canSend, colors = ButtonDefaults.textButtonColorsPrimary(),
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp), onClick = {
                busy = true
                scope.launch {
                    val files = ArrayList<Any>()
                    shots.forEach { files += it.uri }
                    if (withLog) {
                        val limit = minOf(MAX_FILE, MAX_TOTAL - shots.sumOf { it.size })
                        if (limit >= (64L shl 10)) {
                            stage = tr("Packing logs…")
                            runCatching { withContext(Dispatchers.IO) { L.zipForFeedback(ctx, limit) } }
                                .onSuccess { files += it }.onFailure { L.w("Feedback: failed to package logs ${it.message}") }
                        } else L.w("Feedback: screenshots have filled the attachment quota; not attaching logs")
                    }
                    stage = tr("Uploading…")
                    val meta = linkedMapOf<String, Any?>(
                        "app" to BuildConfig.VERSION_NAME, "vc" to BuildConfig.VERSION_CODE,
                        "android" to Build.VERSION.RELEASE, "brand" to Build.MANUFACTURER,
                        "abi" to (Build.SUPPORTED_ABIS.firstOrNull() ?: ""), "lang" to java.util.Locale.getDefault().toLanguageTag(),
                        "shizuku" to !speakerMode, "tier" to liveTier,
                    )
                    BeaconHub.sendFeedback(content.trim(), contact.trim().ifBlank { null }, meta, files) { ok, err ->
                        busy = false; stage = ""
                        if (ok) {
                            toast(tr("Feedback submitted, thank you!"))
                            BeaconHub.event("feedback", mapOf("log" to withLog, "shots" to shots.size))
                            content = ""; contact = ""; shots = emptyList(); withLog = true
                        } else if (err != null && Regex("""(^|\D)405(\D|$)""").containsMatchIn(err)) {
                            L.w("Feedback: submit failed $err, showing dialog guiding to the Tencent channel bug feedback section"); fb405 = true
                        } else toast(tr("Submit failed: {0}", when (err) { "network" -> tr("Network error"); null -> tr("Unknown error"); else -> err }))
                    }
                }
            })
        Text(tr("By submitting, you agree to upload the content above for troubleshooting."), fontSize = 11.sp, color = Dim,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 12.dp))
    }
}

