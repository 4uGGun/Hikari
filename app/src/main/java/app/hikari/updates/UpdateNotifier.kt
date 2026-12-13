package app.hikari.updates

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import app.hikari.MainActivity
import app.hikari.R
import app.hikari.data.db.UpdateRow
import app.hikari.util.plural

/** «Новые серии» notifications. */
object UpdateNotifier {
    private const val CHANNEL = "new_episodes"
    private const val ID = 1001
    const val EXTRA_OPEN = "hikari_open"
    const val OPEN_UPDATES = "updates"

    fun canNotify(context: Context): Boolean =
        (Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED) &&
            NotificationManagerCompat.from(context).areNotificationsEnabled()

    private fun ensureChannel(context: Context) {
        if (Build.VERSION.SDK_INT < 26) return
        val manager = context.getSystemService(NotificationManager::class.java) ?: return
        if (manager.getNotificationChannel(CHANNEL) != null) return
        manager.createNotificationChannel(
            NotificationChannel(CHANNEL, "Новые серии", NotificationManager.IMPORTANCE_DEFAULT).apply {
                description = "Новые серии тайтлов из библиотеки"
            },
        )
    }

    // The permission is checked by canNotify right below; lint does not follow it into the helper.
    @SuppressLint("MissingPermission")
    fun notify(context: Context, rows: List<UpdateRow>) {
        if (!canNotify(context)) return
        ensureChannel(context)
        val groups = groupUpdates(rows) { "" }.flatMap { it.groups }
        if (groups.isEmpty()) return
        val count = groups.sumOf { it.episodes.size }
        val title = if (groups.size == 1) groups[0].title else plural(count, "новая серия", "новые серии", "новых серий").replaceFirstChar { it.uppercase() }
        val text = if (groups.size == 1) groups[0].episodesText else groups.take(3).joinToString(", ") { it.title } + if (groups.size > 3) " и ещё ${groups.size - 3}" else ""
        val open = Intent(context, MainActivity::class.java)
            .putExtra(EXTRA_OPEN, OPEN_UPDATES)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        val pending = PendingIntent.getActivity(context, ID, open, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val style = NotificationCompat.InboxStyle().also { s -> groups.take(6).forEach { s.addLine(notificationLine(it)) } }
        if (groups.size > 6) style.setSummaryText("и ещё ${groups.size - 6}")
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(style)
            .setNumber(count)
            .setContentIntent(pending)
            .setAutoCancel(true)
            .setCategory(NotificationCompat.CATEGORY_RECOMMENDATION)
            .build()
        runCatching { NotificationManagerCompat.from(context).notify(ID, notification) }
    }
}
