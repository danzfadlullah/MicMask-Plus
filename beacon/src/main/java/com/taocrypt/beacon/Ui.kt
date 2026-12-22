package com.taocrypt.beacon

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.graphics.Color
import android.text.Html
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.method.LinkMovementMethod
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView

/** System-native dialogs; for custom styling use Beacon.pendingNotices() / Beacon.update() and draw it yourself */
internal object Ui {
    fun openUrl(ctx: Context, url: String) {
        runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }

    fun showNotices(activity: Activity, list: List<Notice>) {
        if (list.isEmpty() || activity.isFinishing) return
        val n = list.first()
        if (n.force == "block") return showBlock(activity, n)
        if (n.force == "ack") return showAck(activity, n, list.drop(1))
        val b = AlertDialog.Builder(activity).setTitle(title(n)).setView(content(activity, n.body, n.image))
        val btns = n.buttons.take(2)
        if (btns.isEmpty()) b.setPositiveButton(android.R.string.ok, null)
        btns.getOrNull(0)?.let { x -> b.setPositiveButton(x.text) { _, _ -> Beacon.reportNoticeClick(n, x.text); x.url?.let { openUrl(activity, it) } } }
        btns.getOrNull(1)?.let { x -> b.setNegativeButton(x.text) { _, _ -> Beacon.reportNoticeClick(n, x.text); x.url?.let { openUrl(activity, it) } } }
        b.setOnDismissListener { showNotices(activity, list.drop(1)) }
        b.show()
        Beacon.markNoticeShown(n)
    }

    /** Blocking notice: cannot be dismissed; button links can be opened, after which the dialog reappears; "Exit" ends the app */
    private fun showBlock(activity: Activity, n: Notice) {
        val b = AlertDialog.Builder(activity).setTitle(title(n)).setView(content(activity, n.body, n.image)).setCancelable(false)
        n.buttons.firstOrNull { it.url != null }?.let { x -> b.setNegativeButton(x.text) { _, _ -> Beacon.reportNoticeClick(n, x.text); openUrl(activity, x.url!!) } }
        b.setPositiveButton("Exit") { _, _ -> activity.finishAffinity() }
        b.setOnDismissListener { if (!activity.isFinishing) activity.window.decorView.post { showBlock(activity, n) } }
        b.show().setCanceledOnTouchOutside(false)
        Beacon.markNoticeShown(n)
    }

    /** Forced reading: cannot be dismissed; disappears only after tapping "I have read it" once the countdown ends */
    private fun showAck(activity: Activity, n: Notice, rest: List<Notice>) {
        val ok = n.buttons.firstOrNull()?.text ?: "I have read it"
        val b = AlertDialog.Builder(activity).setTitle(title(n)).setView(content(activity, n.body, n.image)).setCancelable(false)
            .setPositiveButton(ok) { _, _ ->
                Beacon.markNoticeAcked(n)
                n.buttons.firstOrNull()?.let { x -> Beacon.reportNoticeClick(n, x.text); x.url?.let { openUrl(activity, it) } }
            }
        b.setOnDismissListener { showNotices(activity, rest) }
        val d = b.show()
        d.setCanceledOnTouchOutside(false)
        Beacon.markNoticeShown(n)
        if (n.ackSeconds > 0) {
            val btn = d.getButton(AlertDialog.BUTTON_POSITIVE)
            btn.isEnabled = false
            var left = n.ackSeconds
            val tick = object : Runnable {
                override fun run() {
                    if (!d.isShowing) return
                    if (left <= 0) { btn.text = ok; btn.isEnabled = true; return }
                    btn.text = "$ok ($left)"; left--; btn.postDelayed(this, 1000)
                }
            }
            tick.run()
        }
    }

    /** Banner popup: shows the popup content; the button (button text, default "Go") navigates to the link */
    fun showBannerPopup(activity: Activity, b: Banner) {
        if (activity.isFinishing) return
        val d = AlertDialog.Builder(activity).setTitle(b.title.ifBlank { null }).setView(content(activity, b.popup, null))
        if (b.url != null) {
            d.setPositiveButton(b.button.ifBlank { "Go" }) { _, _ -> openUrl(activity, b.url) }
            d.setNegativeButton("Close", null)
        } else d.setPositiveButton(android.R.string.ok, null)
        d.show()
    }

