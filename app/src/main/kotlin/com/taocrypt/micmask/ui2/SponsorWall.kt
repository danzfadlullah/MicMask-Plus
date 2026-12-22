package com.taocrypt.micmask.ui2

import com.taocrypt.micmask.ui2.chrome.foldContentSize
import androidx.compose.foundation.border
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.horizontalScroll
import androidx.compose.ui.zIndex
import com.taocrypt.micmask.tr

import com.taocrypt.micmask.Prefs

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.BuildConfig
import com.taocrypt.micmask.L
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import top.yukonga.miuix.kmp.basic.Card
import top.yukonga.miuix.kmp.basic.SmallTitle
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import java.net.HttpURLConnection
import java.net.URL
import java.text.DecimalFormat

/** Sponsor wall: read the Beacon sponsor API (/v1/<app>/sponsors); on failure fall back to sponsors.json on GitHub; same format. */
internal data class SponsorPlan(val id: String, val title: String, val price: Double, val desc: String)

/** Tier in the cached list (only the Beacon API has plans; return empty when absent so the caller uses the default tier) */
internal fun cachedPlans(ctx: Context): List<SponsorPlan> = runCatching {
    val arr = JSONObject(Prefs.main(ctx).getString(KEY, null) ?: return emptyList()).optJSONArray("plans") ?: return emptyList()
    (0 until arr.length()).map { i -> arr.getJSONObject(i).let { SponsorPlan(it.optString("id"), it.optString("title"), it.optDouble("price", 0.0), it.optString("desc")) } }
        .filter { it.id.isNotBlank() }
}.getOrDefault(emptyList())

private data class Sponsor(val name: String, val avatar: String, val amount: Double, val remark: String, val expire: Long, val since: Long = 0, val last: Long = 0,
                           val contributor: Boolean = false, val commits: Int = 0) {
    /** When an old list has no expire field, treat it as current */
    val active: Boolean get() = expire <= 0 || expire * 1000 > System.currentTimeMillis()
}
private data class SponsorDoc(val count: Int, val total: Double, val list: List<Sponsor>, val contributors: List<Sponsor> = emptyList())

/** Avatar: prefer avatar; if absent but a QQ number is given, use QQ's official avatar API */
private fun avatarOf(o: JSONObject): String = o.optString("avatar").ifBlank {
    o.optString("qq").filter { it.isDigit() }.takeIf { it.length in 5..12 }?.let { "https://q1.qlogo.cn/g?b=qq&nk=$it&s=100" } ?: ""
}
private const val KEY = "sponsors_json"
private val avatarCache = HashMap<String, ImageBitmap?>()

private fun parse(text: String): SponsorDoc? = runCatching {
    val j = JSONObject(text)
    val arr = j.optJSONArray("sponsors")
    val all = (0 until (arr?.length() ?: 0)).map { i ->
        val o = arr!!.getJSONObject(i)
        Sponsor(o.optString("name", "Afdian user"), avatarOf(o), o.optDouble("amount", 0.0), o.optString("remark"), o.optLong("expire", 0), o.optLong("since", 0), o.optLong("last", 0),
            contributor = o.optString("kind") == "contributor")
    }
    val list = all.filterNot { it.contributor }
    // Contributors: entries in sponsors with kind=contributor (added manually in the backend) + the contributors array (fetched from GitHub in the backend and cached), deduplicated by name
    val ca = j.optJSONArray("contributors")
    val cons = (all.filter { it.contributor } + (0 until (ca?.length() ?: 0)).map { i ->
        val o = ca!!.getJSONObject(i)
        Sponsor(o.optString("name").ifBlank { o.optString("login") }, avatarOf(o).ifBlank { o.optString("avatar_url") }, 0.0, o.optString("remark"), 0,
            contributor = true, commits = o.optInt("contributions", 0))
    }).filter { it.name.isNotBlank() }.distinctBy { it.name.lowercase() }
    SponsorDoc(j.optInt("count", list.size), j.optDouble("total", list.sumOf { it.amount }), list, cons)
}.getOrNull()

private fun get(url: String, limit: Int = 2 shl 20): ByteArray? = runCatching {
    val c = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 8000; readTimeout = 8000
        setRequestProperty("User-Agent", "MicMask/${BuildConfig.VERSION_NAME}")
    }
    if (c.responseCode != 200) null else c.inputStream.use { it.readBytes() }.takeIf { it.size <= limit }
}.getOrNull()

