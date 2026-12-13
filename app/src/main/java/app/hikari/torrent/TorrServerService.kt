package app.hikari.torrent

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.annotation.SuppressLint
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import app.hikari.MainActivity
import app.hikari.R
import app.hikari.container
import app.hikari.updates.UpdateNotifier
import app.hikari.util.Diag
import app.hikari.util.plural
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * While the built-in TorrServer runs, Hikari keeps a notification: what the server is downloading, how fast and from
 * how many peers, with «Остановить». Being a foreground service, it also keeps Hikari alive, so a player of another app
 * («Открыть в другом плеере») goes on reading the stream while Hikari is out of sight. It ends itself when the server
 * stops — by the button, or the time set in «Торренты» after nothing is watched.
 */
class TorrServerService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var watching: Job? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val manager = container.torrServer
        if (intent?.action == ACTION_STOP) {
            // The server's status turns off, and the service ends itself below.
            scope.launch { manager.stop() }
            return START_NOT_STICKY
        }
        ServiceCompat.startForeground(this, ID, build(manager.active.value), TYPE)
        if (watching == null) {
            watching = scope.launch {
                combine(manager.status, manager.active) { s, a -> s to a }.collect { (status, active) ->
                    if (!status.running || !status.local) {
                        ServiceCompat.stopForeground(this@TorrServerService, ServiceCompat.STOP_FOREGROUND_REMOVE)
                        stopSelf()
                    } else if (UpdateNotifier.canNotify(this@TorrServerService)) {
                        // Guarded by canNotify just above (lint does not follow it) and by runCatching.
                        @SuppressLint("MissingPermission")
                        runCatching { NotificationManagerCompat.from(this@TorrServerService).notify(ID, build(active)) }
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun build(active: List<TorrServerTorrent>): Notification {
        ensureChannel(this)
        val (text, details) = describe(active, container.settings.current.torrentStopMinutes)
        // Like the launcher icon: back to where Hikari was (the player, if it is open).
        val open = Intent(this, MainActivity::class.java)
            .setAction(Intent.ACTION_MAIN)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val stop = Intent(this, TorrServerService::class.java).setAction(ACTION_STOP)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle("TorrServer работает")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(details))
            .setContentIntent(PendingIntent.getActivity(this, ID, open, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
            .addAction(0, "Остановить", PendingIntent.getService(this, ID + 1, stop, PendingIntent.FLAG_IMMUTABLE))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setShowWhen(false)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    companion object {
        private const val CHANNEL = "torrserver"
        private const val ID = 1002
        private const val ACTION_STOP = "app.hikari.torrserver.STOP"
        private val TYPE = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0

        /** Shows the notification while the built-in server runs; the service ends itself when the server stops. */
        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, TorrServerService::class.java))
            } catch (e: Exception) {
                // Android 12+ does not let an app out of sight start it: the server works on, without the notification.
                Diag.w("TorrServer", "Уведомление TorrServer не показано: ${e.message}")
            }
        }

        private fun ensureChannel(context: Context) {
            if (Build.VERSION.SDK_INT < 26) return
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            if (manager.getNotificationChannel(CHANNEL) != null) return
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, "TorrServer", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Пока работает встроенный TorrServer: что он качает и как быстро"
                    setShowBadge(false)
                },
            )
        }

        /**
         * The line of the notification and its expanded text. A torrent being read: «↓ 1,2 МБ/с · раздающих 5 ·
         * подключено 12 · Фрирен — Серия 5»; nothing: «Ничего не качает · выключится через 5 мин».
         */
        fun describe(active: List<TorrServerTorrent>, stopMinutes: Int): Pair<String, String> {
            if (active.isEmpty()) {
                val idle = "Ничего не качает" + if (stopMinutes > 0) " · выключится через $stopMinutes мин" else ""
                return idle to idle
            }
            val main = active.maxBy { it.downloadSpeed ?: 0.0 }
            val name = main.title.ifBlank { main.name.orEmpty() }.ifBlank { "Торрент" }
            val stats = listOfNotNull(
                "↓ " + TorrServerClient.speedText(main.downloadSpeed ?: 0.0),
                main.uploadSpeed?.takeIf { it > 1_000 }?.let { "↑ " + TorrServerClient.speedText(it) },
                main.connectedSeeders?.takeIf { it > 0 }?.let { "раздающих $it" },
                main.activePeers?.takeIf { it > 0 }?.let { "подключено $it" },
            ).joinToString(" · ")
            val more = (active.size - 1).takeIf { it > 0 }?.let { "\nЕщё " + plural(it, "торрент", "торрента", "торрентов") }.orEmpty()
            return "$stats · $name" to "$name\n$stats$more"
        }
    }
}
