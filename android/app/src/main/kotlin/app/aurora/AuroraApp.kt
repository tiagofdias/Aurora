package app.aurora

import android.app.Application
import android.app.UiModeManager
import android.content.Context
import android.content.res.Configuration
import app.aurora.cast.CastController
import app.aurora.core.Net
import app.aurora.data.Repository
import app.aurora.data.Updater
import app.aurora.player.Engine
import app.aurora.player.ExoEngine
import app.aurora.player.PlayerController
import app.aurora.player.VlcEngine
import coil3.ImageLoader
import coil3.PlatformContext
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.crossfade
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

open class AuroraApp : Application(), SingletonImageLoader.Factory {
    protected val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    val isTv: Boolean by lazy {
        BuildConfig.FORCE_TV || (getSystemService(Context.UI_MODE_SERVICE) as UiModeManager).currentModeType == Configuration.UI_MODE_TYPE_TELEVISION
    }
    val repository by lazy { Repository(this, scope) }
    val updater by lazy { Updater(this, scope, updateFeed) }
    val cast by lazy { CastController(this, scope, enabled = !isTv) }
    val player by lazy { PlayerController(this, scope, repository, cast, ::exoPlayer, ::libVlc) }

    protected open val updateFeed = BuildConfig.UPDATE_FEED

    // Tests put a pretend engine here.
    protected open fun exoPlayer(): Engine = ExoEngine(this, scope)
    protected open fun libVlc(): Engine = VlcEngine(this)

    /** Posters decode at the size they are shown, and few stay in memory. */
    override fun newImageLoader(context: PlatformContext): ImageLoader = ImageLoader.Builder(context)
        .components { add(OkHttpNetworkFetcherFactory(callFactory = { Net.client })) }
        .memoryCache { MemoryCache.Builder().maxSizePercent(context, 0.12).build() }
        .crossfade(150)
        .build()
}

val Context.aurora: AuroraApp get() = applicationContext as AuroraApp
