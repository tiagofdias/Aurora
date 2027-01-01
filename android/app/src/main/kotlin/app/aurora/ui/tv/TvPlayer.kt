package app.aurora.ui.tv

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.EngineChoice
import app.aurora.player.NowPlaying
import app.aurora.player.Phase
import app.aurora.player.PlayerState
import app.aurora.player.Track
import app.aurora.ui.common.Gap
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.Health
import app.aurora.ui.common.Ink
import app.aurora.ui.common.LiveDot
import app.aurora.ui.common.Notice
import app.aurora.ui.common.ProgressLine
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Type
import app.aurora.ui.common.VideoSurface
import app.aurora.ui.common.clock
import app.aurora.ui.common.describe
import app.aurora.ui.common.hourOf
import app.aurora.ui.common.rememberGuide
import app.aurora.ui.common.rememberNow
import app.aurora.ui.common.subtitleOf
import app.aurora.ui.common.titleOf
import app.aurora.ui.common.versionLabel
import app.aurora.ui.common.versions
import app.aurora.ui.phone.EpisodeRow
import kotlinx.coroutines.delay

private enum class Over { Nothing, Banner, Controls, List, Versions, Tracks, Engines }

/**
 * Full-screen playback for a remote. Up and down change channel, left opens the channel list, OK
 * shows the controls, back closes whatever is open and then leaves.
 */
@Composable
fun TvPlayer(app: AuroraApp, nav: TvNavigator) {
    val player = app.player
    val state by player.state.collectAsStateWithLifecycle()
    var over by remember { mutableStateOf(Over.Banner) }
    var touched by remember { mutableIntStateOf(0) }
    val screen = remember { FocusRequester() }
    val live = state.item as? NowPlaying.Live
    val open = over != Over.Nothing && over != Over.Banner
    val asking = state.problem != null || (state.engine.phase == Phase.Ended && (state.item as? NowPlaying.File)?.next != null)

    BackHandler { if (open) over = Over.Nothing else nav.stopWatching() }
    LaunchedEffect(live?.entry?.key) { if (!open) over = Over.Banner }
    LaunchedEffect(over, touched, state.loading, state.paused) {
        if ((over == Over.Banner || over == Over.Controls) && !state.loading && !state.paused && !asking) {
            delay(if (over == Over.Banner) 4000 else 6000)
            over = Over.Nothing
        }
    }
    LaunchedEffect(open, asking) { if (!open && !asking) runCatching { screen.requestFocus() } }

    fun onKey(e: KeyEvent): Boolean {
        if (e.type != KeyEventType.KeyDown) return false
        touched++
        when (e.key) {
            Key.MediaPlayPause, Key.MediaPlay, Key.MediaPause -> { player.togglePause(); return true }
            Key.MediaFastForward -> { player.seekBy(30_000); if (!open) over = Over.Controls; return true }
            Key.MediaRewind -> { player.seekBy(-10_000); if (!open) over = Over.Controls; return true }
            Key.ChannelUp, Key.MediaNext -> { if (live != null) player.zap(1) else player.playNext(); return true }
            Key.ChannelDown, Key.MediaPrevious -> { if (live != null) player.zap(-1); return true }
        }
        if (open || asking) return false
        when (e.key) {
            Key.DirectionUp -> if (live != null) player.zap(-1) else over = Over.Controls
            Key.DirectionDown -> if (live != null) player.zap(1) else over = Over.Controls
            Key.DirectionLeft -> if (live != null) over = Over.List else { player.seekBy(-10_000); over = Over.Banner }
            Key.DirectionRight -> if (live != null) over = Over.Controls else { player.seekBy(30_000); over = Over.Banner }
            Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> over = Over.Controls
            else -> return false
        }
        return true
    }

    Box(Modifier.fillMaxSize().background(Color.Black).onPreviewKeyEvent(::onKey)) {
        Box(Modifier.fillMaxSize().focusRequester(screen).focusable()) { VideoSurface(player, state) }
        if (state.loading && !asking) CircularProgressIndicator(Modifier.align(Alignment.Center).size(48.dp), Ink.Gold, 4.dp)
        AnimatedVisibility((over == Over.Banner || over == Over.Controls) && !asking, Modifier.align(Alignment.BottomCenter), fadeIn(), fadeOut()) {
            LowerThird(app, state, controls = over == Over.Controls) { over = it }
        }
        when (over) {
            Over.List -> Channels(app, state) { over = Over.Nothing }
            Over.Versions, Over.Tracks, Over.Engines -> Choices(app, state, over) { over = Over.Nothing }
            else -> Unit
        }
        Notice(state)
        if (asking) Question(app, nav, state)
    }
}

