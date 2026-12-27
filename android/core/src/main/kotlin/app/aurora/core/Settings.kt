package app.aurora.core

import kotlinx.serialization.Serializable

/** Which built-in player opens streams. */
enum class EngineChoice { Automatic, ExoPlayer, Vlc }

/** Everything the app remembers. Channels are named by [Library.Entry.key]. */
@Serializable
data class Settings(
    val sources: List<Source> = emptyList(),
    val activeId: Long? = null,
    val favorites: List<String> = emptyList(),
    /** Newest first. */
    val recent: List<String> = emptyList(),
    /** Section order and hidden sections, by playlist. */
    val layouts: Map<Long, SavedLayout> = emptyMap(),
    /** Versions picked by hand: channel key to stream, and see [pickedVersion]. */
    val pinned: Map<String, String> = emptyMap(),
    /** Movies and episodes started, newest first. */
    val watch: List<WatchEntry> = emptyList(),
    val engine: EngineChoice = EngineChoice.Automatic,
    /** Leaves out movies and series that aren't in English or subtitled in it. */
    val englishOnly: Boolean = true,
    /** The order of the movies and series pages. */
    val sort: TitleSort = TitleSort.Added,
    /** Categories of movies and series hidden by hand, by playlist; see [hiddenIn]. */
    val hiddenCategories: Map<Long, Set<String>> = emptyMap(),
    /** Streams that VLC played after ExoPlayer failed, and why it did. */
    val exoRefused: Map<String, String> = emptyMap(),
    val lastSection: String? = null,
) {
    val active: Source? get() = sources.find { it.id == activeId }

    fun layout(): Library.Layout = layouts[activeId]?.let { Library.Layout(it.order, it.hidden) } ?: Library.Layout()

    fun withSource(source: Source): Settings =
        copy(sources = if (sources.any { it.id == source.id }) sources.map { if (it.id == source.id) source else it } else sources + source)

    fun withoutSource(id: Long): Settings {
        val left = sources.filter { it.id != id }
        return copy(
            sources = left,
            activeId = if (activeId == id) left.firstOrNull()?.id else activeId,
            layouts = layouts - id,
            hiddenCategories = hiddenCategories - id,
            watch = watch.filter { it.source != id },
        )
    }

    fun hiddenIn(kind: Kind): Set<String> {
        val start = "$kind/"
        return hiddenCategories[activeId].orEmpty().filter { it.startsWith(start) }.mapTo(HashSet()) { it.removePrefix(start) }
    }

    fun toggledCategory(kind: Kind, name: String): Settings {
        val id = activeId ?: return this
        val now = hiddenCategories[id].orEmpty()
        val key = "$kind/$name"
        return copy(hiddenCategories = hiddenCategories + (id to if (key in now) now - key else now + key))
    }

    fun toggledFavorite(key: String): Settings =
        copy(favorites = if (key in favorites) favorites - key else favorites + key)

    fun watchedChannel(key: String): Settings = copy(recent = (listOf(key) + (recent - key)).take(MAX_RECENT))

    /** Remembers how far [title] was watched. What was noted under its other versions moves along. */
    fun watchedTitle(entry: WatchEntry, title: Title, episode: Episode?): Settings {
        val others = watch.filterNot { it.isOf(entry.source, entry.kind, title, episode) }
            .map { if (it.isOf(entry.source, entry.kind, title)) it.copy(titleId = title.id) else it }
        return copy(watch = (listOf(entry) + others).take(MAX_WATCH))
    }

    /** What was last watched of [title] in the playlist in use. */
    fun lastSeen(kind: Kind, title: Title): WatchEntry? = watch.find { it.isOf(activeId ?: 0, kind, title) }

    /** How far a movie, or this episode of a series, was watched, in whichever version. */
    fun progressOf(source: Long, kind: Kind, title: Title, episode: Episode?): WatchEntry? = watch.find { it.isOf(source, kind, title, episode) }

    /** The version of [title] picked by hand. */
    fun pickedVersion(source: Long, kind: Kind, title: Title): Title? = title.copies.firstNotNullOfOrNull { c -> pinned[pin(source, kind, c)] }
        ?.let { id -> title.copies.find { it.id.toString() == id } }

    /** Picks a version of a movie or series; null goes back to choosing the best. */
    fun pickingVersion(source: Long, kind: Kind, title: Title, version: Title?): Settings {
        val rest = pinned - title.copies.mapTo(HashSet()) { pin(source, kind, it) }
        return copy(pinned = if (version == null) rest else rest + (pin(source, kind, version) to "${version.id}"))
    }

    private fun pin(source: Long, kind: Kind, version: Title) = "$source/$kind/${version.id}"

    /** What to offer under "Continue watching": one entry per movie or series. */
    fun continueWatching(): List<WatchEntry> =
        watch.filter { it.source == activeId }.distinctBy { it.kind to it.titleId }.filter { it.resumable }

    companion object {
        private const val MAX_RECENT = 40
        private const val MAX_WATCH = 150
    }
}

@Serializable
data class SavedLayout(val order: List<String> = emptyList(), val hidden: Set<String> = emptySet())

/** How far a movie or episode was watched. Times are in seconds. */
@Serializable
data class WatchEntry(
    val source: Long,
    val kind: Kind,
    val titleId: Long,
    /** The episode's id; empty for a movie. */
    val episode: String = "",
    val name: String,
    val subtitle: String = "",
    val poster: String = "",
    val position: Long = 0,
    val duration: Long = 0,
) {
    fun isOf(source: Long, kind: Kind, title: Title) = this.source == source && this.kind == kind && title.isListedAs(titleId)

    fun isOf(source: Long, kind: Kind, title: Title, episode: Episode?) =
        isOf(source, kind, title) && (episode?.isListedAs(this.episode) ?: this.episode.isEmpty())

    /** Watched to the end (the credits count as the end). */
    val finished: Boolean get() = duration > 0 && position >= duration - (duration / 20).coerceIn(30, 300)

    val resumable: Boolean get() = position >= 30 && !finished

    val fraction: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
}
