package app.aurora

import android.app.PictureInPictureParams
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.os.Bundle
import android.util.Rational
import android.view.KeyEvent
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import app.aurora.player.Phase
import app.aurora.player.RemoteControls
import app.aurora.ui.common.AuroraTheme
import app.aurora.ui.phone.PhoneApp
import app.aurora.ui.tv.TvApp
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    /** Set while the app is a small window over other apps. */
    val inPip = MutableStateFlow(false)
    private var remote: RemoteControls? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(SystemBarStyle.dark(0), SystemBarStyle.dark(0))
        super.onCreate(savedInstanceState)
        val app = aurora
        remote = RemoteControls(this, lifecycleScope, app.player)
        setContent {
            AuroraTheme(app.isTv) { if (app.isTv) TvApp(app) else PhoneApp(app, this) }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                app.updater.checkNowAndThen()
                app.repository.keepFresh()
            }
        }
        lifecycleScope.launch {
            app.player.state.map { it.item != null && !it.casting && !it.paused && it.problem == null }.distinctUntilChanged().collect { on ->
                if (on) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    override fun onStart() {
        super.onStart()
        aurora.player.onForeground()
    }

    override fun onStop() {
        super.onStop()
        aurora.player.onBackground()
    }

    override fun onDestroy() {
        remote?.release()
        super.onDestroy()
    }

    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        val s = aurora.player.state.value
        if (!aurora.isTv && s.item != null && !s.casting && s.engine.phase == Phase.Playing) enterPip()
    }

    val canPip: Boolean get() = packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    fun enterPip() {
        if (!canPip) return
        // Refused when the person turned it off for Aurora; playback then stops as usual.
        runCatching { enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build()) }
    }

    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
        inPip.value = isInPictureInPictureMode
    }

    /** While casting, the volume keys change the TV's volume. */
    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        val volume = event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN
        if (volume && aurora.player.state.value.casting) {
            if (event.action == KeyEvent.ACTION_DOWN) aurora.cast.setVolume(event.keyCode == KeyEvent.KEYCODE_VOLUME_UP)
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}
