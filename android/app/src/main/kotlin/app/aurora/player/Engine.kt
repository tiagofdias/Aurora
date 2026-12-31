package app.aurora.player

import android.view.ViewGroup
import app.aurora.core.Frames
import kotlinx.coroutines.flow.StateFlow

/** What an engine opens. */
data class Stream(
    val url: String,
    val headers: Map<String, String>,
    val live: Boolean,
    val title: String,
    val subtitle: String,
    val poster: String = "",
)

enum class Phase { Idle, Loading, Playing, Paused, Ended, Failed }

data class EngineState(
    val phase: Phase = Phase.Idle,
    val positionMs: Long = 0,
    /** 0 when unknown, as for live streams. */
    val durationMs: Long = 0,
    /** Picture height as played, 0 until known. */
    val height: Int = 0,
    val error: String? = null,
    /** The connection failed rather than the video, so another try may work. */
    val passing: Boolean = false,
)

data class Track(
    val id: String,
    val kind: Kind,
    val label: String,
    val selected: Boolean,
    /** Whether it is in English; null when the file doesn't say. */
    val english: Boolean? = null,
) {
    enum class Kind { Audio, Subtitles }
}

/** One of the built-in players. Call it on the main thread. */
interface Engine {
    val name: String
    val state: StateFlow<EngineState>
    val tracks: StateFlow<List<Track>>

    /** Counted since the stream opened; null when this player can't tell, or has no picture to show. */
    val frames: Frames? get() = null

    /** Shows the picture inside [container], filling it without distortion. */
    fun attach(container: ViewGroup)
    fun detach()
    fun open(stream: Stream, startMs: Long)
    fun play()
    fun pause()
    fun seekTo(ms: Long)

    /** Picks an audio or subtitle track; a null [id] turns subtitles off. */
    fun select(kind: Track.Kind, id: String?)
    fun stop()
}
