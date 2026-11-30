package com.keefer.attendance

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit

/**
 * Every ~15 minutes (Android's minimum, and it may run later when the phone is idle) the phone asks the server
 * whether you made edits on the website. Only when there are some does it apply them and upload the result.
 */
class WebEditsWorker(ctx: Context, params: WorkerParameters) : CoroutineWorker(ctx, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext
        if (!AutoSync.enabled(app)) return Result.success()
        runCatching {
            WebEdits.pull(app)                                   // fetches and applies any website edits
            if (WebEdits.lastFetched > 0) AutoSync.pushNow(app)  // then uploads, which also clears them on the server
        }.onFailure { Prefs.setSyncError(app, it.message ?: "background check failed") }
        return Result.success()
    }
}

object BackgroundCheck {
    private const val NAME = "web-edits-check"

    /** Safe to call any time: starts the check if sync is on and a token is set, stops it otherwise. */
    fun schedule(ctx: Context) {
        val wm = WorkManager.getInstance(ctx.applicationContext)
        if (!AutoSync.enabled(ctx)) { wm.cancelUniqueWork(NAME); return }
        val request = PeriodicWorkRequestBuilder<WebEditsWorker>(15, TimeUnit.MINUTES)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .build()
        wm.enqueueUniquePeriodicWork(NAME, ExistingPeriodicWorkPolicy.KEEP, request)
    }
}
