package app.aurora.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient

enum class Kind { Movies, Series }

/** A movie, or a series (Xtream series fetch their episodes on demand). */
@Serializable
data class Title(
    val id: Long,
    val name: String,
    val poster: String = "",
    /** Index into [Catalogue.categories]. */
    val category: Int = 0,
    /** Out of 10; 0 when unknown. */
    val rating: Float = 0f,
    val year: Int = 0,
    /** When the provider added it (Unix seconds), 0 when unknown. */
    val added: Long = 0,
    /** The file type Xtream serves it as (mp4, mkv...). */
    val ext: String = "",
    /** The stream of an M3U movie; Xtream builds it from the id. */
    val url: String = "",
    val episodes: List<Episode> = emptyList(),
    /** The name as the provider writes it, when [name] is tidier. */
    @Transient val label: String = "",
    /** The name of its category, on [copies]. */
    @Transient val group: String = "",
    /** Every version the provider lists, best first, when there are several; see [Copies]. */
    @Transient val copies: List<Title> = emptyList(),
) {
    val fullName: String get() = label.ifEmpty { name }
    val versions: List<Title> get() = copies.ifEmpty { listOf(this) }
    fun isListedAs(id: Long): Boolean = id == this.id || copies.any { it.id == id }
}

@Serializable
data class Episode(
    val id: String,
    val season: Int,
    val number: Int,
    val title: String,
    val ext: String = "",
    val url: String = "",
    val durationSecs: Int = 0,
    val plot: String = "",
    val still: String = "",
    /** The same episode in each version of the series that has it, by the version's id. */
    @Transient val copies: Map<Long, Episode> = emptyMap(),
) {
    fun isListedAs(id: String): Boolean = id == this.id || copies.values.any { it.id == id }
}

/** Details shown on a title's page, fetched when it opens. */
data class Details(
    val plot: String = "",
    val genre: String = "",
    val cast: String = "",
    val durationSecs: Int = 0,
    val year: Int = 0,
    val rating: Float = 0f,
    val backdrop: String = "",
)

data class SeriesInfo(val details: Details, val episodes: List<Episode>)

enum class TitleSort { Added, Rated, Released }

@Serializable
data class Catalogue(val categories: List<String> = emptyList(), val titles: List<Title> = emptyList()) {
    /** Titles in a category (null: all) that contain every word of [query]. */
    fun filter(category: Int? = null, query: String = "", newest: Boolean = false): List<Title> {
        val words = foldAccents(query).split(' ').filter { it.isNotEmpty() }
        val rows = titles.filter { t ->
            (category == null || t.versions.any { it.category == category }) &&
                (words.isEmpty() || foldAccents(t.name).let { n -> words.all(n::contains) })
        }
        return if (newest) rows.sortedByDescending { it.added } else rows
    }

    /** Without the categories called [hidden], nor anything in them. */
    fun without(hidden: Set<String>): Catalogue {
        if (hidden.isEmpty()) return this
        val gone = categories.map { it in hidden }
        return copy(titles = titles.filterNot { t -> t.versions.all { gone.getOrElse(it.category) { false } } })
    }

    /** What to show for the category called [name] (null: all of them), in the order asked for. */
    fun shelf(name: String?, sort: TitleSort): List<Title> {
        val rows = if (name == null) titles else titles.filter { t -> t.versions.any { categories.getOrNull(it.category) == name } }
        return when (sort) {
            TitleSort.Added -> rows.sortedByDescending { it.added }
            TitleSort.Rated -> rows.sortedWith(compareByDescending<Title> { it.trust }.thenByDescending { it.rating }.thenByDescending { it.year })
            TitleSort.Released -> rows.sortedWith(compareByDescending<Title> { it.year }.thenByDescending { it.added })
        }
    }

    /** Even the best loved films score below 9.5. A perfect 10 comes from one or two votes, so it says little. */
    private val Title.trust get() = when { rating <= 0f -> 0; rating > 9.5f -> 1; else -> 2 }
}

object Vod {
    private val yearInBrackets = Regex("""\s*[(\[](\d{4})[)\]]""")
    private val yearAtEnd = Regex("""^(.*\S)\s*-\s*(\d{4})$""")
    private val years = 1900..2100
    // "S01E02", "S1 E2" or "1x02", standing on their own.
    private val marker = Regex("""(?<![A-Za-z0-9])(?:[Ss](\d{1,4}) ?[Ee](\d{1,4})(?![A-Za-z0-9])|(\d{1,3})[xX](\d{2})(?![A-Za-z0-9]))""")

