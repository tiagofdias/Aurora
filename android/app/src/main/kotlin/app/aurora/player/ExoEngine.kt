package app.aurora.player

import android.content.Context
import android.graphics.Color
import android.view.ViewGroup
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.ui.PlayerView
import app.aurora.core.Frames
import app.aurora.core.Net
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** ExoPlayer: hardware decoding, light on battery, with FFmpeg for sound the device can't decode. */
@OptIn(UnstableApi::class)
class ExoEngine(private val context: Context, private val scope: CoroutineScope) : Engine, Player.Listener {
    override val name = "ExoPlayer"
    override val state = MutableStateFlow(EngineState())
    override val tracks = MutableStateFlow<List<Track>>(emptyList())

    override val frames: Frames?
        get() {
            val counters = player?.takeIf { view != null && it.videoFormat != null }?.videoDecoderCounters ?: return null
            counters.ensureUpdated()
            return Frames(counters.renderedOutputBufferCount.toLong(), counters.droppedBufferCount.toLong())
        }

    private val http = Net.client.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(12, TimeUnit.SECONDS).build()
    private var player: ExoPlayer? = null
    private var view: PlayerView? = null
    private var ticker: Job? = null
    private var stream: Stream? = null
    /** Why the stream couldn't be read as a plain file, before trying it as HLS. */
    private var unreadable: String? = null

