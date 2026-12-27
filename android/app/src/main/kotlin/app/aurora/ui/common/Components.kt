package app.aurora.ui.common

import androidx.annotation.DrawableRes
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalContext
import app.aurora.R
import app.aurora.aurora
import app.aurora.core.Library
import coil3.compose.AsyncImage

@Composable
fun Ic(@DrawableRes id: Int, label: String? = null, modifier: Modifier = Modifier, size: Dp = 24.dp, tint: Color = Ink.Text) =
    Icon(painterResource(id), label, modifier.size(size), tint)

/** Remembers which item of a TV page had the focus, to go back to it. */
class FocusMemory {
    var last: FocusRequester? = null
}

val LocalFocusMemory = staticCompositionLocalOf<FocusMemory?> { null }

/** Lets a [FocusMemory] send the focus back here. */
@Composable
private fun Modifier.remembered(): Modifier {
    val memory = LocalFocusMemory.current ?: return this
    val here = remember { FocusRequester() }
    return focusRequester(here).onFocusChanged { if (it.isFocused) memory.last = here }
}

/**
 * Makes something pressable by finger or by remote. On TV the focused item lifts slightly and gets a
 * gold ring; [rest] and [focused] are its backgrounds.
 */
@OptIn(ExperimentalFoundationApi::class)
fun Modifier.tappable(
    shape: Shape = Round.M,
    rest: Color = Color.Transparent,
    focused: Color = Ink.Hover,
    lift: Float = 1.03f,
    role: Role = Role.Button,
    onLongClick: (() -> Unit)? = null,
    onClick: () -> Unit,
): Modifier = composed {
    val tv = LocalIsTv.current
    val source = remember { MutableInteractionSource() }
    val hasFocus by source.collectIsFocusedAsState()
    val scale by animateFloatAsState(if (tv && hasFocus) lift else 1f, label = "lift")
    graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(shape)
        .background(if (hasFocus) focused else rest)
        .then(if (hasFocus) Modifier.border(2.dp, Ink.Gold, shape) else Modifier)
        .remembered()
        .combinedClickable(source, if (tv) null else ripple(color = Ink.Text), role = role, onLongClick = onLongClick, onClick = onClick)
}

@Composable
fun IconAction(@DrawableRes icon: Int, label: String, modifier: Modifier = Modifier, tint: Color = Ink.Text, size: Dp = 24.dp, onClick: () -> Unit) {
    Box(modifier.size(48.dp).tappable(CircleShape, onClick = onClick), Alignment.Center) { Ic(icon, label, size = size, tint = tint) }
}

@Composable
fun GoldButton(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, busy: Boolean = false, onClick: () -> Unit) {
    val tv = LocalIsTv.current
    Row(
        modifier.heightIn(min = 48.dp).tappable(Round.M, rest = Ink.Gold, focused = if (tv) Color.White else Ink.Gold) { if (!busy) onClick() }
            .padding(horizontal = 20.dp, vertical = 12.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        if (busy) CircularProgressIndicator(Modifier.size(18.dp), Ink.GoldInk, 2.dp) else icon?.let { Ic(it, size = 18.dp, tint = Ink.GoldInk) }
        Text(text, style = Type.Label, color = Ink.GoldInk, maxLines = 1)
    }
}

@Composable
fun QuietButton(text: String, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, color: Color = Ink.Text, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 48.dp).tappable(Round.M, rest = Ink.Raised, onClick = onClick).padding(horizontal = 18.dp, vertical = 12.dp),
        Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally), Alignment.CenterVertically,
    ) {
        icon?.let { Ic(it, size = 18.dp, tint = color) }
        Text(text, style = Type.Label, color = color, maxLines = 1)
    }
}

@Composable
fun Chip(text: String, selected: Boolean, modifier: Modifier = Modifier, @DrawableRes icon: Int? = null, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 40.dp).tappable(Round.Full, rest = if (selected) Ink.Gold else Ink.Raised, focused = if (selected) Ink.Gold else Ink.Hover, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp),
        Arrangement.spacedBy(6.dp), Alignment.CenterVertically,
    ) {
        val color = if (selected) Ink.GoldInk else Ink.Text
        icon?.let { Ic(it, size = 16.dp, tint = color) }
        Text(text, style = Type.Label, color = color, maxLines = 1)
    }
}

@Composable
fun SectionHeader(title: String, modifier: Modifier = Modifier, action: String? = null, onAction: () -> Unit = {}) {
    Row(modifier.fillMaxWidth().heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, Modifier.weight(1f).semantics { heading() }, style = Type.Heading, maxLines = 1)
        if (action != null) {
            Box(Modifier.heightIn(min = 44.dp).tappable(Round.S, onClick = onAction).padding(horizontal = 10.dp), Alignment.Center) {
                Text(action, style = Type.Label, color = Ink.Gold)
            }
        }
    }
}

/** A thin gold line: how far into a programme, movie or episode. */
@Composable
fun ProgressLine(fraction: Float, modifier: Modifier = Modifier, height: Dp = 3.dp, track: Color = Ink.Line, fill: Color = Ink.Gold) {
    Box(modifier.height(height).clip(Round.Full).background(track)) {
        Box(Modifier.fillMaxHeight().fillMaxWidth(fraction.coerceIn(0f, 1f)).background(fill))
    }
}

