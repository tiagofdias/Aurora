package app.aurora.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusEnterExitScope
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.Kind
import app.aurora.core.Library
import app.aurora.core.Title
import app.aurora.core.WatchEntry
import app.aurora.data.LibraryState
import app.aurora.player.NowPlaying
import app.aurora.ui.common.Busy
import app.aurora.ui.common.EmptyState
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.FocusMemory
import app.aurora.ui.common.Ic
import app.aurora.ui.common.Ink
import app.aurora.ui.common.LocalFocusMemory
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.Type
import app.aurora.ui.common.tappable
import kotlinx.coroutines.delay

enum class TvTab(val label: String, val icon: Int) {
    Search("Search", R.drawable.ic_search),
    Home("Home", R.drawable.ic_home),
    Live("Live TV", R.drawable.ic_live),
    Movies("Movies", R.drawable.ic_film),
    Series("Series", R.drawable.ic_series),
    Settings("Settings", R.drawable.ic_settings),
}

sealed interface TvPage {
    data class Details(val kind: Kind, val title: Title) : TvPage
    data class Resume(val entry: WatchEntry) : TvPage
    data class Categories(val kind: Kind) : TvPage
    data object Countries : TvPage
    data object AddPlaylist : TvPage
}

/** A place beside the rail, and where in it the remote was when something covered it. */
class TvLayer(val place: Any) {
    val memory = FocusMemory()
    val area = FocusRequester()
    var left: FocusRequester? = null
}

class TvNavigator(private val app: AuroraApp) {
    var tab by mutableStateOf(TvTab.Home)
        private set
    private val base = mutableStateOf(TvLayer(tab))
    private val pages = mutableStateListOf<TvLayer>()
    var watching by mutableStateOf(false)
        private set

    /** The category open on the movies and series pages; missing for all of them. */
    val categories = mutableStateMapOf<Kind, String?>()

    /** The tab, then the pages opened over it. All stay in place, so going back is instant. */
    val layers: List<TvLayer> get() = listOf(base.value) + pages
    val top: TvLayer get() = pages.lastOrNull() ?: base.value
    val atHome: Boolean get() = tab == TvTab.Home && pages.isEmpty()

    fun go(to: TvTab) {
        pages.clear()
        tab = to
        base.value = TvLayer(to)
    }

    fun open(page: TvPage) {
        top.left = top.memory.last
        pages += TvLayer(page)
    }

    fun back() {
        if (pages.isEmpty()) go(TvTab.Home) else pages.removeAt(pages.lastIndex)
    }

    fun showCountry(key: String) {
        app.repository.update { it.copy(lastSection = key) }
        go(TvTab.Live)
    }

    fun watch(entry: Library.Entry, from: List<Library.Entry>) {
        app.player.tune(entry, from)
        cover()
    }

    fun watch(file: NowPlaying.File, fromStart: Boolean = false) {
        app.player.play(file, fromStart)
        cover()
    }

    private fun cover() {
        top.left = top.memory.last
        watching = true
    }

    fun stopWatching() {
        watching = false
        app.player.stop()
    }
}

/** Space TVs may cut off at the edges. */
val TV_EDGE = 40.dp

@Composable
fun TvApp(app: AuroraApp) {
    val nav = remember { TvNavigator(app) }
    val library by app.repository.library.collectAsStateWithLifecycle()
    Box(Modifier.fillMaxSize().background(Ink.Bg)) {
        when (val state = library) {
            LibraryState.Starting -> Unit
            LibraryState.None -> TvAddPlaylist(app, first = true) { nav.go(TvTab.Home) }
            else -> {
                Browse(app, nav, state)
                if (nav.watching) TvPlayer(app, nav)
            }
        }
    }
}

