package com.taocrypt.micmask.ui2

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.taocrypt.micmask.ExpWarnSpec
import com.taocrypt.micmask.ExperimentalSpecs
import com.taocrypt.micmask.tr
import top.yukonga.miuix.kmp.basic.Switch
import top.yukonga.miuix.kmp.basic.Text
import top.yukonga.miuix.kmp.basic.TextButton
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.window.WindowDialog

/**
 * fork: warning dialog shown before enabling an experimental feature (explains what will happen + pros/cons).
 *
 * [guard] returning true means apply can run directly; returning false means a dialog has been shown,
 * and apply runs only when the user taps "Enable this feature". Checking "No longer remind" lets this feature pass through directly
 * (seen_<key> in SharedPreferences "exp_warn").
 */
class ExperimentalGuard {
    var pending by mutableStateOf<ExpWarnSpec?>(null)
        private set
    private var pendingApply: (() -> Unit)? = null
    private var rememberChoice by mutableStateOf(false)

    fun guard(ctx: Context, specKey: String, apply: () -> Unit): Boolean {
        val seen = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("seen_$specKey", false)
        if (seen) {
            apply()
            return true
        }
        pending = ExperimentalSpecs.byKey(specKey)
        pendingApply = apply
        rememberChoice = false
        return false
    }

    private fun dismiss() {
        pending = null
        pendingApply = null
    }

    private fun confirm(ctx: Context) {
        val spec = pending ?: return
        if (rememberChoice) {
            ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean("seen_${spec.key}", true).apply()
        }
        val apply = pendingApply
        dismiss()
        apply?.invoke()
    }

    @Composable
    fun Host() {
        val ctx = LocalContext.current
        val spec = pending ?: return
        val dim = MiuixTheme.colorScheme.onSurfaceVariantSummary
        WindowDialog(show = true, title = tr(spec.title), summary = tr("What happens"), onDismissRequest = { dismiss() }) {
            Column(Modifier.fillMaxWidth()) {
                Text(tr(spec.what), fontSize = 14.sp, color = dim)
                Text(tr("Pros"), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                spec.pros.forEach { Text("• " + tr(it), Modifier.padding(top = 4.dp), fontSize = 14.sp) }
                Text(tr("Cons"), Modifier.padding(top = 12.dp), fontWeight = FontWeight.SemiBold)
                spec.cons.forEach { Text("• " + tr(it), Modifier.padding(top = 4.dp), fontSize = 14.sp) }
                Row(
                    Modifier.fillMaxWidth().padding(top = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(tr("Don't show this again for this feature"), Modifier.weight(1f), fontSize = 14.sp)
                    Switch(checked = rememberChoice, onCheckedChange = { rememberChoice = it })
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 10.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(tr("Cancel"), onClick = { dismiss() })
                    TextButton(tr("Enable feature"), onClick = { confirm(ctx) })
                }
            }
        }
    }

    companion object {
        const val PREFS = "exp_warn"
    }
}

@Composable
fun rememberExperimentalGuard(): ExperimentalGuard = remember { ExperimentalGuard() }
