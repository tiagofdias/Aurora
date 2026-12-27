package app.aurora.ui.phone

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.aurora.AuroraApp
import app.aurora.R
import app.aurora.core.AuroraException
import app.aurora.core.EngineChoice
import app.aurora.core.Library
import app.aurora.core.PlaylistForm
import app.aurora.core.Source
import app.aurora.core.SourceKind
import app.aurora.core.hostOf
import app.aurora.core.normalizeServer
import app.aurora.core.originOf
import app.aurora.ui.common.ABOUT
import app.aurora.ui.common.Chip
import app.aurora.ui.common.Dot
import app.aurora.ui.common.Field
import app.aurora.ui.common.Gap
import app.aurora.ui.common.GoldButton
import app.aurora.ui.common.Ic
import app.aurora.ui.common.IconAction
import app.aurora.ui.common.Ink
import app.aurora.ui.common.QuietButton
import app.aurora.ui.common.Round
import app.aurora.ui.common.SectionHeader
import app.aurora.ui.common.Type
import app.aurora.ui.common.UpdateSettings
import app.aurora.ui.common.describe
import app.aurora.ui.common.describeLanguage
import app.aurora.ui.common.tappable
import kotlinx.coroutines.launch

/** The first screen: what Aurora is, and the form that gets it going. */
@Composable
fun Welcome(app: AuroraApp) {
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(EDGE)) {
        Gap(28.dp)
        Box(Modifier.size(64.dp).background(Ink.Gold, Round.L), Alignment.Center) { Ic(R.drawable.ic_tv, size = 34.dp, tint = Ink.GoldInk) }
        Gap(24.dp)
        Text("Welcome to Aurora", style = Type.Display)
        Gap(8.dp)
        Text("Add the playlist your TV provider gave you. Aurora sorts its channels by country and shows each one once.", style = Type.Body)
        Gap(28.dp)
        PlaylistFields(app, null) {}
    }
}

@Composable
fun PlaylistPage(app: AuroraApp, id: Long?, onDone: () -> Unit) {
    val source = remember(id) { app.repository.settings.value.sources.find { it.id == id } }
    Column(Modifier.fillMaxSize().imePadding()) {
        BackHeader(if (source == null) "Add a playlist" else "Edit playlist", onDone)
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = EDGE)) {
            PlaylistFields(app, source, onDone)
            if (source?.origin != null) Servers(app, source.id)
            Gap(END_SPACE)
        }
    }
}

