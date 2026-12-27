package app.aurora.ui.phone

import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.MainActivity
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
import app.aurora.ui.common.Ic
import app.aurora.ui.common.Ink
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.Type

enum class Tab(val label: String, @DrawableRes val icon: Int) {
    Home("Home", R.drawable.ic_home),
    Live("Live TV", R.drawable.ic_live),
    Movies("Movies", R.drawable.ic_film),
    Series("Series", R.drawable.ic_series),
}

/** Pages that open over the tabs. */
sealed interface Page {
    data object Search : Page
    data object Settings : Page
    data object Countries : Page
    data object AllGames : Page
    data class Playlist(val id: Long?) : Page
    data class Details(val kind: Kind, val title: Title) : Page

    /** A title known only from the watch history. */
    data class Resume(val entry: WatchEntry) : Page
}

/** Where the phone app is, and the moves between places. */
class Navigator(private val app: AuroraApp) {
    var tab by mutableStateOf(Tab.Home)
    val pages = mutableStateListOf<Page>()
    val sheet = PlayerSheetState()
    var picking by mutableStateOf(false)

    fun open(page: Page) {
        pages += page
    }

    fun back() {
        pages.removeLastOrNull()
    }

    fun go(to: Tab) {
        pages.clear()
        tab = to
    }

    fun showCountry(key: String) {
        app.repository.update { it.copy(lastSection = key) }
        go(Tab.Live)
    }

    fun watch(entry: Library.Entry, from: List<Library.Entry>) {
        app.player.tune(entry, from)
        sheet.expand()
    }

    fun watch(file: NowPlaying.File, fromStart: Boolean = false) {
        app.player.play(file, fromStart)
        sheet.expand()
    }
}

@Composable
fun PhoneApp(app: AuroraApp, activity: MainActivity) {
    val nav = remember { Navigator(app) }
    val library by app.repository.library.collectAsStateWithLifecycle()
    val inPip by activity.inPip.collectAsStateWithLifecycle()
    val bar = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(Modifier.fillMaxSize().background(Ink.Bg)) {
        when (val state = library) {
            LibraryState.Starting -> Unit
            LibraryState.None -> Welcome(app)
            else -> {
                Column(Modifier.fillMaxSize()) {
                    Box(Modifier.weight(1f)) { Pages(app, nav, state) }
                    BottomBar(nav, bar)
                }
                BackHandler(nav.tab != Tab.Home || nav.pages.isNotEmpty()) { if (nav.pages.isNotEmpty()) nav.back() else nav.tab = Tab.Home }
                PlayerSheet(app, activity, nav, BAR_HEIGHT + bar, inPip)
            }
        }
        if (nav.picking) CastSheet(app.cast) { nav.picking = false }
    }
}

private val BAR_HEIGHT = 64.dp

@Composable
private fun Pages(app: AuroraApp, nav: Navigator, state: LibraryState) {
    val saved = rememberSaveableStateHolder()
    val place: Any = nav.pages.lastOrNull() ?: nav.tab
    AnimatedContent(place, transitionSpec = { fadeIn(tween(160)) togetherWith fadeOut(tween(90)) }, label = "page") { at ->
        saved.SaveableStateProvider(at.toString()) {
            Box(Modifier.fillMaxSize().background(Ink.Bg).statusBarsPadding()) {
                val ready = state as? LibraryState.Ready
                when {
                    at is Page.Settings -> SettingsPage(app, nav)
                    at is Page.Playlist -> PlaylistPage(app, at.id, onDone = nav::back)
                    state is LibraryState.Loading -> Busy("Loading ${state.source.name}")
                    state is LibraryState.Failed -> EmptyState(R.drawable.ic_alert, "${state.source.name} didn't load", state.message) {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                            GoldButton("Try again") { app.repository.refresh() }
                            QuietButton("Playlist settings") { nav.open(Page.Settings) }
                        }
                    }
                    ready == null -> Unit
                    at is Page.Search -> SearchPage(app, nav, ready.library)
                    at is Page.Countries -> CountriesPage(app, nav, ready.library)
                    at is Page.AllGames -> GamesPage(app, nav, ready.library)
                    at is Page.Details -> TitlePage(app, nav, at.kind, at.title)
                    at is Page.Resume -> ResumePage(app, nav, at.entry)
                    at == Tab.Home -> HomePage(app, nav, ready)
                    at == Tab.Live -> LivePage(app, nav, ready)
                    at == Tab.Movies -> CataloguePage(app, nav, Kind.Movies)
                    at == Tab.Series -> CataloguePage(app, nav, Kind.Series)
                }
            }
        }
    }
}

@Composable
private fun BottomBar(nav: Navigator, inset: androidx.compose.ui.unit.Dp) {
    Row(Modifier.fillMaxWidth().background(Ink.Panel).padding(bottom = inset).height(BAR_HEIGHT), Arrangement.SpaceEvenly, Alignment.CenterVertically) {
        for (tab in Tab.entries) {
            val on = nav.tab == tab
            Column(
                Modifier.weight(1f).height(BAR_HEIGHT).selectable(on, role = Role.Tab) { nav.go(tab) },
                Arrangement.Center, Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(52.dp, 28.dp).background(if (on) Ink.GoldSoft else Ink.Panel, Round.Full), Alignment.Center) {
                    Ic(tab.icon, size = 21.dp, tint = if (on) Ink.Gold else Ink.Text2)
                }
                Text(tab.label, Modifier.padding(top = 3.dp), style = Type.Tiny, color = if (on) Ink.Text else Ink.Text2)
            }
        }
    }
}
