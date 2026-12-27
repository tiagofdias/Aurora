package app.aurora.core

import java.io.Reader
import java.net.URLDecoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/** Extended M3U parser. Reads line by line, so the playlist's text is never all in memory. */
object M3u {
    fun parse(reader: Reader): List<Channel> {
        val out = ArrayList<Channel>()
        var pending: Channel? = null
        var groupHint = ""
        // Headers and DRM tags may sit before or after #EXTINF, always before the URL.
        var headers = LinkedHashMap<String, String>()
        var drm = false
        // Playlist-wide headers from the #EXTM3U line.
        val base = LinkedHashMap<String, String>()

        reader.buffered().forEachLine { raw ->
            val line = raw.trim().trimStart('\uFEFF')
            fun after(tag: String) = if (line.startsWith(tag)) line.substring(tag.length) else null
            when {
                line.isEmpty() -> Unit
                line.startsWith("#EXTM3U") ->
                    attributes(line.substring(7)) { k, v -> headerAttribute(base, k, v) }
                line.startsWith("#EXTINF:") -> pending = extinf(line.substring(8), headers)
                line.startsWith("#EXTGRP:") -> groupHint = line.substring(8).trim()
                line.startsWith("#EXTVLCOPT:") -> {
                    val (k, v) = after("#EXTVLCOPT:")!!.pair() ?: return@forEachLine
                    if (k.lowercase().startsWith("http-")) headers.header(k, v)
                }
                line.startsWith("#EXTHTTP:") ->
                    runCatching { Json.parseToJsonElement(after("#EXTHTTP:")!!) as JsonObject }.getOrNull()
                        ?.forEach { (k, v) -> if (v is JsonPrimitive && v.isString) headers.header(k, v.content) }
                line.startsWith("#KODIPROP:") -> {
                    val (k, v) = after("#KODIPROP:")!!.pair() ?: return@forEachLine
                    when (k.lowercase().removePrefix("inputstream.adaptive.")) {
                        "stream_headers", "manifest_headers" -> queryHeaders(headers, v)
                        "license_type", "license_key", "drm", "drm_legacy" -> drm = true
                    }
                }
                line.startsWith("#") -> Unit
                else -> {
                    // A stream URL, possibly followed by "|User-Agent=...&Referer=...".
                    val url = line.substringBefore('|').trim()
                    queryHeaders(headers, line.substringAfter('|', ""))
                    base.forEach { (k, v) -> headers.putIfAbsent(k, v) }
                    val ch = pending ?: Channel(name = line, url = "")
                    out += ch.copy(
                        name = ch.name.ifEmpty { url.substringAfterLast('/') },
                        url = url,
                        group = ch.group.ifEmpty { groupHint },
                        headers = if (headers.isEmpty()) emptyMap() else headers,
                        drm = drm,
                    )
                    pending = null
                    headers = LinkedHashMap()
                    drm = false
                }
            }
        }
        return out
    }

    private fun String.pair(): Pair<String, String>? {
        val i = indexOf('=')
        return if (i < 0) null else substring(0, i).trim() to substring(i + 1).trim()
    }

    /** Stores a header under its standard name, whatever the playlist calls it. */
    private fun MutableMap<String, String>.header(key: String, value: String) {
        val v = value.trim().trim('"')
        if (v.isEmpty() || '\n' in v || '\r' in v) return
        val name = when (key.trim().lowercase()) {
            "user-agent", "http-user-agent" -> "User-Agent"
            "referer", "referrer", "http-referer", "http-referrer" -> "Referer"
            "origin", "http-origin" -> "Origin"
            "cookie", "http-cookie" -> "Cookie"
            else -> key.trim().takeIf { k -> k.isNotEmpty() && k.all { it.isLetterOrDigit() || it == '-' } } ?: return
        }
        put(name, v)
    }

    private fun headerAttribute(h: MutableMap<String, String>, key: String, value: String) {
        when (key.lowercase().removePrefix("tvg-").removePrefix("http-")) {
            "user-agent", "referer", "referrer", "origin" ->
                h.header(key.lowercase().removePrefix("tvg-").removePrefix("http-"), value)
        }
    }

    private fun queryHeaders(h: MutableMap<String, String>, s: String) {
        for (part in s.trim().split('&')) part.pair()?.let { (k, v) -> h.header(decode(k), decode(v)) }
    }

    // "+" stays a plus sign: these aren't form values.
    private fun decode(s: String): String =
        runCatching { URLDecoder.decode(s.replace("+", "%2B"), "UTF-8") }.getOrDefault(s)

    private fun extinf(rest: String, headers: MutableMap<String, String>): Channel {
        // Attributes end at the first comma outside quotes; the display name follows.
        var quoted = false
        val comma = rest.indexOfFirst { c ->
            if (c == '"') quoted = !quoted
            c == ',' && !quoted
        }
        val name = if (comma < 0) "" else rest.substring(comma + 1).trim()
        var tvgName = ""
        var logo = ""
        var group = ""
        var number = 0
        attributes(if (comma < 0) rest else rest.substring(0, comma)) { k, v ->
            when (k.lowercase()) {
                "tvg-name" -> tvgName = v
                "tvg-logo", "logo" -> logo = v
                "group-title" -> group = v
                "tvg-chno", "channel-number" -> number = v.trim().toIntOrNull() ?: 0
                else -> headerAttribute(headers, k, v)
            }
        }
        return Channel(name = name.ifEmpty { tvgName }, url = "", group = group, number = number, logo = logo)
    }

    /** Calls [each] for every `key="value"` (quotes optional); bare tokens are skipped. */
    private inline fun attributes(s: String, each: (String, String) -> Unit) {
        var i = 0
        while (true) {
            while (i < s.length && s[i].isWhitespace()) i++
            if (i >= s.length) return
            val keyStart = i
            while (i < s.length && s[i] != '=' && !s[i].isWhitespace()) i++
            val key = s.substring(keyStart, i)
            if (i >= s.length || s[i] != '=') continue
            i++
            val quoted = i < s.length && s[i] == '"'
            if (quoted) i++
            val start = i
            while (i < s.length && if (quoted) s[i] != '"' else !s[i].isWhitespace()) i++
            val value = s.substring(start, i)
            if (quoted) i++
            if (key.isNotEmpty()) each(key, value)
        }
    }
}
