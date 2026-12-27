package app.aurora.core

import java.io.OutputStream
import java.net.InetAddress
import java.net.URLDecoder

/** A playlist as someone typed it. */
data class PlaylistForm(
    val name: String = "",
    val server: String = "",
    val username: String = "",
    val password: String = "",
    val link: String = "",
) {
    /** What the form describes, or an [AuroraException] saying what is missing. */
    fun toKind(): SourceKind {
        if (link.isNotBlank()) {
            if (originOf(link) == null) throw AuroraException("The playlist link should start with http:// or https://.")
            return fromLink(link.trim())
        }
        if (server.isBlank()) throw AuroraException("Enter the server address your provider gave you.")
        if (username.isBlank() || password.isBlank()) throw AuroraException("Enter both the username and the password.")
        return SourceKind.Xtream(normalizeServer(server), username.trim(), password.trim())
    }

    val title: String
        get() = name.trim().ifEmpty { hostOf(if (link.isNotBlank()) link.trim() else normalizeServer(server)).substringBefore(':') }

    private companion object {
        /** An Xtream "get.php" link holds a login, which gives a guide, movies and series too. */
        fun fromLink(link: String): SourceKind {
            val query = parseForm(link.substringAfter('?', ""))
            val user = query["username"]
            val pass = query["password"]
            return if ("/get.php" in link && !user.isNullOrEmpty() && !pass.isNullOrEmpty()) {
                SourceKind.Xtream(normalizeServer(link.substringBefore('?')), user, pass)
            } else {
                SourceKind.M3u(link)
            }
        }
    }
}

internal fun parseForm(s: String): Map<String, String> = s.split('&').filter { '=' in it }.associate {
    val decode = { v: String -> runCatching { URLDecoder.decode(v, "UTF-8") }.getOrDefault(v) }
    decode(it.substringBefore('=')) to decode(it.substringAfter('='))
}

/**
 * Lets someone type a playlist on their phone instead of with a TV remote: the TV shows [link] as a
 * QR code, and the page behind it sends the form back to the TV over the local network.
 */
class PhoneSetup(address: InetAddress, private val received: (PlaylistForm) -> Unit) : AutoCloseable {
    private val token = LocalHttp.token().take(12)
    private val http = LocalHttp(address, ::answer)
    val link: String = "${http.origin}/$token"

    private fun answer(request: HttpRequest, out: OutputStream) {
        if (request.path != "/$token") return out.head(404, "Not Found")
        if (request.method != "POST") return out.page(FORM.replace("<!--error-->", ""))
        val f = parseForm(request.body)
        val form = PlaylistForm(
            f["name"].orEmpty(), f["server"].orEmpty(), f["username"].orEmpty(), f["password"].orEmpty(), f["link"].orEmpty(),
        )
        try {
            form.toKind()
        } catch (e: AuroraException) {
            return out.page(FORM.replace("<!--error-->", "<p class=error role=alert>${e.message}</p>"))
        }
        out.page(DONE)
        received(form)
    }

    private fun OutputStream.page(content: String) {
        val body = (HEAD + content).toByteArray()
        head(200, "OK", mapOf("Content-Type" to "text/html; charset=utf-8", "Content-Length" to "${body.size}", "Cache-Control" to "no-store"))
        write(body)
        flush()
    }

    override fun close() = http.close()

    private companion object {
        const val HEAD = """<!doctype html><html lang=en><meta charset=utf-8>
<meta name=viewport content="width=device-width,initial-scale=1"><title>Aurora</title><style>
*{box-sizing:border-box}body{margin:0;background:#0c1322;color:#eef1f8;font:16px/1.5 system-ui,sans-serif}
main{max-width:460px;margin:auto;padding:32px 20px}h1{font-size:26px;line-height:1.2;margin:0 0 6px}p{color:#aab3cc;margin:0 0 24px}
label{display:block;font-weight:600;margin:0 0 16px}input{display:block;width:100%;margin-top:6px;padding:13px 14px;border-radius:10px;
border:1px solid #33456f;background:#111a2d;color:inherit;font:inherit}input:focus{outline:2px solid #f5b83d;border-color:transparent}
button{width:100%;padding:15px;border:0;border-radius:12px;background:#f5b83d;color:#1b1404;font:700 16px system-ui}
details{margin:0 0 20px}summary{padding:10px 0;color:#f5b83d;font-weight:600}.error{color:#ff9c9c}</style><main>"""
        const val FORM = """<h1>Add your playlist to the TV</h1><p>Use the login your provider gave you.</p><!--error-->
<form method=post><label>Name (optional)<input name=name autocomplete=off></label>
<label>Server address<input name=server inputmode=url autocapitalize=none autocorrect=off placeholder="http://example.com:8080"></label>
<label>Username<input name=username autocapitalize=none autocorrect=off autocomplete=off></label>
<label>Password<input name=password type=password autocomplete=off></label>
<details><summary>I have an M3U link instead</summary><label>Playlist link<input name=link inputmode=url autocapitalize=none autocorrect=off></label></details>
<button>Send to TV</button></form></main></html>"""
        const val DONE = """<h1>Sent to your TV</h1><p>Aurora is loading your playlist there. You can close this page.</p></main></html>"""
    }
}
