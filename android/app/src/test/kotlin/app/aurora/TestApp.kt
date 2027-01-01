package app.aurora

import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.View
import android.view.ViewGroup
import app.aurora.core.Frames
import app.aurora.core.Net
import app.aurora.player.Engine
import app.aurora.player.EngineState
import app.aurora.player.Phase
import app.aurora.player.Stream
import app.aurora.player.Track
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.decode.BitmapFactoryDecoder
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** The real app with pretend video engines, since tests have no video decoders. */
class TestApp : AuroraApp() {
    val exo = PretendEngine("ExoPlayer")
    val vlc = PretendEngine("VLC")
    override fun exoPlayer(): Engine = exo
    override fun libVlc(): Engine = vlc

    /** Nothing to update to, unless a test says otherwise. */
    public override var updateFeed = "${System.getenv("AURORA_SERVER")}/none.json"

    /** Robolectric has no ImageDecoder. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context).components {
        add(OkHttpNetworkFetcherFactory(callFactory = { Net.client }))
        add(BitmapFactoryDecoder.Factory())
    }.build()
}

class PretendEngine(override val name: String) : Engine {
    /** Streams this engine can't play. */
    var refuses: (String) -> Boolean = { false }
    val opened = ArrayList<String>()
    var breaks = false
    var passing = false
    override var frames: Frames? = null

    /** What a file has to choose from. */
    var offers = listOf(
        Track("1", Track.Kind.Audio, "English", true), Track("2", Track.Kind.Audio, "Portuguese", false),
        Track("3", Track.Kind.Subtitles, "Portuguese", false),
    )
    private var view: View? = null
    override val state = MutableStateFlow(EngineState())
    override val tracks = MutableStateFlow<List<Track>>(emptyList())

    override fun open(stream: Stream, startMs: Long) {
        opened += stream.url
        check(!breaks) { "This engine is broken" }
        if (refuses(stream.url)) {
            state.value = EngineState(Phase.Failed, error = "Refused", passing = passing)
            return
        }
        state.value = EngineState(Phase.Playing, positionMs = startMs, durationMs = if (stream.live) 0 else 6_480_000, height = 1080)
        tracks.value = offers
    }

    /** Runs dry, or goes on. */
    fun stall(on: Boolean) = state.update { it.copy(phase = if (on) Phase.Loading else Phase.Playing) }

    fun finish() = state.update { it.copy(phase = Phase.Ended) }

    override fun play() = state.update { it.copy(phase = Phase.Playing) }
    override fun pause() = state.update { it.copy(phase = Phase.Paused) }
    override fun seekTo(ms: Long) = state.update { it.copy(positionMs = ms) }
    override fun select(kind: Track.Kind, id: String?) = tracks.update { all -> all.map { if (it.kind == kind) it.copy(selected = it.id == id) else it } }

    override fun stop() {
        state.value = EngineState()
        tracks.value = emptyList()
    }

    override fun attach(container: ViewGroup) {
        view = View(container.context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(Color.rgb(20, 90, 60), Color.rgb(70, 150, 80), Color.rgb(30, 60, 90)))
        }.also(container::addView)
    }

    override fun detach() {
        view?.let { (it.parent as? ViewGroup)?.removeView(it) }
        view = null
    }
}
