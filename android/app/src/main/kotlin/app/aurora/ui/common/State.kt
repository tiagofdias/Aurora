package app.aurora.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.core.AuroraException
import app.aurora.core.Catalogue
import app.aurora.core.Kind
import app.aurora.core.Programme
import app.aurora.core.Settings
import app.aurora.core.Title
import app.aurora.core.TitleSort
import app.aurora.data.Repository
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Something a screen waits for. */
sealed interface Load<out T> {
    data object Busy : Load<Nothing>
    data class Done<T>(val value: T) : Load<T>
    data class Failed(val message: String) : Load<Nothing>
}

/** Runs [block] again whenever a key changes; [retry] on the result runs it once more. */
class Loader<T>(val state: Load<T>, val retry: () -> Unit)

@Composable
fun <T> rememberLoad(vararg keys: Any?, block: suspend (force: Boolean) -> T): Loader<T> {
    var attempt by remember { mutableStateOf(0) }
    var state by remember(*keys) { mutableStateOf<Load<T>>(Load.Busy) }
    LaunchedEffect(*keys, attempt) {
        state = Load.Busy
        state = try {
            Load.Done(block(attempt > 0))
        } catch (e: AuroraException) {
            Load.Failed(e.message.orEmpty())
        }
    }
    return Loader(state) { attempt++ }
}

/** Why a page of movies or series is empty. */
fun nothingHere(name: String, settings: Settings): String =
    if (settings.englishOnly) "Aurora found none in English or with English subtitles. Settings can show every language."
    else "This playlist has no ${name.lowercase()}."

/** The newest movies and series with a poster, the few that Home shows. */
data class Shelves(val movies: List<Title> = emptyList(), val series: List<Title> = emptyList())

@Composable
fun rememberShelves(repo: Repository, settings: Settings): Shelves {
    val source = settings.active
    val shelves by produceState(Shelves(), source?.id, source?.updatedAt, settings.englishOnly, settings.hiddenCategories) {
        value = Shelves()
        suspend fun newest(kind: Kind, show: (List<Title>) -> Unit) = try {
            val c = repo.catalogue(kind).without(settings.hiddenIn(kind))
            // The same movie in two categories shares its poster, and so do titles with a "no image" picture.
            val candidates = c.filter(newest = c.titles.any { it.added > 0 }).asSequence().filter { it.poster.isNotBlank() }.distinctBy { it.poster }
            val shown = ArrayList<Title>()
            for (some in candidates.take(SHELF * 8).chunked(SHELF)) {
                coroutineScope {
                    // Each poster shows as soon as it and those before it are in.
                    for ((title, loads) in some.map { it to async { withTimeoutOrNull(8_000) { repo.posters.check(it.poster) } ?: false } }) {
                        if (loads.await() && shown.size < SHELF) show(shown.apply { add(title) }.toList())
                    }
                }
                if (shown.size >= SHELF) break
            }
        } catch (_: AuroraException) {
            // Home does without the shelf; the page itself explains what is wrong.
        }
        launch { newest(Kind.Movies) { value = value.copy(movies = it) } }
        launch { newest(Kind.Series) { value = value.copy(series = it) } }
    }
    return shelves
}

private const val SHELF = 15

/** Leaves out what turned out to have no picture. A playlist without any pictures shows everything. */
@Composable
fun <T> rememberPictured(repo: Repository, all: List<T>, poster: (T) -> String): List<T> {
    val missing by repo.posters.missing.collectAsStateWithLifecycle()
    return remember(all, missing) { if (all.all { poster(it).isBlank() }) all else all.filter { poster(it).isNotBlank() && poster(it) !in missing } }
}

/** The same for movies and series, which can fall back on the poster of another version. */
@Composable
fun rememberPictured(repo: Repository, all: List<Title>): List<Title> {
    val missing by repo.posters.missing.collectAsStateWithLifecycle()
    return remember(all, missing) {
        if (all.all { it.poster.isBlank() }) all else all.mapNotNull { t ->
            if (t.poster.isNotBlank() && t.poster !in missing) t
            else t.copies.find { it.poster.isNotBlank() && it.poster !in missing }?.let { t.copy(poster = it.poster) }
        }
    }
}

/** A category of movies or series and how many it has to show. */
data class Category(val name: String, val count: Int)

/** The categories with something to show, in the provider's order. */
@Composable
fun rememberCategories(repo: Repository, catalogue: Catalogue): List<Category> {
    val titles = rememberPictured(repo, catalogue.titles)
    return remember(catalogue, titles) {
        val counts = titles.flatMap { t -> t.versions.mapTo(HashSet()) { catalogue.categories.getOrElse(it.category) { "" } } }.groupingBy { it }.eachCount()
        catalogue.categories.distinct().filter(String::isNotBlank).mapNotNull { name -> counts[name]?.let { Category(name, it) } }
    }
}

/** Titles to show and what they answer to. A page keeps its place while [order] stays the same. */
class Titles(val list: List<Title>, val order: String)

/** The titles of a category (null: all), once the first screenful of posters is in; null until then. */
@Composable
fun rememberTitles(repo: Repository, catalogue: Catalogue, category: String?, sort: TitleSort, hidden: Set<String>): Titles? {
    val ready by produceState<Titles?>(null, catalogue, category, sort, hidden) {
        val titles = withContext(Dispatchers.Default) { catalogue.without(hidden).shelf(category, sort) }
        if (titles.any { it.poster.isNotBlank() }) repo.posters.checkFirst(titles)
        value = Titles(titles, "$category $sort")
    }
    return ready?.let { all -> Titles(rememberPictured(repo, all.list), all.order) }
}

fun describe(sort: TitleSort): Pair<String, String> = when (sort) {
    TitleSort.Added -> "Recently added" to "The latest your provider put in."
    TitleSort.Rated -> "Best rated" to "Highest scores first. A perfect 10 comes from very few votes, so those go near the end."
    TitleSort.Released -> "Newest releases" to "By the year they came out."
}

/** Now and next on a channel. Waits a moment first, so flinging through a list asks for nothing. */
@Composable
fun rememberGuide(repo: Repository, streamId: Long?, patience: Long = 250): List<Programme> {
    val minute = rememberNow()
    val list by produceState(repo.savedGuide(streamId), streamId, minute) {
        value = repo.savedGuide(streamId)
        if (streamId != null) {
            delay(patience)
            value = repo.guide(streamId)
        }
    }
    val now = minute.epochSecond
    return list.filter { it.end > now }
}

fun greeting(hour: Int): String = when (hour) {
    in 5..11 -> "Good morning"
    in 12..17 -> "Good afternoon"
    else -> "Good evening"
}

fun today(now: LocalDateTime = LocalDateTime.now()): String = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM", Locale.ENGLISH))

fun clock(ms: Long): String {
    val s = ms / 1000
    return if (s >= 3600) "%d:%02d:%02d".format(s / 3600, s / 60 % 60, s % 60) else "%d:%02d".format(s / 60, s % 60)
}

fun minutes(secs: Int): String = when {
    secs < 60 -> ""
    secs < 3600 -> "${secs / 60} min"
    else -> "${secs / 3600} h ${secs / 60 % 60} min"
}

fun Title.detail(): String = listOfNotNull(
    year.takeIf { it > 0 }?.toString(), rating.takeIf { it > 0 }?.let { "★ %.1f".format(Locale.US, it) },
).joinToString("  ")

fun <T> Loader<T>.valueOrNull(): T? = (state as? Load.Done<T>)?.value

val EMPTY_CATALOGUE = Catalogue()
