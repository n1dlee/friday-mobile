package com.friday.ai.service

import android.content.Context
import android.location.Location
import android.util.Log
import androidx.work.CoroutineWorker
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.friday.ai.core.ErrandPlaces
import com.friday.ai.data.local.dao.ErrandDao
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.ErrandEntity
import com.friday.ai.data.remote.NearbyPlacesService
import java.util.concurrent.TimeUnit

/**
 * Checks, now and then, whether you're near somewhere that would let you do
 * one of your open errands.
 *
 * Real geofences need coordinates up front, but the shops aren't known until
 * we look — so this samples location on a schedule instead and asks
 * OpenStreetMap what's around. It only runs while there are open errands, so
 * the battery cost disappears when there's nothing to watch for.
 */
class ErrandWatchWorker(
    context: Context,
    params: WorkerParameters
) : CoroutineWorker(context, params) {

    companion object {
        private const val TAG = "ErrandWatch"
        private const val WORK_NAME = "friday_errand_watch"

        /** Frequent enough to be useful, rare enough not to drain the battery. */
        private const val INTERVAL_MINUTES = 20L

        /** Don't mention the same errand again within this window. */
        private const val RENOTIFY_QUIET_MS = 2L * 60 * 60 * 1000

        /** A fix older than this says nothing about where you are now. */
        private const val MAX_FIX_AGE_MS = 15L * 60 * 1000
        private const val FIX_TIMEOUT_MS = 10_000L

        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<ErrandWatchWorker>(
                INTERVAL_MINUTES, TimeUnit.MINUTES
            )
                .setConstraints(
                    Constraints.Builder()
                        .setRequiredNetworkType(NetworkType.CONNECTED)
                        .setRequiresBatteryNotLow(true)
                        .build()
                )
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME, ExistingPeriodicWorkPolicy.KEEP, request
            )
            Log.i(TAG, "Errand watch scheduled every $INTERVAL_MINUTES min")
        }

        fun cancel(context: Context) {
            WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }
    }

    override suspend fun doWork(): Result {
        val errandDao: ErrandDao = org.koin.java.KoinJavaComponent.get(ErrandDao::class.java)

        if (runCatching { errandDao.openCount() }.getOrDefault(0) == 0) {
            // Nothing to watch for — stop burning cycles until there is.
            cancel(applicationContext)
            return Result.success()
        }
        // All put off for later: the watch goes on, there is just nothing to say yet.
        val errands = runCatching { errandDao.active() }.getOrDefault(emptyList())
        if (errands.isEmpty()) return Result.success()

        val location = PhoneLocation(applicationContext)
        if (!PhoneLocation.allowedInBackground(applicationContext)) {
            Log.w(TAG, "Location isn't allowed all the time; errands can only be noticed with Friday open")
        }

        val fix = location.last(MAX_FIX_AGE_MS) ?: location.fresh(FIX_TIMEOUT_MS) ?: run {
            Log.i(TAG, "No recent location fix")
            return Result.success()
        }

        promptForNearest(errands, fix, errandDao)
        return Result.success()
    }

    private suspend fun promptForNearest(errands: List<ErrandEntity>, fix: Location, errandDao: ErrandDao) {
        val places: NearbyPlacesService =
            org.koin.java.KoinJavaComponent.get(NearbyPlacesService::class.java)
        val now = System.currentTimeMillis()

        for (errand in errands) {
            if (now - errand.lastNotifiedAt < RENOTIFY_QUIET_MS) continue

            val types = ErrandPlaces.placeTypesFor(errand.what)
            if (types.isEmpty()) continue

            val nearby = places.near(fix.latitude, fix.longitude, types)
            if (nearby.isEmpty()) continue

            val nearest = nearby.first()
            val prefs: UserPreferenceDao = org.koin.java.KoinJavaComponent.get(UserPreferenceDao::class.java)
            val russian = (prefs.get("prefer_russian") ?: "true") == "true"
            ErrandNotification.show(applicationContext, errand, nearest, nearby.size, russian)
            runCatching { errandDao.markNotified(errand.id, now) }

            // One prompt at a time; being told about three errands at once in
            // the street is noise, not help.
            break
        }
    }
}
