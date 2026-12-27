package app.aurora.core

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

@Serializable
data class Channel(
    val name: String,
    val url: String,
    val group: String = "",
    val number: Int = 0,
    /** Xtream stream id, used to look up the programme guide. */
    val streamId: Long? = null,
    /** HTTP headers the playlist asks for when opening this stream. */
    val headers: Map<String, String> = emptyMap(),
    /** Marked as DRM-encrypted by the playlist. Aurora does not decrypt protected streams. */
    val drm: Boolean = false,
    /** Kept only while an M3U is being split into channels, movies and series. */
    val logo: String = "",
)

@Serializable
sealed interface SourceKind {
    @Serializable
    @SerialName("m3u")
    data class M3u(val location: String) : SourceKind

    @Serializable
    @SerialName("xtream")
    data class Xtream(val server: String, val username: String, val password: String) : SourceKind
}

@Serializable
data class ServerHealth(
    val ok: Boolean = false,
    val ms: Long = 0,
    val checked: Long = 0,
    /** When it started failing; 0 while it works. */
    val failingSince: Long = 0,
)

@Serializable
data class Source(
    val id: Long,
    val name: String,
    val kind: SourceKind,
    val channelCount: Int = 0,
    val updatedAt: Long = 0,
    /** Other addresses (scheme://host:port) of the same provider. */
    val backups: List<String> = emptyList(),
    val health: Map<String, ServerHealth> = emptyMap(),
) {
    /** The address in use, if this playlist comes from a server. */
    val origin: String?
        get() = when (kind) {
            is SourceKind.M3u -> originOf(kind.location)
            is SourceKind.Xtream -> originOf(normalizeServer(kind.server))
        }

    /** Every known address, the one in use first. */
    val origins: List<String> get() = (listOfNotNull(origin) + backups).distinct()

    /** Points the playlist at another of its addresses; the old one becomes a backup. */
    fun switchedTo(to: String): Source {
        val from = origin ?: return this
        if (from == to) return this
        val moved = when (kind) {
            is SourceKind.M3u -> kind.copy(location = swapOrigin(kind.location, from, to) ?: kind.location)
            is SourceKind.Xtream ->
                normalizeServer(kind.server).let { kind.copy(server = swapOrigin(it, from, to) ?: it) }
        }
        return copy(kind = moved, backups = (listOf(from) + backups.filter { it != to }).distinct())
    }
}

/** A programme from the provider's guide; times are Unix seconds. */
data class Programme(val title: String, val start: Long, val end: Long) {
    fun fraction(now: Long): Float = ((now - start).toFloat() / (end - start)).coerceIn(0f, 1f)
}

/** "scheme://host:port" of an http(s) URL in lower case; null for anything else. */
fun originOf(url: String): String? {
    val t = url.trim()
    val i = t.indexOf("://")
    if (i < 0) return null
    val scheme = t.substring(0, i).lowercase()
    if (scheme != "http" && scheme != "https") return null
    val host = t.substring(i + 3).takeWhile { it !in "/?#" }
    return if (host.isEmpty()) null else "$scheme://${host.lowercase()}"
}

/** Swaps the origin of [url] when it is [from]; null when it isn't. */
fun swapOrigin(url: String, from: String, to: String): String? {
    if (originOf(url) != from) return null
    val rest = url.substring(url.indexOf("://") + 3)
    val path = rest.indexOfFirst { it in "/?#" }
    return to + if (path < 0) "" else rest.substring(path)
}

fun normalizeServer(server: String): String {
    var s = server.trim().trimEnd('/')
    if (!s.startsWith("http://", true) && !s.startsWith("https://", true)) s = "http://$s"
    // People often paste the whole API link.
    return s.substringBefore("/player_api.php").substringBefore("/get.php")
}

fun hostOf(url: String): String = url.substringAfter("://").takeWhile { it !in "/?" }
