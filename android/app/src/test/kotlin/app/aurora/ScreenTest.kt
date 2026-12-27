package app.aurora

import androidx.compose.ui.input.key.Key
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.pressKey
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import app.aurora.core.Kind
import app.aurora.core.Settings
import app.aurora.core.Source
import app.aurora.core.SourceKind
import app.aurora.core.WatchEntry
import com.github.takahirom.roborazzi.captureRoboImage
import java.io.File
import java.time.Instant
import java.time.temporal.ChronoUnit
import kotlinx.serialization.json.Json
import org.junit.Assume
import org.junit.Before
import org.junit.Rule
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Walks the real app against a playlist server and saves a picture of each screen. Set AURORA_SERVER
 * to an Xtream server that accepts u / pw; without it these are skipped.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], application = TestApp::class)
@OptIn(ExperimentalTestApi::class)
abstract class ScreenTest {
    @get:Rule val ui = createEmptyComposeRule()
    protected val app: TestApp by lazy { ApplicationProvider.getApplicationContext() }
    private val server = System.getenv("AURORA_SERVER")

    @Before fun needsServer() = Assume.assumeNotNull(server)

    private lateinit var activity: ActivityScenario<MainActivity>

    protected fun back() {
        activity.onActivity { it.onBackPressedDispatcher.onBackPressed() }
        ui.waitForIdle()
    }

    protected fun launch(playlist: Boolean = true) {
        if (playlist) {
            val source = Source(1, "Home", SourceKind.Xtream(server, "u", "pw"))
            val settings = Settings(
                sources = listOf(source), activeId = 1,
                favorites = listOf("PT:sic", "PT:rtp1", "PT:sporttv1"), recent = listOf("PT:sporttv1", "PT:sic", "PT:tvi", "GB:bbcone"),
                watch = listOf(WatchEntry(1, Kind.Movies, 502, name = "Night Ferry", poster = "$server/art/m2.jpg", position = 2400, duration = 6480)),
            )
            app.filesDir.mkdirs()
            File(app.filesDir, "settings.json").writeText(Json { encodeDefaults = true }.encodeToString(Settings.serializer(), settings))
        }
        File(app.filesDir, "games.json").writeText(games())
        activity = ActivityScenario.launch(MainActivity::class.java)
    }

    private fun games(): String {
        val now = Instant.now().truncatedTo(ChronoUnit.HOURS)
        fun game(home: String, away: String, competition: String, hours: Long, vararg channels: String) =
            """{"home_team":"$home","away_team":"$away","kickoff_time":"${now.plusSeconds(hours * 3600)}","kickoff_verified":true,
            "classification_verified":true,"channels":[${channels.joinToString { "\"$it\"" }}],"competition":"$competition","sport":"Futebol"}"""
        val list = listOf(
            game("Benfica", "Braga", "Liga Portugal", 0, "SPORT TV 1"), game("Arsenal", "Everton", "Premier League", -1, "DAZN 1"),
            game("Porto", "Famalicão", "Liga Portugal", 3, "SPORT TV 2"), game("Lakers", "Celtics", "NBA", 26, "SPORT TV 5"),
            game("Sporting", "Vitória SC", "Taça de Portugal", 28, "RTP 1"),
        )
        return """{"groups":[{"matches":[${list.joinToString()}]}]}"""
    }

    protected fun press(key: Key) {
        ui.onAllNodes(isRoot()).onLast().performKeyInput { pressKey(key) }
        ui.waitForIdle()
    }

    protected fun waitFor(what: SemanticsMatcher) = ui.waitUntil(8_000) { ui.onAllNodes(what).fetchSemanticsNodes().isNotEmpty() }
    protected fun waitFor(text: String) = waitFor(hasText(text, substring = true) or hasContentDescription(text, substring = true))

    protected fun tap(text: String, last: Boolean = false) {
        waitFor(text)
        val nodes = ui.onAllNodes(hasText(text) or hasContentDescription(text))
        (if (last) nodes.onLast() else nodes.onFirst()).performClick()
    }

    /** Gives posters and the guide a moment, then saves what is on screen. */
    protected fun shot(name: String, settle: Long = 900) {
        val until = System.currentTimeMillis() + settle
        try { ui.waitUntil(settle + 2000) { System.currentTimeMillis() > until } } catch (_: ComposeTimeoutException) { }
        ui.onAllNodes(isRoot()).onLast().captureRoboImage("build/screens/$name.png")
    }
}
