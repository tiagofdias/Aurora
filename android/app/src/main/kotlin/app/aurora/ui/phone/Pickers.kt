package app.aurora.ui.phone

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.aurora.R
import app.aurora.core.TitleSort
import app.aurora.core.foldAccents
import app.aurora.ui.common.Dot
import app.aurora.ui.common.Ic
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.Round
import app.aurora.ui.common.SearchField
import app.aurora.ui.common.SectionHeader
import app.aurora.ui.common.Type
import app.aurora.ui.common.describe
import app.aurora.ui.common.tappable

/** Shows what is chosen and opens the list to choose from. */
@Composable
fun PickerButton(text: String, modifier: Modifier = Modifier, on: Boolean = false, onClick: () -> Unit) {
    val color = if (on) Ink.GoldInk else Ink.Text
    Row(
        modifier.heightIn(min = 46.dp).tappable(Round.Full, rest = if (on) Ink.Gold else Ink.Raised, onClick = onClick).padding(start = 18.dp, end = 12.dp),
        Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        Text(text, Modifier.weight(1f, fill = false), style = Type.Label, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Ic(R.drawable.ic_chevron_down, size = 18.dp, tint = color)
    }
}

/** One line of a [PickerSheet]. */
class Pick(val key: String?, val name: String, val count: Int? = null)

/**
 * A long list to choose from, with a search box. With [onHide] each line can be hidden, and [hidden]
 * ones wait at the end to be brought back.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PickerSheet(
    title: String, picks: List<Pick>, chosen: String?, onClose: () -> Unit,
    hidden: List<Pick> = emptyList(), onHide: ((String) -> Unit)? = null, onPick: (String?) -> Unit,
) {
    var query by remember { mutableStateOf("") }
    fun List<Pick>.found() = filter { foldAccents(query.trim()) in foldAccents(it.name) }
    val list = rememberLazyListState((picks.indexOfFirst { it.key == chosen } - 3).coerceAtLeast(0))
    ModalBottomSheet(onClose, sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true), containerColor = Ink.Panel) {
        Column(Modifier.fillMaxHeight(0.88f)) {
            Text(title, Modifier.padding(start = EDGE, end = EDGE, bottom = 10.dp), style = Type.Heading)
            if (picks.size + hidden.size > 10) {
                SearchField(query, { query = it }, "Find in ${picks.size + hidden.size}", Modifier.padding(start = EDGE, end = EDGE, bottom = 8.dp))
            }
            val shown = picks.found()
            val away = hidden.found()
            LazyColumn(Modifier.fillMaxWidth(), list, PaddingValues(bottom = 28.dp)) {
                items(shown) { p -> PickRow(p, p.key == chosen, false, onHide) { onPick(p.key) } }
                if (away.isNotEmpty()) item { SectionHeader("Hidden", Modifier.padding(start = EDGE, end = EDGE, top = 14.dp)) }
                items(away) { p -> PickRow(p, false, true, onHide) { p.key?.let { onHide?.invoke(it) } } }
                if (shown.isEmpty() && away.isEmpty()) item { Text("Nothing called “${query.trim()}”.", Modifier.padding(EDGE), style = Type.Body) }
            }
        }
    }
}

@Composable
private fun PickRow(p: Pick, on: Boolean, hidden: Boolean, onHide: ((String) -> Unit)?, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 54.dp)
            .tappable(Round.M, rest = if (on) Ink.Raised else Ink.Panel, onClick = onClick).padding(start = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            p.name, Modifier.weight(1f).alpha(if (hidden) 0.55f else 1f).padding(vertical = 8.dp), style = Type.Item,
            color = if (on) Ink.Gold else Ink.Text, maxLines = 2, overflow = TextOverflow.Ellipsis,
        )
        p.count?.let { Text("%,d".format(it), Modifier.padding(horizontal = 12.dp), style = Type.Small, color = Ink.Text3) }
        if (onHide != null && p.key != null) {
            val label = if (hidden) "Show ${p.name}" else "Hide ${p.name}"
            IconAction(if (hidden) R.drawable.ic_eye_off else R.drawable.ic_eye, label, tint = Ink.Text3, size = 20.dp) { onHide(p.key) }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SortSheet(chosen: TitleSort, onClose: () -> Unit, onPick: (TitleSort) -> Unit) {
    ModalBottomSheet(onClose, containerColor = Ink.Panel) {
        Text("Sort by", Modifier.padding(start = EDGE, end = EDGE, bottom = 8.dp), style = Type.Heading)
        for (sort in TitleSort.entries) {
            val (name, note) = describe(sort)
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).tappable(Round.M, rest = Ink.Panel) { onPick(sort) }.padding(12.dp),
                Arrangement.spacedBy(14.dp), Alignment.CenterVertically,
            ) {
                Dot(chosen == sort)
                Column {
                    Text(name, style = Type.Item)
                    Text(note, style = Type.Small, color = Ink.Text3)
                }
            }
        }
        Text("", Modifier.padding(bottom = 16.dp))
    }
}