/** Beacon SDK sponsor wall → local cache format (isomorphic to GitHub sponsors.json; parse can read it) */
private fun wallJson(w: com.taocrypt.beacon.SponsorWall): String {
    val j = JSONObject().put("count", w.count).put("total", w.total)
    j.put("plans", org.json.JSONArray().apply { w.plans.forEach { put(JSONObject().put("id", it.id).put("title", it.title).put("price", it.price).put("desc", it.desc)) } })
    j.put("sponsors", org.json.JSONArray().apply { w.sponsors.forEach { e ->
        put(JSONObject().put("kind", e.kind).put("name", e.name).put("avatar", e.avatar).put("qq", e.qq ?: "").put("remark", e.remark ?: "")
            .put("amount", e.amount ?: 0.0).put("since", e.since).put("last", e.last ?: 0L).put("expire", e.expire ?: 0L))
    } })
    j.put("contributors", org.json.JSONArray().apply { w.contributors.forEach { c ->
        put(JSONObject().put("login", c.login).put("name", c.name).put("avatar_url", c.avatarUrl).put("html_url", c.htmlUrl)
            .put("contributions", c.contributions).put("remark", c.remark ?: ""))
    } })
    return j.toString()
}

private suspend fun loadSponsors(ctx: Context): SponsorDoc? {
    // Beacon SDK first (real-time), falling back to the GitHub Action-generated sponsors.json
    if (com.taocrypt.micmask.BeaconHub.enabled) {
        val w = kotlinx.coroutines.suspendCancellableCoroutine<com.taocrypt.beacon.SponsorWall?> { c -> com.taocrypt.beacon.Beacon.fetchSponsors { if (c.isActive) c.resumeWith(Result.success(it)) } }
        if (w != null) {
            val t = wallJson(w)
            parse(t)?.let { Prefs.main(ctx).edit().putString(KEY, t).apply(); return it }
        }
    }
    return withContext(Dispatchers.IO) {
        for (u in AboutLinks.SPONSORS) {
            val b = get(u) ?: continue
            val t = String(b, Charsets.UTF_8)
            val d = parse(t) ?: continue
            Prefs.main(ctx).edit().putString(KEY, t).apply()
            return@withContext d
        }
        L.w("Sponsor wall: failed to fetch the list, using cache")
        null
    }
}

private suspend fun loadAvatar(url: String): ImageBitmap? {
    if (url.isBlank()) return null
    synchronized(avatarCache) { if (avatarCache.containsKey(url)) return avatarCache[url] }
    val bmp = withContext(Dispatchers.IO) {
        get(url, 4 shl 20)?.let { b ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(b, 0, b.size, o)
            var s = 1; while (o.outWidth / (s * 2) >= 96 && o.outHeight / (s * 2) >= 96) s *= 2
            BitmapFactory.decodeByteArray(b, 0, b.size, BitmapFactory.Options().apply { inSampleSize = s; inPreferredConfig = Bitmap.Config.RGB_565 })
                ?.asImageBitmap()
        }
    }
    synchronized(avatarCache) { avatarCache[url] = bmp }
    return bmp
}


/** Sample list for preview (displayed locally only, no network, no cache write): long-press the sponsor-wall card to toggle */
private fun demoDoc(): SponsorDoc {
    val now = System.currentTimeMillis() / 1000
    val names = listOf("Bambi", "NightOwl AJ", "Kirito", "Lemony", "momo", "SaltedFish", "EternalStars", "Awu", "Lumi", "PumpkinSoup",
        "SleepEarlyTonight", "WindChime", "Echo", "CheeseFoam", "WangsNeighbor", "Neko", "PlainWater", "July", "Rain", "OrangeSoda",
        "NoCilantro", "Ali", "Moonlight", "IcedAmericano", "FishBallNoodles", "Sakura", "EveningBreeze", "Eleven", "Pixel", "BlueberryPie", "Cloud", "Tofu")
    val remarks = listOf("A must-have for squad games, support!", "ATRI is so cute", "", "Hope for more male voices", "", "Keep going, author!", "For pranking my roommate lol", "", "Waiting for the iOS version", "")
    val list = names.mapIndexed { i, n ->
        val amt = listOf(200.0, 128.0, 66.6, 50.0, 30.0, 20.0, 18.8, 10.0, 6.0, 5.0)[i % 10] * (if (i < 3) 2 else 1)
        Sponsor(n, "", amt, remarks[i % remarks.size], if (i < 7) now + 86400L * (30 - i) else now - 86400L * (i + 3),
            since = now - 86400L * (40 + i * 5), last = if (i < 7) now - 86400L * i else now - 86400L * (i + 33))
    }.sortedByDescending { it.amount }
    val cons = listOf("Taocrypt" to "Maintainer", "Kirito" to "Fixed an injection bug", "Lumi" to "English translation").map { (n, r) -> Sponsor(n, "", 0.0, r, 0, contributor = true) }
    return SponsorDoc(list.size, list.sumOf { it.amount }, list, cons)
}