    /** "Heat (1995)" and "Heat - 1995" are "Heat", 1995. The year is 0 when there is none. */
    fun splitYear(name: String): Pair<String, Int> {
        val t = name.trim()
        yearInBrackets.findAll(t).lastOrNull { it.groupValues[1].toInt() in years }?.let {
            val rest = t.removeRange(it.range).trim().trimEnd('-', ' ')
            if (rest.isNotEmpty()) return rest to it.groupValues[1].toInt()
        }
        yearAtEnd.find(t)?.let {
            val y = it.groupValues[2].toInt()
            if (y in years) return it.groupValues[1].trimEnd('-', ' ') to y
        }
        return t to 0
    }

    data class EpisodeName(val show: String, val season: Int, val number: Int, val suffix: String)

    fun episodeOf(name: String): EpisodeName? {
        val m = marker.findAll(name).firstOrNull { it.range.first > 0 || it.groupValues[1].isNotEmpty() } ?: return null
        val g = m.groupValues
        return EpisodeName(
            show = name.substring(0, m.range.first).trim().trimEnd('-', '|', ':', ' '),
            season = g[1].ifEmpty { g[3] }.toInt(),
            number = g[2].ifEmpty { g[4] }.toInt(),
            suffix = name.substring(m.range.last + 1).trimStart(' ', '-', ':', '|', '.').trim(),
        )
    }

    /** Providers often repeat the show and "S01E02" in each episode's title. */
    fun episodeTitle(title: String, number: Int): String =
        (episodeOf(title)?.suffix ?: title.trim()).ifEmpty { "Episode $number" }

    private val files = listOf(".mp4", ".mkv", ".avi", ".mov", ".m4v", ".wmv", ".webm")

    private fun kindOf(ch: Channel): Kind? {
        val path = ch.url.substringBefore('?').lowercase()
        return when {
            "/series/" in path -> Kind.Series
            "/movie/" in path || files.any(path::endsWith) ->
                if (episodeOf(ch.name)?.show.isNullOrEmpty()) Kind.Movies else Kind.Series
            else -> null
        }
    }

    data class Split(val live: List<Channel>, val movies: Catalogue, val series: Catalogue)

    /** Takes the movies and episodes out of an M3U playlist's entries. */
    fun split(entries: List<Channel>): Split {
        class Categories {
            val index = LinkedHashMap<String, Int>()
            fun of(group: String) = index.getOrPut(categoryName(group)) { index.size }
        }
        class Show(val title: Title, val episodes: MutableList<Episode> = ArrayList())

        val live = ArrayList<Channel>(entries.size)
        val movies = ArrayList<Title>()
        val movieCats = Categories()
        val seriesCats = Categories()
        val shows = LinkedHashMap<Pair<Int, String>, Show>()
        entries.forEachIndexed { pos, ch ->
            when (kindOf(ch)) {
                null -> live += ch.copy(logo = "")
                Kind.Movies -> {
                    val (name, year) = splitYear(ch.name)
                    movies += Title(pos.toLong(), name, ch.logo, movieCats.of(ch.group), year = year, url = ch.url)
                }
                Kind.Series -> {
                    val e = episodeOf(ch.name)?.takeIf { it.show.isNotEmpty() } ?: EpisodeName(ch.name, 1, 0, "")
                    val (name, year) = splitYear(e.show)
                    val category = seriesCats.of(ch.group)
                    val show = shows.getOrPut(category to foldAccents(name)) {
                        Show(Title(pos.toLong(), name, ch.logo, category, year = year))
                    }
                    val number = if (e.number == 0) show.episodes.size + 1 else e.number
                    show.episodes +=
                        Episode(pos.toString(), e.season, number, e.suffix.ifEmpty { "Episode $number" }, url = ch.url)
                }
            }
        }
        val series = shows.values.map { s ->
            s.title.copy(episodes = s.episodes.sortedWith(compareBy({ it.season }, { it.number })))
        }
        return Split(
            live,
            Catalogue(movieCats.index.keys.toList(), movies),
            Catalogue(seriesCats.index.keys.toList(), series),
        )
    }

    private val categoryPrefix =
        Regex("""^(?:movies?|films?|filmes|vod|tv series|tv shows|series|séries)\s*[|:/-]\s*(?=\S)""", RegexOption.IGNORE_CASE)

    /** "Movies | Action" is just "Action" on the Movies page. */
    fun categoryName(group: String): String = group.trim().replace(categoryPrefix, "").ifEmpty { "Other" }

    fun yearOf(text: String): Int = text.take(4).toIntOrNull()?.takeIf { it in years } ?: 0
}
