package app.aurora.ui.common

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.core.Copies
import app.aurora.core.Details
import app.aurora.core.Episode
import app.aurora.core.Kind
import app.aurora.core.SeriesInfo
import app.aurora.core.Settings
import app.aurora.core.Title
import app.aurora.core.WatchEntry
import app.aurora.player.NowPlaying
import java.util.Locale

fun progress(settings: Settings, kind: Kind, t: Title): Float? =
    settings.lastSeen(kind, t)?.fraction

/** Everything a title's page shows, for the phone and the TV. */
class TitleModel(val kind: Kind, val title: Title, val info: SeriesInfo?, val details: Details, val settings: Settings) {
    private val source = settings.activeId ?: 0
    private val lastSeen = settings.lastSeen(kind, title)

    /** The episode to go on with: the one in progress, or the one after the last finished. */
    val upNext: Episode? = info?.episodes?.let { all ->
        val i = all.indexOfFirst { e -> lastSeen != null && e.isListedAs(lastSeen.episode) }
        if (i < 0) all.firstOrNull() else if (lastSeen?.finished == true) all.getOrNull(i + 1) ?: all[i] else all[i]
    }

    fun seen(e: Episode?): WatchEntry? = settings.progressOf(source, kind, title, e)
    fun file(e: Episode?) = NowPlaying.File(source, kind, title, e, info?.episodes.orEmpty())

    val resumable: Boolean = seen(upNext)?.resumable == true
    val playLabel: String = when {
        kind == Kind.Movies -> if (resumable) "Resume" else "Play"
        upNext == null -> "Play"
        else -> "${if (resumable) "Resume" else "Play"} S${upNext.season} E${upNext.number}"
    }
    val facts: String = listOfNotNull(
        (details.year.takeIf { it > 0 } ?: title.year.takeIf { it > 0 })?.toString(),
        minutes(details.durationSecs).ifEmpty { null },
        Copies.qualityOf(title.versions.first()),
        info?.episodes?.map { it.season }?.distinct()?.size?.takeIf { it > 0 }?.let { if (it == 1) "1 season" else "$it seasons" },
        (details.rating.takeIf { it > 0 } ?: title.rating.takeIf { it > 0 })?.let { "★ %.1f".format(Locale.US, it) },
    ).joinToString("   ")
}

@Composable
fun rememberTitle(app: AuroraApp, kind: Kind, title: Title): Pair<TitleModel, String?> {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val load = rememberLoad(title.id, kind) {
        if (kind == Kind.Movies) SeriesInfo(app.repository.movieDetails(title), emptyList()) else app.repository.seriesInfo(title)
    }
    val info = load.valueOrNull()
    val note = when (val s = load.state) {
        Load.Busy -> if (kind == Kind.Series) "Loading episodes" else null
        is Load.Failed -> if (kind == Kind.Series) s.message else null
        is Load.Done -> if (kind == Kind.Series && s.value.episodes.isEmpty()) "Your provider lists no episodes for this series." else null
    }
    val model = remember(info, settings) { TitleModel(kind, title, info.takeIf { kind == Kind.Series }, info?.details ?: Details(), settings) }
    return model to note
}
