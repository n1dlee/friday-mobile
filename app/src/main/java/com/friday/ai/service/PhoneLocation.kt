package com.friday.ai.service

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.CancellationSignal
import android.util.Log
import androidx.core.content.ContextCompat
import kotlin.coroutines.resume
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** Where the phone is: the last fix it already has, or a new one that doesn't wake GPS. */
class PhoneLocation(private val context: Context) {

    companion object {
        private const val TAG = "PhoneLocation"

        fun allowed(context: Context): Boolean =
            listOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
                .any { granted(context, it) }

        /**
         * "Allow all the time". Without it Android gives no location to work
         * done while Friday is off the screen, which is when errands matter.
         */
        fun allowedInBackground(context: Context): Boolean =
            allowed(context) && (
                Build.VERSION.SDK_INT < Build.VERSION_CODES.Q ||
                    granted(context, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
                )

        private fun granted(context: Context, permission: String) =
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    private val manager get() = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager

    /** The newest fix any provider has, if it is no older than [maxAgeMs]. */
    @SuppressLint("MissingPermission") // checked by allowed()
    fun last(maxAgeMs: Long): Location? {
        if (!allowed(context)) return null
        return try {
            val now = System.currentTimeMillis()
            manager.getProviders(true)
                .mapNotNull { runCatching { manager.getLastKnownLocation(it) }.getOrNull() }
                .filter { now - it.time < maxAgeMs }
                .maxByOrNull { it.time }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read location: ${e.message}")
            null
        }
    }

    /**
     * A new network fix (Android 11+): good to a street, and answered in a
     * second or two without waking GPS.
     */
    @SuppressLint("MissingPermission") // checked by allowed()
    suspend fun fresh(timeoutMs: Long): Location? {
        if (!allowed(context) || Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val provider = LocationManager.NETWORK_PROVIDER.takeIf { manager.isProviderEnabled(it) } ?: return null
        return withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine { cont ->
                val cancel = CancellationSignal()
                cont.invokeOnCancellation { cancel.cancel() }
                runCatching {
                    manager.getCurrentLocation(provider, cancel, context.mainExecutor) { cont.resume(it) }
                }.onFailure { cont.resume(null) }
            }
        }
    }
}
