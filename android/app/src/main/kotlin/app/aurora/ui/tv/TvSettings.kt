package app.aurora.ui.tv

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.AuroraException
import app.aurora.core.EngineChoice
import app.aurora.core.Library
import app.aurora.core.PhoneSetup
import app.aurora.core.PlaylistForm
import app.aurora.data.localAddress
import app.aurora.ui.common.ABOUT
import app.aurora.ui.common.Busy
import app.aurora.ui.common.Dot
import app.aurora.ui.common.Field
import app.aurora.ui.common.Gap
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.Type
import app.aurora.ui.common.UpdateSettings
import app.aurora.ui.common.describe
import app.aurora.ui.common.describeLanguage
import app.aurora.ui.common.tappable
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Adding a playlist: scan the code and type on a phone, or use the remote. */
@Composable
fun TvAddPlaylist(app: AuroraApp, first: Boolean, onDone: () -> Unit) {
    val scope = rememberCoroutineScope()
    var link by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    var typing by remember { mutableStateOf(false) }
    var form by remember { mutableStateOf(PlaylistForm()) }

    fun save(f: PlaylistForm) {
        if (busy) return
        busy = true
        problem = null
        form = f
        scope.launch {
            try {
                app.repository.add(f.title, f.toKind())
                onDone()
            } catch (e: AuroraException) {
                problem = e.message
            } finally {
                busy = false
            }
        }
    }
    DisposableEffect(Unit) {
        var setup: PhoneSetup? = null
        val job: Job = scope.launch {
            val address = localAddress(app) ?: return@launch
            setup = withContext(Dispatchers.IO) {
                runCatching { PhoneSetup(address) { f -> scope.launch { save(f) } } }.getOrNull()
            }
            link = setup?.link
        }
        onDispose {
            job.cancel()
            setup?.let { s -> Thread { s.close() }.start() }
        }
    }

    if (busy) return Busy("Loading ${form.title}")
    Row(Modifier.fillMaxSize().padding(horizontal = 64.dp), Arrangement.spacedBy(56.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(vertical = 40.dp)) {
            Text(if (first) "Welcome to Aurora" else "Add a playlist", style = Type.Display)
            Gap(10.dp)
            problem?.let { Text(it, Modifier.padding(bottom = 14.dp), style = Type.Item, color = Ink.Danger) }
            if (typing) {
                Field(form.server, { form = form.copy(server = it) }, "Server address", placeholder = "http://example.com:8080", type = KeyboardType.Uri)
                Gap(8.dp)
                Field(form.username, { form = form.copy(username = it) }, "Username")
                Gap(8.dp)
                Field(form.password, { form = form.copy(password = it) }, "Password", secret = true)
                Gap(8.dp)
                Field(form.link, { form = form.copy(link = it) }, "Or an M3U link", type = KeyboardType.Uri)
                Gap(16.dp)
                GoldButton("Add playlist") { save(form) }
            } else {
                val how = if (link != null) "Scan the code with your phone's camera and type your playlist there. Your phone needs to be on the same Wi-Fi as this TV."
                else "Connect this TV to Wi-Fi to add your playlist from your phone, or type it here."
                Text(how, style = Type.Body)
                Gap(24.dp)
                QuietButton("Type it with the remote", icon = R.drawable.ic_pencil) { typing = true }
            }
        }
        link?.let { url ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                QrCode(url, Modifier.size(230.dp))
                Gap(12.dp)
                Text(url.removePrefix("http://"), Modifier.width(230.dp), style = Type.Tiny, color = Ink.Text3, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
            }
        }
    }
}

@Composable
private fun QrCode(text: String, modifier: Modifier) {
    val image = remember(text) {
        val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.MARGIN to 0))
        val pixels = IntArray(m.width * m.height) { if (m[it % m.width, it / m.width]) 0xFF0C1322.toInt() else 0xFFFFFFFF.toInt() }
        Bitmap.createBitmap(pixels, m.width, m.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    Box(modifier.background(Color.White, Round.L).padding(18.dp)) {
        Image(image, "QR code that opens the playlist form on your phone", Modifier.fillMaxSize(), filterQuality = FilterQuality.None)
    }
}

