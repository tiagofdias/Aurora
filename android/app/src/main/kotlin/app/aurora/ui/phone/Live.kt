package app.aurora.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.Kind
import app.aurora.core.Library
import app.aurora.core.Title
import app.aurora.data.LibraryState
import app.aurora.data.Repository
import app.aurora.player.NowPlaying
import app.aurora.ui.common.EmptyState
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.PosterCard
import app.aurora.ui.common.ProgressLine
import app.aurora.ui.common.Round
import app.aurora.ui.common.SearchField
import app.aurora.ui.common.SectionHeader
import app.aurora.ui.common.Type
import app.aurora.ui.common.detail
import app.aurora.ui.common.rememberGuide
import app.aurora.ui.common.rememberNow
import app.aurora.ui.common.rememberPictured
import app.aurora.ui.common.tappable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Not real sections: the chips before the countries. */
const val FAVORITES = "*favorites"
const val RECENT = "*recent"

@Composable
fun LivePage(app: AuroraApp, nav: Navigator, ready: LibraryState.Ready) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val playing by app.player.state.collectAsStateWithLifecycle()
    val library = ready.library
    val sections = library.visibleSections
    val chosen = settings.lastSection?.takeIf { k -> k == FAVORITES || k == RECENT || sections.any { it.key == k } } ?: sections.firstOrNull()?.key
    val entries = when (chosen) {
        FAVORITES -> settings.favorites.mapNotNull(library::entry)
        RECENT -> settings.recent.mapNotNull(library::entry)
        else -> sections.find { it.key == chosen }?.entries.orEmpty()
    }
    val onNow = (playing.item as? NowPlaying.Live)?.entry?.key

    Column {
        PageHeader(app, nav, "Live TV")
        val places = if (library.byCountry) "countries" else "categories"
        val here = sections.find { it.key == chosen }
        var picking by remember { mutableStateOf(false) }
        Row(Modifier.padding(start = EDGE, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            PickerButton(here?.name ?: "All $places", Modifier.weight(1f).padding(end = 6.dp)) { picking = true }
            for ((key, name, icon) in listOf(Triple(FAVORITES, "Favorites", R.drawable.ic_star), Triple(RECENT, "Recent", R.drawable.ic_clock))) {
                val on = chosen == key
                IconAction(icon, name, if (on) Modifier.background(Ink.Raised, Round.Full) else Modifier, tint = if (on) Ink.Gold else Ink.Text2) { nav.showCountry(key) }
            }
            IconAction(R.drawable.ic_list, "Arrange $places", tint = Ink.Text2) { nav.open(Page.Countries) }
        }
        if (picking) PickerSheet(
            places.replaceFirstChar(Char::uppercase), sections.map { Pick(it.key, it.name, it.entries.size) }, chosen, { picking = false },
        ) { key -> picking = false; key?.let(nav::showCountry) }
        ready.problem?.let { Problem(it) { app.repository.refresh() } }
        if (entries.isEmpty()) {
            return when (chosen) {
                FAVORITES -> EmptyState(R.drawable.ic_star, "No favorites yet", "Tap the star next to a channel and it will show up here.")
                RECENT -> EmptyState(R.drawable.ic_clock, "Nothing watched yet", "Channels you open will show up here.")
                else -> EmptyState(R.drawable.ic_tv, "No live channels", "This playlist has no live channels Aurora can show.")
            }
        }
        val list = rememberLazyListState()
        var shown by rememberSaveable { mutableStateOf(chosen) }
        LaunchedEffect(chosen) {
            if (shown != chosen) list.scrollToItem(0)
            shown = chosen
        }
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = END_SPACE)) {
            items(entries, { it.key }) { e ->
                ChannelRow(app.repository, e, e.key in settings.favorites, e.key == onNow, showSection = chosen == FAVORITES || chosen == RECENT) { nav.watch(e, entries) }
            }
        }
    }
}

/** A channel with what is on it now. The star is its own target. */
@Composable
fun ChannelRow(repo: Repository, e: Library.Entry, favorite: Boolean, playing: Boolean, showSection: Boolean = false, onClick: () -> Unit) {
    val now = rememberGuide(repo, e.best.streamId).firstOrNull()
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 68.dp).tappable(Round.M, rest = if (playing) Ink.Raised else Ink.Bg, onClick = onClick)
            .padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (playing) Box(Modifier.padding(end = 12.dp).width(3.dp).height(34.dp).background(Ink.Gold, Round.Full))
        Column(Modifier.weight(1f).padding(vertical = 10.dp)) {
            Text(e.name, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                Text(now.title, style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProgressLine(now.fraction(rememberNow().epochSecond), Modifier.padding(top = 6.dp).fillMaxWidth(), 2.dp, fill = Ink.Text3)
            } else if (showSection) {
                Text(e.section, style = Type.Small, color = Ink.Text3, maxLines = 1)
            }
        }
        StarAction(repo, e.key, favorite)
    }
}

