package app.aurora

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.performTextInput
import kotlin.test.Test
import org.robolectric.annotation.Config

@Config(qualifiers = "w411dp-h891dp-420dpi")
class PhoneScreensTest : ScreenTest() {
    @Test fun welcome() {
        launch(playlist = false)
        waitFor("Aurora")
        shot("phone-welcome")
    }

    @Test fun browse() {
        launch()
        waitFor("Good ")
        shot("phone-home")
        tap("Live TV")
        waitFor("RTP 1")
        shot("phone-live")
        tap("Portugal")
        tap("Spain")
        waitFor("LA 1")
        tap("Movies")
        waitFor("The Salt Road")
        shot("phone-movies")
        tap("Night Ferry")
        waitFor("captain")
        shot("phone-movie")
        tap("Series", last = true)
        tap("Tideline")
        waitFor("Arrivals")
        shot("phone-series")
    }

    /** The server also offers movies in French and Korean, and new ones without a working poster. */
    @Test fun `home shows posters, and movies are in English`() {
        fun gone(name: String) = ui.onAllNodes(hasText(name, substring = true)).assertCountEquals(0)
        launch()
        waitFor("Good ")
        ui.waitUntil(8_000) {
            runCatching { ui.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("New movies")) }.isSuccess
        }
        waitFor("The Salt Road")
        listOf("No Poster", "Broken Poster", "Nuit Blanche").forEach(::gone)
        shot("phone-home-movies")
        tap("Movies", last = true)
        waitFor("Seoul Winter")
        shot("phone-movies-clean")
        // An English movie in a French category shows, the category doesn't.
        ui.onAllNodes(hasText("Le Phare")).assertCountEquals(1)
        listOf("No Poster", "Broken Poster", "Nuit Blanche", "Films", "NF - ").forEach(::gone)
        app.repository.update { it.copy(englishOnly = false) }
        waitFor("Nuit Blanche")
    }

    @Test fun `movies sort, and categories hide`() {
        launch()
        waitFor("Good ")
        tap("Movies")
        waitFor("The Salt Road")
        tap("Recently added")
        shot("phone-sort", 600)
        tap("Best rated")
        waitFor("Lisbon After Rain")
        ui.onNodeWithText("Lisbon After Rain", useUnmergedTree = false).assertIsDisplayed()
        shot("phone-movies-rated", 600)
        tap("All categories")
        waitFor("KOREAN [ENG SUB]")
        shot("phone-categories", 600)
        tap("Hide KOREAN [ENG SUB]")
        waitFor("Show KOREAN [ENG SUB]")
        tap("Drama")
        waitFor("Harbour Lights")
        ui.onAllNodes(hasText("The Salt Road")).assertCountEquals(0)
        ui.onAllNodes(hasText("Seoul Winter")).assertCountEquals(0)
    }

    @Test fun `a movie listed twice shows once, with its versions in the player`() {
        launch()
        waitFor("Good ")
        tap("Movies", last = true)
        waitFor("The Salt Road")
        ui.onAllNodes(hasText("The Salt Road", substring = true)).assertCountEquals(1)
        tap("The Salt Road")
        waitFor("captain")
        shot("phone-movie-4k")
        tap("Play")
        waitFor("4K")
        tap("4K")
        waitFor("The best one that works")
        shot("phone-versions")
    }

    @Test fun `the player says why ExoPlayer isn't playing`() {
        app.exo.refuses = { true }
        launch()
        waitFor("Good ")
        tap("Movies", last = true)
        tap("The Salt Road")
        waitFor("captain")
        tap("Play")
        waitFor("VLC")
        tap("VLC")
        waitFor("ExoPlayer couldn't play this")
        shot("phone-refusal")
    }

    @Test fun updates() {
        app.updateFeed = "${System.getenv("AURORA_SERVER")}/update/update.json"
        launch()
        waitFor("Aurora 9.9 is here")
        shot("phone-update")
        tap("Update now")
        // The server's file doesn't match what it promised, so it isn't installed.
        waitFor("didn't arrive whole")
        tap("Settings")
        ui.onAllNodes(hasScrollToNodeAction()).onFirst().performScrollToNode(hasText("Updates"))
        waitFor("You have ")
        shot("phone-updates-settings", 400)
    }

    @Test fun watch() {
        launch()
        waitFor("Good ")
        tap("Live TV")
        tap("SIC")
        ui.waitUntil(5000) { app.exo.opened.isNotEmpty() }
        waitFor("Stable")
        shot("phone-player")
        app.exo.stall(true)
        waitFor("Stopped")
        shot("phone-player-stopped")
        app.exo.stall(false)
        tap("Movies", last = true)
        back()
        shot("phone-mini")
    }

    @Test fun manage() {
        launch()
        waitFor("Good ")
        tap("Search")
        ui.onNode(hasSetTextAction()).performTextInput("sport")
        waitFor("SPORT TV")
        shot("phone-search")
        back()
        tap("Settings")
        waitFor("Video player")
        shot("phone-settings")
        back()
        tap("Live TV")
        tap("Arrange countries")
        waitFor("Portugal")
        shot("phone-countries")
    }
}
