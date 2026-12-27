package app.aurora.ui.tv

import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.Kind
import app.aurora.core.Library
import app.aurora.core.Settings
import app.aurora.core.Title
import app.aurora.core.TitleSort
import app.aurora.core.WatchEntry
import app.aurora.data.LibraryState
import app.aurora.data.Repository
import app.aurora.ui.common.Busy
import app.aurora.ui.common.ChannelTile
import app.aurora.ui.common.Chip
import app.aurora.ui.common.EmptyState
import app.aurora.ui.common.GameCard
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.Ic
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.Load
import app.aurora.ui.common.PosterCard
import app.aurora.ui.common.ProgressLine
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.SearchField
import app.aurora.ui.common.Type
import app.aurora.ui.common.UpdateCard
import app.aurora.ui.common.describe
import app.aurora.ui.common.detail
import app.aurora.ui.common.greeting
import app.aurora.ui.common.hourOf
import app.aurora.ui.common.nothingHere
import app.aurora.ui.common.progress
import app.aurora.ui.common.rememberCategories
import app.aurora.ui.common.rememberGames
import app.aurora.ui.common.rememberGuide
import app.aurora.ui.common.rememberLoad
import app.aurora.ui.common.rememberNow
import app.aurora.ui.common.rememberPictured
import app.aurora.ui.common.rememberShelves
import app.aurora.ui.common.rememberTitle
import app.aurora.ui.common.rememberTitles
import app.aurora.ui.common.tappable
import app.aurora.ui.common.today
import app.aurora.ui.phone.EpisodeRow
import app.aurora.ui.phone.FAVORITES
import app.aurora.ui.phone.RECENT
import app.aurora.ui.phone.ResumeCard
import coil3.compose.AsyncImage
import java.time.LocalTime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** A titled row that remembers which of its items had the focus. */
private fun LazyListScope.row(title: String, content: LazyListScope.() -> Unit) {
    item(title) {
        Column(Modifier.padding(top = 14.dp)) {
            Text(title, Modifier.padding(start = TV_EDGE), style = Type.Heading)
            LazyRow(
                Modifier.fillMaxWidth().focusRestorer().focusGroup(), contentPadding = PaddingValues(TV_EDGE, 12.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp), content = content,
            )
        }
    }
}

@Composable
fun TvHome(app: AuroraApp, nav: TvNavigator, ready: LibraryState.Ready) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val feed by app.repository.games.collectAsStateWithLifecycle()
    val library = ready.library
    val games = rememberGames(feed, library)
    val shelves = rememberShelves(app.repository, settings)
    val recent = settings.recent.mapNotNull(library::entry)
    val favorites = settings.favorites.mapNotNull(library::entry)
    val resume = rememberPictured(app.repository, remember(settings) { settings.continueWatching() }) { it.poster }

    LazyColumn(Modifier.fillMaxSize().focusRestorer().focusGroup(), contentPadding = PaddingValues(top = 26.dp, bottom = 30.dp)) {
        item {
            Row(Modifier.padding(horizontal = TV_EDGE), verticalAlignment = Alignment.Bottom) {
                Column(Modifier.weight(1f)) {
                    Text(greeting(LocalTime.now().hour), style = Type.Display)
                    Text(today(), style = Type.Small)
                }
                Text(hourOf(rememberNow().epochSecond), style = Type.Title, color = Ink.Text2)
            }
        }
        if (recent.isNotEmpty()) row("Channels you watched") {
            items(recent.take(12)) { e -> ChannelTile(e, e.key in settings.favorites, false, Modifier.width(190.dp)) { nav.watch(e, recent) } }
        }
        // Below the channels, so that pressing OK when the app opens still plays the last one.
        item { UpdateCard(app.updater, Modifier.padding(start = TV_EDGE, end = TV_EDGE, top = 14.dp)) }
        if (games.isNotEmpty()) row("Games on TV") {
            items(games.take(20)) { g -> GameCard(g, Modifier.width(262.dp)) { nav.watch(it, listOf(it)) } }
        }
        if (favorites.isNotEmpty()) row("Favorites") {
            items(favorites) { e -> ChannelTile(e, false, false, Modifier.width(190.dp)) { nav.watch(e, favorites) } }
        }
        if (resume.isNotEmpty()) row("Continue watching") {
            items(resume) { e -> ResumeCard(e, Modifier.width(260.dp)) { nav.open(TvPage.Resume(e)) } }
        }
        posters("New movies", Kind.Movies, shelves.movies, settings, nav)
        posters("New series", Kind.Series, shelves.series, settings, nav)
        row(if (library.byCountry) "Countries" else "Categories") {
            items(library.visibleSections) { s -> QuietButton(s.name) { nav.showCountry(s.key) } }
        }
    }
}

