package si.skladisce.app.cloud

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import si.skladisce.app.SkladisceApplication

/**
 * Opravilo WorkManager za samodejno sinhronizacijo v ozadju takoj, ko se vrne omrežni signal
 * (tudi če je bila aplikacija vmes zaprta).
 */
class CloudSyncWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val app = applicationContext as? SkladisceApplication ?: return Result.failure()
        val manager = app.cloudSyncManager
        if (!app.prefs.isCloudLoggedIn) {
            return Result.success()
        }

        val outcome = manager.syncNow("workmanager")
        return when {
            outcome.ok -> Result.success()
            outcome.authExpired -> Result.success() // Ne ponavljaj ob 401; uporabnik se mora ponovno prijaviti
            else -> Result.retry()
        }
    }
}
