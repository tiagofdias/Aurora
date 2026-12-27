package app.aurora.data

import android.content.Context
import android.net.ConnectivityManager
import app.aurora.core.Title
import coil3.imageLoader
import coil3.network.HttpException
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import java.net.SocketTimeoutException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer

/**
 * Remembers which posters don't load, because movies and series without a picture aren't shown.
 * They get another chance after [RETRY_SECS]. Used on the main thread.
 */
class Posters(private val context: Context, private val scope: CoroutineScope, private val store: Store) {
    private val _missing = MutableStateFlow<Set<String>>(emptySet())
    val missing: StateFlow<Set<String>> = _missing.asStateFlow()

    /** Address to when it failed, in Unix seconds. */
    private val failed = HashMap<String, Long>()
    private var publishing: Job? = null

    /** Whether any picture has arrived. Until one has, failures say more about the connection than the poster. */
    private var anyLoaded = false

    init {
        scope.launch {
            val saved = withContext(Dispatchers.IO) { store.read(FILE, format) }.orEmpty()
            failed += saved.filterValues { now() - it < RETRY_SECS }
            _missing.value = failed.keys.toSet()
        }
    }

    /** Loads a poster into the cache its card reads from, so checking costs no second download. */
    suspend fun check(url: String): Boolean {
        if (url in failed) return false
        return when (val result = context.imageLoader.execute(ImageRequest.Builder(context).data(url).size(240).build())) {
            is SuccessResult -> loaded(url, result.image.width)
            is ErrorResult -> false.also { failed(url, result.throwable) }
        }
    }

    /** Checks the first screenful, so cards rarely vanish in front of the viewer. Gives up waiting after a moment. */
    suspend fun checkFirst(titles: List<Title>) {
        withTimeoutOrNull(1_500) { coroutineScope { titles.take(24).map { async { check(it.poster) } }.awaitAll() } }
    }

    fun loaded(url: String, width: Int): Boolean {
        anyLoaded = true
        // Some servers answer with a 1x1 dot instead of an error.
        if (width <= 16) forget(url)
        return width > 16
    }

    fun failed(url: String, why: Throwable) {
        val refused = why is HttpException && why.response.code in 400..499 && why.response.code != 429
        val hopeless = anyLoaded && why !is SocketTimeoutException && (why !is HttpException || refused)
        if (refused || hopeless && online()) forget(url)
    }

    private fun forget(url: String) {
        if (failed.put(url, now()) != null || publishing?.isActive == true) return
        // Failures come in bursts; lists are filtered once per burst.
        publishing = scope.launch {
            delay(150)
            _missing.value = failed.keys.toSet()
            val copy = HashMap(failed)
            withContext(Dispatchers.IO) { store.write(FILE, format, copy) }
        }
    }

    private fun online() = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null

    private companion object {
        const val FILE = "missing-posters.json"
        const val RETRY_SECS = 2 * 24 * 3600L
        val format = MapSerializer(String.serializer(), Long.serializer())
        fun now() = System.currentTimeMillis() / 1000
    }
}