@Composable
fun TvSettings(app: AuroraApp, nav: TvNavigator) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<Long?>(null) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(TV_EDGE, 26.dp)) {
        item { Text("Playlists", Modifier.padding(bottom = 8.dp), style = Type.Title) }
        for (s in settings.sources) item(s.id) {
            Row(Modifier.width(620.dp).padding(vertical = 2.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                Choice(s.name, "%,d channels".format(s.channelCount), s.id == settings.activeId, Modifier.weight(1f)) { app.repository.select(s.id) }
                if (removing == s.id) {
                    QuietButton("Remove it", color = Ink.Danger) { app.repository.remove(s.id); removing = null }
                    QuietButton("Keep it") { removing = null }
                } else {
                    if (s.id == settings.activeId) IconAction(R.drawable.ic_refresh, "Refresh ${s.name}", size = 20.dp) { app.repository.refresh() }
                    IconAction(R.drawable.ic_trash, "Remove ${s.name}", size = 20.dp) { removing = s.id }
                }
            }
        }
        item {
            Row(Modifier.padding(vertical = 12.dp), Arrangement.spacedBy(12.dp)) {
                QuietButton("Add a playlist", icon = R.drawable.ic_plus) { nav.open(TvPage.AddPlaylist) }
                QuietButton("Arrange countries", icon = R.drawable.ic_list) { nav.open(TvPage.Countries) }
            }
        }
        item { Text("Movies and series", Modifier.padding(top = 18.dp, bottom = 8.dp), style = Type.Title) }
        for (english in listOf(true, false)) item("english $english") {
            val (name, note) = describeLanguage(english)
            Choice(name, note, settings.englishOnly == english, Modifier.width(620.dp).padding(vertical = 2.dp)) {
                app.repository.update { it.copy(englishOnly = english) }
            }
        }
        item { Text("Video player", Modifier.padding(top = 18.dp, bottom = 8.dp), style = Type.Title) }
        for (choice in EngineChoice.entries) item(choice) {
            val (name, note) = describe(choice)
            Choice(name, note, settings.engine == choice, Modifier.width(620.dp).padding(vertical = 2.dp)) { app.player.setEngine(choice) }
        }
        item { Text("Updates", Modifier.padding(top = 18.dp, bottom = 8.dp), style = Type.Title) }
        item { UpdateSettings(app.updater) }
        item { Text(ABOUT, Modifier.padding(top = 24.dp).width(620.dp), style = Type.Small, color = Ink.Text3) }
    }
}

/** One of several, with the chosen one marked. */
@Composable
fun Choice(title: String, note: String?, on: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    Row(modifier.heightIn(min = 54.dp).tappable(Round.M, rest = Ink.Panel, lift = 1.02f, onClick = onClick).padding(horizontal = 16.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Dot(on)
        Column(Modifier.padding(start = 14.dp)) {
            Text(title, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (!note.isNullOrEmpty()) Text(note, style = Type.Small, color = Ink.Text3, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
fun TvCountries(app: AuroraApp, library: Library) {
    fun save(rows: List<Library.Section>, hidden: Set<String>) = app.repository.setLayout(rows.map { it.key }, hidden)
    val rows = library.sections
    val hidden = rows.filter { it.hidden }.map { it.key }.toSet()
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(TV_EDGE, 26.dp)) {
        item { Text(if (library.byCountry) "Countries" else "Categories", Modifier.padding(bottom = 10.dp), style = Type.Title) }
        itemsIndexed(rows, { _, s -> s.key }) { i, s ->
            Row(Modifier.animateItem().width(560.dp).padding(vertical = 2.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                Column(Modifier.weight(1f).alpha(if (s.hidden) 0.5f else 1f)) {
                    Text(s.name, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("${s.entries.size} channels", style = Type.Tiny, color = Ink.Text3)
                }
                IconAction(if (s.hidden) R.drawable.ic_eye_off else R.drawable.ic_eye, if (s.hidden) "Show ${s.name}" else "Hide ${s.name}", size = 20.dp) {
                    save(rows, if (s.hidden) hidden - s.key else hidden + s.key)
                }
                IconAction(R.drawable.ic_chevron_up, "Move ${s.name} up", size = 20.dp) {
                    if (i > 0) save(rows.toMutableList().apply { add(i - 1, removeAt(i)) }, hidden)
                }
                IconAction(R.drawable.ic_chevron_down, "Move ${s.name} down", size = 20.dp) {
                    if (i < rows.lastIndex) save(rows.toMutableList().apply { add(i + 1, removeAt(i)) }, hidden)
                }
            }
        }
    }
}