/** Second-level timestamp → date; 0 means an old list lacks this field */
private fun day(sec: Long, pat: String = "yyyy-MM-dd") = if (sec <= 0) "" else java.text.SimpleDateFormat(pat, java.util.Locale.getDefault()).format(java.util.Date(sec * 1000))
/** Colours by Afdian tier (cumulative amount): 1 month ¥5 / 3 months ¥15 / 6 months ¥28.2 / 1 year ¥54 / 2 years ¥103.2 / 3 years ¥151.2 */
private fun tierColor(amount: Double): androidx.compose.ui.graphics.Color = androidx.compose.ui.graphics.Color(when {
    amount >= 151.2 -> 0xFFE0A030   // 3 years: gold
    amount >= 103.2 -> 0xFFE0607A   // 2 years: rose
    amount >= 54.0 -> 0xFF9A6CE0    // 1 year: purple
    amount >= 28.2 -> 0xFF4C8DF0    // 6 months: blue
    amount >= 15.0 -> 0xFF2FB39A    // 3 months: teal
    else -> 0xFF8A94A6              // 1 month: slate blue-grey
})
private fun yuan(v: Double) = "¥" + DecimalFormat("#,##0.##").format(v)

@Composable
fun SponsorWall(header: @Composable () -> Unit = {}) {
    val ctx = LocalContext.current
    var doc by remember { mutableStateOf(Prefs.main(ctx).getString(KEY, null)?.let(::parse)) }
    var showAll by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { val d = loadSponsors(ctx); if (d != null) doc = d else failed = true }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary

    var demo by remember { mutableStateOf(false) }
    Card(Modifier.fillMaxWidth().padding(horizontal = 12.dp)
        .pointerInput(Unit) { detectTapGestures(onLongPress = {
            demo = !demo
            android.widget.Toast.makeText(ctx, if (demo) tr("Previewing sample list (local only, not real)") else tr("Sample list off"), android.widget.Toast.LENGTH_SHORT).show()
        }) }) {
        header()
        Box(Modifier.fillMaxWidth().padding(horizontal = 16.dp).height(0.5.dp).background(summary.copy(alpha = 0.25f)))
        val d = if (demo) demoDoc() else doc
        if (demo) Text(tr("Sample data for preview · long-press to exit"), fontSize = 12.sp, color = MiuixTheme.colorScheme.primary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp))
        var tab by remember { mutableStateOf(0) }   // 0 sponsors 1 contributors
        if (d != null && d.contributors.isNotEmpty()) Row(Modifier.padding(start = 12.dp, end = 12.dp, top = 10.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf(tr("Sponsors"), tr("Contributors")).forEachIndexed { i, t ->
                val on = (if (d.contributors.isEmpty()) 0 else tab) == i
                Text(t, fontSize = 13.sp, fontWeight = if (on) FontWeight.SemiBold else FontWeight.Normal,
                    color = if (on) MiuixTheme.colorScheme.onPrimary else summary,
                    modifier = Modifier.clip(RoundedCornerShape(50)).background(if (on) MiuixTheme.colorScheme.primary else MiuixTheme.colorScheme.secondaryContainer)
                        .clickable { tab = i }.padding(horizontal = 14.dp, vertical = 5.dp))
            }
        }
        if (d != null && tab == 1 && d.contributors.isNotEmpty()) {
            Text(tr("{0} contributors, thank you!", d.contributors.size), fontSize = 13.sp, color = summary,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp))
            Danmaku(d.contributors)
            Collapsible(tr("All {0} contributors", d.contributors.size)) {
                Column { d.contributors.forEachIndexed { i, s -> SponsorRow(99, s) }; Spacer(Modifier.size(8.dp)) }
            }
            return@Card
        }
        if (d == null || d.list.isEmpty()) {
            Text(if (d == null) (if (failed) tr("Can't load the list right now, check back later") else tr("Loading list…")) else tr("No sponsors yet, be the first!"),
                fontSize = 13.sp, color = summary, modifier = Modifier.padding(16.dp))
            return@Card
        }
        Text(tr("{0} sponsors · {1} in total, thank you!", d.count, yuan(d.total)), fontSize = 13.sp, color = summary,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 4.dp))
        // Full list: current sponsors first, expired ones go to "Past sponsors", each sorted by amount descending
        val cur = d.list.filter { it.active }.sortedByDescending { it.amount }
        val past = d.list.filterNot { it.active }.sortedByDescending { it.amount }
        // Danmaku: current sponsors only, three lanes scrolling left at different speeds; background colour by sponsor tier
        // Danmaku order: most recent sponsors first (by most recent sponsorship date, newest to oldest)
        if (cur.isNotEmpty()) Danmaku(cur.sortedByDescending { if (it.last > 0) it.last else it.since })
        else Text(tr("No active sponsorships right now"), fontSize = 13.sp, color = summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp))
        Collapsible(tr("{0} current · {1} past", cur.size, past.size)) {
            @Composable fun head(t: String) = Text(t, fontSize = 12.sp, color = summary, fontWeight = FontWeight.SemiBold,
                modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 2.dp))
            Column(Modifier.foldContentSize()) {
                head(tr("Current sponsors {0}", cur.size))
                if (cur.isEmpty()) Text(tr("No active sponsorships right now"), fontSize = 13.sp, color = summary, modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
                cur.forEachIndexed { i, s -> SponsorRow(i + 1, s) }
                if (past.isNotEmpty()) {
                    head(tr("Past sponsors {0}", past.size))
                    val shown = if (showAll) past else past.take(20)
                    shown.forEach { s -> SponsorRow(99, s) }
                    if (past.size > 20) TextButton(text = if (showAll) tr("Collapse") else tr("Show all {0}", past.size), onClick = { showAll = !showAll },
                        modifier = Modifier.fillMaxWidth().padding(12.dp))
                }
                Spacer(Modifier.size(8.dp))
            }
        }
    }
}

