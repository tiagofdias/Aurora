package app.aurora.player

import android.content.Context
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Connects headset buttons, watches, picture-in-picture and TV remotes to the player. */
class RemoteControls(context: Context, scope: CoroutineScope, private val player: PlayerController) {
    private val session = MediaSession(context, "Aurora").apply {
        setCallback(object : MediaSession.Callback() {
            override fun onPlay() { if (player.state.value.paused) player.togglePause() }
            override fun onPause() = player.pause()
            override fun onStop() = player.stop()
            override fun onSkipToNext() = if (player.state.value.live) player.zap(1) else player.playNext()
            override fun onSkipToPrevious() { if (player.state.value.live) player.zap(-1) else player.seekTo(0) }
            override fun onSeekTo(pos: Long) = player.seekTo(pos)
            override fun onFastForward() = player.seekBy(30_000)
            override fun onRewind() = player.seekBy(-10_000)
        })
    }
    private val job = scope.launch { player.state.collect(::show) }

    private fun show(s: PlayerState) {
        session.isActive = s.item != null && !s.casting
        val (title, subtitle) = when (val i = s.item) {
            is NowPlaying.Live -> i.entry.name to i.entry.section
            is NowPlaying.File -> i.title.name to i.subtitle
            null -> return
        }
        session.setMetadata(
            MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, subtitle)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, if (s.live) -1 else s.engine.durationMs)
                .build(),
        )
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_STOP or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (!s.live) actions = actions or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or PlaybackState.ACTION_REWIND
        val code = when (s.engine.phase) {
            Phase.Playing -> PlaybackState.STATE_PLAYING
            Phase.Loading -> PlaybackState.STATE_BUFFERING
            Phase.Paused -> PlaybackState.STATE_PAUSED
            else -> PlaybackState.STATE_STOPPED
        }
        session.setPlaybackState(
            PlaybackState.Builder().setActions(actions)
                .setState(code, s.engine.positionMs, if (s.engine.phase == Phase.Playing) 1f else 0f).build(),
        )
    }

    fun release() {
        job.cancel()
        session.release()
    }
}