@Composable
private fun Browse(app: AuroraApp, nav: TvNavigator, state: LibraryState) {
    val saved = rememberSaveableStateHolder()
    val rail = remember { FocusRequester() }
    val top = nav.top
    BackHandler(!nav.watching && !nav.atHome, nav::back)

    // Nothing under the player can take the focus.
    Row(Modifier.fillMaxSize().closed(nav.watching)) {
        Rail(nav, rail)
        Box(Modifier.weight(1f).fillMaxHeight()) {
            for (layer in nav.layers) key(layer) {
                val shown = layer === top
                // Coming from the rail, the remote returns to the item it left.
                val returning: FocusEnterExitScope.() -> Unit = {
                    if (requestedFocusDirection == FocusDirection.Right) runCatching { layer.memory.last?.requestFocus() }
                }
                val open = if (shown) Modifier.focusProperties { onEnter = returning }.focusGroup() else Modifier.closed(true).drawWithContent { }
                Box(Modifier.fillMaxSize().focusRequester(layer.area).then(open).background(Ink.Bg)) {
                    CompositionLocalProvider(LocalFocusMemory provides layer.memory) {
                        if (layer.place is TvTab) saved.SaveableStateProvider(layer.place) { Place(app, nav, state, layer.place) }
                        else Place(app, nav, state, layer.place)
                    }
                }
            }
        }
    }
    // Something new to look at, or something uncovered: the remote goes there.
    LaunchedEffect(top, nav.watching, state::class) {
        if (nav.watching) return@LaunchedEffect
        val left = top.left
        top.left = null
        repeat(20) {
            if (left != null && runCatching { left.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            if (runCatching { top.area.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
            delay(50)
        }
    }
}

/** Keeps the focus out of everything inside while [on]. */
private fun Modifier.closed(on: Boolean) = focusProperties { if (on) onEnter = { cancelFocusChange() } }.focusGroup()

@Composable
private fun Place(app: AuroraApp, nav: TvNavigator, state: LibraryState, at: Any) {
    val ready = state as? LibraryState.Ready
    when {
        at == TvTab.Settings -> TvSettings(app, nav)
        at is TvPage.AddPlaylist -> TvAddPlaylist(app, first = false, onDone = nav::back)
        state is LibraryState.Loading -> Busy("Loading ${state.source.name}")
        state is LibraryState.Failed -> EmptyState(R.drawable.ic_alert, "${state.source.name} didn't load", state.message) {
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GoldButton("Try again") { app.repository.refresh() }
                QuietButton("Playlist settings") { nav.go(TvTab.Settings) }
            }
        }
        ready == null -> Unit
        at is TvPage.Details -> TvTitle(app, nav, at.kind, at.title)
        at is TvPage.Resume -> TvResume(app, nav, at.entry)
        at is TvPage.Categories -> TvCategories(app, nav, at.kind)
        at is TvPage.Countries -> TvCountries(app, ready.library)
        at == TvTab.Search -> TvSearch(app, nav, ready.library)
        at == TvTab.Home -> TvHome(app, nav, ready)
        at == TvTab.Live -> TvLive(app, nav, ready.library)
        at == TvTab.Movies -> TvCatalogue(app, nav, Kind.Movies)
        at == TvTab.Series -> TvCatalogue(app, nav, Kind.Series)
    }
}

@Composable
private fun Rail(nav: TvNavigator, selected: FocusRequester) {
    Column(
        Modifier.fillMaxHeight().width(92.dp).background(Ink.Panel).padding(vertical = 20.dp, horizontal = 8.dp)
            .focusProperties { onEnter = { selected.requestFocus() } }.focusGroup(),
        Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally,
    ) {
        for (tab in TvTab.entries) {
            val on = nav.tab == tab
            Column(
                Modifier.fillMaxWidth().then(if (on) Modifier.focusRequester(selected) else Modifier)
                    .tappable(Round.M) { nav.go(tab) }.padding(vertical = 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(48.dp, 28.dp).background(if (on) Ink.GoldSoft else androidx.compose.ui.graphics.Color.Transparent, Round.Full), Alignment.Center) {
                    Ic(tab.icon, size = 20.dp, tint = if (on) Ink.Gold else Ink.Text2)
                }
                Text(tab.label, Modifier.padding(top = 4.dp), style = Type.Tiny, color = if (on) Ink.Text else Ink.Text2)
            }
        }
    }
}
