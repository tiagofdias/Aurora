package app.aurora

import app.aurora.core.EngineChoice
import app.aurora.core.Frames
import app.aurora.core.HealthReport
import app.aurora.core.Kind
import app.aurora.core.Title
import app.aurora.data.LibraryState
import app.aurora.player.NowPlaying
import app.aurora.player.Phase
import app.aurora.player.Track
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch
import org.robolectric.Shadows.shadowOf

/** Which stream, engine and language get played. */
class PlaybackTest : ScreenTest() {
    private fun until(what: String, seconds: Int = 8, done: () -> Boolean) {
        repeat(seconds * 20) {
            shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(50))
            if (done()) return
            Thread.sleep(50)
        }
        error("never happened: $what, opened ${app.exo.opened} ${app.vlc.opened}, ${app.repository.library.value}")
    }

    private fun open(key: String) {
        launch()
        until("library") { app.repository.library.value is LibraryState.Ready }
        app.player.tune(app.repository.currentLibrary!!.entry(key)!!)
    }

    @Test fun `VLC takes over and is remembered`() {
        app.exo.refuses = { true }
        open("PT:sic")
        until("VLC plays") { app.player.state.value.run { engineName == "VLC" && engine.phase == Phase.Playing } }
        assertEquals(app.exo.opened, app.vlc.opened)
        assertEquals("Refused", app.player.state.value.refusal)
        app.player.stop()
        app.player.tune(app.repository.currentLibrary!!.entry("PT:sic")!!)
        until("VLC again") { app.vlc.opened.size == 2 }
        until("still says why") { app.player.state.value.refusal != null }
        assertEquals(1, app.exo.opened.size)
    }

    @Test fun `a bad moment is tried again, and VLC isn't remembered for it`() {
        app.exo.passing = true
        app.exo.refuses = { app.exo.opened.size == 1 }
        open("PT:sic")
        until("plays") { app.player.state.value.engine.phase == Phase.Playing }
        assertEquals(2, app.exo.opened.size)
        assertEquals(null, app.player.state.value.refusal)
        app.exo.refuses = { true }
        app.player.tune(app.repository.currentLibrary!!.entry("PT:sic")!!)
        until("VLC plays") { app.player.state.value.run { engineName == "VLC" && engine.phase == Phase.Playing } }
        assertEquals(emptyMap(), app.repository.settings.value.exoRefused)
    }

    @Test fun `an engine that breaks doesn't take the app down`() {
        app.exo.breaks = true
        open("PT:sic")
        until("VLC plays") { app.player.state.value.run { engineName == "VLC" && engine.phase == Phase.Playing } }
        app.vlc.breaks = true
        app.player.tune(app.repository.currentLibrary!!.entry("PT:sic")!!)
        until("gives up", 30) { app.player.state.value.problem != null }
    }

    @Test fun `another version of the channel takes over`() {
        app.exo.refuses = { app.exo.opened.size == 1 }
        app.vlc.refuses = { true }
        open("PT:sic")
        until("plays") { app.player.state.value.engine.phase == Phase.Playing }
        assertEquals(2, app.exo.opened.distinct().size)
        app.exo.finish()
        until("a dropped stream reopens") { app.exo.opened.size == 3 }
        assertEquals(app.exo.opened[1], app.exo.opened[2])
    }

    private fun play(seconds: Double) = shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis((seconds * 1000).toLong()))

    /** The channel plays, but stops for two seconds every five. */
    private fun stumble(times: Int) = repeat(times) {
        app.exo.stall(true)
        play(2.0)
        app.exo.stall(false)
        play(3.0)
    }

    private val version get() = (app.player.state.value.item as NowPlaying.Live).version

    @Test fun `a channel that keeps stopping moves to another version, and settles when all do`() {
        open("PT:sic")
        until("plays") { app.player.state.value.health?.level == HealthReport.Level.Stable }
        val versions = app.repository.currentLibrary!!.entry("PT:sic")!!.versions
        stumble(2)
        assertEquals(HealthReport.Level.Unstable, app.player.state.value.health?.level)
        assertEquals(versions[0], version)
        stumble(1)
        assertEquals(versions[1], version)
        assertNotNull(app.player.state.value.notice)
        play(6.0)
        assertEquals(null, app.player.state.value.notice)
        app.exo.stall(true)
        play(10.0)
        assertEquals(versions[2], version)
        app.exo.stall(true)
        play(10.0)
        // The first one stumbled least.
        assertEquals(versions[0], version)
        assertTrue("struggling" in app.player.state.value.notice!!)
        val opened = app.exo.opened.size
        stumble(6)
        assertEquals(opened, app.exo.opened.size)
        assertEquals(emptyMap(), app.repository.settings.value.exoRefused)
    }

    @Test fun `a frozen picture moves on too`() {
        app.exo.frames = Frames(0, 0)
        open("PT:sic")
        until("plays") { app.player.state.value.health != null }
        app.exo.frames = Frames(100, 0)
        play(14.0)
        assertEquals(app.repository.currentLibrary!!.entry("PT:sic")!!.versions[1], version)
    }

    @Test fun `a version picked by hand stays`() {
        launch()
        until("library") { app.repository.library.value is LibraryState.Ready }
        val sic = app.repository.currentLibrary!!.entry("PT:sic")!!
        app.player.tune(sic, version = sic.versions[1])
        until("plays") { app.player.state.value.health != null }
        stumble(6)
        assertEquals(sic.versions[1], version)
        assertEquals(1, app.exo.opened.size)
        assertEquals(null, app.player.state.value.notice)
    }

    @Test fun `gives up with a reason, and a chosen engine is respected`() {
        app.exo.refuses = { true }
        app.vlc.refuses = { true }
        launch()
        until("library") { app.repository.library.value is LibraryState.Ready }
        app.player.setEngine(EngineChoice.ExoPlayer)
        app.player.tune(app.repository.currentLibrary!!.entry("PT:sic")!!)
        until("gives up", 30) { app.player.state.value.problem != null }
        assertNotNull(app.player.state.value.item)
        assertTrue(app.vlc.opened.isEmpty())
        assertEquals(3, app.exo.opened.distinct().size)
    }

    @Test fun `another version of a movie takes over, and a picked one is kept`() {
        lateinit var movie: Title
        launch()
        until("library") { app.repository.library.value is LibraryState.Ready }
        val loading = MainScope().launch { movie = app.repository.catalogue(Kind.Movies).titles.single { it.copies.size == 2 } }
        until("movies") { loading.isCompleted }
        assertEquals(listOf(690L, 500), movie.copies.map { it.id })
        app.exo.refuses = { "/690." in it }
        app.vlc.refuses = { true }
        app.player.play(NowPlaying.File(1, Kind.Movies, movie))
        until("plays") { app.player.state.value.engine.phase == Phase.Playing }
        assertTrue("/500." in app.exo.opened.last())
        fun file() = app.player.state.value.item as NowPlaying.File
        assertEquals(500, file().version?.id)
        app.exo.refuses = { false }
        app.player.pickVersion(file(), movie.copies[1])
        until("plays the picked one") { app.exo.opened.size == 3 }
        app.player.stop()
        app.player.play(NowPlaying.File(1, Kind.Movies, movie))
        until("plays it again") { app.exo.opened.size == 4 }
        assertTrue(app.exo.opened.takeLast(2).all { "/500." in it })
    }

    @Test fun `a series has the episodes of all its versions`() {
        launch()
        until("library") { app.repository.library.value is LibraryState.Ready }
        var ids = emptyList<String>()
        val loading = MainScope().launch {
            ids = app.repository.seriesInfo(app.repository.catalogue(Kind.Series).titles.single { it.copies.size == 2 }).episodes.map { "${it.season}x${it.number} ${it.copies.keys}" }
        }
        until("episodes") { loading.isCompleted }
        assertEquals(12, ids.size)
        assertEquals(listOf("1x1 [700]", "2x1 [790, 700]"), listOf(ids[0], ids[6]))
    }

    @Test fun `a foreign movie starts with English subtitles`() {
        fun track(id: String, kind: Track.Kind, english: Boolean, on: Boolean = false, label: String = "Track $id") = Track(id, kind, label, on, english)
        val foreign = listOf(
            track("1", Track.Kind.Audio, false, on = true), track("2", Track.Kind.Subtitles, false),
            track("3", Track.Kind.Subtitles, true, label = "English (Forced)"), track("4", Track.Kind.Subtitles, true),
        )
        fun playing() = app.exo.tracks.value.filter { it.selected }.map { it.id }
        launch()
        until("library") { app.repository.library.value is LibraryState.Ready }
        val file = NowPlaying.File(1, Kind.Movies, Title(502, "Night Ferry"))
        app.exo.offers = foreign
        app.player.play(file)
        until("subtitles") { playing() == listOf("1", "4") }
        app.exo.offers = foreign + track("5", Track.Kind.Audio, true)
        app.player.play(file)
        until("English sound") { playing() == listOf("5") }
    }
}
