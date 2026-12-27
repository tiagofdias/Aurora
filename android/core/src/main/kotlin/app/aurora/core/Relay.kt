package app.aurora.core

import java.io.OutputStream
import java.net.InetAddress
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import okhttp3.Request

/**
 * Hands streams from the phone to a cast-only Chromecast. The Chromecast's player is a web page: it
 * needs CORS headers IPTV servers don't send, and it can't send the User-Agent or Referer some
 * channels need. The relay adds both, and rewrites HLS playlists so their segments come through it
 * too. Links hold random tokens, so other devices on the network can only reach what is being cast.
 */
class Relay : AutoCloseable {
    private class Target(val url: String, val headers: Map<String, String>)

    private val targets = ConcurrentHashMap<String, Target>()
    private val tokens = ConcurrentHashMap<String, String>()
    private val client = Net.client.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
    private var http: LocalHttp? = null

    /** The link the Chromecast should open for [url]; [address] is this phone on the local network. */
    @Synchronized
    fun publish(url: String, headers: Map<String, String>, address: InetAddress): String {
        close()
        val server = LocalHttp(address, ::answer).also { http = it }
        return server.origin + path(url, headers)
    }

    private fun path(url: String, headers: Map<String, String>): String {
        val token = tokens.getOrPut(url) {
            // Live playlists name new segments for hours; the oldest links are long gone.
            if (targets.size > MAX_TARGETS) { targets.clear(); tokens.clear() }
            LocalHttp.token()
        }
        targets[token] = Target(url, headers)
        val ext = url.substringBefore('?').substringAfterLast('/').substringAfterLast('.', "").filter { it.isLetterOrDigit() }.take(5)
        return "/$token/s" + if (ext.isEmpty()) "" else ".$ext"
    }

    private fun answer(request: HttpRequest, out: OutputStream) {
        val target = targets[request.path.split('/').getOrNull(1).orEmpty()]
        when {
            request.method == "OPTIONS" -> out.head(204, "No Content", cors)
            request.method != "GET" && request.method != "HEAD" -> out.head(405, "Method Not Allowed", cors)
            target == null -> out.head(404, "Not Found", cors)
            else -> forward(target, request.headers["range"], request.method == "HEAD", out)
        }
    }

    private fun forward(target: Target, range: String?, headOnly: Boolean, out: OutputStream) {
        val request = Request.Builder().url(target.url)
        target.headers.forEach { (k, v) -> request.header(k, v) }
        range?.let { request.header("Range", it) }
        val response = try { client.newCall(request.build()).execute() } catch (_: Exception) {
            return out.head(502, "Bad Gateway", cors)
        }
        response.use { r ->
            val url = r.request.url.toString()
            val type = r.header("Content-Type").orEmpty()
            if (r.isSuccessful && isHls(url, type)) {
                val body = rewrite(r.body.string(), url, target.headers).toByteArray()
                out.head(200, "OK", cors + mapOf("Content-Type" to HLS, "Content-Length" to "${body.size}", "Cache-Control" to "no-store"))
                if (!headOnly) out.write(body)
            } else {
                // OkHttp drops the length of what it unzips itself, so a present length is right.
                val kept = listOf("Content-Length", "Content-Range", "Accept-Ranges")
                    .mapNotNull { h -> r.header(h)?.let { h to it } }
                out.head(r.code, r.message.ifEmpty { "OK" }, cors + kept + ("Content-Type" to contentType(url, type)))
                if (!headOnly) r.body.byteStream().copyTo(out, 64 * 1024)
            }
            out.flush()
        }
    }

    /** Points every address in an HLS playlist back at the relay. */
    private fun rewrite(playlist: String, base: String, headers: Map<String, String>): String {
        val root = URI(base)
        fun relayed(uri: String) = path(root.resolve(uri.replace(" ", "%20")).toString(), headers)
        return playlist.lineSequence().joinToString("\n") { line ->
            val t = line.trim()
            when {
                t.isEmpty() -> ""
                t.startsWith("#") -> uriAttribute.replace(t) { m -> "URI=\"${relayed(m.groupValues[1])}\"" }
                else -> relayed(t)
            }
        }
    }

    @Synchronized
    override fun close() {
        http?.close()
        http = null
        targets.clear()
        tokens.clear()
    }

    companion object {
        const val HLS = "application/x-mpegURL"
        private const val MAX_TARGETS = 4000
        private val uriAttribute = Regex("URI=\"([^\"]+)\"")
        private val cors = mapOf(
            "Access-Control-Allow-Origin" to "*",
            "Access-Control-Allow-Headers" to "*",
            "Access-Control-Allow-Methods" to "GET, HEAD, OPTIONS",
            "Access-Control-Expose-Headers" to "Content-Length, Content-Range",
        )

        private fun isHls(url: String, type: String) =
            type.contains("mpegurl", true) || url.substringBefore('?').endsWith(".m3u8", true)

        /** What to call a stream when casting: servers often say "octet-stream". */
        fun contentType(url: String, reported: String = ""): String =
            when (url.substringBefore('?').substringAfterLast('.').lowercase()) {
                "m3u8" -> HLS
                "ts" -> "video/mp2t"
                "mp4", "m4v", "mov" -> "video/mp4"
                "mkv" -> "video/x-matroska"
                "webm" -> "video/webm"
                "mpd" -> "application/dash+xml"
                else -> reported.ifEmpty { "video/mp4" }
            }
    }
}
