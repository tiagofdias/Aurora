package app.aurora.ui.phone

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.Episode
import app.aurora.core.Kind
import app.aurora.core.Title
import app.aurora.core.WatchEntry
import app.aurora.ui.common.Busy
import app.aurora.ui.common.Chip
import app.aurora.ui.common.EmptyState
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.Ic
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.Load
import app.aurora.ui.common.PosterCard
import app.aurora.ui.common.PosterImage
import app.aurora.ui.common.ProgressLine
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.Type
import app.aurora.ui.common.describe
import app.aurora.ui.common.detail
import app.aurora.ui.common.minutes
import app.aurora.ui.common.nothingHere
import app.aurora.ui.common.progress
import app.aurora.ui.common.rememberCategories
import app.aurora.ui.common.rememberLoad
import app.aurora.ui.common.rememberTitle
import app.aurora.ui.common.rememberTitles
import app.aurora.ui.common.tappable
import coil3.compose.AsyncImage

@Composable
fun CataloguePage(app: AuroraApp, nav: Navigator, kind: Kind) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val name = if (kind == Kind.Movies) "Movies" else "Series"
    val load = rememberLoad(kind, settings.activeId, settings.englishOnly) { force -> app.repository.catalogue(kind, force) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    var picking by remember { mutableStateOf(false) }
    var sorting by remember { mutableStateOf(false) }
    Column {
        PageHeader(app, nav, name)
        when (val s = load.state) {
            Load.Busy -> Busy("Loading ${name.lowercase()}")
            is Load.Failed -> EmptyState(R.drawable.ic_alert, "$name didn't load", s.message) { GoldButton("Try again", onClick = load.retry) }
            is Load.Done -> {
                val c = s.value
                if (c.titles.isEmpty()) return EmptyState(R.drawable.ic_film, "No ${name.lowercase()} here", nothingHere(name, settings))
                val hidden = remember(settings) { settings.hiddenIn(kind) }
                val all = rememberCategories(app.repository, c)
                val (away, offered) = all.partition { it.name in hidden }
                val category = picked?.takeIf { p -> offered.any { it.name == p } }
                val titles = rememberTitles(app.repository, c, category, settings.sort, hidden)
                Row(Modifier.fillMaxWidth().padding(horizontal = EDGE, vertical = 10.dp), Arrangement.spacedBy(10.dp)) {
                    if (all.isNotEmpty()) PickerButton(category ?: "All categories", Modifier.weight(1f)) { picking = true }
                    PickerButton(describe(settings.sort).first) { sorting = true }
                }
                if (picking) {
                    val everything = Pick(null, "All categories", offered.sumOf { it.count })
                    PickerSheet(
                        "Categories", listOf(everything) + offered.map { Pick(it.name, it.name, it.count) }, category, { picking = false },
                        away.map { Pick(it.name, it.name, it.count) }, { n -> app.repository.update { it.toggledCategory(kind, n) } },
                    ) { picked = it; picking = false }
                }
                if (sorting) SortSheet(settings.sort, { sorting = false }) { by -> app.repository.update { it.copy(sort = by) }; sorting = false }
                if (titles == null) Busy("Loading ${name.lowercase()}") else LazyVerticalGrid(
                    GridCells.Adaptive(104.dp), Modifier.fillMaxSize(), state = key(titles.order) { rememberLazyGridState() }, contentPadding = PaddingValues(EDGE, 6.dp, EDGE, END_SPACE),
                    horizontalArrangement = Arrangement.spacedBy(12.dp), verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    items(titles.list, { it.id }) { t ->
                        PosterCard(t.name, t.detail(), t.poster, progress(settings, kind, t), Modifier.animateItem()) { nav.open(Page.Details(kind, t)) }
                    }
                }
            }
        }
    }
}

/** Finds the title behind a "Continue watching" card, then shows its page. */
@Composable
fun ResumePage(app: AuroraApp, nav: Navigator, entry: WatchEntry) {
    val load = rememberLoad(entry) { app.repository.title(entry.kind, entry.titleId) }
    when (val s = load.state) {
        Load.Busy -> Busy("Opening ${entry.name}")
        is Load.Failed -> EmptyState(R.drawable.ic_alert, "${entry.name} didn't open", s.message) { GoldButton("Try again", onClick = load.retry) }
        is Load.Done -> s.value?.let { TitlePage(app, nav, entry.kind, it) }
            ?: EmptyState(R.drawable.ic_film, "${entry.name} is gone", "Your provider no longer offers it.") { QuietButton("Go back", onClick = nav::back) }
    }
}

