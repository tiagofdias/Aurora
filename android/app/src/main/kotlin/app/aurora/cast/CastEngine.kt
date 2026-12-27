package app.aurora.cast

import android.content.Context
import android.net.Uri
import android.view.ViewGroup
import app.aurora.core.Relay
import app.aurora.data.localAddress
import app.aurora.player.Engine
import app.aurora.player.EngineState
import app.aurora.player.Phase
import app.aurora.player.Stream
import app.aurora.player.Track
import com.google.android.gms.cast.HlsSegmentFormat
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.MediaTrack
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Plays on a Chromecast. The stream goes through this phone's [Relay]. */
class CastEngine(private val context: Context, private val scope: CoroutineScope, private val session: () -> CastSession?) : Engine {
    override val name = "Chromecast"
    override val state = MutableStateFlow(EngineState())
    override val tracks = MutableStateFlow<List<Track>>(emptyList())

    private val relay = Relay()
    private var client: RemoteMediaClient? = null
    private var loading: Job? = null
    private var closing: Job? = null

    private val statusCallback = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() = read()
        override fun onMetadataUpdated() = read()
    }
    private val progress = RemoteMediaClient.ProgressListener { position, duration ->
        state.update { it.copy(positionMs = position, durationMs = if (client?.isLiveStream == true) 0 else duration.coerceAtLeast(0)) }
    }

    fun bind(s: CastSession) {
        unbind()
        client = s.remoteMediaClient?.also {
            it.registerCallback(statusCallback)
            it.addProgressListener(progress, 1000)
        }
    }

    fun unbind() {
        client?.unregisterCallback(statusCallback)
        client?.removeProgressListener(progress)
        client = null
        stopRelay()
    }

    private fun stopRelay() {
        loading?.cancel()
        closing = scope.launch(Dispatchers.IO) { relay.close() }
        RelayService.stop(context)
    }

    override fun open(stream: Stream, startMs: Long) {
        loading?.cancel()
        state.value = EngineState(Phase.Loading, positionMs = startMs)
        tracks.value = emptyList()
        val remote = client ?: session()?.also(::bind)?.remoteMediaClient ?: return fail("not connected")
        val url = castable(stream)
        loading = scope.launch {
            closing?.join()
            val address = localAddress(context) ?: return@launch fail("no local network")
            RelayService.start(context, stream.title, session()?.castDevice?.friendlyName ?: "Chromecast")
            val link = withContext(Dispatchers.IO) { runCatching { relay.publish(url, stream.headers, address) }.getOrNull() }
                ?: return@launch fail("relay")
            val metadata = MediaMetadata(if (stream.live) MediaMetadata.MEDIA_TYPE_GENERIC else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
                putString(MediaMetadata.KEY_TITLE, stream.title)
                putString(MediaMetadata.KEY_SUBTITLE, stream.subtitle)
                if (stream.poster.isNotEmpty()) addImage(WebImage(Uri.parse(stream.poster)))
            }
            val type = Relay.contentType(url)
            val info = MediaInfo.Builder(link)
                .setStreamType(if (stream.live) MediaInfo.STREAM_TYPE_LIVE else MediaInfo.STREAM_TYPE_BUFFERED)
                .setContentType(type)
                .setMetadata(metadata)
                .apply { if (type == Relay.HLS) setHlsSegmentFormat(HlsSegmentFormat.TS) }
                .build()
            val request = MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true)
            if (!stream.live && startMs > 0) request.setCurrentTime(startMs)
            remote.load(request.build()).setResultCallback { r -> if (!r.status.isSuccess && !r.status.isCanceled) fail("load ${r.status.statusCode}") }
        }
    }

    private fun fail(why: String) = state.update { it.copy(phase = Phase.Failed, error = why) }

    /** Chromecasts don't play bare .ts streams. Xtream servers offer the same channel as HLS. */
    private fun castable(s: Stream): String =
        if (s.live && "/live/" in s.url && s.url.endsWith(".ts")) s.url.removeSuffix(".ts") + ".m3u8" else s.url

    private fun read() {
        val c = client ?: return
        val phase = when (c.playerState) {
            MediaStatus.PLAYER_STATE_PLAYING -> Phase.Playing
            MediaStatus.PLAYER_STATE_PAUSED -> Phase.Paused
            MediaStatus.PLAYER_STATE_BUFFERING, MediaStatus.PLAYER_STATE_LOADING -> Phase.Loading
            MediaStatus.PLAYER_STATE_IDLE -> when (c.idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> Phase.Ended
                MediaStatus.IDLE_REASON_ERROR -> Phase.Failed
                else -> return
            }
            else -> return
        }
        state.update { it.copy(phase = phase) }
        val active = c.mediaStatus?.activeTrackIds?.toSet().orEmpty()
        tracks.value = c.mediaInfo?.mediaTracks.orEmpty().mapNotNull { t ->
            val kind = when (t.type) {
                MediaTrack.TYPE_AUDIO -> Track.Kind.Audio
                MediaTrack.TYPE_TEXT -> Track.Kind.Subtitles
                else -> return@mapNotNull null
            }
            Track("${t.id}", kind, t.name ?: t.languageLocale?.displayLanguage ?: "Track ${t.id}", t.id in active, t.languageLocale?.language?.takeIf { it.isNotEmpty() }?.let { it == "en" })
        }
    }

    override fun play() { client?.play() }
    override fun pause() { client?.pause() }
    override fun seekTo(ms: Long) { client?.seek(MediaSeekOptions.Builder().setPosition(ms).build()) }

    override fun select(kind: Track.Kind, id: String?) {
        val kept = tracks.value.filter { it.selected && it.kind != kind }.map { it.id.toLong() }
        client?.setActiveMediaTracks((kept + listOfNotNull(id?.toLong())).toLongArray())
    }

    override fun stop() {
        client?.stop()
        stopRelay()
        state.value = EngineState()
        tracks.value = emptyList()
    }

    // The picture is on the TV.
    override fun attach(container: ViewGroup) = Unit
    override fun detach() = Unit
}
