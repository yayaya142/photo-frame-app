package io.github.yayaya142.photoframe.sync

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import io.github.yayaya142.photoframe.app
import java.util.concurrent.TimeUnit

/** Keeps the album fresh while the slideshow is not on the screen. */
class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext.app
        // The slideshow may have looked a moment ago.
        if (app.prefs.checkEvery > 0 && app.sync.isDue(app.prefs.checkEvery * 45_000L)) app.sync.sync()
        return Result.success() // The next period is the retry; the error is kept for the settings.
    }

    companion object {
        fun schedule(context: Context) {
            if (!WorkManager.isInitialized()) return // Only in unit tests.
            val work = WorkManager.getInstance(context)
            val every = context.app.prefs.checkEvery.toLong()
            if (every == 0L) { work.cancelUniqueWork("sync"); return }
            val request = PeriodicWorkRequestBuilder<SyncWorker>(every, TimeUnit.MINUTES)
                .setInitialDelay(every, TimeUnit.MINUTES)
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .build()
            // Updating keeps the time that already passed.
            work.enqueueUniquePeriodicWork("sync", ExistingPeriodicWorkPolicy.UPDATE, request)
        }
    }
}
