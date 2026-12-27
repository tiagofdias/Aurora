package app.aurora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aurora.R
import app.aurora.core.Game
import app.aurora.core.Library
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay

/** A game with the channels showing it, matched to the playlist. */
class GameOnTv(val game: Game, val channels: List<Pair<String, Library.Entry?>>, val onNow: Boolean, val day: String, val time: String) {
    val watch: Library.Entry? get() = channels.firstNotNullOfOrNull { it.second }
}

private val clock = DateTimeFormatter.ofPattern("HH:mm")

fun hourOf(unix: Long): String = Instant.ofEpochSecond(unix).atZone(ZoneId.systemDefault()).format(clock)

/** The current time, updated every half minute. */
@Composable
fun rememberNow(): Instant {
    val now by produceState(Instant.now()) {
        while (true) {
            delay(30_000)
            value = Instant.now()
        }
    }
    return now
}

@Composable
fun rememberGames(games: List<Game>, library: Library?): List<GameOnTv> {
    val now = rememberNow()
    val found = remember(library) { HashMap<String, Library.Entry?>() }
    return remember(games, library, now) {
        val today = LocalDate.now()
        games.filter { it.relevant(now) }.map { g ->
            val start = g.start.atZone(ZoneId.systemDefault())
            GameOnTv(
                g, g.channels.map { c -> c to found.getOrPut(c) { library?.channelNamed(c, Game.COUNTRY) } },
                g.onNow(now), Game.dayLabel(start.toLocalDate(), today), start.format(clock),
            )
        }
    }
}

/** Two teams set like a scoreboard, with when and where to watch. Pressing it tunes in. */
@Composable
fun GameCard(g: GameOnTv, modifier: Modifier = Modifier, onWatch: (Library.Entry) -> Unit) {
    val watch = g.watch
    val content = Modifier.padding(16.dp)
    val shell = modifier.alpha(if (watch == null) 0.7f else 1f)
        .tappable(Round.L, rest = Ink.Panel) { watch?.let(onWatch) }
        .border(1.dp, if (g.onNow) Ink.Live.copy(alpha = 0.7f) else Ink.Line, Round.L)
    Column(shell.then(content)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            if (g.onNow) {
                LiveDot(Modifier.padding(end = 0.dp))
                Text("On now", Modifier.padding(start = 7.dp), style = Type.Label, color = Ink.Live)
            } else {
                Text("${g.day} ${g.time}", style = Type.Label, color = Ink.Gold, maxLines = 1)
            }
            Text(
                g.game.competition, Modifier.weight(1f).padding(start = 12.dp), style = Type.Tiny, color = Ink.Text3,
                maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = androidx.compose.ui.text.style.TextAlign.End,
            )
        }
        Spacer(Modifier.height(12.dp))
        Text(g.game.home, style = Type.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(g.game.away, style = Type.Heading, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(14.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for ((name, entry) in g.channels.take(2)) ChannelBadge(name, entry != null)
        }
    }
}

@Composable
fun ChannelBadge(name: String, available: Boolean) {
    val shell = if (available) Modifier.background(Ink.GoldSoft, Round.Full) else Modifier.border(1.dp, Ink.Line, Round.Full)
    Row(shell.padding(horizontal = 11.dp, vertical = 6.dp), Arrangement.spacedBy(5.dp), Alignment.CenterVertically) {
        if (available) Ic(R.drawable.ic_play, size = 11.dp, tint = Ink.Gold)
        Text(name, style = Type.Tiny, color = if (available) Ink.Gold else Ink.Text3, maxLines = 1)
    }
}