@Composable
fun StarAction(repo: Repository, key: String, favorite: Boolean) {
    IconAction(
        if (favorite) R.drawable.ic_star_fill else R.drawable.ic_star, if (favorite) "Remove from favorites" else "Add to favorites",
        tint = if (favorite) Ink.Gold else Ink.Text3, size = 20.dp,
    ) { repo.update { it.toggledFavorite(key) } }
}

private class Found(val channels: List<Library.Entry>, val movies: List<Title>, val series: List<Title>, val finished: Boolean)

/** One search for channels, movies and series. */
@Composable
fun SearchPage(app: AuroraApp, nav: Navigator, library: Library) {
    var query by rememberSaveable { mutableStateOf("") }
    var found by remember { mutableStateOf<Found?>(null) }
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val focus = remember { FocusRequester() }
    LaunchedEffect(Unit) { if (query.isEmpty()) focus.requestFocus() }
    LaunchedEffect(query, library) {
        if (query.isBlank()) { found = null; return@LaunchedEffect }
        delay(120)
        val channels = withContext(Dispatchers.Default) { library.search(query).take(60) }
        found = Found(channels, emptyList(), emptyList(), false)
        suspend fun titles(kind: Kind) = runCatching { app.repository.catalogue(kind) }.getOrNull()
            ?.let { c -> withContext(Dispatchers.Default) { c.without(settings.hiddenIn(kind)).filter(query = query).take(30) } }.orEmpty().also { app.repository.posters.checkFirst(it) }
        found = Found(channels, titles(Kind.Movies), titles(Kind.Series), true)
    }
    Column {
        Row(Modifier.padding(start = 8.dp, end = EDGE, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_left, "Back", onClick = nav::back)
            SearchField(query, { query = it }, "Channels, movies, series", Modifier.focusRequester(focus))
        }
        val f = found ?: return
        val movies = rememberPictured(app.repository, f.movies)
        val series = rememberPictured(app.repository, f.series)
        if (f.finished && f.channels.isEmpty() && movies.isEmpty() && series.isEmpty()) {
            return EmptyState(R.drawable.ic_search, "Nothing called “${query.trim()}”", "Check the spelling, or try fewer words.")
        }
        LazyColumn(contentPadding = PaddingValues(bottom = END_SPACE)) {
            titleRow("Movies", Kind.Movies, movies.takeIf { f.channels.isEmpty() }.orEmpty(), nav)
            titleRow("Series", Kind.Series, series.takeIf { f.channels.isEmpty() }.orEmpty(), nav)
            if (f.channels.isNotEmpty()) item { SectionHeader("Channels", Modifier.padding(horizontal = EDGE)) }
            items(f.channels.take(if (movies.isEmpty() && series.isEmpty()) 60 else 8), { it.key }) { e ->
                ChannelRow(app.repository, e, e.key in settings.favorites, false, showSection = true) { nav.watch(e, f.channels) }
            }
            if (f.channels.isNotEmpty()) {
                titleRow("Movies", Kind.Movies, movies, nav)
                titleRow("Series", Kind.Series, series, nav)
            }
            if (!f.finished) item {
                Row(Modifier.padding(EDGE), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    CircularProgressIndicator(Modifier.height(18.dp).width(18.dp), Ink.Gold, 2.dp)
                    Text("Looking through movies and series", style = Type.Small)
                }
            }
        }
    }
}

private fun androidx.compose.foundation.lazy.LazyListScope.titleRow(heading: String, kind: Kind, titles: List<Title>, nav: Navigator) {
    if (titles.isEmpty()) return
    item(heading) {
        SectionHeader(heading, Modifier.padding(start = EDGE, top = 12.dp))
        LazyRow(contentPadding = PaddingValues(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(titles) { t -> PosterCard(t.name, t.detail(), t.poster, null, Modifier.width(116.dp)) { nav.open(Page.Details(kind, t)) } }
        }
    }
}
