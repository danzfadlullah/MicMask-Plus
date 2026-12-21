package com.taocrypt.micmask.ui2

import android.content.Context
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.taocrypt.micmask.R
import androidx.compose.ui.platform.LocalContext
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.common.BitMatrix
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.journeyapps.barcodescanner.ScanContract
import com.journeyapps.barcodescanner.ScanOptions
import com.taocrypt.micmask.tr

/*
 * QR-code pairing for the link feature (2.1.1-alpha.13):
 *  - Receiver: [QrImage] uses zxing core to draw micmask://link?h=…&c=… (compact form) as a QR code (from 2.1.1-alpha.14: error correction H, rounded white-background card, App icon in the middle; still a white-background dark block in dark themes so it can be scanned);
 *  - Sender: [rememberQrScanner] first requests camera permission on demand, prompts for manual entry if denied; on approval opens the zxing-android-embedded scanner UI, QR only.
 */

/**
 * QR matrix (recomputed only when the content changes); returns null on errors such as overlong content.
 * 2.1.1-alpha.14: content changed to the compact form (about 40–90 characters), error correction raised to H (can obscure about 30%), still scannable with a logo in the middle; the margin is drawn by [QrImage] itself, so 0 here.
 */
internal fun qrMatrix(text: String, ec: ErrorCorrectionLevel = ErrorCorrectionLevel.H): BitMatrix? = runCatching {
    QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(
        EncodeHintType.ERROR_CORRECTION to ec, EncodeHintType.MARGIN to 0, EncodeHintType.CHARACTER_SET to "UTF-8"))
}.getOrNull()

/**
 * QR code (beautified in 2.1.1-alpha.14): rounded white-background card + 2-cell quiet zone (white-background dark blocks in both light and dark themes, ensuring scan contrast);
 * data points drawn as small rounded squares, the three finder patterns as rounded frames + rounded solid blocks; App icon in the middle (float_logo, about 20% of the side length,
 * on a white rounded pad below with this area data points cleared — H-level error correction can tolerate it), logo area at most about 7% of the code area.
 */
@Composable
internal fun QrImage(text: String, modifier: Modifier = Modifier) {
    val m = remember(text) { qrMatrix(text) } ?: return
    val logo = ImageBitmap.imageResource(R.drawable.float_logo)
    val dark = Color(0xFF1B1530)          // Deep purple-black close to the icon background, scan contrast comparable to pure black
    Canvas(modifier.aspectRatio(1f)) {
        val n = m.width
        val quiet = 2                      // Quiet-zone cell count (included in the card)
        val cell = size.minDimension / (n + quiet * 2)
        val off = cell * quiet
        // Rounded white background
        drawRoundRect(Color.White, cornerRadius = CornerRadius(cell * 2.2f))
        // Logo placement: centered, odd cell width, about 20% of the side length
        var lg = (n * 0.20f).toInt().coerceAtLeast(5); if (lg % 2 == 0) lg++
        val l0 = (n - lg) / 2; val l1 = l0 + lg
        fun inFinder(x: Int, y: Int) = (x < 7 && y < 7) || (x >= n - 7 && y < 7) || (x < 7 && y >= n - 7)
        fun inLogo(x: Int, y: Int) = x in l0 until l1 && y in l0 until l1
        val r = CornerRadius(cell * 0.32f)
        val inset = cell * 0.06f
        for (y in 0 until n) for (x in 0 until n) {
            if (!m[x, y] || inFinder(x, y) || inLogo(x, y)) continue
            drawRoundRect(dark, Offset(off + x * cell + inset, off + y * cell + inset), Size(cell - inset * 2, cell - inset * 2), r)
        }
        // Finder patterns: 7×7 rounded outer frame (1 cell thick) + 3×3 rounded solid
        fun finder(fx: Int, fy: Int) {
            val o = Offset(off + fx * cell, off + fy * cell)
            drawRoundRect(dark, Offset(o.x + cell / 2, o.y + cell / 2), Size(cell * 6, cell * 6), CornerRadius(cell * 1.6f), style = Stroke(width = cell))
            drawRoundRect(dark, Offset(o.x + cell * 2, o.y + cell * 2), Size(cell * 3, cell * 3), CornerRadius(cell * 0.9f))
        }
        finder(0, 0); finder(n - 7, 0); finder(0, n - 7)
        // logo: white rounded pad underneath + icon
        val lx = off + l0 * cell; val lw = lg * cell
        drawRoundRect(Color.White, Offset(lx, lx), Size(lw, lw), CornerRadius(lw * 0.24f))
        val pad = lw * 0.08f
        drawImage(logo, srcOffset = IntOffset.Zero, srcSize = IntSize(logo.width, logo.height),
            dstOffset = IntOffset((lx + pad).toInt(), (lx + pad).toInt()), dstSize = IntSize((lw - pad * 2).toInt(), (lw - pad * 2).toInt()))
    }
}

private fun hasCamera(ctx: Context) = ctx.checkSelfPermission(android.Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED

/**
 * Returns the "Start scanning" function. [onText] receives the scanned text; not called when the user cancels; calls [onDenied] when camera permission is denied (the UI then prompts for manual entry).
 */
@Composable
internal fun rememberQrScanner(onText: (String) -> Unit, onDenied: () -> Unit): () -> Unit {
    val ctx = LocalContext.current
    val scan = rememberLauncherForActivityResult(ScanContract()) { r -> r.contents?.takeIf { it.isNotEmpty() }?.let(onText) }
    fun launch() = scan.launch(ScanOptions().setDesiredBarcodeFormats(ScanOptions.QR_CODE).setPrompt(tr("Point at the QR code on the receiver's Link page"))
        .setBeepEnabled(false).setOrientationLocked(false))
    val perm = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok -> if (ok) launch() else onDenied() }
    return { if (hasCamera(ctx)) launch() else perm.launch(android.Manifest.permission.CAMERA) }
}
