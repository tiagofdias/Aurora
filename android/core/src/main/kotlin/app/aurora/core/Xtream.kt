package app.aurora.core

import java.net.URLEncoder
import java.util.Base64
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.nullable
import kotlinx.serialization.descriptors.PrimitiveKind
import kotlinx.serialization.descriptors.PrimitiveSerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonDecoder
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromStream

/** Servers send numbers as numbers or strings, and null for both. */
internal object LooseString : KSerializer<String> {
    override val descriptor = PrimitiveSerialDescriptor("LooseString", PrimitiveKind.STRING)
    override fun serialize(encoder: Encoder, value: String) = encoder.encodeString(value)
    override fun deserialize(decoder: Decoder): String =
        ((decoder as JsonDecoder).decodeJsonElement() as? JsonPrimitive)?.contentOrNull.orEmpty()
}

private typealias Loose = @Serializable(LooseString::class) String

/** Xtream Codes player API (`player_api.php`). Calls block; use them off the main thread. */
@OptIn(ExperimentalSerializationApi::class)
class Xtream(server: String, username: String, password: String) {
    private val base = normalizeServer(server)
    private val user = encode(username.trim())
    private val pass = encode(password.trim())
    private val login = "$base/player_api.php?username=$user&password=$pass"

    private fun api(action: String) = "$login&action=$action"

    /** Throws when the server doesn't answer or refuses the login. */
    fun checkLogin(quick: Boolean = false) {
        val info = (json(login, quick) as? JsonObject)?.get("user_info") as? JsonObject
            ?: throw AuroraException("${hostOf(base)} didn't answer like an Xtream server. Check the address.")
        if (info.string("auth") == "0") throw AuroraException("The server didn't accept this username and password.")
        val status = info.string("status")
        if (status.isNotEmpty() && !status.equals("active", true)) {
            throw AuroraException("This account is ${status.lowercase()}. Contact your provider.")
        }
    }

    fun liveChannels(): List<Channel> {
        checkLogin()
        val names = categories("get_live_categories").associate { it.id to it.name }
        return list(api("get_live_streams"), RawStream.serializer()).mapIndexedNotNull { i, s ->
            val id = s.streamId.toLongOrNull() ?: return@mapIndexedNotNull null
            Channel(
                name = s.name.trim(),
                url = "$base/live/$user/$pass/$id.ts",
                group = names[s.categoryId].orEmpty(),
                number = s.num.toIntOrNull() ?: (i + 1),
                streamId = id,
            )
        }
    }

    fun catalogue(kind: Kind): Catalogue {
        val movies = kind == Kind.Movies
        val index = LinkedHashMap<String, Int>()
        val categories = ArrayList<String>()
        for (c in categories(if (movies) "get_vod_categories" else "get_series_categories")) {
            index[c.id] = categories.size
            categories += c.name.trim().ifEmpty { "Other" }
        }
        val titles = list(api(if (movies) "get_vod_streams" else "get_series"), RawTitle.serializer()).mapNotNull { r ->
            val id = (if (movies) r.streamId else r.seriesId).toLongOrNull() ?: return@mapNotNull null
            if (r.name.isBlank()) return@mapNotNull null
            val (name, nameYear) = Vod.splitYear(r.name)
            Title(
                id = id,
                name = name,
                poster = r.icon.ifEmpty { r.cover },
                category = index.getOrPut(r.categoryId) { categories.add("Other"); categories.lastIndex },
                rating = r.rating.toFloatOrNull()?.coerceIn(0f, 10f) ?: 0f,
                year = listOf(Vod.yearOf(r.year), Vod.yearOf(r.releaseDate), nameYear).firstOrNull { it > 0 } ?: 0,
                added = r.added.toLongOrNull() ?: r.lastModified.toLongOrNull() ?: 0,
                ext = r.ext,
            )
        }
        return Catalogue(categories, titles)
    }

    fun movieUrl(id: Long, ext: String) = "$base/movie/$user/$pass/$id.${ext.ifEmpty { "mp4" }}"

    fun episodeUrl(id: String, ext: String) = "$base/series/$user/$pass/$id.${ext.ifEmpty { "mp4" }}"

    fun movieDetails(id: Long): Details =
        details((json("${api("get_vod_info")}&vod_id=$id", true) as? JsonObject)?.get("info"))

    fun seriesInfo(id: Long): SeriesInfo {
        val root = json("${api("get_series_info")}&series_id=$id") as? JsonObject ?: JsonObject(emptyMap())
        // "episodes" is an object keyed by season number, or a list of seasons.
        val seasons = when (val e = root["episodes"]) {
            is JsonObject -> e.map { (k, v) -> k.toIntOrNull() to v }
            is JsonArray -> e.mapIndexed { i, v -> i + 1 to v }
            else -> emptyList()
        }
        val episodes = seasons.flatMap { (season, list) ->
            (list as? JsonArray).orEmpty().mapNotNull { item ->
                val e = item as? JsonObject ?: return@mapNotNull null
                val info = e["info"]
                val number = e.string("episode_num").toIntOrNull() ?: 0
                Episode(
                    id = e.string("id"),
                    season = e.string("season").toIntOrNull() ?: season ?: 1,
                    number = number,
                    title = Vod.episodeTitle(e.string("title"), number),
                    ext = e.string("container_extension"),
                    durationSecs = duration(info),
                    plot = info.string("plot").trim(),
                    still = info.string("movie_image"),
                )
            }
        }
        return SeriesInfo(details(root["info"]), episodes.sortedWith(compareBy({ it.season }, { it.number })))
    }