    private val KIND = mapOf("important" to ("Important notice" to 0xFF2F6FEB.toInt()), "risk" to ("Risk alert" to 0xFFD1242F.toInt()), "event" to ("Event notice" to 0xFFBF8700.toInt()))

    /** Prefix non-normal notices with a colored type label before the title */
    private fun title(n: Notice): CharSequence {
        val k = KIND[n.kind] ?: return n.title
        return SpannableStringBuilder().apply {
            append("[${k.first}]", ForegroundColorSpan(k.second), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            setSpan(StyleSpan(android.graphics.Typeface.BOLD), 0, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            append(n.title)
        }
    }

    /** Header image (nullable, loaded async, hidden on failure) + body text */
    private fun content(ctx: Context, md: String, image: String?): View {
        val text = body(ctx, md)
        if (image.isNullOrBlank()) return text
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        val iv = ImageView(ctx).apply {
            adjustViewBounds = true; scaleType = ImageView.ScaleType.CENTER_CROP; visibility = View.GONE
            setPadding(pad, pad / 2, pad, 0); setBackgroundColor(Color.TRANSPARENT)
        }
        Images.load(image, ctx.resources.displayMetrics.widthPixels) { bmp -> if (bmp != null) { iv.setImageBitmap(bmp); iv.visibility = View.VISIBLE } }
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            addView(iv, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(text)
        }
    }

    fun showUpdate(activity: Activity, u: Update, onSkip: () -> Unit) {
        if (activity.isFinishing) return
        val title = "New version ${u.versionName}" + (u.size?.let { " (%.1f MB)".format(it / 1048576.0) } ?: "")
        val b = AlertDialog.Builder(activity).setTitle(title).setView(body(activity, u.changelog.ifBlank { " " })).setCancelable(!u.force)
        val mirrors = u.mirrors
        val go = { m: Mirror -> Beacon.track("\$update_click", mapOf("to" to u.versionCode, "mirror" to m.name)); openUrl(activity, m.url) }
        if (mirrors.size <= 1) {
            mirrors.firstOrNull()?.let { m -> b.setPositiveButton("Download") { _, _ -> go(m) } }
        } else {
            b.setPositiveButton("Download") { _, _ ->
                AlertDialog.Builder(activity).setTitle("Select download address")
                    .setItems(mirrors.map { it.name }.toTypedArray()) { _, i -> go(mirrors[i]) }
                    .setCancelable(!u.force).show()
            }
        }
        if (!u.force) {
            b.setNegativeButton("Later", null)
            b.setNeutralButton("Skip this version") { _, _ -> onSkip() }
        }
        val d = b.show()
        if (u.force) d.setCanceledOnTouchOutside(false)
    }

    /** Minimal Markdown: paragraphs, line breaks, - lists, **bold**, [text](link) */
    private fun body(ctx: Context, md: String): TextView {
        val esc = md.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;")
        val html = esc.lines().joinToString("<br>") { line ->
            val l = if (line.trimStart().startsWith("- ")) "• " + line.trimStart().removePrefix("- ") else line
            l.replace(Regex("\\*\\*(.+?)\\*\\*"), "<b>$1</b>")
                .replace(Regex("\\[(.+?)]\\((https?://[^)\\s]+)\\)"), "<a href=\"$2\">$1</a>")
        }
        val pad = (20 * ctx.resources.displayMetrics.density).toInt()
        return TextView(ctx).apply {
            text = if (android.os.Build.VERSION.SDK_INT >= 24) Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY) else @Suppress("DEPRECATION") Html.fromHtml(html)
            movementMethod = LinkMovementMethod.getInstance()
            setPadding(pad, pad / 2, pad, 0)
            textSize = 15f
        }
    }
}