private fun LazyListScope.posters(title: String, kind: Kind, titles: List<Title>, settings: Settings, nav: TvNavigator) {
    if (titles.isEmpty()) return
    row(title) {
        items(titles) { t -> PosterCard(t.name, t.detail(), t.poster, progress(settings, kind, t), Modifier.width(128.dp)) { nav.open(TvPage.Details(kind, t)) } }
    }
}

/** Countries, their channels, and what is on the one in focus. */
@Composable
fun TvLive(app: AuroraApp, nav: TvNavigator, library: Library) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val sections = library.visibleSections
    val places = listOf(FAVORITES to "Favorites", RECENT to "Recent") + sections.map { it.key to it.name }
    val start = settings.lastSection?.takeIf { k -> places.any { it.first == k } } ?: sections.firstOrNull()?.key
    var chosen by rememberSaveable { mutableStateOf(start) }
    var hovered by remember { mutableStateOf(chosen) }
    // Moving down the countries shows each one's channels after a beat, not on every step.
    LaunchedEffect(hovered) { delay(180); chosen = hovered }
    val entries = when (chosen) {
        FAVORITES -> settings.favorites.mapNotNull(library::entry)
        RECENT -> settings.recent.mapNotNull(library::entry)
        else -> sections.find { it.key == chosen }?.entries.orEmpty()
    }
    var focused by remember(chosen) { mutableStateOf(entries.firstOrNull()) }

    val country = remember { FocusRequester() }
    val channel = remember(chosen) { FocusRequester() }
    Row(Modifier.fillMaxSize()) {
        val at = places.indexOfFirst { it.first == start }.coerceAtLeast(0)
        LazyColumn(
            Modifier.width(210.dp).focusRestorer(country).focusGroup(), rememberLazyListState((at - 2).coerceAtLeast(0)),
            PaddingValues(start = 16.dp, top = 24.dp, end = 8.dp, bottom = 24.dp),
        ) {
            items(places, { it.first }) { (key, name) ->
                Row(
                    Modifier.fillMaxWidth().then(if (key == chosen) Modifier.focusRequester(country) else Modifier)
                        .onFocusChanged { if (it.isFocused) hovered = key }
                        .tappable(Round.M, rest = if (key == chosen) Ink.Raised else Color.Transparent) { hovered = key; chosen = key }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    Arrangement.spacedBy(10.dp), Alignment.CenterVertically,
                ) {
                    if (key == FAVORITES) Ic(R.drawable.ic_star, size = 16.dp, tint = Ink.Gold)
                    if (key == RECENT) Ic(R.drawable.ic_clock, size = 16.dp, tint = Ink.Gold)
                    Text(name, style = Type.Label, color = if (key == chosen) Ink.Text else Ink.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        if (entries.isEmpty()) {
            val text = if (chosen == FAVORITES) "Press the star while watching a channel and it will show up here." else "Channels you open will show up here."
            EmptyState(R.drawable.ic_tv, "Nothing here yet", text, Modifier.weight(1f))
        } else {
            // Coming back returns to the same channel; a new country starts at its first.
            key(chosen) {
                LazyColumn(Modifier.weight(1f).focusRestorer(channel).focusGroup(), contentPadding = PaddingValues(8.dp, 24.dp)) {
                    items(entries, { it.key }) { e ->
                        val place = if (e.key == focused?.key) Modifier.focusRequester(channel) else Modifier
                        TvChannelRow(app.repository, e, e.key in settings.favorites, false, place.onFocusChanged { if (it.isFocused) focused = e }) {
                            app.repository.update { it.copy(lastSection = chosen) }
                            nav.watch(e, entries)
                        }
                    }
                }
            }
            focused?.let { Guide(app.repository, it) }
        }
    }
}

@Composable
private fun Guide(repo: Repository, e: Library.Entry) {
    val guide = rememberGuide(repo, e.best.streamId, 350)
    Column(Modifier.width(270.dp).padding(start = 20.dp, end = TV_EDGE, top = 36.dp)) {
        Text(e.name, style = Type.Title, maxLines = 2, overflow = TextOverflow.Ellipsis)
        if (e.versions.size > 1) Text("${e.versions.size} versions", style = Type.Small, color = Ink.Text3)
        guide.forEachIndexed { i, p ->
            Column(Modifier.padding(top = if (i == 0) 24.dp else 16.dp)) {
                Text(if (i == 0) "Now, until ${hourOf(p.end)}" else hourOf(p.start), style = Type.Tiny, color = if (i == 0) Ink.Gold else Ink.Text3)
                Text(p.title, Modifier.padding(top = 2.dp), style = if (i == 0) Type.Item else Type.Small, maxLines = 3, overflow = TextOverflow.Ellipsis)
                if (i == 0) ProgressLine(p.fraction(rememberNow().epochSecond), Modifier.padding(top = 8.dp).fillMaxWidth())
            }
        }
    }
}

@Composable
fun TvChannelRow(repo: Repository, e: Library.Entry, favorite: Boolean, playing: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val now = rememberGuide(repo, e.best.streamId).firstOrNull()
    Row(
        modifier.fillMaxWidth().heightIn(min = 56.dp).tappable(Round.M, lift = 1.02f, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(e.name, style = Type.Item, color = if (playing) Ink.Gold else Ink.Text, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (now != null) Text(now.title, style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (favorite) Ic(R.drawable.ic_star_fill, "Favorite", Modifier.padding(start = 8.dp), 14.dp, Ink.Gold)
    }
}

@Composable
fun TvCatalogue(app: AuroraApp, nav: TvNavigator, kind: Kind) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val name = if (kind == Kind.Movies) "Movies" else "Series"
    val load = rememberLoad(kind, settings.activeId, settings.englishOnly) { force -> app.repository.catalogue(kind, force) }
    when (val s = load.state) {
        Load.Busy -> Busy("Loading ${name.lowercase()}")
        is Load.Failed -> EmptyState(R.drawable.ic_alert, "$name didn't load", s.message) { GoldButton("Try again", onClick = load.retry) }
        is Load.Done -> {
            val c = s.value
            if (c.titles.isEmpty()) return EmptyState(R.drawable.ic_film, "No ${name.lowercase()} here", nothingHere(name, settings))
            val hidden = remember(settings) { settings.hiddenIn(kind) }
            val offered = rememberCategories(app.repository, c).filter { it.name !in hidden }
            val category = nav.categories[kind]?.takeIf { p -> offered.any { it.name == p } }
            val titles = rememberTitles(app.repository, c, category, settings.sort, hidden)
            Column {
                Text(name, Modifier.padding(start = TV_EDGE, top = 26.dp), style = Type.Title)
                Row(Modifier.padding(horizontal = TV_EDGE, vertical = 12.dp).focusRestorer().focusGroup(), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                    QuietButton(category ?: "All categories", icon = R.drawable.ic_list) { nav.open(TvPage.Categories(kind)) }
                    Spacer(Modifier.weight(1f))
                    for (sort in TitleSort.entries) Chip(describe(sort).first, settings.sort == sort) { app.repository.update { it.copy(sort = sort) } }
                }
                if (titles == null) Busy("Loading ${name.lowercase()}") else LazyVerticalGrid(
                    GridCells.Adaptive(128.dp), Modifier.fillMaxSize().focusRestorer().focusGroup(), state = key(titles.order) { rememberLazyGridState() }, contentPadding = PaddingValues(TV_EDGE, 8.dp, TV_EDGE, 30.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp), verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    items(titles.list, { it.id }) { t -> PosterCard(t.name, t.detail(), t.poster, progress(settings, kind, t)) { nav.open(TvPage.Details(kind, t)) } }
                }
            }
        }
    }
}

/** Every category, to open or to hide. */
@Composable
fun TvCategories(app: AuroraApp, nav: TvNavigator, kind: Kind) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val load = rememberLoad(kind) { app.repository.catalogue(kind) }
    val c = (load.state as? Load.Done)?.value ?: return
    val all = rememberCategories(app.repository, c)
    val hidden = settings.hiddenIn(kind)
    fun show(name: String?) {
        nav.categories[kind] = name
        nav.back()
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(TV_EDGE, 26.dp)) {
        item { Text("Categories", Modifier.padding(bottom = 10.dp), style = Type.Title) }
        item { Choice("All categories", null, nav.categories[kind] == null, Modifier.width(560.dp).padding(vertical = 2.dp)) { show(null) } }
        items(all, { it.name }) { row ->
            val off = row.name in hidden
            fun toggle() = app.repository.update { it.toggledCategory(kind, row.name) }
            Row(Modifier.width(620.dp).padding(vertical = 2.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Choice(row.name, if (off) "Hidden" else "%,d".format(row.count), nav.categories[kind] == row.name, Modifier.width(560.dp).alpha(if (off) 0.5f else 1f)) {
                    if (off) toggle() else show(row.name)
                }
                IconAction(if (off) R.drawable.ic_eye_off else R.drawable.ic_eye, if (off) "Show ${row.name}" else "Hide ${row.name}", size = 20.dp) { toggle() }
            }
        }
    }
}

@Composable
fun TvResume(app: AuroraApp, nav: TvNavigator, entry: WatchEntry) {
    val load = rememberLoad(entry.kind, entry.titleId) { app.repository.title(entry.kind, entry.titleId) }
    when (val s = load.state) {
        Load.Busy -> Busy("Opening ${entry.name}")
        is Load.Failed -> EmptyState(R.drawable.ic_alert, "${entry.name} didn't open", s.message) { GoldButton("Try again", onClick = load.retry) }
        is Load.Done -> s.value?.let { TvTitle(app, nav, entry.kind, it) }
            ?: EmptyState(R.drawable.ic_film, "${entry.name} is gone", "Your provider no longer offers it.") { QuietButton("Go back", onClick = nav::back) }
    }
}

@Composable
fun TvTitle(app: AuroraApp, nav: TvNavigator, kind: Kind, title: Title) {
    val (m, note) = rememberTitle(app, kind, title)
    val seasons = remember(m.info) { m.info?.episodes?.map { it.season }?.distinct().orEmpty() }
    var picked by rememberSaveable { mutableStateOf<Int?>(null) }
    val season = picked ?: m.upNext?.season
    val play = remember { FocusRequester() }
    val playable = kind == Kind.Movies || m.upNext != null
    LaunchedEffect(playable) { if (playable) runCatching { play.requestFocus() } }
    Box(Modifier.fillMaxSize()) {
        Box(Modifier.align(Alignment.TopEnd).width(560.dp).aspectRatio(16f / 9f)) {
            AsyncImage(m.details.backdrop.ifEmpty { title.poster }, null, Modifier.fillMaxSize().alpha(0.55f), contentScale = ContentScale.Crop)
            Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(0f to Ink.Bg, 0.7f to Color.Transparent)))
            Box(Modifier.fillMaxSize().background(Brush.verticalGradient(0.4f to Color.Transparent, 1f to Ink.Bg)))
        }
        LazyColumn(Modifier.fillMaxSize().focusRestorer().focusGroup(), contentPadding = PaddingValues(top = 60.dp, bottom = 30.dp)) {
            item {
                Column(Modifier.padding(start = TV_EDGE).width(480.dp)) {
                    Text(title.name, style = Type.Display, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(m.facts, Modifier.padding(top = 8.dp), style = Type.Label, color = Ink.Text2)
                    if (m.details.genre.isNotEmpty()) Text(m.details.genre, Modifier.padding(top = 2.dp), style = Type.Small, color = Ink.Text3)
                    if (m.details.plot.isNotEmpty()) Text(m.details.plot, Modifier.padding(top = 14.dp), style = Type.Body, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    m.seen(m.upNext)?.takeIf { m.resumable }?.let { ProgressLine(it.fraction, Modifier.padding(top = 16.dp).fillMaxWidth()) }
                    Row(Modifier.padding(top = 20.dp, bottom = 8.dp), Arrangement.spacedBy(12.dp)) {
                        if (playable) GoldButton(m.playLabel, Modifier.focusRequester(play), R.drawable.ic_play) { nav.watch(m.file(m.upNext)) }
                        if (m.resumable) QuietButton("Start over") { nav.watch(m.file(m.upNext), fromStart = true) }
                    }
                    if (note != null) Text(note, Modifier.padding(top = 12.dp), style = Type.Body)
                }
            }
            if (seasons.size > 1) item {
                LazyRow(Modifier.focusRestorer().focusGroup(), contentPadding = PaddingValues(TV_EDGE, 10.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(seasons) { s -> Chip("Season $s", s == season) { picked = s } }
                }
            }
            items(m.info?.episodes.orEmpty().filter { it.season == season }, { it.id }) { e ->
                Box(Modifier.padding(horizontal = TV_EDGE - 16.dp).width(640.dp)) { EpisodeRow(e, m.seen(e)) { nav.watch(m.file(e)) } }
            }
        }
    }
}

@Composable
fun TvSearch(app: AuroraApp, nav: TvNavigator, library: Library) {
    var query by rememberSaveable { mutableStateOf("") }
    var channels by remember { mutableStateOf(emptyList<Library.Entry>()) }
    var movies by remember { mutableStateOf(emptyList<Title>()) }
    var series by remember { mutableStateOf(emptyList<Title>()) }
    var searched by remember { mutableStateOf("") }
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    LaunchedEffect(query, library) {
        delay(150)
        suspend fun titles(kind: Kind) = runCatching { app.repository.catalogue(kind) }.getOrNull()
            ?.let { c -> withContext(Dispatchers.Default) { c.without(settings.hiddenIn(kind)).filter(query = query).take(30) } }.orEmpty().also { app.repository.posters.checkFirst(it) }
        channels = withContext(Dispatchers.Default) { library.search(query).take(40) }
        movies = if (query.isBlank()) emptyList() else titles(Kind.Movies)
        series = if (query.isBlank()) emptyList() else titles(Kind.Series)
        searched = query.trim()
    }
    val shownMovies = rememberPictured(app.repository, movies)
    val shownSeries = rememberPictured(app.repository, series)
    LazyColumn(Modifier.fillMaxSize().focusRestorer().focusGroup(), contentPadding = PaddingValues(top = 26.dp, bottom = 30.dp)) {
        item { SearchField(query, { query = it }, "Channels, movies, series", Modifier.padding(horizontal = TV_EDGE).width(520.dp)) }
        if (searched.isNotEmpty() && channels.isEmpty() && shownMovies.isEmpty() && shownSeries.isEmpty()) item {
            Text("Nothing called “$searched”. Check the spelling, or try fewer words.", Modifier.padding(TV_EDGE), style = Type.Body)
        }
        if (channels.isNotEmpty()) row("Channels") {
            items(channels) { e -> ChannelTile(e, e.key in settings.favorites, false, Modifier.width(190.dp)) { nav.watch(e, channels) } }
        }
        posters("Movies", Kind.Movies, shownMovies, settings, nav)
        posters("Series", Kind.Series, shownSeries, settings, nav)
    }
}