@Composable
private fun Danmaku(list: List<Sponsor>) {
    val lanes = 3
    val byLane = List(lanes) { l -> list.filterIndexed { i, _ -> i % lanes == l } }.filter { it.isNotEmpty() }
    // Long-press any lane: everything at 5x while held; tap a danmaku: only that one pauses, tap again or wait 5 seconds to resume
    var fast by remember { mutableStateOf(false) }
    // How many items are currently held on each lane; while any item is held, all other danmaku get a grey overlay
    val held = remember { androidx.compose.runtime.mutableStateMapOf<Int, Int>() }
    val dim = held.values.sum() > 0
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        byLane.forEachIndexed { l, items ->
            DanmakuLane(items, speedDp = 26f + l * 9f, lead = (l * 28).dp, fast = fast, onFast = { fast = it },
                dim = dim, onHeld = { held[l] = it })
        }
    }
}

/** One danmaku item: x is the left edge (px), w is the measured width; when paused it stays in place */
private class Bullet(val id: Long, val s: Sponsor, x0: Float) {
    var x by mutableStateOf(x0)
    var w = 0
    var paused by mutableStateOf(false)
    var pauseAt = 0L
}

@Composable
private fun DanmakuLane(items: List<Sponsor>, speedDp: Float, lead: androidx.compose.ui.unit.Dp, fast: Boolean, onFast: (Boolean) -> Unit,
                         dim: Boolean, onHeld: (Int) -> Unit) {
    val density = androidx.compose.ui.platform.LocalDensity.current
    val gapPx = with(density) { 12.dp.toPx() }
    val speedPx = with(density) { speedDp.dp.toPx() }
    val leadPx = with(density) { lead.toPx() }
    var laneW by remember { mutableStateOf(0) }
    val bullets = remember { androidx.compose.runtime.mutableStateListOf<Bullet>() }
    val fastNow by androidx.compose.runtime.rememberUpdatedState(fast)
    val onHeldNow by androidx.compose.runtime.rememberUpdatedState(onHeld)
    val maskA by androidx.compose.animation.core.animateFloatAsState(if (dim) 0.72f else 0f, label = "dim")
    val maskC = MiuixTheme.colorScheme.surface
    LaunchedEffect(items) {
        bullets.clear()
        var next = 0          // Index into the list for the next item to emit (cyclic)
        var seq = 0L
        var tail: Float? = leadPx   // Start position of the next item, moving left with the lane; null = the newest item's width is not yet measured
        var last = 0L
        var heldNow = 0
        while (true) {
            androidx.compose.runtime.withFrameNanos { t ->
                val dt = if (last == 0L) 0f else (t - last) / 1e9f
                last = t
                val dx = dt * speedPx * (if (fastNow) 5f else 1f)
                val now = System.currentTimeMillis()
                for (b in bullets) {
                    if (b.paused && now - b.pauseAt > 5000) b.paused = false
                    if (!b.paused) b.x -= dx
                }
                bullets.removeAll { !it.paused && it.w > 0 && it.x + it.w < 0 }
                val h = bullets.count { it.paused }
                if (h != heldNow) { heldNow = h; onHeldNow(h) }
                if (tail == null) {
                    val nb = bullets.lastOrNull()
                    if (nb == null) tail = laneW.toFloat()
                    // When there are few items, spread them out instead of scrolling tightly: at least half of (lane width / count) between items
                    else if (nb.w > 0) tail = maxOf(nb.x, -1e6f) + nb.w + maxOf(gapPx, if (items.size < 4) laneW * 0.5f / items.size else 0f)
                } else tail = tail!! - dx
                val tl = tail
                if (laneW > 0 && tl != null && tl < laneW) {
                    bullets.add(Bullet(seq++, items[next % items.size], tl))
                    next++
                    tail = null
                }
            }
        }
    }
    Box(Modifier.fillMaxWidth().height(if (items.any { twoLine(it) }) 50.dp else 33.dp).clipToBounds()
        .onSizeChanged { laneW = it.width }
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { p ->
                    // Pause only the tapped item (held items take priority; they are drawn on top)
                    val hit = bullets.lastOrNull { it.paused && p.x >= it.x && p.x <= it.x + it.w }
                        ?: bullets.lastOrNull { p.x >= it.x && p.x <= it.x + it.w }
                    if (hit != null) { hit.paused = !hit.paused; hit.pauseAt = System.currentTimeMillis() }
                },
                onLongPress = { onFast(true) },
                onPress = { tryAwaitRelease(); onFast(false) },
            )
        }) {
        for (b in bullets) {
            androidx.compose.runtime.key(b.id) {
                Box(Modifier.align(Alignment.CenterStart).wrapContentWidth(Alignment.Start, unbounded = true)
                    .zIndex(if (b.paused) 1f else 0f)
                    .offset { androidx.compose.ui.unit.IntOffset(b.x.toInt(), 0) }
                    .onSizeChanged { b.w = it.width }) { DanmakuChip(b.s, held = b.paused) }
            }
        }
        // Greyscale overlay: above flowing danmaku, below held danmaku
        if (maskA > 0f) Box(Modifier.matchParentSize().zIndex(0.5f).background(maskC.copy(alpha = maskA)))
    }
}

