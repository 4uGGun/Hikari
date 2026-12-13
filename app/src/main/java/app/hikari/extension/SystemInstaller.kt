package app.hikari.extension

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import app.hikari.util.Diag
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Installs extensions system-wide through the Android package installer (with its confirmation dialog). */
class SystemInstaller(private val context: Context) {
    class PermissionRequired : Exception("Разрешите Hikari устанавливать приложения")
    class Cancelled : Exception("Установка отменена")

    private val pending = ConcurrentHashMap<Int, CompletableDeferred<Pair<Int, String?>>>()

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            val session = intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, -1)
            val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java) ?: return
                runCatching { ctx.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    .onFailure {
                        Diag.e(TAG, "Не удалось показать окно установки", it)
                        pending.remove(session)?.complete(PackageInstaller.STATUS_FAILURE to "Android не показал окно установки")
                    }
                return
            }
            val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)
            pending.remove(session)?.complete(status to message)
        }
    }

    init {
        ContextCompat.registerReceiver(context, receiver, IntentFilter(ACTION), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    fun canInstall(): Boolean = Build.VERSION.SDK_INT < 26 || context.packageManager.canRequestPackageInstalls()

    suspend fun install(apk: File, pkgName: String) {
        if (!canInstall()) throw PermissionRequired()
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkgName)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            if (Build.VERSION.SDK_INT >= 33) setPackageSource(PackageInstaller.PACKAGE_SOURCE_DOWNLOADED_FILE)
        }
        val result = CompletableDeferred<Pair<Int, String?>>()
        val sessionId = withContext(Dispatchers.IO) {
            val id = installer.createSession(params)
            pending[id] = result
            installer.openSession(id).use { session ->
                session.openWrite("extension.apk", 0, apk.length()).use { out ->
                    apk.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                val intent = Intent(ACTION).setPackage(context.packageName)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
                val pi = PendingIntent.getBroadcast(context, id, intent, flags)
                session.commit(pi.intentSender)
            }
            id
        }
        val (status, message) = try {
            withTimeout(15 * 60_000L) { result.await() }
        } finally {
            pending.remove(sessionId)
        }
        when (status) {
            PackageInstaller.STATUS_SUCCESS -> Unit
            PackageInstaller.STATUS_FAILURE_ABORTED -> throw Cancelled()
            PackageInstaller.STATUS_FAILURE_CONFLICT -> error("Конфликт с уже установленной версией (другая подпись). Удалите её и повторите.")
            PackageInstaller.STATUS_FAILURE_STORAGE -> error("Недостаточно места")
            PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> error("Расширение несовместимо с устройством")
            else -> error(message?.takeIf { it.isNotBlank() } ?: "Установщик Android вернул ошибку ($status)")
        }
    }

    companion object {
        private const val TAG = "Installer"
        private const val ACTION = "app.hikari.EXTENSION_INSTALL_STATUS"
    }
}