@Composable
private fun ColumnScope.PlaylistFields(app: AuroraApp, source: Source?, onDone: () -> Unit) {
    val xtream = source?.kind as? SourceKind.Xtream
    val link = (source?.kind as? SourceKind.M3u)?.location
    var byLink by rememberSaveable { mutableStateOf(link != null) }
    var form by remember {
        mutableStateOf(PlaylistForm(source?.name.orEmpty(), xtream?.server.orEmpty(), xtream?.username.orEmpty(), xtream?.password.orEmpty(), link.orEmpty()))
    }
    var file by remember { mutableStateOf<Uri?>(null) }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { if (it != null) file = it }

    fun save() {
        busy = true
        problem = null
        scope.launch {
            try {
                val chosen = file
                val typed = if (byLink) form.copy(server = "") else form.copy(link = "")
                if (byLink && chosen != null) {
                    app.repository.add(form.name.ifBlank { "My playlist" }, SourceKind.M3u(app.repository.importFile(chosen)), source?.id)
                } else {
                    val kind = typed.toKind()
                    app.repository.add(typed.title, kind, source?.id)
                }
                onDone()
            } catch (e: AuroraException) {
                problem = e.message
            } finally {
                busy = false
            }
        }
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Chip("Login", !byLink) { byLink = false }
        Chip("M3U link or file", byLink) { byLink = true }
    }
    Gap(18.dp)
    Field(form.name, { form = form.copy(name = it) }, "Name (optional)")
    Gap(12.dp)
    if (byLink) {
        if (file == null) {
            Field(form.link, { form = form.copy(link = it) }, "Playlist link", placeholder = "https://", type = KeyboardType.Uri)
            Gap(12.dp)
            QuietButton("Choose a file instead", Modifier.fillMaxWidth(), R.drawable.ic_folder) { pick.launch(arrayOf("*/*")) }
        } else {
            Row(Modifier.fillMaxWidth().background(Ink.Panel, Round.M).padding(start = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(file?.lastPathSegment?.substringAfterLast('/').orEmpty(), Modifier.weight(1f), style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
                IconAction(R.drawable.ic_close, "Use a link instead", size = 18.dp) { file = null }
            }
        }
    } else {
        Field(form.server, { form = form.copy(server = it) }, "Server address", placeholder = "http://example.com:8080", type = KeyboardType.Uri)
        Gap(12.dp)
        Field(form.username, { form = form.copy(username = it) }, "Username")
        Gap(12.dp)
        Field(form.password, { form = form.copy(password = it) }, "Password", secret = true)
    }
    problem?.let { Text(it, Modifier.padding(top = 14.dp), style = Type.Body, color = Ink.Danger) }
    Gap(20.dp)
    GoldButton(if (busy) "Checking the playlist" else if (source == null) "Add playlist" else "Save", Modifier.fillMaxWidth(), busy = busy) { save() }
}

/** Other addresses of the same provider, tried when the one in use stops answering. */
@Composable
private fun Servers(app: AuroraApp, id: Long) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    val source = settings.sources.find { it.id == id } ?: return
    var typed by rememberSaveable { mutableStateOf("") }
    var problem by remember { mutableStateOf<String?>(null) }
    SectionHeader("Backup servers", Modifier.padding(top = 24.dp))
    Text("If your provider gave you more than one address, add the others. Aurora switches to one that works when a server goes down.", style = Type.Small)
    Gap(12.dp)
    for (o in source.origins) {
        val health = source.health[o]
        Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(hostOf(o), style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
                val status = when {
                    health == null -> null
                    health.ok -> "Working, answers in ${health.ms} ms"
                    else -> "Not answering"
                }
                val text = listOfNotNull(if (o == source.origin) "In use" else null, status).joinToString(". ")
                if (text.isNotEmpty()) Text(text, style = Type.Tiny, color = if (health?.ok == false) Ink.Danger else Ink.Text3)
            }
            if (o != source.origin) IconAction(R.drawable.ic_trash, "Remove ${hostOf(o)}", tint = Ink.Text2, size = 20.dp) {
                app.repository.update { it.withSource(source.copy(backups = source.backups - o)) }
            }
        }
    }
    Field(typed, { typed = it; problem = null }, "Another address", type = KeyboardType.Uri)
    problem?.let { Text(it, Modifier.padding(top = 8.dp), style = Type.Small, color = Ink.Danger) }
    Gap(10.dp)
    QuietButton("Add server", Modifier.fillMaxWidth(), R.drawable.ic_plus) {
        val origin = originOf(normalizeServer(typed))
        if (typed.isBlank() || origin == null) { problem = "Enter an address like http://example.com:8080."; return@QuietButton }
        app.repository.update { it.withSource(source.copy(backups = (source.backups + origin - source.origin.orEmpty()).distinct())) }
        typed = ""
    }
}

@Composable
fun SettingsPage(app: AuroraApp, nav: Navigator) {
    val settings by app.repository.settings.collectAsStateWithLifecycle()
    var removing by remember { mutableStateOf<Source?>(null) }
    LazyColumn(contentPadding = PaddingValues(bottom = END_SPACE)) {
        item { BackHeader("Settings", nav::back) }
        item { SectionHeader("Playlists", Modifier.padding(horizontal = EDGE)) }
        for (s in settings.sources) item(s.id) {
            val on = s.id == settings.activeId
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 68.dp).tappable(Round.M) { app.repository.select(s.id) }.padding(start = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Dot(on)
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    Text(s.name, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text("%,d channels".format(s.channelCount), style = Type.Tiny, color = Ink.Text3)
                }
                if (on) IconAction(R.drawable.ic_refresh, "Refresh ${s.name}", tint = Ink.Text2, size = 20.dp) { app.repository.refresh() }
                IconAction(R.drawable.ic_pencil, "Edit ${s.name}", tint = Ink.Text2, size = 20.dp) { nav.open(Page.Playlist(s.id)) }
                IconAction(R.drawable.ic_trash, "Remove ${s.name}", tint = Ink.Text2, size = 20.dp) { removing = s }
            }
        }
        item { QuietButton("Add a playlist", Modifier.padding(horizontal = EDGE, vertical = 8.dp).fillMaxWidth(), R.drawable.ic_plus) { nav.open(Page.Playlist(null)) } }

        item { SectionHeader("Movies and series", Modifier.padding(start = EDGE, end = EDGE, top = 20.dp)) }
        for (english in listOf(true, false)) item("english $english") {
            val (name, note) = describeLanguage(english)
            Option(name, note, settings.englishOnly == english) { app.repository.update { it.copy(englishOnly = english) } }
        }

        item { SectionHeader("Video player", Modifier.padding(start = EDGE, end = EDGE, top = 20.dp)) }
        for (choice in EngineChoice.entries) item(choice) {
            val (name, note) = describe(choice)
            Option(name, note, settings.engine == choice) { app.player.setEngine(choice) }
        }
        item { SectionHeader("Updates", Modifier.padding(start = EDGE, end = EDGE, top = 20.dp)) }
        item { UpdateSettings(app.updater, Modifier.padding(horizontal = EDGE)) }
        item { SectionHeader("About", Modifier.padding(start = EDGE, end = EDGE, top = 20.dp)) }
        item { Text(ABOUT, Modifier.padding(horizontal = EDGE), style = Type.Small, color = Ink.Text3) }
    }
    removing?.let { s ->
        AlertDialog(
            { removing = null },
            title = { Text("Remove ${s.name}?", style = Type.Heading) },
            text = { Text("Its channels and your place in its movies and series are removed from this device.", style = Type.Body) },
            confirmButton = { QuietButton("Remove", color = Ink.Danger) { app.repository.remove(s.id); removing = null } },
            dismissButton = { QuietButton("Keep it") { removing = null } },
            containerColor = Ink.Panel,
        )
    }
}

