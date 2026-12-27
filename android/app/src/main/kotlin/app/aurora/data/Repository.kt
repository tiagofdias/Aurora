package app.aurora.data

import android.content.Context
import android.net.Uri
import android.util.Log
import app.aurora.core.AuroraException
import app.aurora.core.Catalogue
import app.aurora.core.Channel
import app.aurora.core.Copies
import app.aurora.core.Details
import app.aurora.core.English
import app.aurora.core.Failover
import app.aurora.core.Game
import app.aurora.core.Kind
import app.aurora.core.Library
import app.aurora.core.Net
import app.aurora.core.Playlists
import app.aurora.core.Programme
import app.aurora.core.SavedLayout
import app.aurora.core.SeriesInfo
import app.aurora.core.Settings
import app.aurora.core.Source
import app.aurora.core.SourceKind
import app.aurora.core.Tags
import app.aurora.core.Title
import app.aurora.core.Xtream
import app.aurora.core.swapOrigin
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.lang.ref.SoftReference
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext

sealed interface LibraryState {
    /** Settings are still being read. */
    data object Starting : LibraryState

    /** No playlist has been added yet. */
    data object None : LibraryState
    data class Loading(val source: Source) : LibraryState
    data class Failed(val source: Source, val message: String) : LibraryState
    data class Ready(
        val source: Source,
        val library: Library,
        val refreshing: Boolean = false,
        /** Why the last refresh failed; the saved channels still show. */
        val problem: String? = null,
    ) : LibraryState
}

/** Playlists, settings, catalogues, the guide and the games: everything the screens show. */
class Repository(private val context: Context, private val scope: CoroutineScope) {
    private val store = Store(context.filesDir)
    private val _settings = MutableStateFlow(Settings())
    val settings: StateFlow<Settings> = _settings.asStateFlow()

    private val _library = MutableStateFlow<LibraryState>(LibraryState.Starting)
    val library: StateFlow<LibraryState> = _library.asStateFlow()
    val currentLibrary: Library? get() = (_library.value as? LibraryState.Ready)?.library

    private val _games = MutableStateFlow<List<Game>>(emptyList())
    val games: StateFlow<List<Game>> = _games.asStateFlow()

    private var loading: Job? = null
    private var gamesFetched = 0L
    private val saving = Mutex()

    /** The games from last time, to show until fresh ones arrive. */
    private val savedGames = scope.launch(start = CoroutineStart.LAZY) {
        withContext(Dispatchers.IO) { store.text(GAMES)?.let { runCatching { Game.parse(it) }.getOrNull() } }?.let {
            _games.value = it
            gamesFetched = store.savedAt(GAMES)
        }
    }

    fun update(change: (Settings) -> Settings) {
        _settings.update(change)
        scope.launch(Dispatchers.IO) { saving.withLock { store.write(SETTINGS, Settings.serializer(), _settings.value) } }
    }

    // Playlists ---------------------------------------------------------------------------------

    /** Checks a playlist by loading it, then saves it and switches to it. Throws when it fails. */
    suspend fun add(name: String, kind: SourceKind, replacing: Long? = null) {
        val old = _settings.value.sources.find { it.id == replacing }
        val id = old?.id ?: ((_settings.value.sources.maxOfOrNull { it.id } ?: 0) + 1)
        val source = Source(id, name, kind, backups = old?.backups.orEmpty())
        val fresh = download(source)
        update { it.withSource(fresh).copy(activeId = id) }
        open(force = false)
    }

    fun select(id: Long) {
        if (id == _settings.value.activeId) return
        update { it.copy(activeId = id, lastSection = null) }
        open(force = false)
    }

    fun remove(id: Long) {
        update { it.withoutSource(id) }
        scope.launch(Dispatchers.IO) { store.delete(channels(id), titles(id, Kind.Movies), titles(id, Kind.Series)) }
        forgetCatalogues()
        open(force = false)
    }

    fun refresh() = open(force = true)