@Composable
fun TitlePage(app: AuroraApp, nav: Navigator, kind: Kind, title: Title) {
    val (m, note) = rememberTitle(app, kind, title)
    val seasons = remember(m.info) { m.info?.episodes?.map { it.season }?.distinct().orEmpty() }
    var picked by rememberSaveable { mutableStateOf<Int?>(null) }
    val season = picked ?: m.upNext?.season
    var wholePlot by rememberSaveable { mutableStateOf(false) }

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = END_SPACE)) {
        item {
            Box {
                AsyncImage(
                    m.details.backdrop.ifEmpty { title.poster }, null, Modifier.fillMaxWidth().aspectRatio(16f / 10f).alpha(0.45f),
                    contentScale = ContentScale.Crop,
                )
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 10f).background(Brush.verticalGradient(listOf(Color.Transparent, Ink.Bg))))
                IconAction(R.drawable.ic_arrow_left, "Back", Modifier.padding(8.dp), onClick = nav::back)
                Row(Modifier.align(Alignment.BottomStart).padding(EDGE), Arrangement.spacedBy(16.dp), Alignment.Bottom) {
                    PosterImage(title.name, title.poster, Modifier.width(104.dp).aspectRatio(2f / 3f))
                    Column(Modifier.weight(1f)) {
                        Text(title.name, style = Type.Title, maxLines = 3, overflow = TextOverflow.Ellipsis)
                        Text(m.facts, Modifier.padding(top = 6.dp), style = Type.Small)
                        if (m.details.genre.isNotEmpty()) Text(m.details.genre, style = Type.Small, color = Ink.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (kind == Kind.Movies || m.upNext != null) item {
            Column(Modifier.padding(horizontal = EDGE), Arrangement.spacedBy(10.dp)) {
                m.seen(m.upNext)?.takeIf { m.resumable }?.let { ProgressLine(it.fraction, Modifier.padding(bottom = 4.dp).fillMaxWidth()) }
                GoldButton(m.playLabel, Modifier.fillMaxWidth(), R.drawable.ic_play) { nav.watch(m.file(m.upNext)) }
                if (m.resumable) QuietButton("Start over", Modifier.fillMaxWidth()) { nav.watch(m.file(m.upNext), fromStart = true) }
            }
        }
        if (m.details.plot.isNotEmpty()) item {
            Text(
                m.details.plot, Modifier.padding(horizontal = 12.dp, vertical = 10.dp).tappable(Round.S) { wholePlot = !wholePlot }.padding(8.dp),
                style = Type.Body, maxLines = if (wholePlot) 40 else 4, overflow = TextOverflow.Ellipsis,
            )
        }
        if (m.details.cast.isNotEmpty()) item {
            Text("With ${m.details.cast}", Modifier.padding(horizontal = EDGE), style = Type.Small, color = Ink.Text3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        if (note != null) item { Text(note, Modifier.padding(EDGE), style = Type.Body) }
        if (seasons.size > 1) item {
            LazyRow(contentPadding = PaddingValues(EDGE, 18.dp, EDGE, 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(seasons) { s -> Chip("Season $s", s == season) { picked = s } }
            }
        }
        items(m.info?.episodes.orEmpty().filter { it.season == season }, { it.id }) { e -> EpisodeRow(e, m.seen(e)) { nav.watch(m.file(e)) } }
    }
}

@Composable
fun EpisodeRow(e: Episode, seen: WatchEntry?, playing: Boolean = false, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 64.dp).tappable(Round.M, rest = if (playing) Ink.Raised else Color.Transparent, onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("${e.number}", Modifier.width(34.dp), style = Type.Heading, color = if (playing) Ink.Gold else Ink.Text3)
        Column(Modifier.weight(1f)) {
            Text(e.title, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val length = minutes(e.durationSecs)
            if (length.isNotEmpty()) Text(length, style = Type.Tiny, color = Ink.Text3)
            if (e.plot.isNotEmpty()) Text(e.plot, style = Type.Small, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (seen?.resumable == true) ProgressLine(seen.fraction, Modifier.padding(top = 6.dp).fillMaxWidth(), 2.dp)
        }
        if (seen?.finished == true) Ic(R.drawable.ic_check, "Watched", Modifier.padding(start = 10.dp), 18.dp, Ink.Gold)
    }
}
