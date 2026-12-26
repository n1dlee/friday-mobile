package com.friday.ai.service.proactive

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import java.util.concurrent.TimeUnit
import org.koin.java.KoinJavaComponent.get

/** Looks around every quarter of an hour, also when Friday's voice service isn't running. */
class ProactiveWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        get<ProactiveEngine>(ProactiveEngine::class.java).check()
        return Result.success()
    }

    companion object {
        private const val WORK_NAME = "friday_initiative"
        private const val EVERY_MINUTES = 15L

        fun schedule(context: Context) {
            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP,
                PeriodicWorkRequestBuilder<ProactiveWorker>(EVERY_MINUTES, TimeUnit.MINUTES).build()
            )
        }
    }
}
