package app.hikari.updates

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import app.hikari.container
import app.hikari.util.Diag
import java.util.concurrent.TimeUnit

/** The background check of the favourites; a notification tells about the new episodes. */
class UpdateWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val c = applicationContext.container
        val result = try {
            c.updater.update() ?: return Result.success()
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Throwable) {
            Diag.w(TAG, "фоновая проверка: ${e.message}")
            return Result.retry()
        }
        if (c.settings.current.notifyNewEpisodes && result.newEpisodes.isNotEmpty()) {
            UpdateNotifier.notify(applicationContext, result.newEpisodes)
        }
        return Result.success()
    }

    companion object {
        private const val TAG = "Updates"
        private const val NAME = "favorites_update"

        /** Checks every [hours] when there is a network; 0 — no background checks. */
        fun schedule(context: Context, hours: Int) {
            runCatching {
                val work = WorkManager.getInstance(context)
                if (hours <= 0) {
                    work.cancelUniqueWork(NAME)
                    return
                }
                val request = PeriodicWorkRequestBuilder<UpdateWorker>(hours.toLong(), TimeUnit.HOURS, 1, TimeUnit.HOURS)
                    .setConstraints(
                        Constraints.Builder()
                            .setRequiredNetworkType(NetworkType.CONNECTED)
                            .setRequiresBatteryNotLow(true)
                            .build(),
                    )
                    .setInitialDelay(hours.toLong(), TimeUnit.HOURS)
                    .build()
                work.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.UPDATE, request)
            }.onFailure { Diag.w(TAG, "не удалось запланировать проверку: ${it.message}") }
        }
    }
}