    /** What is on now and next. */
    fun guide(streamId: Long): List<Programme> {
        val root = json("${api("get_short_epg")}&stream_id=$streamId&limit=4", true) as? JsonObject
        return (root?.get("epg_listings") as? JsonArray).orEmpty().mapNotNull { p ->
            val title = decodeBase64(p.string("title"))
            val start = p.string("start_timestamp").toLongOrNull() ?: 0
            val end = p.string("stop_timestamp").toLongOrNull() ?: 0
            if (title.isEmpty() || end <= start) null else Programme(title, start, end)
        }.sortedBy { it.start }
    }

    // Some servers answer an empty list with {}, null or an error.
    private fun categories(action: String): List<RawCategory> =
        try { list(api(action), RawCategory.serializer()) } catch (_: AuroraException) { emptyList() }

    /** Reads a long list straight from the connection, keeping only the fields we use. */
    private fun <T> list(url: String, item: KSerializer<T>): List<T> = Net.open(url) { stream ->
        val input = stream.buffered()
        input.mark(64)
        val first = generateSequence { input.read().takeIf { it >= 0 }?.toChar() }.take(60).firstOrNull { !it.isWhitespace() }
        input.reset()
        if (first != '[') return@open emptyList()
        try {
            lenient.decodeFromStream(ListSerializer(item).nullable, input).orEmpty()
        } catch (e: IllegalArgumentException) {
            throw AuroraException("${hostOf(url)} sent a list Aurora can't read. Try again.", e)
        }
    }

    private fun json(url: String, quick: Boolean = false): JsonElement {
        val text = Net.text(url, quick)
        return try {
            lenient.parseToJsonElement(text)
        } catch (e: IllegalArgumentException) {
            throw AuroraException("${hostOf(url)} didn't send a valid answer. Check the server address.", e)
        }
    }

    @Serializable
    private class RawCategory(
        @SerialName("category_id") val id: Loose = "",
        @SerialName("category_name") val name: Loose = "",
    )

    @Serializable
    private class RawStream(
        @SerialName("stream_id") val streamId: Loose = "",
        val num: Loose = "",
        val name: Loose = "",
        @SerialName("category_id") val categoryId: Loose = "",
    )

    @Serializable
    private class RawTitle(
        @SerialName("stream_id") val streamId: Loose = "",
        @SerialName("series_id") val seriesId: Loose = "",
        val name: Loose = "",
        @SerialName("stream_icon") val icon: Loose = "",
        val cover: Loose = "",
        val rating: Loose = "",
        val added: Loose = "",
        @SerialName("last_modified") val lastModified: Loose = "",
        @SerialName("category_id") val categoryId: Loose = "",
        @SerialName("container_extension") val ext: Loose = "",
        val year: Loose = "",
        val releaseDate: Loose = "",
    )

    private companion object {
        val lenient = Json { ignoreUnknownKeys = true; isLenient = true }

        fun encode(s: String): String = URLEncoder.encode(s, "UTF-8").replace("+", "%20")

        fun JsonElement?.string(key: String): String =
            ((this as? JsonObject)?.get(key) as? JsonPrimitive)?.contentOrNull.orEmpty()

        fun details(info: JsonElement?) = Details(
            plot = info.string("plot").trim(),
            genre = info.string("genre"),
            cast = info.string("cast"),
            durationSecs = duration(info),
            year = listOf("releasedate", "releaseDate", "release_date", "year")
                .map { Vod.yearOf(info.string(it)) }.firstOrNull { it > 0 } ?: 0,
            rating = info.string("rating").toFloatOrNull() ?: 0f,
            backdrop = when (val b = (info as? JsonObject)?.get("backdrop_path")) {
                is JsonArray -> (b.firstOrNull() as? JsonPrimitive)?.contentOrNull.orEmpty()
                is JsonPrimitive -> b.contentOrNull.orEmpty()
                else -> ""
            },
        )

        /** "duration_secs", or "duration" as HH:MM:SS. */
        fun duration(info: JsonElement?): Int = info.string("duration_secs").toIntOrNull()
            ?: info.string("duration").split(':').mapNotNull { it.trim().toIntOrNull() }.fold(0) { a, n -> a * 60 + n }

        fun decodeBase64(s: String): String =
            runCatching { String(Base64.getDecoder().decode(s.trim()), Charsets.UTF_8) }.getOrDefault(s).trim()
    }
}
