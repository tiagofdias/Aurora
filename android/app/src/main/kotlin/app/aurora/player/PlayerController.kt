package app.aurora.player

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import android.util.Log
import android.view.ViewGroup
import app.aurora.cast.CastController
import app.aurora.cast.CastState
import app.aurora.core.Channel
import app.aurora.core.EngineChoice
import app.aurora.core.Episode
import app.aurora.core.HealthReport
import app.aurora.core.Kind
import app.aurora.core.Library
import app.aurora.core.StreamHealth
import app.aurora.core.Title
import app.aurora.core.VersionHopper
import app.aurora.core.WatchEntry
import app.aurora.data.Repository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** What is on. */
sealed interface NowPlaying {
    data class Live(val entry: Library.Entry, val version: Channel) : NowPlaying

    data class File(
        val source: Long,
        val kind: Kind,
        val title: Title,
        val episode: Episode? = null,
        /** Every episode of the series, so the next one can follow. */
        val episodes: List<Episode> = emptyList(),
        /** The one of [versions] that is on. */
        val version: Title? = null,
    ) : NowPlaying {
        /** The title's versions that have this movie or episode, best first. */
        val versions: List<Title> get() = title.copies.filter { episode == null || it.id in episode.copies }
        val next: Episode? get() = episode?.let { e -> episodes.getOrNull(episodes.indexOfFirst { it.id == e.id } + 1) }
        val subtitle: String get() = episode?.let { "S${it.season} E${it.number}  ${it.title}" } ?: title.year.takeIf { it > 0 }?.toString().orEmpty()
    }
}

data class PlayerState(
    val item: NowPlaying? = null,
    val engine: EngineState = EngineState(),
    val engineName: String = "",
    val casting: Boolean = false,
    /** Every way to play this was tried and failed. */
    val problem: String? = null,
    /** Why ExoPlayer isn't the one playing this. */
    val refusal: String? = null,
    /** How the channel has been playing; null for movies and episodes, and until it plays. */
    val health: HealthReport? = null,
    /** What Aurora just did on its own, for a few seconds. */
    val notice: String? = null,
) {
    val live: Boolean get() = item is NowPlaying.Live
    val paused: Boolean get() = engine.phase == Phase.Paused
    val loading: Boolean get() = problem == null && (engine.phase == Phase.Loading || engine.phase == Phase.Failed || engine.phase == Phase.Idle)
}