/** What to do when a screen has nothing to show. */
@Composable
fun EmptyState(@DrawableRes icon: Int, title: String, body: String, modifier: Modifier = Modifier, action: @Composable () -> Unit = {}) {
    Column(modifier.fillMaxSize().padding(32.dp), Arrangement.Center, Alignment.CenterHorizontally) {
        Ic(icon, size = 36.dp, tint = Ink.Gold)
        Spacer(Modifier.height(18.dp))
        Text(title, style = Type.Title, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(body, Modifier.widthIn(max = 420.dp), style = Type.Body, textAlign = TextAlign.Center)
        Spacer(Modifier.height(24.dp))
        action()
    }
}

@Composable
fun Busy(text: String, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize(), Arrangement.Center, Alignment.CenterHorizontally) {
        CircularProgressIndicator(Modifier.size(32.dp), Ink.Gold, 3.dp)
        Spacer(Modifier.height(16.dp))
        Text(text, style = Type.Body)
    }
}

/** A movie or series poster with its name under it. */
@Composable
fun PosterCard(name: String, detail: String, poster: String, progress: Float?, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Column(modifier.tappable(Round.M, focused = Ink.Raised, lift = 1.05f, onClick = onClick).padding(if (LocalIsTv.current) 6.dp else 0.dp)) {
        PosterImage(name, poster, Modifier.fillMaxWidth().aspectRatio(2f / 3f), progress)
        Text(name, Modifier.padding(top = 8.dp), style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(detail, Modifier.padding(bottom = 2.dp), style = Type.Tiny, color = Ink.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

@Composable
fun PosterImage(name: String, url: String, modifier: Modifier = Modifier, progress: Float? = null) {
    val posters = LocalContext.current.aurora.repository.posters
    Box(modifier.clip(Round.M).background(Ink.Raised)) {
        // Shows through until the poster is in.
        Text(name, Modifier.align(Alignment.Center).padding(10.dp), style = Type.Small, textAlign = TextAlign.Center, maxLines = 4, overflow = TextOverflow.Ellipsis)
        if (url.isNotEmpty()) AsyncImage(
            url, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop,
            onSuccess = { posters.loaded(url, it.result.image.width) }, onError = { posters.failed(url, it.result.throwable) },
        )
        if (progress != null && progress > 0f) {
            ProgressLine(progress, Modifier.align(Alignment.BottomCenter).padding(8.dp).fillMaxWidth(), 4.dp, Color(0x99000000))
        }
    }
}

/** A channel as a small card: name, country, and whether it is a favorite. */
@Composable
fun ChannelTile(entry: Library.Entry, favorite: Boolean, playing: Boolean, modifier: Modifier = Modifier, onLongClick: (() -> Unit)? = null, onClick: () -> Unit) {
    Row(
        modifier.heightIn(min = 60.dp).tappable(Round.M, rest = Ink.Panel, onLongClick = onLongClick, onClick = onClick)
            .border(1.dp, if (playing) Ink.Gold else Ink.Line, Round.M).padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(entry.name, style = Type.Label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            val note = if (playing) "Playing now" else entry.section
            Text(note, style = Type.Tiny, color = if (playing) Ink.Gold else Ink.Text3, maxLines = 1)
        }
        if (favorite) Ic(R.drawable.ic_star_fill, "Favorite", Modifier.padding(start = 6.dp), 14.dp, Ink.Gold)
    }
}

@Composable
fun Field(
    value: String,
    onValue: (String) -> Unit,
    label: String,
    modifier: Modifier = Modifier,
    placeholder: String = "",
    type: KeyboardType = KeyboardType.Text,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value, onValue, modifier.fillMaxWidth(),
        label = { Text(label, fontFamily = Manrope) },
        placeholder = { Text(placeholder, style = Type.Body, color = Ink.Text3) },
        textStyle = Type.Item, singleLine = true, shape = Round.M,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = if (secret) KeyboardType.Password else type),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Ink.Panel, unfocusedContainerColor = Ink.Panel, unfocusedBorderColor = Ink.Line,
            unfocusedLabelColor = Ink.Text2,
        ),
    )
}

@Composable
fun SearchField(value: String, onValue: (String) -> Unit, placeholder: String, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value, onValue, modifier.fillMaxWidth(), textStyle = Type.Item, singleLine = true, shape = Round.Full,
        placeholder = { Text(placeholder, style = Type.Body, color = Ink.Text3, maxLines = 1) },
        leadingIcon = { Ic(R.drawable.ic_search, size = 20.dp, tint = Ink.Text2) },
        trailingIcon = if (value.isEmpty()) null else ({ IconAction(R.drawable.ic_close, "Clear", size = 18.dp) { onValue("") } }),
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false),
        colors = OutlinedTextFieldDefaults.colors(
            focusedContainerColor = Ink.Raised, unfocusedContainerColor = Ink.Raised, unfocusedBorderColor = Color.Transparent,
        ),
    )
}

/** Red dot for what is on air right now. */
@Composable
fun LiveDot(modifier: Modifier = Modifier) =
    Box(modifier.size(8.dp).background(Ink.Live, CircleShape).semantics { contentDescription = "Live" })

@Composable
fun Gap(size: Dp) = Spacer(Modifier.size(size))
