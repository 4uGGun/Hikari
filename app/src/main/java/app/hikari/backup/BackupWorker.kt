package app.hikari.backup

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.hikari.container
import app.hikari.util.Diag
import kotlinx.coroutines.CancellationException
import java.util.concurrent.TimeUnit

/** The daily automatic backup into the folder the user picked. */
class BackupWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val s = c.settings.current
        val folder = s.backupFolder
        if (!s.autoBackup || folder == null) return Result.success()
        return try {
            val name = c.backup.writeToFolder(Uri.parse(folder))
            c.settings.saveLastBackupAt(System.currentTimeMillis())
            Diag.i(TAG, "автокопия: $name")
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SecurityException) {
            // The folder was deleted or the access was taken back: retrying will not help.
            Diag.w(TAG, "нет доступа к папке автокопий: ${e.message}")
            Result.failure()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "автокопия: ${e.message}")
            if (runAttemptCount < 3) Result.retry() else Result.failure()
        }
    }

    companion object {
        private const val TAG = "Backup"
        private const val NAME = "auto_backup"

        /** Once a day while [enabled]; otherwise the job is cancelled. */
        fun schedule(context: Context, enabled: Boolean) {
            runCatching {
                val work = WorkManager.getInstance(context)
                if (!enabled) {
                    work.cancelUniqueWork(NAME)
                    return
                }
                val request = PeriodicWorkRequestBuilder<BackupWorker>(1, TimeUnit.DAYS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiresBatteryNotLow(true)
                            .setRequiresStorageNotLow(true)
                            .build(),
                    )
                    .setInitialDelay(6, TimeUnit.HOURS)
                    .build()
                work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
            }.onFailure { Diag.w(TAG, "не удалось запланировать автокопию: ${it.message}") }
        }
    }
}