    fun setLayout(order: List<String>, hidden: Set<String>) {
        val id = _settings.value.activeId ?: return
        update { it.copy(layouts = it.layouts + (id to SavedLayout(order, hidden))) }
        scope.launch {
            val ready = _library.value as? LibraryState.Ready ?: return@launch
            val rebuilt = withContext(Dispatchers.Default) { Library(ready.library.channels, _settings.value.layout()) }
            _library.update { if (it is LibraryState.Ready && it.source.id == id) it.copy(library = rebuilt) else it }
        }
    }

    private fun open(force: Boolean) {
        loading?.cancel()
        val source = _settings.value.active
        if (source == null) {
            _library.value = LibraryState.None
            return
        }
        loading = scope.launch {
            val shown = _library.value as? LibraryState.Ready
            if (shown?.source?.id != source.id) {
                forgetCatalogues()
                _library.value = LibraryState.Loading(source)
                saved(source)?.let { _library.value = LibraryState.Ready(source, it) }
            }
            val stale = now() - source.updatedAt > MAX_AGE_SECS
            if (_library.value is LibraryState.Ready && !force && !stale) {
                checkServers()
                return@launch
            }
            _library.update { if (it is LibraryState.Ready) it.copy(refreshing = true, problem = null) else it }
            try {
                val fresh = downloadFromAnyServer(source)
                update { it.withSource(fresh) }
                forgetCatalogues()
                val library = saved(fresh) ?: throw AuroraException("Aurora couldn't save this playlist. Free some storage and try again.")
                _library.value = LibraryState.Ready(fresh, library)
            } catch (e: AuroraException) {
                val message = e.message.orEmpty()
                _library.update {
                    if (it is LibraryState.Ready) it.copy(refreshing = false, problem = message) else LibraryState.Failed(source, message)
                }
            }
        }
    }

    private suspend fun saved(source: Source): Library? {
        val list = withContext(Dispatchers.IO) { store.readList(channels(source.id), Channel.serializer()) } ?: return null
        return withContext(Dispatchers.Default) { Library(list, _settings.value.layout()) }
    }

    private suspend fun downloadFromAnyServer(source: Source): Source = try {
        download(source)
    } catch (e: AuroraException) {
        val moved = checkServers() ?: throw e
        download(moved)
    }

    /** Fetches a playlist and saves what it holds. */
    private suspend fun download(source: Source): Source = withContext(Dispatchers.IO) {
        val loaded = Playlists.load(source, ::openFile)
        store.writeList(channels(source.id), Channel.serializer(), loaded.channels)
        loaded.movies?.let { store.write(titles(source.id, Kind.Movies), Catalogue.serializer(), it) }
        loaded.series?.let { store.write(titles(source.id, Kind.Series), Catalogue.serializer(), it) }
        source.copy(channelCount = loaded.channels.size, updatedAt = now())
    }

    private fun openFile(location: String): InputStream = try {
        if (location.startsWith("/")) FileInputStream(location) else context.contentResolver.openInputStream(Uri.parse(location))!!
    } catch (e: Exception) {
        throw AuroraException("Aurora can't open that file any more. Add the playlist again.", e)
    }

    /** Copies a picked file into the app, so it can be read again later. */
    suspend fun importFile(uri: Uri): String = withContext(Dispatchers.IO) {
        val target = File(context.filesDir, "import-${now()}.m3u")
        openFile(uri.toString()).use { input -> target.outputStream().use { input.copyTo(it) } }
        target.path
    }

    /**
     * Checks every address of the playlist in use. When the current one is down and a backup works,
     * moves to it and returns the playlist as it is now; otherwise null.
     */
    suspend fun checkServers(): Source? {
        val source = _settings.value.active?.takeIf { it.backups.isNotEmpty() } ?: return null
        val results = coroutineScope {
            source.origins.map { o ->
                async(Dispatchers.IO) { o to runCatching { Failover.probe(source, o) }.getOrNull() }
            }.awaitAll().toMap()
        }
        val current = _settings.value.sources.find { it.id == source.id } ?: return null
        val next = Failover.apply(current, results, now())
        update { it.withSource(next) }
        val from = current.origin
        val to = next.origin
        if (from == null || to == null || from == to) return null
        // The saved channels point at the old address.
        val ready = _library.value as? LibraryState.Ready ?: return next
        val moved = withContext(Dispatchers.Default) {
            ready.library.channels.map { c -> swapOrigin(c.url, from, to)?.let { c.copy(url = it) } ?: c }
        }
        withContext(Dispatchers.IO) { store.writeList(channels(source.id), Channel.serializer(), moved) }
        saved(next)?.let { lib -> _library.value = LibraryState.Ready(next, lib) }
        return next
    }