@Composable
private fun Option(name: String, note: String, on: Boolean, onClick: () -> Unit) {
    Row(
        Modifier.fillMaxWidth().padding(horizontal = 8.dp).tappable(Round.M, onClick = onClick).padding(horizontal = 12.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Dot(on)
        Column(Modifier.padding(start = 14.dp)) {
            Text(name, style = Type.Item)
            Text(note, style = Type.Small, color = Ink.Text3)
        }
    }
}

/** Drag countries into order, and hide the ones you never watch. */
@Composable
fun CountriesPage(app: AuroraApp, nav: Navigator, library: Library) {
    val rows = remember(library) { mutableStateListOf(*library.sections.toTypedArray()) }
    val hidden = remember(library) { mutableStateListOf(*library.sections.filter { it.hidden }.map { it.key }.toTypedArray()) }
    val list = rememberLazyListState()
    var dragging by remember { mutableStateOf<String?>(null) }
    var offset by remember { mutableFloatStateOf(0f) }
    fun save() = app.repository.setLayout(rows.map { it.key }, hidden.toSet())

    Column {
        BackHeader(if (library.byCountry) "Countries" else "Categories", nav::back)
        Text("Drag to reorder. Tap the eye to hide.", Modifier.padding(start = EDGE, end = EDGE, bottom = 8.dp), style = Type.Small)
        LazyColumn(Modifier.fillMaxSize(), list, PaddingValues(bottom = END_SPACE)) {
            itemsIndexed(rows, { _, s -> s.key }) { _, s ->
                val held = dragging == s.key
                val off = s.key in hidden
                Row(
                    Modifier.then(if (held) Modifier.zIndex(1f).graphicsLayer { translationY = offset } else Modifier.animateItem())
                        .fillMaxWidth().padding(horizontal = 8.dp).heightIn(min = 60.dp).background(if (held) Ink.Hover else Ink.Bg, Round.M).padding(start = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(48.dp).pointerInput(s.key) {
                            detectDragGestures(
                                onDragStart = { dragging = s.key; offset = 0f },
                                onDragEnd = { dragging = null; save() },
                                onDragCancel = { dragging = null; save() },
                            ) { change, by ->
                                change.consume()
                                offset += by.y
                                val shown = list.layoutInfo.visibleItemsInfo
                                val me = shown.find { it.key == s.key } ?: return@detectDragGestures
                                val middle = me.offset + me.size / 2 + offset
                                val over = shown.find { it.key != s.key && middle.toInt() in it.offset..(it.offset + it.size) }
                                if (over != null) {
                                    offset += me.offset - over.offset
                                    rows.add(over.index, rows.removeAt(me.index))
                                }
                                // Near an edge, the list follows the finger.
                                val view = list.layoutInfo
                                if (middle > view.viewportEndOffset - 120) offset += list.dispatchRawDelta(18f)
                                if (middle < view.viewportStartOffset + 120) offset += list.dispatchRawDelta(-18f)
                            }
                        },
                        Alignment.Center,
                    ) { Ic(R.drawable.ic_grip, "Move ${s.name}", size = 20.dp, tint = Ink.Text3) }
                    Column(Modifier.weight(1f).alpha(if (off) 0.5f else 1f).padding(start = 6.dp)) {
                        Text(s.name, style = Type.Item, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${s.entries.size} channels", style = Type.Tiny, color = Ink.Text3)
                    }
                    IconAction(if (off) R.drawable.ic_eye_off else R.drawable.ic_eye, if (off) "Show ${s.name}" else "Hide ${s.name}", tint = if (off) Ink.Text3 else Ink.Text, size = 20.dp) {
                        if (off) hidden.remove(s.key) else hidden.add(s.key)
                        save()
                    }
                }
            }
        }
    }
}