/** The band across the bottom, like a broadcaster's: what this is and how far along. */
@Composable
private fun LowerThird(app: AuroraApp, state: PlayerState, controls: Boolean, show: (Over) -> Unit) {
    val player = app.player
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val tracks by player.tracks.collectAsStateWithLifecycle()
    val live = state.item as? NowPlaying.Live
    Column(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent, Color(0xE6060A13), Color(0xF2060A13))))
            .padding(start = 48.dp, end = 48.dp, top = 70.dp, bottom = 30.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(titleOf(state), Modifier.weight(1f, fill = false), style = Type.Display, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (live != null) {
                LiveDot(Modifier.padding(start = 14.dp))
                val height = state.engine.height
                Text(if (height > 0) "${height}p" else "", Modifier.padding(start = 8.dp), style = Type.Label, color = Ink.Text2)
                state.health?.let { Health(it, Modifier.padding(start = 18.dp), detail = true) }
            }
        }
        if (live != null) {
            val guide = rememberGuide(app.repository, live.version.streamId ?: live.entry.best.streamId, 0)
            val now = guide.firstOrNull()
            if (now == null) Text(live.entry.section, style = Type.Body) else {
                Text(now.title, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Row(Modifier.padding(top = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                    Text(hourOf(now.start), style = Type.Label)
                    ProgressLine(now.fraction(rememberNow().epochSecond), Modifier.width(320.dp), 4.dp, Color(0x40FFFFFF))
                    Text(hourOf(now.end), style = Type.Label)
                    guide.getOrNull(1)?.let { Text("Next: ${it.title}", Modifier.padding(start = 16.dp), style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                }
            }
        } else {
            Text(subtitleOf(state), style = Type.Item, color = Ink.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val e = state.engine
            Row(Modifier.padding(top = 12.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Text(clock(e.positionMs), style = Type.Label)
                ProgressLine(if (e.durationMs > 0) e.positionMs.toFloat() / e.durationMs else 0f, Modifier.weight(1f), 5.dp, Color(0x40FFFFFF))
                Text(if (e.durationMs > 0) clock(e.durationMs) else "", style = Type.Label)
            }
        }
        if (controls) {
            val first = remember { FocusRequester() }
            LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
            Row(Modifier.padding(top = 18.dp).focusGroup(), Arrangement.spacedBy(10.dp)) {
                QuietButton(if (state.paused) "Play" else "Pause", Modifier.focusRequester(first), if (state.paused) R.drawable.ic_play else R.drawable.ic_pause, onClick = player::togglePause)
                if (live != null) {
                    val starred = live.entry.key in settings.favorites
                    QuietButton("Channels", icon = R.drawable.ic_list) { show(Over.List) }
                    QuietButton(if (starred) "Remove star" else "Add star", icon = if (starred) R.drawable.ic_star_fill else R.drawable.ic_star) {
                        app.repository.update { it.toggledFavorite(live.entry.key) }
                    }
                } else {
                    if ((state.item as? NowPlaying.File)?.episodes.orEmpty().size > 1) QuietButton("Episodes", icon = R.drawable.ic_list) { show(Over.List) }
                    QuietButton("Start over", icon = R.drawable.ic_back10) { player.seekTo(0) }
                }
                versionLabel(state.item)?.let { QuietButton(it, icon = R.drawable.ic_versions) { show(Over.Versions) } }
                if (tracks.count { it.kind == Track.Kind.Audio } > 1 || tracks.any { it.kind == Track.Kind.Subtitles }) {
                    QuietButton("Audio, subtitles", icon = R.drawable.ic_tracks) { show(Over.Tracks) }
                }
                QuietButton(state.engineName.ifEmpty { "Player" }, icon = R.drawable.ic_engine) { show(Over.Engines) }
            }
        }
    }
}

@Composable
private fun BoxScope.Channels(app: AuroraApp, state: PlayerState, onClose: () -> Unit) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val here = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(10) { if (runCatching { here.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; delay(30) } }
    Box(Modifier.align(Alignment.CenterStart).width(400.dp).fillMaxHeight().background(Color(0xF20C1322)).focusGroup()) {
        when (val i = state.item) {
            is NowPlaying.Live -> {
                val entries = app.player.zapList
                val at = entries.indexOfFirst { it.key == i.entry.key }.coerceAtLeast(0)
                LazyColumn(state = rememberLazyListState((at - 3).coerceAtLeast(0)), contentPadding = PaddingValues(16.dp, 24.dp)) {
                    items(entries, { it.key }) { e ->
                        val on = e.key == i.entry.key
                        TvChannelRow(app.repository, e, e.key in settings.favorites, on, if (on) Modifier.focusRequester(here) else Modifier) { app.player.tune(e); onClose() }
                    }
                }
            }
            is NowPlaying.File -> {
                val at = i.episodes.indexOfFirst { it.id == i.episode?.id }.coerceAtLeast(0)
                LazyColumn(state = rememberLazyListState((at - 2).coerceAtLeast(0)), contentPadding = PaddingValues(8.dp, 24.dp)) {
                    items(i.episodes, { it.id }) { e ->
                        val on = e.id == i.episode?.id
                        Box(if (on) Modifier.focusRequester(here) else Modifier) {
                            EpisodeRow(e, settings.progressOf(i.source, i.kind, i.title, e), on) { app.player.play(i.copy(episode = e)); onClose() }
                        }
                    }
                }
            }
            null -> Unit
        }
    }
}

@Composable
private fun BoxScope.Choices(app: AuroraApp, state: PlayerState, what: Over, onClose: () -> Unit) {
    val player = app.player
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val tracks by player.tracks.collectAsStateWithLifecycle()
    val panel = remember { FocusRequester() }
    LaunchedEffect(Unit) { repeat(10) { if (runCatching { panel.requestFocus() }.getOrDefault(false)) return@LaunchedEffect; delay(30) } }
    val wide = Modifier.fillMaxWidth()
    fun LazyListScope.heading(text: String) = item { Text(text, Modifier.padding(start = 4.dp, bottom = 6.dp, top = 8.dp), style = Type.Heading) }
    LazyColumn(
        Modifier.align(Alignment.CenterEnd).width(400.dp).fillMaxHeight().background(Color(0xF20C1322)).focusRequester(panel).focusGroup(),
        contentPadding = PaddingValues(24.dp), verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        when (what) {
            Over.Versions -> {
                heading("Version")
                items(versions(player, settings, state.item)) { v -> Choice(v.name, v.note, v.picked, wide) { v.pick(); onClose() } }
            }
            Over.Engines -> {
                heading("Video player")
                state.refusal?.let { item { Text("ExoPlayer couldn't play this: $it", Modifier.padding(start = 4.dp, bottom = 6.dp), style = Type.Small) } }
                items(EngineChoice.entries) { e -> Choice(describe(e).first, null, settings.engine == e, wide) { player.setEngine(e); onClose() } }
            }
            else -> {
                val audio = tracks.filter { it.kind == Track.Kind.Audio }
                val subtitles = tracks.filter { it.kind == Track.Kind.Subtitles }
                if (audio.size > 1) {
                    heading("Audio")
                    items(audio) { t -> Choice(t.label, null, t.selected, wide) { player.select(t.kind, t.id) } }
                }
                if (subtitles.isNotEmpty()) {
                    heading("Subtitles")
                    item { Choice("Off", null, subtitles.none { it.selected }, wide) { player.select(Track.Kind.Subtitles, null) } }
                    items(subtitles) { t -> Choice(t.label, null, t.selected, wide) { player.select(t.kind, t.id) } }
                }
            }
        }
    }
}

/** Playback stopped and needs an answer: a stream that failed, or the next episode. */
@Composable
private fun Question(app: AuroraApp, nav: TvNavigator, state: PlayerState) {
    val player = app.player
    val first = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { first.requestFocus() } }
    Column(Modifier.fillMaxSize().background(Color(0xE60C1322)).padding(60.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        val problem = state.problem
        val next = (state.item as? NowPlaying.File)?.next
        if (problem != null) {
            Text(titleOf(state), style = Type.Title)
            Text(problem, Modifier.padding(top = 8.dp), style = Type.Body, textAlign = TextAlign.Center)
            Gap(24.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GoldButton("Try again", Modifier.focusRequester(first)) { player.retry() }
                if (state.live && player.zapList.size > 1) QuietButton("Next channel") { player.zap(1) }
                QuietButton("Go back", onClick = nav::stopWatching)
            }
        } else if (next != null) {
            var left by remember(next.id) { mutableIntStateOf(10) }
            LaunchedEffect(next.id) {
                while (left > 0) { delay(1000); left-- }
                player.playNext()
            }
            Text("Next episode in $left", style = Type.Body)
            Text(next.title, Modifier.padding(top = 6.dp), style = Type.Title)
            Gap(24.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                GoldButton("Play now", Modifier.focusRequester(first), R.drawable.ic_play) { player.playNext() }
                QuietButton("Go back", onClick = nav::stopWatching)
            }
        }
    }
}