    private fun player(): ExoPlayer = player ?: ExoPlayer.Builder(context)
        .setRenderersFactory(
            DefaultRenderersFactory(context)
                .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
                .setEnableDecoderFallback(true),
        )
        .setLoadControl(DefaultLoadControl.Builder().setBufferDurationsMs(15_000, 40_000, 900, 2_500).build())
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(C.USAGE_MEDIA).setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(),
            true,
        )
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .build()
        .also {
            it.addListener(this)
            player = it
            view?.player = it
        }

    override fun attach(container: ViewGroup) {
        val v = view ?: PlayerView(container.context).apply {
            useController = false
            isFocusable = false
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            setShutterBackgroundColor(Color.BLACK)
            setBackgroundColor(Color.BLACK)
        }.also { view = it }
        (v.parent as? ViewGroup)?.removeView(v)
        container.addView(v, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        v.player = player
    }

    override fun detach() {
        view?.let { v ->
            v.player = null
            (v.parent as? ViewGroup)?.removeView(v)
        }
        view = null
    }

    override fun open(stream: Stream, startMs: Long) {
        this.stream = stream
        unreadable = null
        load(stream, startMs, asHls = false)
    }

    private fun load(stream: Stream, startMs: Long, asHls: Boolean) {
        val source = OkHttpDataSource.Factory(http)
            .setUserAgent(stream.headers["User-Agent"] ?: Net.USER_AGENT)
            .setDefaultRequestProperties(stream.headers - "User-Agent")
        val extractors = DefaultExtractorsFactory().setTsExtractorFlags(
            DefaultTsPayloadReaderFactory.FLAG_ALLOW_NON_IDR_KEYFRAMES or DefaultTsPayloadReaderFactory.FLAG_DETECT_ACCESS_UNITS,
        )
        val item = MediaItem.Builder().setUri(stream.url)
        if (asHls) item.setMimeType(MimeTypes.APPLICATION_M3U8)
        state.value = EngineState(Phase.Loading, positionMs = startMs)
        tracks.value = emptyList()
        player().run {
            trackSelectionParameters = trackSelectionParameters.buildUpon().clearOverrides().build()
            setMediaSource(
                DefaultMediaSourceFactory(DefaultDataSource.Factory(context, source), extractors).createMediaSource(item.build()),
                if (startMs > 0) startMs else C.TIME_UNSET,
            )
            playWhenReady = true
            prepare()
        }
        ticker?.cancel()
        ticker = scope.launch {
            while (true) {
                player?.let { p -> state.update { it.copy(positionMs = p.currentPosition.coerceAtLeast(0), durationMs = duration(p)) } }
                delay(500)
            }
        }
    }

    private fun duration(p: Player) = if (p.isCurrentMediaItemLive || p.duration == C.TIME_UNSET) 0 else p.duration

    override fun play() {
        player?.run { if (playbackState == Player.STATE_ENDED) seekTo(0); play() }
    }

    override fun pause() {
        player?.pause()
    }

    override fun seekTo(ms: Long) {
        player?.seekTo(ms)
        state.update { it.copy(positionMs = ms) }
    }

    override fun select(kind: Track.Kind, id: String?) {
        val p = player ?: return
        val type = if (kind == Track.Kind.Audio) C.TRACK_TYPE_AUDIO else C.TRACK_TYPE_TEXT
        val params = p.trackSelectionParameters.buildUpon().clearOverridesOfType(type).setTrackTypeDisabled(type, id == null)
        if (id != null) {
            val (group, track) = id.split(':').map(String::toInt)
            p.currentTracks.groups.getOrNull(group)?.let {
                params.setOverrideForType(TrackSelectionOverride(it.mediaTrackGroup, track))
            }
        }
        p.trackSelectionParameters = params.build()
    }

    override fun stop() {
        ticker?.cancel()
        stream = null
        // Releasing frees the decoder, which the other engine or a second app may need.
        player?.release()
        player = null
        view?.player = null
        state.value = EngineState()
        tracks.value = emptyList()
    }

    override fun onEvents(player: Player, events: Player.Events) {
        val phase = when {
            player.playerError != null -> return
            player.playbackState == Player.STATE_ENDED -> Phase.Ended
            player.playbackState == Player.STATE_BUFFERING -> Phase.Loading
            player.playbackState == Player.STATE_READY -> if (player.playWhenReady) Phase.Playing else Phase.Paused
            else -> return
        }
        state.update { it.copy(phase = phase) }
    }

    override fun onVideoSizeChanged(videoSize: VideoSize) = state.update { it.copy(height = videoSize.height) }

    override fun onPlayerError(error: PlaybackException) {
        val s = stream ?: return
        // Links without an extension are often HLS playlists.
        val reason = describe(error)
        val garbled = error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
        if (garbled && unreadable == null && ".m3u8" !in s.url && ".mpd" !in s.url) {
            unreadable = reason
            load(s, 0, asHls = true)
            return
        }
        state.update { it.copy(phase = Phase.Failed, error = unreadable ?: reason, passing = unreadable == null && error.errorCode in IO_ERRORS) }
    }

    private companion object {
        /** Every ERROR_CODE_IO_ of [PlaybackException]. */
        val IO_ERRORS = 2000..2999
    }

    /** Says what went wrong without the stream's address, which holds the playlist's password. */
    private fun describe(error: PlaybackException): String {
        val status = generateSequence(error.cause) { it.cause }.filterIsInstance<HttpDataSource.InvalidResponseCodeException>().firstOrNull()?.responseCode
        val format = (error as? ExoPlaybackException)?.rendererFormat?.let { f ->
            listOfNotNull(f.sampleMimeType, f.codecs, "${f.width}x${f.height}".takeIf { f.width > 0 }).joinToString(" ")
        }
        return listOfNotNull(error.errorCodeName.removePrefix("ERROR_CODE_"), status?.let { "server answered $it" }, format).joinToString(", ")
    }

    override fun onTracksChanged(tracks: Tracks) {
        this.tracks.value = tracks.groups.flatMapIndexed { g, group ->
            val kind = when (group.type) {
                C.TRACK_TYPE_AUDIO -> Track.Kind.Audio
                C.TRACK_TYPE_TEXT -> Track.Kind.Subtitles
                else -> return@flatMapIndexed emptyList()
            }
            (0 until group.length).filter { group.isTrackSupported(it) }.map { i ->
                val f = group.getTrackFormat(i)
                val language = f.language?.let { Locale.forLanguageTag(it).displayLanguage }
                val label = listOfNotNull(f.label, language).distinct().joinToString(", ").ifEmpty { "Track ${g + i + 1}" }
                Track("$g:$i", kind, label, group.isTrackSelected(i), f.language?.let { it.startsWith("en") })
            }
        }
    }
}
