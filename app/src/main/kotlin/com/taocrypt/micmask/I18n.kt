package com.taocrypt.micmask

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Runtime UI translation. Source strings in code are English and act as keys
 * (placeholders are written {0}{1}…).
 *
 * - Translations live in assets/i18n/zh.json (English → Simplified Chinese) and
 *   assets/i18n/id.json (English → Indonesian). A missing entry falls back to the English key.
 * - Language pref: prefs "ui" int "lang": 0 follow system (zh→Chinese, id/in→Indonesian,
 *   anything else → English), 1 Simplified Chinese, 2 English, 3 Bahasa Indonesia (fork addition).
 * - State is kept in Compose mutableState so tr() callers recompose when the language changes.
 * - The shell (injector) process never calls [init] and writes English logs; display-layer
 *   localization of shell strings is handled by BenchLocalizer.
 */
object I18n {
    const val PREFS = "ui"
    const val KEY = "lang"

    /** 0 follow system, 1 Simplified Chinese, 2 English, 3 Bahasa Indonesia */
    var lang by mutableIntStateOf(0); private set
    /** Whether English is active (already resolved from the setting + system language) */
    var english by mutableStateOf(false); private set
    /** Whether Indonesian is active (setting = 3 or follow system with id/in) */
    var indonesian by mutableStateOf(false); private set

    @Volatile private var zh: Map<String, String> = emptyMap()
    @Volatile private var id: Map<String, String> = emptyMap()
    @Volatile private var loaded = false

    fun init(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        if (!loaded) synchronized(this) {
            if (!loaded) {
                zh = loadMap(app, "zh.json")
                id = loadMap(app, "id.json")
                loaded = true
            }
        }
        apply(app.getSharedPreferences(PREFS, 0).getInt(KEY, 0))
    }

    private fun loadMap(app: Context, file: String): Map<String, String> = runCatching {
        val o = org.json.JSONObject(app.assets.open("i18n/$file").bufferedReader().use { it.readText() })
        val m = HashMap<String, String>(o.length() * 2)
        o.keys().forEach { k -> m[k] = o.optString(k) }
        m
    }.getOrElse { L.w("Failed to load translation $file: ${it.message}"); emptyMap() }

    /** Switch language and persist it */
    fun set(ctx: Context, v: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, 0).edit().putInt(KEY, v).apply()
        apply(v)
    }

    /** Pure function: setting value (0 follow system / 1 Chinese / 2 English / 3 Indonesian) + system language → effective index 1/2/3 */
    fun resolveLangIndex(setting: Int, systemLang: String): Int = when (setting) {
        1, 2, 3 -> setting
        else -> when (systemLang.lowercase()) {
            "zh" -> 1
            "id", "in" -> 3
            else -> 2
        }
    }

    private fun apply(v: Int) {
        lang = v
        val eff = resolveLangIndex(v, Locale.getDefault().language)
        english = eff == 2
        indonesian = eff == 3
    }

    /** Chinese translation for an English key; used only to migrate values persisted by older builds. */
    fun legacyZhValue(key: String): String? = zh[key]

    fun tr(key: String, vararg a: Any?): String {
        var s = when {
            indonesian -> id[key]?.takeIf { it.isNotEmpty() } ?: key
            english -> key
            else -> zh[key]?.takeIf { it.isNotEmpty() } ?: key
        }
        if (a.isNotEmpty()) for (i in a.indices) s = s.replace("{$i}", a[i].toString())
        return s
    }
}

/** UI text: English template → current language. Placeholders {0}{1}… are replaced by the args in order. */
fun tr(key: String, vararg a: Any?): String = I18n.tr(key, *a)
