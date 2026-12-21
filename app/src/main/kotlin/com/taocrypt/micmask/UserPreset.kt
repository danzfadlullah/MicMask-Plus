package com.taocrypt.micmask

import org.json.JSONArray
import org.json.JSONObject

/** User-saved voice/scene preset. mode: 1=normal voice change, 2=virtual sound card */
data class UserPreset(val name: String, val mode: Int, val semis: Float, val fx: List<Float>) {
    fun toJson(): JSONObject = JSONObject().put("v", 1).put("name", name).put("mode", mode).put("semis", semis.toDouble())
        .put("fx", JSONArray(fx.map { it.toDouble() }))

    /** Share code: MICMASK-PRESET:<base64(json)>, can be pasted directly into a chat */
    fun toShareCode(): String = PREFIX + android.util.Base64.encodeToString(toJson().toString().toByteArray(), android.util.Base64.NO_WRAP or android.util.Base64.URL_SAFE)

    companion object {
        const val PREFIX = "MICMASK-PRESET:"
        fun fromJson(o: JSONObject): UserPreset {
            val a = o.getJSONArray("fx")
            val n = com.taocrypt.micmask.inject.FxChain.neutral()
            // Older version has fewer parameters: fill missing ones with neutral values; drop extras
            val fx = n.indices.map { i -> if (i < a.length()) a.getDouble(i).toFloat() else n[i] }
            return UserPreset(o.getString("name").take(24), o.optInt("mode", 2).coerceIn(1, 2), o.optDouble("semis", 0.0).toFloat().coerceIn(-24f, 24f), fx)
        }
        fun fromShareCode(text: String): UserPreset? = runCatching {
            val i = text.indexOf(PREFIX); if (i < 0) return null
            val b64 = text.substring(i + PREFIX.length).trim().takeWhile { !it.isWhitespace() }
            fromJson(JSONObject(String(android.util.Base64.decode(b64, android.util.Base64.URL_SAFE))))
        }.getOrNull()
    }
}