    // Movies and series -------------------------------------------------------------------------

    val posters = Posters(context, scope, store)

    private class Titles(raw: Catalogue) {
        private val all = raw.copy(titles = Tags.clean(raw.titles))
        val everyLanguage by lazy { offer(all) }
        val english by lazy {
            val english = English.only(raw)
            val ids = english.titles.mapTo(HashSet()) { it.id }
            offer(Catalogue(english.categories, all.titles.filter { it.id in ids }))
        }

        /** Each title once, and only those with a picture, unless the playlist has none at all. */
        private fun offer(some: Catalogue): Catalogue {
            val merged = Copies.merge(some)
            return merged.copy(titles = merged.titles.filter { it.poster.isNotBlank() }.ifEmpty { merged.titles })
        }

        fun find(id: Long, from: Catalogue): Title? = from.titles.find { it.isListedAs(id) } ?: all.titles.find { it.id == id }
    }

    /** One catalogue is large, so memory may be reclaimed once no screen shows it. */
    private val catalogues = ConcurrentHashMap<Kind, SoftReference<Titles>>()
    private val catalogueLock = Mutex()

    private fun forgetCatalogues() = catalogues.clear()

    /** The movies or series to offer from the playlist in use. Throws an [AuroraException] when it can't load. */
    suspend fun catalogue(kind: Kind, force: Boolean = false): Catalogue {
        val titles = titles(kind, force)
        return withContext(Dispatchers.Default) { if (_settings.value.englishOnly) titles.english else titles.everyLanguage }
    }

    /** One title, whatever its language: something half watched can always be opened. */
    suspend fun title(kind: Kind, id: Long): Title? = catalogue(kind).let { shown -> titles(kind).let { withContext(Dispatchers.Default) { it.find(id, shown) } } }

    private suspend fun titles(kind: Kind, force: Boolean = false): Titles = catalogueLock.withLock {
        val source = _settings.value.active ?: return Titles(Catalogue())
        if (!force) catalogues[kind]?.get()?.let { return it }
        withContext(Dispatchers.IO) {
            val name = titles(source.id, kind)
            val saved = if (force) null else store.read(name, Catalogue.serializer())
            val stale = now() - store.savedAt(name) > MAX_AGE_SECS
            val account = account(source)
            val fresh = if (account != null && (saved == null || stale)) {
                try {
                    account.catalogue(kind).also { store.write(name, Catalogue.serializer(), it) }
                } catch (e: AuroraException) {
                    saved ?: throw e
                }
            } else {
                saved ?: Catalogue()
            }
            Titles(fresh).also { catalogues[kind] = SoftReference(it) }
        }
    }

    suspend fun movieDetails(title: Title): Details = withContext(Dispatchers.IO) {
        val account = activeAccount() ?: return@withContext Details(year = title.year, rating = title.rating)
        val first = account.movieDetails(title.id)
        // Some versions come without a description.
        val other = title.copies.takeIf { first.plot.isBlank() }?.firstOrNull { it.id != title.id } ?: return@withContext first
        try { account.movieDetails(other.id).takeIf { it.plot.isNotBlank() } ?: first } catch (_: AuroraException) { first }
    }

