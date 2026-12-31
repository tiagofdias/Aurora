package app.aurora.ui.phone

import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.MainActivity
import app.aurora.R
import app.aurora.cast.CastController
import app.aurora.cast.CastState
import app.aurora.core.EngineChoice
import app.aurora.player.NowPlaying
import app.aurora.player.Phase
import app.aurora.player.PlayerController
import app.aurora.player.PlayerState
import app.aurora.player.Track
import app.aurora.ui.common.Dot
import app.aurora.ui.common.Gap
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.Ic
import app.aurora.ui.common.Health
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.LiveDot
import app.aurora.ui.common.Notice
import app.aurora.ui.common.ProgressLine
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.Type
import app.aurora.ui.common.VideoSurface
import app.aurora.ui.common.clock
import app.aurora.ui.common.describe
import app.aurora.ui.common.hourOf
import app.aurora.ui.common.rememberGuide
import app.aurora.ui.common.rememberNow
import app.aurora.ui.common.subtitleOf
import app.aurora.ui.common.tappable
import app.aurora.ui.common.titleOf
import app.aurora.ui.common.versionLabel
import app.aurora.ui.common.versions
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** 0: a small bar above the tabs. 1: the whole screen. */
@Stable
class PlayerSheetState {
    val open = Animatable(0f)
    internal var scope: CoroutineScope? = null
    private var wanted = 0f

    fun expand() = move(1f)
    fun collapse() = move(0f)

    private fun move(to: Float) {
        wanted = to
        scope?.launch { open.animateTo(to, spring(0.9f, 420f)) }
    }

    /** Picks up a move asked for before the player was on screen. */
    internal suspend fun attach(scope: CoroutineScope) {
        this.scope = scope
        open.animateTo(wanted, spring(0.9f, 420f))
    }

    internal fun release(velocity: Float) = if (velocity < -400 || (velocity < 400 && open.value > 0.5f)) expand() else collapse()
}

private val MINI = 64.dp

/** The player: one picture that grows from a bar above the tabs to the full screen. */
@Composable
fun PlayerSheet(app: AuroraApp, activity: MainActivity, nav: Navigator, below: Dp, inPip: Boolean) {
    val player = app.player
    val state by player.state.collectAsStateWithLifecycle()
    if (state.item == null) return
    val sheet = nav.sheet
    val scope = rememberCoroutineScope()
    LaunchedEffect(sheet) { sheet.attach(scope) }
    var forced by remember { mutableStateOf(false) }

    BoxWithConstraints(Modifier.fillMaxSize()) {
        val w = maxWidth
        val h = maxHeight
        val wide = w > h
        val p = if (inPip) 1f else sheet.open.value
        val full = inPip || (wide && p > 0.5f)
        FullScreen(activity, on = full && !inPip, forced = forced && p > 0.5f)
        BackHandler(p > 0.5f) { if (forced) forced = false else sheet.collapse() }

        val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
        val top = lerp(h - below - MINI - 8.dp, 0.dp, p)
        val height = lerp(MINI, h, p)
        val side = lerp(8.dp, 0.dp, p)
        val videoW = if (full) w else lerp(MINI * 16 / 9, w, p)
        val videoH = if (full) h else lerp(MINI, w * 9 / 16, p)
        val travel = with(LocalDensity.current) { (h - below - MINI).toPx() }
        val drag = rememberDraggableState { dy -> scope.launch { sheet.open.snapTo((sheet.open.value - dy / travel).coerceIn(0f, 1f)) } }

        Box(
            Modifier.offset(side, top).size(w - side * 2, height).clip(if (p < 0.98f) Round.M else androidx.compose.ui.graphics.RectangleShape)
                .background(if (p > 0.9f) Ink.Bg else Ink.Raised)
                .draggable(drag, Orientation.Vertical, enabled = !full, onDragStopped = { sheet.release(it) }),
        ) {
            Box(Modifier.offset(y = if (full) 0.dp else status * p).size(videoW, videoH).background(Color.Black)) {
                VideoSurface(player, state)
                if (p > 0.95f && !inPip) Controls(app, activity, nav, state, full, onFull = { forced = !full })
            }
            if (p < 0.6f) MiniBar(player, state, videoW, Modifier.alpha((1 - p * 2.5f).coerceIn(0f, 1f)), sheet::expand)
            if (!full && p > 0.4f) {
                Column(Modifier.offset(y = status * p + videoH).size(w, (h - status - videoH).coerceAtLeast(0.dp)).alpha(((p - 0.5f) * 2).coerceIn(0f, 1f))) {
                    Below(app, activity, nav, state)
                }
            }
        }
    }
}

