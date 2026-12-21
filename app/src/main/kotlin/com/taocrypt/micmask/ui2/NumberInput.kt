package com.taocrypt.micmask.ui2

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.ButtonDefaults
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.basic.TextField
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog
import kotlin.math.roundToInt

/** Round to [step] (0.1 / 0.5 …) to avoid floating-point tails like 0.30000001 */
internal fun snapTo(v: Float, step: Float): Float = ((v / step).roundToInt() * step).let { (it * 1000f).roundToInt() / 1000f }

/** Semitone / dB display: integers without decimals, otherwise 1 decimal place (a 0.5 step also uses 1 place) */
internal fun fmtSigned(v: Float): String {
    val r = (v * 10f).roundToInt() / 10f
    val s = if (r == r.roundToInt().toFloat()) r.roundToInt().toString() else "%.1f".format(r)
    return if (r > 0f) "+$s" else s
}

/**
 * Tap a value to type it directly (round 6): shared by pitch, tone, file pitch shift, and volume gain. Input is rounded to [step] and clamped to [min]..[max];
 * invalid input does not close the dialog; show the allowed range instead.
 */
@Composable
internal fun NumberInputDialog(title: String, unit: String, value: Float, min: Float, max: Float, step: Float, onDismiss: () -> Unit, onOk: (Float) -> Unit) {
    var text by remember { mutableStateOf(fmtSigned(value).removePrefix("+")) }
    var err by remember { mutableStateOf(false) }
    WindowDialog(show = true, title = title, onDismissRequest = onDismiss) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TextField(value = text, onValueChange = { text = it.take(8); err = false }, label = tr("Value ({0})", unit), singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal))
            Text(tr("Range {0} to {1}, step {2}", fmtSigned(min), fmtSigned(max), if (step < 1f) "%.1f".format(step) else step.roundToInt().toString()), fontSize = 13.sp,
                color = if (err) MiuixTheme.colorScheme.error else MiuixTheme.colorScheme.onSurfaceVariantSummary)
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                TextButton(tr("Cancel"), onClick = onDismiss, modifier = Modifier.weight(1f))
                TextButton(tr("OK"), onClick = {
                    val v = text.trim().replace('，', '.').replace(',', '.').removePrefix("+").toFloatOrNull()
                    if (v == null || v.isNaN() || v < min - 1e-4f || v > max + 1e-4f) err = true
                    else { onOk(snapTo(v.coerceIn(min, max), step)); onDismiss() }
                }, modifier = Modifier.weight(1f), colors = ButtonDefaults.textButtonColorsPrimary())
            }
        }
    }
}
