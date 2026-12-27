package app.aurora.ui.common

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.BuildConfig
import app.aurora.core.Update
import app.aurora.data.UpdateState
import app.aurora.data.Updater

/** On Home when there is a newer version: what is new, and one button. */
@Composable
fun UpdateCard(updater: Updater, modifier: Modifier = Modifier) {
    val state by updater.state.collectAsStateWithLifecycle()
    val update = when (val s = state) {
        is UpdateState.Ready -> s.update
        is UpdateState.Downloading -> s.update
        is UpdateState.Installing -> s.update
        else -> return
    }
    val card = modifier.fillMaxWidth().background(Ink.Raised, Round.L).padding(18.dp)
    if (LocalIsTv.current) {
        Row(card, Arrangement.spacedBy(24.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) { News(update) }
            UpdateAction(updater, state, Modifier.widthIn(max = 260.dp))
        }
    } else {
        Column(card) {
            News(update)
            UpdateAction(updater, state, Modifier.padding(top = 14.dp))
        }
    }
}

@Composable
private fun News(update: Update) {
    Text("Aurora ${update.version} is here", style = Type.Heading)
    for (note in update.notes) Text(note, Modifier.padding(top = 4.dp), style = Type.Small)
}

/** In Settings: the version in use, and a way to look for a newer one. */
@Composable
fun UpdateSettings(updater: Updater, modifier: Modifier = Modifier) {
    val state by updater.state.collectAsStateWithLifecycle()
    Column(modifier) {
        val line = when (val s = state) {
            UpdateState.Latest -> "You have the newest version, ${BuildConfig.VERSION_NAME}."
            is UpdateState.Unreachable -> s.message
            is UpdateState.Ready -> "Aurora ${s.update.version} is here. You have ${BuildConfig.VERSION_NAME}."
            else -> "You have version ${BuildConfig.VERSION_NAME}."
        }
        Text(line, Modifier.padding(bottom = 10.dp), style = Type.Small)
        UpdateAction(updater, state)
    }
}

@Composable
private fun UpdateAction(updater: Updater, state: UpdateState, modifier: Modifier = Modifier) {
    val wide = if (LocalIsTv.current) Modifier else Modifier.fillMaxWidth()
    Column(modifier) {
        when (state) {
            is UpdateState.Ready -> {
                state.problem?.let { Text(it, Modifier.padding(bottom = 10.dp), style = Type.Small, color = Ink.Danger) }
                GoldButton(if (state.problem == null) "Update now" else "Try again", wide, onClick = updater::install)
            }
            is UpdateState.Downloading -> {
                Text("Downloading, ${(state.fraction * 100).toInt()}%", Modifier.padding(bottom = 10.dp), style = Type.Small)
                ProgressLine(state.fraction, wide)
            }
            is UpdateState.Installing -> {
                Text("Android asks you to confirm. Aurora then closes, so open it again.", Modifier.padding(bottom = 10.dp), style = Type.Small)
                QuietButton("Ask again", wide, onClick = updater::install)
            }
            else -> QuietButton(if (state == UpdateState.Checking) "Checking" else "Check for updates", wide, onClick = updater::check)
        }
    }
}
