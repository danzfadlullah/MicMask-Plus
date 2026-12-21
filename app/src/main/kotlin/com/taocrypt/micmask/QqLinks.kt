package com.taocrypt.micmask

import java.net.URI
import java.net.URLDecoder
import java.util.Base64

/**
 * QQ channel / voice-room links (pure logic, unit-testable).
 *
 * `mqqguild://` tested white-screening when launching QQ directly, so use the `mqqapi://forward/url` that the "join channel" button on QQ's web page actually launches:
 * have QQ open the corresponding pd.qq.com page in its built-in browser ([forward]); when launching fails (QQ not installed, etc.), open the page in a browser instead ([web]).
 */
object QqLinks {
    /** Web share page of the official MicMask001 channel (the same qunpro/share long link as QQ web "join channel", attaContentID kept) */
    const val CHANNEL_WEB = "https://pd.qq.com/qqweb/qunpro/share?_wv=3&_wwv=128&appChannel=share" +
        "&attaContentID=52e2f61d5f1b4354a3fc33b79c39a447&biz=ka&businessType=9&from=246610" +
        "&inviteCode=2ShAXwM1bvp&mainSourceId=share&subSourceId=others"
    /** Short link previously used for the official channel (may still appear in old versions / remotely pushed links; recognize it and unify to [CHANNEL_WEB]) */
    const val CHANNEL_SHORT = "https://pd.qq.com/s/0u1o5c1sow?b=9"
    private val CHANNEL_CODES = setOf("2ShAXwM1bvp", "0u1o5c1sow")

    /** QQ client package names preferred for handoff (QQ, TIM) */
    val QQ_PACKAGES = listOf("com.tencent.mobileqq", "com.tencent.tim")

    /**
     * pd.qq.com web address -> QQ launch address, format strictly following measured QQ web "join channel":
     * `mqqapi://forward/url?` + encodeURIComponent(`src_type=web&version=1&url_prefix=<standard Base64(web address)>&t=<milliseconds>`) + `&plg_auth=1`
     * (Base64 uses the standard alphabet with `=` padding; the inner string is encodeURIComponent-encoded as a whole, `=`->%3D, `&`->%26, `+`/`/` also encoded; plg_auth=1 is not encoded)
     */
    fun forward(webUrl: String, nowMs: Long): String {
        val b64 = Base64.getEncoder().encodeToString(webUrl.toByteArray(Charsets.UTF_8))
        return "mqqapi://forward/url?" + encodeUriComponent("src_type=web&version=1&url_prefix=$b64&t=$nowMs") + "&plg_auth=1"
    }

    /** Same as JS encodeURIComponent: keep only A-Z a-z 0-9 - _ . ! ~ * ' ( ), everything else UTF-8 percent-encoded (uppercase hex) */
    fun encodeUriComponent(s: String): String {
        val sb = StringBuilder()
        for (b in s.toByteArray(Charsets.UTF_8)) {
            val c = (b.toInt() and 0xff)
            val ch = c.toChar()
            if (c < 0x80 && (ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch in "-_.!~*'()")) sb.append(ch)
            else sb.append('%').append("0123456789ABCDEF"[c shr 4]).append("0123456789ABCDEF"[c and 15])
        }
        return sb.toString()
    }

    /**
     * Channel / voice-room link -> corresponding pd.qq.com web address; null when not a channel / voice-room link.
     * - mqqguild:// with inviteCode: official channel (new and old invite codes) -> [CHANNEL_WEB], others -> `https://pd.qq.com/s/<inviteCode>`; unrecognized target -> [CHANNEL_WEB]
     * - https://pd.qq.com/...: official-channel old short link -> [CHANNEL_WEB], others unchanged (e.g. voice room `https://pd.qq.com/s/329kebisgn?b=4`)
     */
    fun channelWeb(url: String): String? {
        val u = url.trim()
        if (u.startsWith("mqqguild:", ignoreCase = true)) {
            val code = u.substringAfter('?', "").split('&').firstNotNullOfOrNull { kv ->
                val k = kv.substringBefore('='); val v = kv.substringAfter('=', "")
                if (k.equals("inviteCode", true) && v.isNotEmpty()) runCatching { URLDecoder.decode(v, "UTF-8") }.getOrNull() else null
            }?.takeIf { it.matches(Regex("[A-Za-z0-9_-]{4,64}")) }
            return if (code == null || code in CHANNEL_CODES) CHANNEL_WEB else "https://pd.qq.com/s/$code"
        }
        val host = runCatching { URI(u).takeIf { it.scheme.equals("https", true) || it.scheme.equals("http", true) }?.host }.getOrNull()
        if (host == null || !host.equals("pd.qq.com", ignoreCase = true)) return null
        val path = runCatching { URI(u).path }.getOrNull().orEmpty()
        return if (path.trimEnd('/').equals("/s/0u1o5c1sow", ignoreCase = true)) CHANNEL_WEB else u
    }

    /** Web address before opening a link: channel / voice-room links switch to [channelWeb], others unchanged (compatible with old callers) */
    fun web(url: String): String = channelWeb(url) ?: url
}
