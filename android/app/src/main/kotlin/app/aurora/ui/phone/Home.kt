package app.aurora.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.cast.CastState
import app.aurora.core.Kind
import app.aurora.core.Library
import app.aurora.core.Settings
import app.aurora.core.Title
import app.aurora.core.WatchEntry
import app.aurora.data.LibraryState
import app.aurora.player.NowPlaying
import app.aurora.ui.common.ChannelTile
import app.aurora.ui.common.EmptyState
import app.aurora.ui.common.GameCard
import app.aurora.ui.common.GameOnTv
import app.aurora.ui.common.Ic
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.PosterCard
import app.aurora.ui.common.PosterImage
import app.aurora.ui.common.ProgressLine
import app.aurora.ui.common.Round
import app.aurora.ui.common.SectionHeader
import app.aurora.ui.common.Type
import app.aurora.ui.common.UpdateCard
import app.aurora.ui.common.detail
import app.aurora.ui.common.greeting
import app.aurora.ui.common.hourOf
import app.aurora.ui.common.progress
import app.aurora.ui.common.rememberGames
import app.aurora.ui.common.rememberGuide
import app.aurora.ui.common.rememberNow
import app.aurora.ui.common.rememberPictured
import app.aurora.ui.common.rememberShelves
import app.aurora.ui.common.tappable
import app.aurora.ui.common.today
import java.time.LocalTime

val EDGE = 20.dp

/** Room at the end of a page for the small player. */
val END_SPACE = 96.dp

@Composable
fun PageHeader(app: AuroraApp, nav: Navigator, title: String, subtitle: String? = null, settings: Boolean = false) {
    val cast by app.cast.state.collectAsStateWithLifecycle()
    Row(Modifier.fillMaxWidth().padding(start = EDGE, end = 8.dp, top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title, Modifier.semantics { heading() }, style = if (subtitle != null) Type.Display else Type.Title, maxLines = 1)
            subtitle?.let { Text(it, style = Type.Small) }
        }
        IconAction(R.drawable.ic_search, "Search") { nav.open(Page.Search) }
        if (cast != CastState.Unavailable) {
            val on = cast is CastState.Connected
            IconAction(if (on) R.drawable.ic_cast_on else R.drawable.ic_cast, "Cast", tint = if (on) Ink.Gold else Ink.Text) { nav.picking = true }
        }
        if (settings) IconAction(R.drawable.ic_settings, "Settings") { nav.open(Page.Settings) }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HomePage(app: AuroraApp, nav: Navigator, ready: LibraryState.Ready) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val feed by app.repository.games.collectAsStateWithLifecycle()
    val playing by app.player.state.collectAsStateWithLifecycle()
    val library = ready.library
    val games = rememberGames(feed, library)
    val shelves = rememberShelves(app.repository, settings)
    val recent = settings.recent.mapNotNull(library::entry)
    val favorites = settings.favorites.mapNotNull(library::entry)
    val resume = rememberPictured(app.repository, remember(settings) { settings.continueWatching() }) { it.poster }
    val onNow = (playing.item as? NowPlaying.Live)?.entry?.key

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = END_SPACE)) {
        item { PageHeader(app, nav, greeting(LocalTime.now().hour), today(), settings = true) }
        item { UpdateCard(app.updater, Modifier.padding(start = EDGE, end = EDGE, top = 18.dp)) }
        ready.problem?.let { p -> item { Problem(p) { app.repository.refresh() } } }

        recent.firstOrNull()?.takeIf { it.key != onNow }?.let { last ->
            item { LastChannel(app, last) { nav.watch(last, recent) } }
        }
        if (games.isNotEmpty()) {
            shelf("Games on TV", "All ${games.size}", { nav.open(Page.AllGames) }) {
                LazyRow(contentPadding = PaddingValues(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(games.take(12)) { g -> GameCard(g, Modifier.width(272.dp)) { nav.watch(it, listOf(it)) } }
                }
            }
        }
        if (resume.isNotEmpty()) {
            shelf("Continue watching") {
                LazyRow(contentPadding = PaddingValues(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    items(resume) { e -> ResumeCard(e, Modifier.width(250.dp)) { nav.open(Page.Resume(e)) } }
                }
            }
        }
        if (favorites.isNotEmpty() || recent.isEmpty()) {
            shelf("Favorites") {
                if (favorites.isEmpty()) Hint("Tap the star next to a channel and it will wait for you here.") else Tiles(favorites, settings, onNow, nav)
            }
        }
        if (recent.size > 1) shelf("Channels you watched") { Tiles(recent.drop(1).take(8), settings, onNow, nav) }
        posters("New movies", Kind.Movies, shelves.movies, settings, nav)
        posters("New series", Kind.Series, shelves.series, settings, nav)
        shelf(if (library.byCountry) "Countries" else "Categories", "Edit", { nav.open(Page.Countries) }) {
            FlowRow(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(8.dp), Arrangement.spacedBy(8.dp)) {
                for (s in library.visibleSections.take(18)) {
                    Row(
                        Modifier.heightIn(min = 44.dp).tappable(Round.Full, rest = Ink.Panel) { nav.showCountry(s.key) }
                            .border(1.dp, Ink.Line, Round.Full).padding(horizontal = 16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(s.name, style = Type.Label, maxLines = 1)
                        Text("${s.entries.size}", Modifier.padding(start = 8.dp), style = Type.Tiny, color = Ink.Text3)
                    }
                }
            }
        }
    }
}

private fun LazyListScope.shelf(title: String, action: String? = null, onAction: () -> Unit = {}, content: @Composable () -> Unit) {
    item(title) {
        Column(Modifier.padding(top = 20.dp)) {
            SectionHeader(title, Modifier.padding(start = EDGE, end = 10.dp), action, onAction)
            content()
        }
    }
}

private fun LazyListScope.posters(title: String, kind: Kind, titles: List<Title>, settings: Settings, nav: Navigator) {
    if (titles.isEmpty()) return
    shelf(title, "See all", { nav.go(if (kind == Kind.Movies) Tab.Movies else Tab.Series) }) {
        LazyRow(contentPadding = PaddingValues(horizontal = EDGE), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            items(titles) { t ->
                PosterCard(t.name, t.detail(), t.poster, progress(settings, kind, t), Modifier.width(116.dp)) { nav.open(Page.Details(kind, t)) }
            }
        }
    }
}

/** One tap back to the channel watched last, with what is on it now. */
@Composable
private fun LastChannel(app: AuroraApp, entry: Library.Entry, onClick: () -> Unit) {
    val now = rememberGuide(app.repository, entry.best.streamId, 0).firstOrNull()
    Row(
        Modifier.padding(start = EDGE, end = EDGE, top = 18.dp).fillMaxWidth().tappable(Round.L, rest = Ink.Raised, onClick = onClick).padding(18.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 16.dp)) {
            Text(entry.name, style = Type.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) {
                Text("${now.title}, until ${hourOf(now.end)}", Modifier.padding(top = 2.dp, bottom = 12.dp), style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
                ProgressLine(now.fraction(rememberNow().epochSecond), Modifier.fillMaxWidth(), track = Ink.Line)
            } else {
                Text("Last watched", Modifier.padding(top = 2.dp), style = Type.Small)
            }
        }
        Box(Modifier.background(Ink.Gold, Round.Full).padding(14.dp)) { Ic(R.drawable.ic_play, "Watch", size = 20.dp, tint = Ink.GoldInk) }
    }
}

@Composable
fun ResumeCard(e: WatchEntry, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.tappable(Round.M, rest = Ink.Panel, onClick = onClick).border(1.dp, Ink.Line, Round.M).padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
        PosterImage("", e.poster, Modifier.width(54.dp).aspectRatio(2f / 3f))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(e.name, style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val left = ((e.duration - e.position) / 60).coerceAtLeast(1)
            Text(e.subtitle.ifEmpty { "Movie" }, style = Type.Tiny, color = Ink.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
            ProgressLine(e.fraction, Modifier.padding(top = 9.dp, bottom = 5.dp).fillMaxWidth())
            Text("$left min left", style = Type.Tiny)
        }
    }
}

@Composable
private fun Tiles(entries: List<Library.Entry>, settings: Settings, onNow: String?, nav: Navigator) {
    Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(10.dp)) {
        for (pair in entries.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                for (e in pair) ChannelTile(e, e.key in settings.favorites, e.key == onNow, Modifier.weight(1f)) { nav.watch(e, entries) }
                if (pair.size == 1) Box(Modifier.weight(1f))
            }
        }
    }
}

