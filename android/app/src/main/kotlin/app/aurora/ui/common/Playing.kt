package app.aurora.ui.common

import android.widget.FrameLayout
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import app.aurora.BuildConfig
import app.aurora.core.Copies
import app.aurora.core.EngineChoice
import app.aurora.core.Settings
import app.aurora.player.NowPlaying
import app.aurora.player.PlayerController
import app.aurora.player.PlayerState

/** Where the video shows. While casting there is none, so it is a plain panel. */
@Composable
fun VideoSurface(player: PlayerController, state: PlayerState) {
    AndroidView(::FrameLayout, Modifier.fillMaxSize(), onRelease = player::detach, update = player::attach)
    if (state.casting) Box(Modifier.fillMaxSize().background(Ink.Panel))
}

fun titleOf(s: PlayerState): String = when (val i = s.item) {
    is NowPlaying.Live -> i.entry.name
    is NowPlaying.File -> i.title.name
    null -> ""
}

fun subtitleOf(s: PlayerState): String = when (val i = s.item) {
    is NowPlaying.Live -> i.entry.section
    is NowPlaying.File -> i.subtitle
    null -> ""
}

/** Something to pick from a list: a name, a second line, whether it is picked, and what picking it does. */
class Pickable(val name: String, val note: String?, val picked: Boolean, val pick: () -> Unit)

/**
 * For the button that opens [versions]; null when there is one version. Movies and series show their
 * quality. Channels don't, because providers often label those wrong.
 */
fun versionLabel(item: NowPlaying?): String? = when (item) {
    is NowPlaying.Live -> if (item.entry.versions.size > 1) "Version" else null
    is NowPlaying.File -> if (item.versions.size > 1) (item.version ?: item.versions.first()).let(Copies::qualityOf) ?: "Version" else null
    null -> null
}

/** The versions of what is on. */
fun versions(player: PlayerController, settings: Settings, item: NowPlaying?): List<Pickable> {
    fun automatic(on: Boolean, pick: () -> Unit) = Pickable("Automatic", "The best one that works", on, pick)
    return when (item) {
        is NowPlaying.Live -> {
            val pinned = settings.pinned[item.entry.key]
            listOf(automatic(pinned == null) { player.automaticVersion(item.entry) }) +
                item.entry.versions.map { v -> Pickable(v.name, v.group, pinned == v.url) { player.tune(item.entry, version = v) } }
        }
        is NowPlaying.File -> {
            val picked = settings.pickedVersion(item.source, item.kind, item.title)
            listOf(automatic(picked == null) { player.pickVersion(item, null) }) +
                item.versions.map { v -> Pickable(v.fullName, v.group.ifEmpty { null }, picked?.id == v.id) { player.pickVersion(item, v) } }
        }
        null -> emptyList()
    }
}

fun describe(choice: EngineChoice): Pair<String, String> = when (choice) {
    EngineChoice.Automatic -> "Automatic" to "Starts with ExoPlayer and switches to VLC when a channel needs it."
    EngineChoice.ExoPlayer -> "ExoPlayer only" to "Fastest, and easiest on the battery."
    EngineChoice.Vlc -> "VLC only" to "Plays the widest range of streams."
}

fun describeLanguage(englishOnly: Boolean): Pair<String, String> =
    if (englishOnly) "English" to "In English, or with English subtitles. Goes by how your provider labels them."
    else "Every language" to "Everything your provider offers."

val ABOUT = "Aurora ${BuildConfig.VERSION_NAME}. Video by ExoPlayer (Apache 2.0), FFmpeg (GPL 3) and libVLC (LGPL 2.1). " +
    "Set in Manrope (SIL Open Font License). Game times from MATCH-FINDER."

@Composable
fun Dot(on: Boolean) {
    Box(Modifier.size(20.dp).border(2.dp, if (on) Ink.Gold else Ink.Text3, CircleShape), Alignment.Center) {
        if (on) Box(Modifier.size(10.dp).background(Ink.Gold, CircleShape))
    }
}