    suspend fun seriesInfo(title: Title): SeriesInfo = withContext(Dispatchers.IO) {
        val account = activeAccount()
        fun load(t: Title) = account?.seriesInfo(t.id) ?: SeriesInfo(Details(year = t.year, rating = t.rating), t.episodes)
        if (title.copies.isEmpty()) return@withContext load(title)
        // One version may have episodes another lacks, so the page shows them all together.
        val loaded = coroutineScope {
            title.copies.take(MAX_COPIES).map { t -> async { t to runCatching { load(t) }.onFailure { if (it !is AuroraException) throw it } } }.awaitAll()
        }
        val found = loaded.mapNotNull { (t, info) -> info.getOrNull()?.let { t to it } }
        if (found.isEmpty()) throw loaded.first().second.exceptionOrNull()!!
        val details = found.map { it.second.details }
        SeriesInfo(details.find { it.plot.isNotBlank() } ?: details.first(), Copies.episodes(found.map { (t, info) -> t to info.episodes }))
    }

    fun movieUrl(title: Title): String = title.url.ifEmpty { activeAccount()?.movieUrl(title.id, title.ext).orEmpty() }

    fun episodeUrl(episode: app.aurora.core.Episode): String =
        episode.url.ifEmpty { activeAccount()?.episodeUrl(episode.id, episode.ext).orEmpty() }

    private fun activeAccount(): Xtream? = _settings.value.active?.let(::account)

    private fun account(source: Source): Xtream? =
        (source.kind as? SourceKind.Xtream)?.let { Xtream(it.server, it.username, it.password) }

    // Guide -------------------------------------------------------------------------------------

    private class Guide(val fetched: Long, val programmes: List<Programme>)

    private val guides = ConcurrentHashMap<Long, Guide>()
    private val guideSlots = Semaphore(3)

    fun savedGuide(streamId: Long?): List<Programme> = streamId?.let { guides[it]?.programmes }.orEmpty()

    /** Now and next on a channel; empty when the provider has no guide for it. */
    suspend fun guide(streamId: Long?): List<Programme> {
        val account = activeAccount()
        if (streamId == null || account == null) return emptyList()
        fun fresh() = guides[streamId]?.takeIf { g ->
            val age = now() - g.fetched
            age < GUIDE_EMPTY_SECS || (g.programmes.lastOrNull()?.end ?: 0) > now() && age < GUIDE_SECS
        }
        fresh()?.let { return it.programmes }
        return guideSlots.withPermit {
            fresh()?.programmes ?: withContext(Dispatchers.IO) {
                runCatching { account.guide(streamId) }.getOrDefault(emptyList())
            }.also { guides[streamId] = Guide(now(), it) }
        }
    }

    // Games -------------------------------------------------------------------------------------

    /** Reads the games feed again when it is due. Games already shown stay if it fails. */
    suspend fun refreshGames() {
        savedGames.join()
        if (now() - gamesFetched < GAMES_SECS) return
        gamesFetched = now()
        withContext(Dispatchers.IO) {
            runCatching {
                val text = Net.text(Game.FEED_URL)
                Game.parse(text).also { store.writeText(GAMES, text) }
            }.onSuccess { _games.value = it }.onFailure {
                Log.w("Aurora", "games feed: ${it.message}")
                gamesFetched = now() - GAMES_SECS + 600
            }
        }
    }

    /** Runs while the app is on screen. */
    suspend fun keepFresh(): Unit = coroutineScope {
        launch {
            // A TV that just woke up is often still joining the Wi-Fi.
            connections(context).collect { if (_library.value is LibraryState.Failed) refresh() }
        }
        while (true) {
            refreshGames()
            delay(60_000)
        }
    }

    // Last, because it can run at once and uses everything above.
    init {
        scope.launch {
            _settings.value = withContext(Dispatchers.IO) { store.read(SETTINGS, Settings.serializer()) } ?: Settings()
            open(force = false)
        }
    }

    private companion object {
        const val SETTINGS = "settings.json"
        const val GAMES = "games.json"
        const val MAX_AGE_SECS = 12 * 3600L
        const val GAMES_SECS = 2 * 3600L
        const val GUIDE_SECS = 3600L
        const val GUIDE_EMPTY_SECS = 600L

        /** Versions of a series to ask for episodes. */
        const val MAX_COPIES = 4

        fun channels(id: Long) = "channels-$id.json"
        fun titles(id: Long, kind: Kind) = "${kind.name.lowercase()}-$id.json"
        fun now() = System.currentTimeMillis() / 1000
    }
}
