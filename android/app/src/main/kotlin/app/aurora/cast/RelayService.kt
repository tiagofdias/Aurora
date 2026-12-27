package app.aurora.cast

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.aurora.MainActivity
import app.aurora.R
import app.aurora.aurora

/** Keeps the phone passing the stream along while its screen is off. */
class RelayService : Service() {
    private var cpu: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            aurora.cast.disconnect()
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(
            this, 1, notification(intent?.getStringExtra(TITLE).orEmpty(), intent?.getStringExtra(DEVICE).orEmpty()),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK else 0,
        )
        if (cpu == null) {
            cpu = getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aurora:cast")
                .apply { acquire(8 * 3600_000L) }
            @Suppress("DEPRECATION")
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "aurora:cast").apply { acquire() }
        }
        return START_NOT_STICKY
    }

    private fun notification(title: String, device: String): Notification {
        getSystemService(NotificationManager::class.java)
            .createNotificationChannel(NotificationChannel(CHANNEL, "Casting", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RelayService::class.java).setAction(STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_cast)
            .setContentTitle(title)
            .setContentText("Playing on $device")
            .setContentIntent(open)
            .addAction(0, "Stop casting", stop)
            .setOngoing(true)
            .build()
    }

    override fun onDestroy() {
        cpu?.takeIf { it.isHeld }?.release()
        wifi?.takeIf { it.isHeld }?.release()
    }

    override fun onBind(intent: Intent?) = null

    companion object {
        private const val CHANNEL = "cast"
        private const val STOP = "app.aurora.STOP_CASTING"
        private const val TITLE = "title"
        private const val DEVICE = "device"

        fun start(context: Context, title: String, device: String) {
            val intent = Intent(context, RelayService::class.java).putExtra(TITLE, title).putExtra(DEVICE, device)
            // Refused only when the app isn't on screen; casting then lasts while the phone is awake.
            runCatching { ContextCompat.startForegroundService(context, intent) }
        }

        fun stop(context: Context) {
            context.stopService(Intent(context, RelayService::class.java))
        }
    }
}