/**
 * Plays channels, movies and episodes on whichever engine works. When a stream fails it tries, in
 * order: the other built-in engine, then the other versions, then the backup servers. A channel that
 * plays badly moves to another version too, unless its version was picked by hand.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val repository: Repository,
    private val cast: CastController,
    exoPlayer: () -> Engine,
    libVlc: () -> Engine,
) {
    private class Attempt(val engine: Engine, val stream: Stream, val channel: Channel? = null, val version: Title? = null)

    private val exo by lazy(exoPlayer)
    private val vlc by lazy(libVlc)

    private val item = MutableStateFlow<NowPlaying?>(null)
    private val engine = MutableStateFlow<Engine?>(null)
    private val problem = MutableStateFlow<String?>(null)
    private val refusal = MutableStateFlow<String?>(null)
    private val health = MutableStateFlow<HealthReport?>(null)
    private val notice = MutableStateFlow<String?>(null)
    private var noticeEnds: Job? = null
    private var container: ViewGroup? = null
    private var playing: Job? = null

    /** The list the current channel was opened from; up and down move through it. */
    private var lineup: List<Library.Entry> = emptyList()

    val state: StateFlow<PlayerState> = combine(
        item, engine, engine.flatMapLatest { it?.state ?: MutableStateFlow(EngineState()) }, problem, refusal,
    ) { item, engine, state, problem, refusal ->
        PlayerState(item, state, engine?.name.orEmpty(), engine === cast.engine && engine != null, problem, refusal)
    }.combine(health) { s, health -> s.copy(health = health) }
        .combine(notice) { s, notice -> s.copy(notice = notice) }
        .stateIn(scope, SharingStarted.Eagerly, PlayerState())

    val tracks: StateFlow<List<Track>> = engine.flatMapLatest { it?.tracks ?: MutableStateFlow(emptyList()) }
        .stateIn(scope, SharingStarted.Eagerly, emptyList())

    init {
        // Moves what is playing to the Chromecast when one connects, and back when it leaves.
        scope.launch {
            var wasOn = false
            cast.state.map { it is CastState.Connected }.distinctUntilChanged().collect { on ->
                if (on != wasOn) restart(resume = on || engine.value !== cast.engine || state.value.engine.phase == Phase.Playing)
                wasOn = on
            }
        }
    }

    // Opening ------------------------------------------------------------------------------------

    /** Plays a channel. With [version] only that version is tried, and it is remembered. */
    fun tune(entry: Library.Entry, from: List<Library.Entry> = lineup, version: Channel? = null) {
        lineup = from
        repository.update {
            val s = it.watchedChannel(entry.key)
            if (version != null) s.copy(pinned = s.pinned + (entry.key to version.url)) else s
        }
        start(NowPlaying.Live(entry, version ?: pinnedVersion(entry) ?: entry.best), 0)
    }

    /** Goes back to picking the best version on its own. */
    fun automaticVersion(entry: Library.Entry) {
        repository.update { it.copy(pinned = it.pinned - entry.key) }
        start(NowPlaying.Live(entry, entry.best), 0)
    }

    private fun pinnedVersion(entry: Library.Entry): Channel? =
        repository.settings.value.pinned[entry.key]?.let { url -> entry.versions.find { it.url == url } }

    fun play(file: NowPlaying.File, fromStart: Boolean = false) {
        saveProgress()
        val seen = repository.settings.value.progressOf(file.source, file.kind, file.title, file.episode)
        start(file, if (fromStart || seen == null || !seen.resumable) 0 else seen.position * 1000)
    }

    /** Goes on with another version of the movie or series; null chooses the best that works. */
    fun pickVersion(file: NowPlaying.File, version: Title?) {
        repository.update { it.pickingVersion(file.source, file.kind, file.title, version) }
        restart(resume = true)
    }

    fun playNext() {
        val file = item.value as? NowPlaying.File ?: return
        file.next?.let { play(file.copy(episode = it, version = null), fromStart = false) }
    }

    /** Moves to the next ([step] 1) or previous (-1) channel of the list. */
    fun zap(step: Int) {
        val live = item.value as? NowPlaying.Live ?: return
        if (lineup.size < 2) return
        val at = lineup.indexOfFirst { it.key == live.entry.key }
        tune(lineup[(at + step).mod(lineup.size)])
    }

    val zapList: List<Library.Entry> get() = lineup

    /** Tries again after every attempt failed. */
    fun retry() = restart(resume = true)

    private fun restart(resume: Boolean) {
        val current = item.value ?: return
        val at = state.value.engine.positionMs
        if (!resume) return stop()
        start(current, if (current is NowPlaying.File) at else 0)
    }

    private fun start(what: NowPlaying, startMs: Long) {
        playing?.cancel()
        problem.value = null
        health.value = null
        item.value = what
        playing = scope.launch {
            if (!run(what, startMs)) return@launch
            // Nothing worked. Another server of the same provider might.
            if (what is NowPlaying.Live && repository.checkServers() != null) {
                val moved = repository.currentLibrary?.entry(what.entry.key)
                if (moved != null) {
                    lineup = lineup.mapNotNull { repository.currentLibrary?.entry(it.key) }
                    val again = NowPlaying.Live(moved, pinnedVersion(moved) ?: moved.best)
                    item.value = again
                    if (!run(again, 0)) return@launch
                }
            }
            engine.value?.stop()
            problem.value = when {
                !online() -> "You're offline. Connect to the internet and try again."
                state.value.casting -> "Your Chromecast can't play this one. Stop casting to watch it on this device."
                what is NowPlaying.Live -> "This channel isn't sending a picture right now."
                else -> "This video couldn't be played."
            }
        }
    }

    /** Works through the versions, and the engines for each. Returns true when all of them failed. */
    private suspend fun run(what: NowPlaying, startMs: Long): Boolean {
        val versions = attempts(what).groupBy { it.stream.url }
        val hopper = VersionHopper(versions.keys.toList())
        var position = startMs
        /** The address ExoPlayer just failed on. */
        var refused: String? = null
        var lasting = true
        var url = versions.keys.firstOrNull()
        while (url != null) {
            val current: String = url
            /** Where to go when this version plays, but badly. */
            var better: String? = null
            for (attempt in versions.getValue(current)) {
                when (val now = item.value) {
                    is NowPlaying.Live -> if (attempt.channel != null) item.value = now.copy(version = attempt.channel)
                    is NowPlaying.File -> item.value = now.copy(version = attempt.version)
                    null -> Unit
                }
                if (refused != current) refusal.value = repository.settings.value.exoRefused[current]?.ifEmpty { null }
                val watched = StreamHealth()
                health.value = null
                var drops = 0
                var retried = false
                while (true) {
                    use(attempt.engine)
                    if (!opens(attempt, position)) break
                    val state = attempt.engine.state
                    val started = withTimeoutOrNull(patience(attempt)) {
                        state.first { it.phase == Phase.Playing || it.phase == Phase.Paused || it.phase == Phase.Failed || it.phase == Phase.Ended }
                    }
                    if (started?.phase != Phase.Playing && started?.phase != Phase.Paused) {
                        if (started?.passing == true && !retried) {
                            // Providers often refuse a stream for a moment while they close the one before it.
                            retried = true
                            delay(RETRY_MS)
                            continue
                        }
                        if (attempt.engine === exo) {
                            refused = current
                            refusal.value = started?.error ?: "It took too long to start"
                            lasting = started != null && !started.passing
                        }
                        break
                    }
                    if (attempt.engine === exo) refusal.value = null
                    if (attempt.engine !== vlc || refused != current || lasting) remember(attempt)
                    val since = System.currentTimeMillis()
                    val end = watch(attempt.engine, what, watched) { trouble ->
                        better = betterVersion(hopper, current, trouble)
                        better != null
                    }
                    if (better != null) break
                    if (end == Phase.Ended && what is NowPlaying.File) {
                        saveProgress()
                        return false
                    }
                    // A stream that was fine and dropped is worth reopening before trying another.
                    position = if (what is NowPlaying.File) state.value.positionMs.takeIf { it > 0 } ?: position else 0
                    drops = if (System.currentTimeMillis() - since > STABLE_MS) 0 else drops + 1
                    if (drops > 2) break
                    delay(700L * (drops + 1))
                }
                if (better != null) break
            }
            url = better ?: hopper.leave(current, VersionHopper.FAILED, SystemClock.elapsedRealtime())
        }
        return true
    }

    /** The version to move to when [current] plays badly; null to stay with it. */
    private fun betterVersion(hopper: VersionHopper<String>, current: String, trouble: Float): String? {
        val now = SystemClock.elapsedRealtime()
        if (hopper.resting(now) || !online()) return null
        val better = hopper.leave(current, trouble, now)
        if (better != null || hopper.size > 1) {
            announce(if (hopper.resting(now)) "Every version is struggling. This one did best, and your connection may be the cause." else "That version kept stopping. Trying another one.")
        }
        return better
    }

    private fun announce(text: String) {
        noticeEnds?.cancel()
        notice.value = text
        noticeEnds = scope.launch {
            delay(NOTICE_MS)
            notice.value = null
        }
    }

    /** How long a stream may take to start. Movies come from slower servers, and VLC reads the device's fonts for their subtitles first. */
    private fun patience(attempt: Attempt): Long = when {
        attempt.engine === cast.engine -> CAST_START_TIMEOUT_MS
        attempt.stream.live -> START_TIMEOUT_MS
        else -> if (attempt.engine === exo) FILE_START_TIMEOUT_MS else VLC_FILE_START_TIMEOUT_MS
    }

    /** An engine that breaks while opening is one that can't play this; the next may. */
    private fun opens(attempt: Attempt, position: Long): Boolean = try {
        attempt.engine.open(attempt.stream, position)
        true
    } catch (e: RuntimeException) {
        Log.e("Aurora", "${attempt.engine.name} broke", e)
        false
    } catch (e: LinkageError) {
        Log.e("Aurora", "${attempt.engine.name} broke", e)
        false
    }

    /**
     * Follows a running stream and returns how it stopped. Long stalls count as failing. A channel that
     * plays badly is offered to [leaves] with how bad it is; when that says yes, this ends too.
     */
    private suspend fun watch(engine: Engine, what: NowPlaying, watched: StreamHealth, leaves: (Float) -> Boolean): Phase {
        var stalledFor = 0
        var tick = 0
        var languageSet = what !is NowPlaying.File
        while (true) {
            delay(500)
            val s = engine.state.value
            if (what is NowPlaying.Live) {
                if (s.phase == Phase.Paused) watched.pause() else {
                    val report = watched.observe(SystemClock.elapsedRealtime(), s.phase == Phase.Playing, engine.frames)
                    health.value = report
                    if (report.poor && leaves(report.trouble)) return s.phase
                }
            }
            when (s.phase) {
                Phase.Ended, Phase.Failed -> return s.phase
                Phase.Loading -> if (++stalledFor * 500 > STALL_MS) return Phase.Failed
                else -> stalledFor = 0
            }
            if (!languageSet && engine.tracks.value.any { it.kind == Track.Kind.Audio && it.selected }) {
                languageSet = true
                preferEnglish(engine)
            }
            if (what is NowPlaying.File && ++tick % 20 == 0) saveProgress()
        }
    }

    /** Starts a movie or episode in English, or with English subtitles when it is spoken in another language. */
    private fun preferEnglish(engine: Engine) {
        val (audio, subtitles) = engine.tracks.value.partition { it.kind == Track.Kind.Audio }
        if (audio.first { it.selected }.english != false) return
        val spoken = audio.find { it.english == true }
        if (spoken != null) return engine.select(Track.Kind.Audio, spoken.id)
        if (subtitles.any { it.selected && it.english == true }) return
        val english = subtitles.filter { it.english == true }
        // "Forced" subtitles only cover the odd foreign line.
        (english.find { !it.label.contains("forced", ignoreCase = true) } ?: english.firstOrNull())?.let { engine.select(Track.Kind.Subtitles, it.id) }
    }

    private fun attempts(what: NowPlaying): List<Attempt> {
        val settings = repository.settings.value
        val casting = cast.state.value is CastState.Connected
        fun engines(stream: Stream): List<Engine> = when {
            casting -> listOf(cast.engine)
            settings.engine == EngineChoice.ExoPlayer -> listOf(exo)
            settings.engine == EngineChoice.Vlc -> listOf(vlc)
            stream.url in settings.exoRefused || VLC_SCHEMES.any(stream.url::startsWith) -> listOf(vlc, exo)
            else -> listOf(exo, vlc)
        }
        return when (what) {
            is NowPlaying.Live -> {
                val chosen = what.version
                val manual = settings.pinned[what.entry.key] == chosen.url
                val versions = if (manual) listOf(chosen) else (listOf(chosen) + (what.entry.versions - chosen)).take(MAX_VERSIONS)
                versions.flatMap { v ->
                    val s = Stream(v.url, v.headers, true, what.entry.name, what.entry.section)
                    engines(s).map { Attempt(it, s, v) }
                }
            }
            is NowPlaying.File -> {
                val picked = settings.pickedVersion(what.source, what.kind, what.title)?.takeIf { it in what.versions }
                val versions = if (picked != null) listOf(picked) else what.versions.take(MAX_VERSIONS).ifEmpty { listOf(what.title) }
                versions.flatMap { v ->
                    val url = what.episode?.let { repository.episodeUrl(it.copies[v.id] ?: it) } ?: repository.movieUrl(v)
                    val s = Stream(url, emptyMap(), false, what.title.name, what.subtitle, what.title.poster)
                    engines(s).map { Attempt(it, s, version = v) }
                }
            }
        }
    }

    private fun remember(attempt: Attempt) {
        val settings = repository.settings.value
        if (settings.engine != EngineChoice.Automatic) return
        val url = attempt.stream.url
        val refused = when (attempt.engine) {
            vlc -> settings.exoRefused + (url to refusal.value.orEmpty())
            exo -> settings.exoRefused - url
            else -> return
        }
        if (refused != settings.exoRefused) repository.update { it.copy(exoRefused = refused) }
    }

    private fun use(next: Engine) {
        val old = engine.value
        if (old === next) return
        old?.stop()
        old?.detach()
        engine.value = next
        container?.let(next::attach)
    }

    // Controls -----------------------------------------------------------------------------------

    fun togglePause() {
        val e = engine.value ?: return
        when (e.state.value.phase) {
            Phase.Playing, Phase.Loading -> pause()
            // A paused live stream has fallen behind or been cut off: open it again.
            Phase.Paused -> if (item.value is NowPlaying.Live) restart(resume = true) else e.play()
            Phase.Ended -> item.value?.let { start(it, 0) }
            else -> restart(resume = true)
        }
    }

    fun pause() {
        engine.value?.pause()
        saveProgress()
    }

    fun seekTo(ms: Long) {
        val s = state.value.engine
        if (s.durationMs > 0) engine.value?.seekTo(ms.coerceIn(0, s.durationMs))
    }

    fun seekBy(ms: Long) = seekTo(state.value.engine.positionMs + ms)

    fun select(kind: Track.Kind, id: String?) = engine.value?.select(kind, id)

    /** Plays the current item again after the engine setting changed. */
    fun setEngine(choice: EngineChoice) {
        repository.update { it.copy(engine = choice) }
        if (item.value != null && !state.value.casting) restart(resume = true)
    }

    fun stop() {
        saveProgress()
        playing?.cancel()
        engine.value?.stop()
        item.value = null
        problem.value = null
        health.value = null
    }

    private fun saveProgress() {
        val file = item.value as? NowPlaying.File ?: return
        val s = state.value.engine
        if (s.durationMs <= 0 || s.positionMs <= 0) return
        repository.update {
            it.watchedTitle(
                WatchEntry(
                    file.source, file.kind, file.title.id, file.episode?.id.orEmpty(), file.title.name,
                    if (file.episode != null) file.subtitle else "", file.title.poster, s.positionMs / 1000, s.durationMs / 1000,
                ),
                file.title, file.episode,
            )
        }
    }

    // Picture -----------------------------------------------------------------------------------

    fun attach(host: ViewGroup) {
        if (container === host) return
        engine.value?.detach()
        container = host
        engine.value?.attach(host)
    }

    fun detach(host: ViewGroup) {
        if (container !== host) return
        engine.value?.detach()
        container = null
    }

    private var pausedInBackground = false

    /** The app left the screen. Sound without a picture isn't wanted, but casting goes on. */
    fun onBackground() {
        val s = state.value
        if (s.item == null || s.casting || s.paused || s.problem != null) return
        pausedInBackground = true
        saveProgress()
        playing?.cancel()
        engine.value?.stop()
    }

    fun onForeground() {
        if (!pausedInBackground) return
        pausedInBackground = false
        when (val current = item.value) {
            is NowPlaying.File -> play(current)
            is NowPlaying.Live -> start(current, 0)
            null -> Unit
        }
    }

    private fun online(): Boolean =
        (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).activeNetwork != null

    private companion object {
        const val START_TIMEOUT_MS = 14_000L
        const val FILE_START_TIMEOUT_MS = 20_000L
        const val VLC_FILE_START_TIMEOUT_MS = 45_000L

        /** A Chromecast loads its player page first. */
        const val CAST_START_TIMEOUT_MS = 25_000L
        const val STALL_MS = 15_000
        const val STABLE_MS = 20_000L
        const val RETRY_MS = 1_500L
        const val NOTICE_MS = 5_000L
        const val MAX_VERSIONS = 5

        /** Protocols only VLC speaks. */
        val VLC_SCHEMES = listOf("rtmp", "rtp", "udp", "mms", "srt")
    }
}