/** When a message exceeds 12 characters, the danmaku switches to two lines */
private fun twoLine(s: Sponsor) = s.remark.trim().length > 12

@Composable
private fun DanmakuChip(s: Sponsor, held: Boolean = false) {
    var img by remember(s.avatar) { mutableStateOf(synchronized(avatarCache) { avatarCache[s.avatar] }) }
    LaunchedEffect(s.avatar) { if (img == null) img = loadAvatar(s.avatar) }
    val cs = MiuixTheme.colorScheme
    val dark = cs.background.luminance() < 0.5f
    val tc = if (s.contributor) cs.primary else tierColor(s.amount)
    val bg = androidx.compose.ui.graphics.lerp(cs.surface, tc, if (dark) 0.26f else 0.16f)
    val fg = androidx.compose.ui.graphics.lerp(tc, if (dark) androidx.compose.ui.graphics.Color.White else androidx.compose.ui.graphics.Color.Black, if (dark) 0.2f else 0.2f)
    // Emphasise while held: slightly enlarged, tier-coloured outline, darker background
    val k by androidx.compose.animation.core.animateFloatAsState(if (held) 1f else 0f, label = "held")
    val two = twoLine(s)
    val shape = RoundedCornerShape(if (two) 22.dp else 50.dp)
    val av = if (two) 34.dp else 24.dp
    Row(Modifier
        .graphicsLayer { val sc = 1f + 0.06f * k; scaleX = sc; scaleY = sc }
        .clip(shape)
        .background(androidx.compose.ui.graphics.lerp(bg, androidx.compose.ui.graphics.lerp(cs.surface, tc, if (dark) 0.42f else 0.30f), k))
        .border((1.5f * k).dp, tc.copy(alpha = k), shape)
        .padding(start = 3.dp, end = 12.dp, top = 3.dp, bottom = 3.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(av).clip(CircleShape).background(cs.secondaryContainer), contentAlignment = Alignment.Center) {
            val b = img
            if (b != null) Image(b, null, Modifier.size(av), contentScale = ContentScale.Crop)
            else Text(s.name.take(1), fontSize = 11.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(6.dp))
        @Composable fun head() {
            Text(s.name, fontSize = 13.sp, maxLines = 1, fontWeight = FontWeight.Medium, color = cs.onSurface)
            if (!s.contributor) Text("  " + yuan(s.amount), fontSize = 12.sp, maxLines = 1, color = fg)
            if (!s.contributor && s.last > 0) Text("  " + day(s.last, "MM-dd"), fontSize = 11.sp, maxLines = 1, color = cs.onSurfaceVariantSummary)
        }
        if (two) Column {
            Row(verticalAlignment = Alignment.CenterVertically) { head() }
            // Long messages wrap to the second line, at most 30 characters, width capped at 260dp
            Text(s.remark.take(30), fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = cs.onSurfaceVariantSummary, modifier = Modifier.widthIn(max = 260.dp))
        } else {
            head()
            if (s.remark.isNotBlank()) Text("  " + s.remark, fontSize = 12.sp, maxLines = 1, color = cs.onSurfaceVariantSummary)
        }
    }
}

@Composable
private fun SponsorRow(rank: Int, s: Sponsor) {
    var img by remember(s.avatar) { mutableStateOf(synchronized(avatarCache) { avatarCache[s.avatar] }) }
    LaunchedEffect(s.avatar) { if (img == null) img = loadAvatar(s.avatar) }
    val summary = MiuixTheme.colorScheme.onSurfaceVariantSummary
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(38.dp).clip(CircleShape).background(MiuixTheme.colorScheme.secondaryContainer), contentAlignment = Alignment.Center) {
            val b = img
            if (b != null) Image(b, null, Modifier.size(38.dp), contentScale = ContentScale.Crop)
            else Text(s.name.take(1), fontSize = 15.sp, fontWeight = FontWeight.Bold)
        }
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                fontWeight = if (rank <= 3) FontWeight.Bold else FontWeight.Normal)
            if (s.remark.isNotBlank()) Text(s.remark, fontSize = 12.sp, color = summary, maxLines = 2, overflow = TextOverflow.Ellipsis)
            val dates = if (s.contributor) listOfNotNull(s.commits.takeIf { it > 0 }?.let { tr("{0} commits", it) }) else listOfNotNull(
                day(s.since, "yy-MM-dd").takeIf { it.isNotEmpty() }?.let { tr("Since {0}", it) },
                day(s.last, "yy-MM-dd").takeIf { it.isNotEmpty() && s.last != s.since }?.let { tr("Latest {0}", it) },
                day(s.expire, "yy-MM-dd").takeIf { it.isNotEmpty() && s.active }?.let { tr("Until {0}", it) },
            )
            // The date can scroll horizontally when it does not fit on one line
            if (dates.isNotEmpty()) Text(dates.joinToString(" · "), fontSize = 11.sp, color = summary, maxLines = 1, softWrap = false,
                modifier = Modifier.horizontalScroll(androidx.compose.foundation.rememberScrollState()))
        }
        Spacer(Modifier.width(8.dp))
        if (!s.contributor) Text(yuan(s.amount), fontSize = 14.sp, fontWeight = FontWeight.Medium, color = if (s.active) tierColor(s.amount) else summary)
    }
}