@Composable
private fun Hint(text: String) {
    Row(Modifier.padding(horizontal = EDGE).fillMaxWidth().border(1.dp, Ink.Line, Round.M).padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Ic(R.drawable.ic_star, size = 20.dp, tint = Ink.Gold)
        Text(text, style = Type.Small)
    }
}

@Composable
fun Problem(text: String, onRetry: () -> Unit) {
    Row(
        Modifier.padding(horizontal = EDGE, vertical = 12.dp).fillMaxWidth().background(Ink.Raised, Round.M).padding(start = 16.dp, end = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("$text Your saved channels are below.", Modifier.weight(1f).padding(vertical = 14.dp), style = Type.Small)
        IconAction(R.drawable.ic_refresh, "Try again", tint = Ink.Gold, size = 20.dp, onClick = onRetry)
    }
}

@Composable
fun GamesPage(app: AuroraApp, nav: Navigator, library: Library) {
    val feed by app.repository.games.collectAsStateWithLifecycle()
    val games = rememberGames(feed, library)
    Column {
        BackHeader("Games on TV", nav::back)
        if (games.isEmpty()) return EmptyState(R.drawable.ic_tv, "No games listed", "Aurora checks for new games every two hours.")
        LazyColumn(contentPadding = PaddingValues(start = EDGE, end = EDGE, bottom = END_SPACE), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            for ((day, list) in games.groupBy(GameOnTv::day)) {
                item(day) { SectionHeader(day, Modifier.padding(top = 8.dp)) }
                items(list) { g -> GameCard(g, Modifier.fillMaxWidth()) { nav.watch(it, listOf(it)) } }
            }
            if (games.any { it.game.broadcastTime }) item { Text("Times are when the broadcast starts.", style = Type.Small, color = Ink.Text3) }
        }
    }
}

@Composable
fun BackHeader(title: String, onBack: () -> Unit, actions: @Composable () -> Unit = {}) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        IconAction(R.drawable.ic_arrow_left, "Back", onClick = onBack)
        Text(title, Modifier.weight(1f).padding(start = 6.dp).semantics { heading() }, style = Type.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
        actions()
    }
}
