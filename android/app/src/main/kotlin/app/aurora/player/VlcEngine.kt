package app.aurora.player

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.view.ViewGroup
import app.aurora.core.Frames
import java.util.concurrent.Executors
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.util.VLCVideoLayout

/** libVLC: slower to start, but plays formats Android's own decoders refuse. */
class VlcEngine(private val context: Context) : Engine {
    override val name = "VLC"
    override val state = MutableStateFlow(EngineState())
    override val tracks = MutableStateFlow<List<Track>>(emptyList())

    /** VLC draws the last picture again and again while a stream is dry, so this counts what it decodes. */
    override val frames: Frames?
        get() = media?.stats?.takeIf { it.decodedVideo > 0 }?.let { Frames((it.decodedVideo - it.lostPictures).toLong(), it.lostPictures.toLong()) }

    /** Stopping a stalled stream can block for seconds, so VLC never runs on the main thread. */
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "aurora-vlc").apply { isDaemon = true } }
    private val options = listOf("--network-caching=1500", "--audio-time-stretch")

    // LibVLC adds options of its own to the list it gets, so each one needs a list that can grow.
    private val forFiles by lazy { LibVLC(context, options.toMutableList()) }

    /** VLC reads every font on the device before its first picture. Channels send subtitles as images, so they skip it. */
    private val forChannels by lazy { LibVLC(context, (options + "--text-renderer=none").toMutableList()) }
    private var player: MediaPlayer? = null
    private var media: Media? = null
    private var container: ViewGroup? = null
    private var layout: VLCVideoLayout? = null
    private var startMs = 0L

    private val audio = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(
            AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build(),
        )
        .setOnAudioFocusChangeListener { if (it == AudioManager.AUDIOFOCUS_LOSS || it == AudioManager.AUDIOFOCUS_LOSS_TRANSIENT) pause() }
        .build()

    override fun attach(container: ViewGroup) {
        this.container = container
        player?.let(::show)
    }

    private fun show(p: MediaPlayer) {
        val host = container ?: return
        hide(p)
        val v = VLCVideoLayout(host.context)
        host.addView(v, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        // Otherwise VLC fits the picture to an upright screen, though the phone page gives it a wide frame.
        p.setUseOrientationFromBounds(true)
        p.attachViews(v, null, true, false)
        layout = v
    }

    private fun hide(p: MediaPlayer?) {
        p?.detachViews()
        layout?.let { (it.parent as? ViewGroup)?.removeView(it) }
        layout = null
    }

    override fun detach() {
        hide(player)
        container = null
    }

    override fun open(stream: Stream, startMs: Long) {
        stop()
        this.startMs = startMs
        state.value = EngineState(Phase.Loading, positionMs = startMs)
        audio.requestAudioFocus(focus)
        val vlc = if (stream.live) forChannels else forFiles
        val p = MediaPlayer(vlc)
        player = p
        p.setEventListener { if (player === p) onEvent(p, it) }
        show(p)
        val opened = Media(vlc, Uri.parse(stream.url)).apply {
            setHWDecoderEnabled(true, false)
            for ((k, v) in stream.headers) when (k) {
                "User-Agent" -> addOption(":http-user-agent=$v")
                "Referer" -> addOption(":http-referrer=$v")
            }
            if (startMs > 0) addOption(":start-time=${startMs / 1000}")
        }
        p.media = opened
        media = opened
        worker.execute { if (!p.isReleased) p.play() }
    }

    private fun onEvent(p: MediaPlayer, e: MediaPlayer.Event) {
        when (e.type) {
            MediaPlayer.Event.Vout -> if (e.voutCount > 0) {
                state.update { it.copy(phase = Phase.Playing, height = p.currentVideoTrack?.height ?: 0) }
                readTracks(p)
            }
            MediaPlayer.Event.TimeChanged -> state.update {
                // Time moving with no picture for a while is a radio station.
                val radio = it.phase == Phase.Loading && it.height == 0 && e.timeChanged - startMs > 4_000
                it.copy(positionMs = e.timeChanged, phase = if (radio) Phase.Playing else it.phase)
            }
            MediaPlayer.Event.LengthChanged -> state.update { it.copy(durationMs = e.lengthChanged) }
            MediaPlayer.Event.Buffering -> state.update {
                when {
                    it.height == 0 || it.phase == Phase.Paused -> it
                    e.buffering < 100f -> it.copy(phase = Phase.Loading)
                    else -> it.copy(phase = Phase.Playing)
                }
            }
            MediaPlayer.Event.Playing -> if (state.value.height > 0) state.update { it.copy(phase = Phase.Playing) }
            MediaPlayer.Event.Paused -> state.update { it.copy(phase = Phase.Paused) }
            MediaPlayer.Event.EndReached -> state.update { it.copy(phase = Phase.Ended) }
            MediaPlayer.Event.EncounteredError -> state.update { it.copy(phase = Phase.Failed, error = "VLC couldn't open it") }
            MediaPlayer.Event.ESAdded, MediaPlayer.Event.ESDeleted -> readTracks(p)
        }
    }

    private fun readTracks(p: MediaPlayer) {
        fun list(kind: Track.Kind, all: Array<MediaPlayer.TrackDescription>?, current: Int) =
            all.orEmpty().filter { it.id >= 0 }.map { Track("${it.id}", kind, it.name, it.id == current, language(it.name)) }
        tracks.value = list(Track.Kind.Audio, p.audioTracks, p.audioTrack) + list(Track.Kind.Subtitles, p.spuTracks, p.spuTrack)
    }

    /** VLC only gives a name: "Commentary - [English]", or "Track 1" when the language is unknown. */
    private fun language(name: String): Boolean? = name.substringAfterLast('[', "").ifEmpty { null }?.startsWith("en", ignoreCase = true)

    override fun play() {
        val p = player ?: return
        audio.requestAudioFocus(focus)
        worker.execute { if (!p.isReleased) p.play() }
    }

    override fun pause() {
        val p = player ?: return
        worker.execute { if (!p.isReleased) p.pause() }
    }

    override fun seekTo(ms: Long) {
        player?.time = ms
        state.update { it.copy(positionMs = ms) }
    }

    override fun select(kind: Track.Kind, id: String?) {
        val p = player ?: return
        val track = id?.toInt() ?: -1
        if (kind == Track.Kind.Audio) p.audioTrack = track else p.spuTrack = track
        readTracks(p)
    }

    override fun stop() {
        val p = player ?: return
        val opened = media
        player = null
        media = null
        p.setEventListener(null)
        hide(p)
        audio.abandonAudioFocusRequest(focus)
        worker.execute {
            p.stop()
            p.release()
            opened?.release()
        }
        state.value = EngineState()
        tracks.value = emptyList()
    }
}
