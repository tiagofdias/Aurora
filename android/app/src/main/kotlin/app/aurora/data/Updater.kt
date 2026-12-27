package app.aurora.data

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import app.aurora.BuildConfig
import app.aurora.aurora
import app.aurora.core.AuroraException
import app.aurora.core.Net
import app.aurora.core.Update
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface UpdateState {
    data object Unknown : UpdateState
    data object Checking : UpdateState
    data object Latest : UpdateState

    /** Asking for the newest version failed. */
    data class Unreachable(val message: String) : UpdateState
    data class Ready(val update: Update, /** Why the last try didn't work. */ val problem: String? = null) : UpdateState
    data class Downloading(val update: Update, val fraction: Float) : UpdateState

    /** Android is asking the person, or replacing the app. */
    data class Installing(val update: Update) : UpdateState
}

/** Finds newer versions of the app at [feed], downloads them and hands them to Android to install. */
class Updater(private val context: Context, private val scope: CoroutineScope, private val feed: String) {
    private val _state = MutableStateFlow<UpdateState>(UpdateState.Unknown)
    val state: StateFlow<UpdateState> = _state.asStateFlow()
    private val abis = Build.SUPPORTED_ABIS.toList()
    private var checked = 0L

    /** Looks for a new version when the last look was a while ago. */
    fun checkNowAndThen() {
        if (System.currentTimeMillis() - checked > CHECK_MS) check()
    }

    fun check() {
        if (_state.value.let { it is UpdateState.Checking || it is UpdateState.Downloading || it is UpdateState.Installing }) return
        checked = System.currentTimeMillis()
        _state.value = UpdateState.Checking
        scope.launch {
            _state.value = try {
                val found = withContext(Dispatchers.IO) { Update.parse(Net.text(feed, quick = true)) }
                if (found.code > BuildConfig.VERSION_CODE && found.apkFor(abis) != null) UpdateState.Ready(found) else UpdateState.Latest
            } catch (e: AuroraException) {
                UpdateState.Unreachable("Couldn't check for updates. Try again later.").also { Log.w("Aurora", "update: ${e.message}") }
            } catch (e: IllegalArgumentException) {
                UpdateState.Unreachable("Couldn't check for updates. Try again later.").also { Log.w("Aurora", "update: $e") }
            }
        }
    }

    fun install() {
        val update = when (val s = _state.value) {
            is UpdateState.Ready -> s.update
            is UpdateState.Installing -> s.update
            else -> return
        }
        val apk = update.apkFor(abis) ?: return
        _state.value = UpdateState.Downloading(update, 0f)
        scope.launch {
            val file = File(context.cacheDir, "update.apk")
            try {
                withContext(Dispatchers.IO) {
                    Update.download(feed, apk, file) { _state.value = UpdateState.Downloading(update, it) }
                    _state.value = UpdateState.Installing(update)
                    hand(file)
                }
            } catch (e: AuroraException) {
                _state.value = UpdateState.Ready(update, e.message)
            } catch (e: IOException) {
                Log.w("Aurora", "update: $e")
                _state.value = UpdateState.Ready(update, "There isn't enough free space for the update.")
            } finally {
                file.delete()
            }
        }
    }

    private fun hand(file: File) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        params.setSize(file.length())
        // Once Aurora has updated itself, Android can skip its question the next time.
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("aurora", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out) }
                session.fsync(out)
            }
            val answer = Intent(context, UpdateReceiver::class.java)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
            session.commit(PendingIntent.getBroadcast(context, id, answer, flags).intentSender)
        }
    }

    internal fun stopped(status: Int, detail: String?) {
        val update = (_state.value as? UpdateState.Installing)?.update ?: return
        Log.w("Aurora", "update stopped: $status $detail")
        _state.value = UpdateState.Ready(
            update,
            when (status) {
                PackageInstaller.STATUS_FAILURE_ABORTED -> null
                PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough free space for the update."
                PackageInstaller.STATUS_FAILURE_BLOCKED -> "This device doesn't allow Aurora to install updates."
                else -> "Android couldn't install the update. Try again."
            },
        )
    }

    private companion object {
        const val CHECK_MS = 15 * 60_000L
    }
}

/** Android's answers while it installs an update. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            @Suppress("DEPRECATION") val ask = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
            context.startActivity(ask.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        } else if (status != PackageInstaller.STATUS_SUCCESS) {
            context.aurora.updater.stopped(status, intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE))
        }
    }
}