@Composable
private fun MiniBar(player: PlayerController, state: PlayerState, videoW: Dp, modifier: Modifier, onOpen: () -> Unit) {
    Row(modifier.fillMaxWidth().height(MINI).tappable(Round.M, onClick = onOpen).padding(start = videoW + 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(titleOf(state), style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val note = state.problem?.let { "Not playing" } ?: if (state.loading) "Opening" else subtitleOf(state)
            Text(note, style = Type.Tiny, color = Ink.Text2, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        IconAction(if (state.paused) R.drawable.ic_play else R.drawable.ic_pause, if (state.paused) "Play" else "Pause", size = 20.dp, onClick = player::togglePause)
        IconAction(R.drawable.ic_close, "Stop", size = 20.dp, onClick = player::stop)
    }
}

/** Hides the system bars and turns the phone sideways while the picture fills the screen. */
@Composable
private fun FullScreen(activity: MainActivity, on: Boolean, forced: Boolean) {
    DisposableEffect(forced) {
        activity.requestedOrientation = if (forced) ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        onDispose { activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
    }
    DisposableEffect(on) {
        val bars = WindowCompat.getInsetsController(activity.window, activity.window.decorView)
        if (on) {
            bars.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            bars.hide(WindowInsetsCompat.Type.systemBars())
        }
        onDispose {
            bars.show(WindowInsetsCompat.Type.systemBars())
            activity.window.attributes = activity.window.attributes.apply { screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE }
        }
    }
}

@Composable
private fun BoxScope.Controls(app: AuroraApp, activity: MainActivity, nav: Navigator, state: PlayerState, full: Boolean, onFull: () -> Unit) {
    val player = app.player
    val cast by app.cast.state.collectAsStateWithLifecycle()
    var shown by remember { mutableStateOf(true) }
    var touched by remember { mutableIntStateOf(0) }
    var channels by remember { mutableStateOf(false) }
    var level by remember { mutableStateOf<Pair<Int, Float>?>(null) }
    val busy = state.engine.phase != Phase.Playing || state.problem != null || state.casting
    LaunchedEffect(shown, touched, busy) {
        if (shown && !busy) { delay(3500); shown = false }
    }
    LaunchedEffect(level) { if (level != null) { delay(700); level = null } }
    val current by rememberUpdatedState(state)

    var gestures = Modifier.fillMaxSize().pointerInput(Unit) {
        detectTapGestures(
            onTap = { if (channels) channels = false else shown = !shown },
            onDoubleTap = { at ->
                if (current.live) shown = !shown else player.seekBy(if (at.x < size.width / 2) -10_000 else 30_000)
            },
        )
    }
    if (full) gestures = gestures.pointerInput(Unit) {
        val audio = activity.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        var left = false
        var value = 0f
        detectVerticalDragGestures(onDragStart = { at ->
            left = at.x < size.width / 2
            value = if (left) activity.window.attributes.screenBrightness.takeIf { it >= 0 } ?: 0.5f
            else audio.getStreamVolume(AudioManager.STREAM_MUSIC).toFloat() / max
        }) { _, dy ->
            value = (value - dy / size.height * 1.3f).coerceIn(0f, 1f)
            level = (if (left) R.drawable.ic_eye else R.drawable.ic_volume) to value
            if (left) activity.window.attributes = activity.window.attributes.apply { screenBrightness = value.coerceAtLeast(0.01f) }
            else audio.setStreamVolume(AudioManager.STREAM_MUSIC, (value * max).toInt(), 0)
        }
    }
    Box(gestures.semantics { contentDescription = "Show or hide the controls" })

    state.problem?.let { p ->
        Column(Modifier.fillMaxSize().background(Color(0xE60C1322)).padding(20.dp), Arrangement.Center, Alignment.CenterHorizontally) {
            Text(p, style = Type.Label, textAlign = TextAlign.Center)
            Gap(12.dp)
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                GoldButton("Try again", onClick = player::retry)
                if (state.live && player.zapList.size > 1) QuietButton("Next channel") { player.zap(1) }
            }
        }
    }

    AnimatedVisibility(shown || state.paused, Modifier.fillMaxSize(), fadeIn(), fadeOut()) {
        Box(Modifier.fillMaxSize().background(if (state.problem == null) Color(0x73060A13) else Color.Transparent)) {
            Row(Modifier.align(Alignment.TopStart).fillMaxWidth().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                IconAction(R.drawable.ic_chevron_down, "Minimize") { if (full) onFull() else nav.sheet.collapse() }
                if (full) Column(Modifier.weight(1f).padding(start = 8.dp)) {
                    Text(titleOf(state), style = Type.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(subtitleOf(state), style = Type.Small, maxLines = 1)
                } else Box(Modifier.weight(1f))
                if (cast != CastState.Unavailable) IconAction(if (state.casting) R.drawable.ic_cast_on else R.drawable.ic_cast, "Cast", tint = if (state.casting) Ink.Gold else Ink.Text) { nav.picking = true }
                if (full && player.zapList.size > 1 && state.live) IconAction(R.drawable.ic_list, "Channels") { channels = true }
            }
            if (state.problem == null) Row(Modifier.align(Alignment.Center), Arrangement.spacedBy(if (full) 40.dp else 22.dp), Alignment.CenterVertically) {
                val many = player.zapList.size > 1
                if (!state.live) Big(R.drawable.ic_back10, "Back 10 seconds") { touched++; player.seekBy(-10_000) }
                else if (many) Big(R.drawable.ic_chevron_up, "Previous channel") { touched++; player.zap(-1) }
                Box(Modifier.size(64.dp), Alignment.Center) {
                    if (state.loading) CircularProgressIndicator(Modifier.size(44.dp), Ink.Gold, 3.dp)
                    else Big(if (state.engine.phase == Phase.Playing) R.drawable.ic_pause else R.drawable.ic_play, if (state.engine.phase == Phase.Playing) "Pause" else "Play", 34.dp) { touched++; player.togglePause() }
                }
                if (!state.live) Big(R.drawable.ic_fwd10, "Forward 30 seconds") { touched++; player.seekBy(30_000) }
                else if (many) Big(R.drawable.ic_chevron_down, "Next channel") { touched++; player.zap(1) }
            }
            Row(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                if (state.live) {
                    LiveDot()
                    val quality = if (state.engine.height > 0) "Live, ${state.engine.height}p" else "Live"
                    Text(if (state.casting) "Playing on your TV" else quality, Modifier.padding(start = 8.dp), style = Type.Tiny, color = Ink.Text)
                    Box(Modifier.weight(1f).padding(start = 14.dp)) { if (full) state.health?.let { Health(it, detail = true) } }
                } else Timeline(state, Modifier.weight(1f)) { touched++; player.seekTo(it) }
                if (!state.casting) IconAction(if (full) R.drawable.ic_minimize else R.drawable.ic_maximize, if (full) "Leave full screen" else "Full screen", size = 20.dp, onClick = onFull)
            }
        }
    }
    if (!shown && state.loading && state.problem == null) CircularProgressIndicator(Modifier.align(Alignment.Center).size(44.dp), Ink.Gold, 3.dp)
    Notice(state)
    level?.let { (icon, v) ->
        Row(Modifier.align(Alignment.TopCenter).padding(20.dp).background(Color(0xCC0C1322), Round.Full).padding(horizontal = 16.dp, vertical = 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Ic(icon, size = 18.dp)
            ProgressLine(v, Modifier.width(120.dp), 4.dp)
        }
    }
    if (full) AnimatedVisibility(channels, Modifier.align(Alignment.CenterEnd)) {
        Box(Modifier.width(340.dp).fillMaxHeight().background(Color(0xF20C1322))) { ChannelList(app, state) }
    }
    UpNext(player, state)
}

@Composable
private fun Big(@DrawableRes icon: Int, label: String, size: Dp = 26.dp, onClick: () -> Unit) =
    Box(Modifier.size(56.dp).tappable(Round.Full, onClick = onClick), Alignment.Center) { Ic(icon, label, size = size) }

@Composable
private fun Timeline(state: PlayerState, modifier: Modifier, onSeek: (Long) -> Unit) {
    var held by remember { mutableStateOf<Float?>(null) }
    val length = state.engine.durationMs
    val at = held?.let { (it * length).toLong() } ?: state.engine.positionMs
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Text(clock(at), style = Type.Tiny, color = Ink.Text)
        Slider(
            if (length > 0) (at.toFloat() / length).coerceIn(0f, 1f) else 0f, { held = it }, Modifier.weight(1f).padding(horizontal = 8.dp),
            enabled = length > 0, onValueChangeFinished = { held?.let { onSeek((it * length).toLong()) }; held = null },
            colors = SliderDefaults.colors(thumbColor = Ink.Gold, activeTrackColor = Ink.Gold, inactiveTrackColor = Color(0x59FFFFFF)),
        )
        Text(if (length > 0) clock(length) else "", style = Type.Tiny, color = Ink.Text)
    }
}

/** When an episode ends, the next starts after a countdown. */
@Composable
private fun BoxScope.UpNext(player: PlayerController, state: PlayerState) {
    val next = (state.item as? NowPlaying.File)?.next ?: return
    if (state.engine.phase != Phase.Ended) return
    var left by remember(next.id) { mutableIntStateOf(10) }
    var stay by remember(next.id) { mutableStateOf(false) }
    if (stay) return
    LaunchedEffect(next.id) {
        while (left > 0) { delay(1000); left-- }
        player.playNext()
    }
    Column(Modifier.matchParentSize().background(Color(0xE60C1322)).padding(16.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Text("Next episode in $left", style = Type.Small)
        Text(next.title, Modifier.padding(top = 2.dp, bottom = 12.dp), style = Type.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            GoldButton("Play now", icon = R.drawable.ic_play, onClick = player::playNext)
            QuietButton("Not now") { stay = true }
        }
    }
}

private enum class Choice { Version, Tracks, Engine }

/** Under the picture in portrait: what is on, ways to change it, and where to go next. */
@Composable
private fun Below(app: AuroraApp, activity: MainActivity, nav: Navigator, state: PlayerState) {
    val player = app.player
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val tracks by player.tracks.collectAsStateWithLifecycle()
    var choosing by remember { mutableStateOf<Choice?>(null) }
    val live = state.item as? NowPlaying.Live
    Row(Modifier.padding(start = EDGE, end = 8.dp, top = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(titleOf(state), style = Type.Title, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(subtitleOf(state), style = Type.Small, maxLines = 1, overflow = TextOverflow.Ellipsis)
            state.health?.let { Health(it, Modifier.padding(top = 6.dp), detail = true) }
        }
        live?.let { StarAction(app.repository, it.entry.key, it.entry.key in settings.favorites) }
    }
    live?.let { OnNow(app, it) }
    LazyRow(contentPadding = PaddingValues(horizontal = EDGE, vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        versionLabel(state.item)?.let { label -> item { Option(R.drawable.ic_versions, label) { choosing = Choice.Version } } }
        if (tracks.count { it.kind == Track.Kind.Audio } > 1 || tracks.any { it.kind == Track.Kind.Subtitles }) item {
            Option(R.drawable.ic_tracks, "Audio and subtitles") { choosing = Choice.Tracks }
        }
        if (!state.casting) item { Option(R.drawable.ic_engine, state.engineName.ifEmpty { "Player" }) { choosing = Choice.Engine } }
        if (!state.casting && activity.canPip) item { Option(R.drawable.ic_pip, "Pop out", onClick = activity::enterPip) }
    }
    Box(Modifier.fillMaxWidth().height(1.dp).background(Ink.Line))
    when (val i = state.item) {
        is NowPlaying.Live -> ChannelList(app, state)
        is NowPlaying.File -> if (i.episodes.isNotEmpty()) {
            val list = rememberLazyListState((i.episodes.indexOfFirst { it.id == i.episode?.id } - 1).coerceAtLeast(0))
            LazyColumn(state = list, contentPadding = PaddingValues(top = 8.dp, bottom = 32.dp)) {
                items(i.episodes, { it.id }) { e ->
                    EpisodeRow(e, settings.progressOf(i.source, i.kind, i.title, e), e.id == i.episode?.id) { player.play(i.copy(episode = e)) }
                }
            }
        }
        null -> Unit
    }
    choosing?.let { c -> ChoiceSheet(app, state, tracks, c) { choosing = null } }
}

@Composable
private fun OnNow(app: AuroraApp, live: NowPlaying.Live) {
    val guide = rememberGuide(app.repository, live.version.streamId ?: live.entry.best.streamId, 0)
    val now = guide.firstOrNull() ?: return
    Column(Modifier.padding(start = EDGE, end = EDGE, top = 12.dp)) {
        Text(now.title, style = Type.Item, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Row(Modifier.padding(top = 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Text(hourOf(now.start), style = Type.Tiny)
            ProgressLine(now.fraction(rememberNow().epochSecond), Modifier.weight(1f))
            Text(hourOf(now.end), style = Type.Tiny)
        }
        guide.getOrNull(1)?.let { Text("Next: ${it.title}", Modifier.padding(top = 6.dp), style = Type.Small, color = Ink.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis) }
    }
}

@Composable
private fun Option(@DrawableRes icon: Int, text: String, onClick: () -> Unit) {
    Row(Modifier.heightIn(min = 44.dp).tappable(Round.Full, rest = Ink.Raised, onClick = onClick).padding(horizontal = 16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Ic(icon, size = 18.dp, tint = Ink.Text2)
        Text(text, style = Type.Label)
    }
}

@Composable
private fun ChannelList(app: AuroraApp, state: PlayerState) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val key = (state.item as? NowPlaying.Live)?.entry?.key
    val entries = app.player.zapList
    val list = rememberLazyListState((entries.indexOfFirst { it.key == key } - 1).coerceAtLeast(0))
    LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(top = 6.dp, bottom = 32.dp)) {
        items(entries, { it.key }) { e -> ChannelRow(app.repository, e, e.key in settings.favorites, e.key == key) { app.player.tune(e) } }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ChoiceSheet(app: AuroraApp, state: PlayerState, tracks: List<Track>, what: Choice, onClose: () -> Unit) {
    val player = app.player
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    ModalBottomSheet(onClose, containerColor = Ink.Panel) {
        LazyColumn(Modifier.navigationBarsPadding(), contentPadding = PaddingValues(bottom = 16.dp)) {
            when (what) {
                Choice.Version -> {
                    item { SheetTitle("Version") }
                    items(versions(player, settings, state.item)) { v -> ChoiceRow(v.name, v.note, v.picked) { v.pick(); onClose() } }
                }
                Choice.Engine -> {
                    item { SheetTitle("Video player") }
                    state.refusal?.let { item { Text("ExoPlayer couldn't play this: $it", Modifier.padding(horizontal = EDGE).padding(bottom = 8.dp), style = Type.Small) } }
                    items(EngineChoice.entries) { e ->
                        val (name, note) = describe(e)
                        ChoiceRow(name, note, settings.engine == e) { player.setEngine(e); onClose() }
                    }
                }
                Choice.Tracks -> {
                    val audio = tracks.filter { it.kind == Track.Kind.Audio }
                    val subtitles = tracks.filter { it.kind == Track.Kind.Subtitles }
                    if (audio.size > 1) {
                        item { SheetTitle("Audio") }
                        items(audio) { t -> ChoiceRow(t.label, null, t.selected) { player.select(t.kind, t.id) } }
                    }
                    if (subtitles.isNotEmpty()) {
                        item { SheetTitle("Subtitles") }
                        item { ChoiceRow("Off", null, subtitles.none { it.selected }) { player.select(Track.Kind.Subtitles, null) } }
                        items(subtitles) { t -> ChoiceRow(t.label, null, t.selected) { player.select(t.kind, t.id) } }
                    }
                }
            }
        }
    }
}

@Composable
private fun SheetTitle(text: String) = Text(text, Modifier.padding(horizontal = EDGE, vertical = 8.dp), style = Type.Heading)

@Composable
private fun ChoiceRow(title: String, note: String?, on: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 56.dp).tappable(Round.M, onClick = onClick).padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(on)
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!note.isNullOrEmpty()) Text(note, style = Type.Small, color = Ink.Text3, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Picks the Chromecast to play on. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CastSheet(cast: CastController, onClose: () -> Unit) {
    val state by cast.state.collectAsStateWithLifecycle()
    val devices by cast.devices.collectAsStateWithLifecycle()
    DisposableEffect(Unit) {
        cast.startSearch()
        onDispose(cast::stopSearch)
    }
    ModalBottomSheet(onClose, containerColor = Ink.Panel) {
        Column(Modifier.navigationBarsPadding().padding(bottom = 16.dp)) {
            when (val s = state) {
                is CastState.Connected -> {
                    SheetTitle("Casting to ${s.device}")
                    Text("Keep this phone on the same Wi-Fi. The volume buttons control the TV.", Modifier.padding(horizontal = EDGE), style = Type.Small)
                    QuietButton("Stop casting", Modifier.padding(EDGE).fillMaxWidth(), color = Ink.Danger) { cast.disconnect(); onClose() }
                }
                is CastState.Connecting -> Searching("Connecting to ${s.device}")
                else -> {
                    SheetTitle("Play on a TV")
                    for (d in devices) Row(
                        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 60.dp).tappable(Round.M) { cast.connect(d) }.padding(horizontal = 12.dp),
                        Arrangement.spacedBy(16.dp), Alignment.CenterVertically,
                    ) {
                        Ic(R.drawable.ic_tv, tint = Ink.Gold)
                        Text(d.name, style = Type.Item)
                    }
                    Searching(if (devices.isEmpty()) "Looking for Chromecasts on your Wi-Fi" else "Looking for more")
                }
            }
        }
    }
}

@Composable
private fun Searching(text: String) {
    Row(Modifier.padding(EDGE), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
        CircularProgressIndicator(Modifier.size(20.dp), Ink.Gold, 2.dp)
        Text(text, style = Type.Body)
    }
}
