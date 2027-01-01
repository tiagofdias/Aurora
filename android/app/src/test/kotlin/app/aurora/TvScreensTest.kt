package app.aurora

import android.app.UiModeManager
import android.content.res.Configuration
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.test.platform.app.InstrumentationRegistry
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import org.junit.Before
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@Config(qualifiers = "w960dp-h540dp-land-television-xhdpi")
class TvScreensTest : ScreenTest() {
    @Before fun onTv() {
        shadowOf(app.getSystemService(UiModeManager::class.java)).currentModeType = Configuration.UI_MODE_TYPE_TELEVISION
        InstrumentationRegistry.getInstrumentation().setInTouchMode(false)
    }

    private fun waitFocus(text: String) = try {
        waitFor(isFocused() and (hasText(text) or hasAnyDescendant(hasText(text))))
    } catch (e: Throwable) {
        val on = ui.onAllNodes(isFocused()).fetchSemanticsNodes().map { it.config.getOrNull(SemanticsProperties.Text) }
        shot("tv-remote-failed")
        throw AssertionError("wanted focus on $text, have $on", e)
    }

    @Test fun updates() {
        app.updateFeed = "${System.getenv("AURORA_SERVER")}/update/update.json"
        launch()
        waitFor("Aurora 9.9 is here")
        waitFocus("SPORT TV 1")
        press(Key.DirectionDown)
        waitFocus("Update now")
        shot("tv-update")
    }

    @Test fun remote() {
        launch()
        waitFor("Good ")
        waitFocus("SPORT TV 1")
        shot("tv-remote-home")
        press(Key.DirectionDown)
        waitFocus("Arsenal")
        press(Key.DirectionRight)
        waitFocus("Benfica")
        press(Key.DirectionDown)
        press(Key.DirectionUp)
        waitFocus("Benfica")
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        waitFocus("Home")
        press(Key.DirectionRight)
        waitFocus("Arsenal")
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { app.exo.opened.isNotEmpty() }
        back()
        waitFocus("Benfica")
        press(Key.DirectionLeft)
        press(Key.DirectionLeft)
        waitFocus("Home")
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        waitFocus("Portugal")
        press(Key.DirectionDown)
        waitFocus("United Kingdom")
        waitFor("BBC ONE")
        press(Key.DirectionRight)
        waitFocus("BBC ONE")
        press(Key.DirectionDown)
        shot("tv-remote-live")
        // Back at the countries, the one in view is still selected.
        press(Key.DirectionLeft)
        waitFocus("United Kingdom")
        press(Key.DirectionRight)
        waitFocus("BBC TWO")
        watch()
    }

    @Test fun movie() {
        launch()
        waitFocus("SPORT TV 1")
        tap("Movies")
        waitFocus("All categories")
        press(Key.DirectionDown)
        waitFocus("The Salt Road")
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        waitFocus("Night Ferry")
        press(Key.DirectionCenter)
        waitFocus("Resume")
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { app.exo.opened.isNotEmpty() }
        assertEquals(2400_000, app.exo.state.value.positionMs)
        press(Key.DirectionRight)
        assertEquals(2430_000, app.exo.state.value.positionMs)
        press(Key.DirectionCenter)
        waitFocus("Pause")
        shot("tv-player-movie", 400)
        back()
        back()
        waitFocus("Resume")
        back()
        waitFocus("Night Ferry")
    }

    private fun watch() {
        press(Key.DirectionCenter)
        ui.waitUntil(5000) { app.exo.opened.isNotEmpty() }
        waitFor("Stable")
        shot("tv-player-banner", 300)
        press(Key.DirectionUp)
        waitFor("BBC ONE")
        press(Key.DirectionDown)
        press(Key.DirectionLeft)
        waitFocus("BBC TWO")
        shot("tv-player-channels", 400)
        press(Key.DirectionDown)
        press(Key.DirectionCenter)
        press(Key.DirectionCenter)
        waitFocus("Pause")
        shot("tv-player-controls", 400)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        press(Key.DirectionRight)
        press(Key.DirectionCenter)
        waitFocus("Automatic")
        shot("tv-player-versions", 400)
        back()
        back()
        waitFocus("BBC TWO")
        assertNull(app.player.state.value.item)
    }

    @Test fun welcome() {
        launch(playlist = false)
        waitFor("Welcome")
        shot("tv-welcome")
    }

    @Test fun browse() {
        launch()
        waitFor("Good ")
        shot("tv-home")
        tap("Live TV")
        waitFor("RTP 1")
        shot("tv-live")
        tap("Movies")
        waitFor("The Salt Road")
        shot("tv-movies")
        tap("All categories")
        waitFor("Documentary")
        shot("tv-categories", 500)
        tap("Drama")
        waitFor("Harbour Lights")
        tap("Series")
        tap("Tideline")
        waitFor("Arrivals")
        shot("tv-series")
    }

    @Test fun manage() {
        launch()
        waitFor("Good ")
        tap("Settings")
        waitFor("Video player")
        waitFor("Every language")
        shot("tv-settings")
        tap("Arrange countries")
        waitFor("Portugal")
        shot("tv-countries")
    }
}
