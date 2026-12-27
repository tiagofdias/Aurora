package app.aurora.core

import java.io.BufferedInputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.SecureRandom
import java.util.concurrent.Executors

/** A minimal HTTP server for the local network: one request per connection. */
internal class LocalHttp(private val address: InetAddress, private val handle: (HttpRequest, OutputStream) -> Unit) :
    AutoCloseable {
    private val socket = ServerSocket(0, 16, address)
    private val pool = Executors.newCachedThreadPool { r -> Thread(r, "aurora-http").apply { isDaemon = true } }

    val origin: String =
        address.hostAddress!!.substringBefore('%').let { if (':' in it) "[$it]" else it }.let { "http://$it:${socket.localPort}" }

    init {
        pool.execute {
            while (!socket.isClosed) {
                val peer = try { socket.accept() } catch (_: Exception) { break }
                runCatching { pool.execute { serve(peer) } }.onFailure { peer.close() }
            }
        }
    }

    private fun serve(peer: Socket) = peer.use {
        // A peer that hangs up mid-answer is routine.
        runCatching {
            it.soTimeout = 15_000
            val input = BufferedInputStream(it.getInputStream())
            val (method, path) = input.line()?.split(' ')?.takeIf { p -> p.size >= 2 } ?: return@runCatching
            val headers = generateSequence { input.line()?.takeIf(String::isNotEmpty) }.take(100)
                .associate { l -> l.substringBefore(':').trim().lowercase() to l.substringAfter(':').trim() }
            val length = headers["content-length"]?.toIntOrNull()?.coerceIn(0, MAX_BODY) ?: 0
            val body = ByteArray(length)
            var n = 0
            while (n < length) { val r = input.read(body, n, length - n); if (r < 0) break; n += r }
            handle(HttpRequest(method, path, headers, String(body, 0, n, Charsets.UTF_8)), it.getOutputStream())
        }
    }

    override fun close() {
        socket.close()
        pool.shutdownNow()
    }

    companion object {
        private const val MAX_BODY = 64 * 1024
        private val random = SecureRandom()

        fun token(): String = ByteArray(16).also(random::nextBytes).joinToString("") { "%02x".format(it) }

        private fun BufferedInputStream.line(): String? {
            val sb = StringBuilder()
            while (sb.length < 8192) {
                val c = read()
                if (c < 0) return if (sb.isEmpty()) null else sb.toString()
                if (c == '\n'.code) return sb.toString().trimEnd('\r')
                sb.append(c.toChar())
            }
            return null
        }
    }
}

internal class HttpRequest(val method: String, val path: String, val headers: Map<String, String>, val body: String)

internal fun OutputStream.head(code: Int, message: String, headers: Map<String, String> = emptyMap()) {
    val text = buildString {
        append("HTTP/1.1 $code $message\r\nConnection: close\r\n")
        headers.forEach { (k, v) -> append("$k: $v\r\n") }
        append("\r\n")
    }
    write(text.toByteArray())
    flush()
}
