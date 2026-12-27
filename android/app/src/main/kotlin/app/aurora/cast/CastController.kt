package app.aurora.cast

import android.content.Context
import android.util.Log
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import app.aurora.player.Engine
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import java.util.concurrent.Executors
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

sealed interface CastState {
    /** No Google Play services, or this is the TV app. */
    data object Unavailable : CastState
    data object Off : CastState
    data class Connecting(val device: String) : CastState
    data class Connected(val device: String) : CastState
}

data class CastDevice(val id: String, val name: String)

/** Named in the manifest; Google's own receiver plays the stream, so nothing is installed on the TV. */
class CastOptions : OptionsProvider {
    override fun getCastOptions(context: Context): com.google.android.gms.cast.framework.CastOptions =
        com.google.android.gms.cast.framework.CastOptions.Builder()
            .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
            .setStopReceiverApplicationWhenEndingSession(true)
            .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

/** Finds Chromecasts and connects to them. */
class CastController(private val context: Context, scope: CoroutineScope, enabled: Boolean) {
    private val _state = MutableStateFlow<CastState>(CastState.Unavailable)
    val state: StateFlow<CastState> = _state
    private val _devices = MutableStateFlow<List<CastDevice>>(emptyList())
    val devices: StateFlow<List<CastDevice>> = _devices

    private var castContext: CastContext? = null
    private val castEngine = CastEngine(context, scope) { castContext?.sessionManager?.currentCastSession }
    val engine: Engine get() = castEngine

    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID))
        .build()
    private val router by lazy { MediaRouter.getInstance(context) }
    private val routes = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = list()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = list()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = list()
    }

    init {
        if (enabled) {
            // Phones without Google Play services just don't get a cast button.
            runCatching {
                CastContext.getSharedInstance(context, Executors.newSingleThreadExecutor())
                    .addOnSuccessListener(::ready)
                    .addOnFailureListener { Log.i("Aurora", "no casting here: $it") }
            }.onFailure { Log.i("Aurora", "no casting here: $it") }
        }
    }

    private fun ready(cast: CastContext) {
        castContext = cast
        _state.value = CastState.Off
        cast.sessionManager.addSessionManagerListener(Sessions(), CastSession::class.java)
        cast.sessionManager.currentCastSession?.takeIf { it.isConnected }?.let(::connected)
    }

    private fun connected(s: CastSession) {
        castEngine.bind(s)
        _state.value = CastState.Connected(name(s))
    }

    private fun name(s: CastSession) = s.castDevice?.friendlyName ?: "Chromecast"

    /** Looks for devices while the picker is open. */
    fun startSearch() {
        router.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
        list()
    }

    fun stopSearch() = router.removeCallback(routes)

    private fun list() {
        _devices.value = router.routes.filter { !it.isDefault && it.isEnabled && it.matchesSelector(selector) }
            .map { CastDevice(it.id, it.name) }.sortedBy { it.name }
    }

    fun connect(device: CastDevice) {
        val route = router.routes.find { it.id == device.id } ?: return
        _state.value = CastState.Connecting(device.name)
        router.selectRoute(route)
    }

    fun disconnect() {
        castContext?.sessionManager?.endCurrentSession(true)
    }

    fun setVolume(up: Boolean): Boolean {
        val s = castContext?.sessionManager?.currentCastSession?.takeIf { it.isConnected } ?: return false
        runCatching { s.volume = (s.volume + if (up) 0.05 else -0.05).coerceIn(0.0, 1.0) }
        return true
    }

    private inner class Sessions : SessionManagerListener<CastSession> {
        override fun onSessionStarting(s: CastSession) { _state.value = CastState.Connecting(name(s)) }
        override fun onSessionStarted(s: CastSession, id: String) = connected(s)
        override fun onSessionResumed(s: CastSession, wasSuspended: Boolean) = connected(s)
        override fun onSessionStartFailed(s: CastSession, error: Int) = off()
        override fun onSessionResumeFailed(s: CastSession, error: Int) = off()
        override fun onSessionEnded(s: CastSession, error: Int) = off()
        override fun onSessionEnding(s: CastSession) = Unit
        override fun onSessionResuming(s: CastSession, id: String) = Unit
        override fun onSessionSuspended(s: CastSession, reason: Int) { _state.value = CastState.Connecting(name(s)) }

        private fun off() {
            castEngine.unbind()
            _state.value = CastState.Off
        }
    }
}
