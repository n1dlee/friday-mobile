package com.friday.ai.service.proactive

import android.app.AlarmManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.location.Geocoder
import android.os.BatteryManager
import android.util.Log
import com.friday.ai.core.CalendarWriter
import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.core.ErrandPlaces
import com.friday.ai.core.proactive.Facts
import com.friday.ai.core.proactive.Trip
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.remote.WeatherApiService
import com.friday.ai.service.PhoneLocation
import com.friday.ai.service.PromiseKeeper
import com.friday.ai.service.messages.MessengerInbox
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** Gathers [Facts] from the phone. Everything is optional: what can't be read is simply not suggested about. */
// A source each; bundling them would only hide what is looked at.
@Suppress("LongParameterList")
class FactFinder(
    private val context: Context,
    private val calendar: CalendarWriter,
    private val promises: PromiseKeeper,
    private val inbox: MessengerInbox,
    private val weather: WeatherApiService,
    private val prefs: UserPreferenceDao
) {

    private companion object {
        const val TAG = "FactFinder"
        const val HOUR_MS = 60 * 60 * 1000L

        /** Only events this near are worth finding on a map. */
        const val TRIP_AHEAD_MS = 4 * HOUR_MS
        const val MAX_FIX_AGE_MS = HOUR_MS / 2
        const val FIX_TIMEOUT_MS = 8_000L
        const val RAIN_HOURS = 3L
        const val RAIN_CHANCE = 55
        const val PERCENT = 100
    }

    suspend fun find(now: LocalDateTime = LocalDateTime.now(), zone: ZoneId = ZoneId.systemDefault()): Facts {
        val from = now.atZone(zone).toInstant().toEpochMilli()
        val until = now.toLocalDate().plusDays(2).atStartOfDay(zone).toInstant().toEpochMilli()
        val events = calendar.events(from, until).filter { it.startMillis >= from }
        val soon = events.filter { !it.allDay && it.startMillis - from <= TRIP_AHEAD_MS && !it.place.isNullOrBlank() }
        val location = PhoneLocation(context)
        val here = if (soon.isEmpty()) null else location.last(MAX_FIX_AGE_MS) ?: location.fresh(FIX_TIMEOUT_MS)
        val trips = here?.let { fix -> soon.mapNotNull { trip(it, fix.latitude, fix.longitude) } }.orEmpty()
        val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        return Facts(
            now = now, zone = zone, events = events, trips = trips,
            promises = promises.open(), chats = inbox.chats(),
            nextAlarm = context.getSystemService(AlarmManager::class.java)?.nextAlarmClock?.triggerTime
                ?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone) },
            battery = percent(battery), charging = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0,
            wet = here != null && trips.isNotEmpty() && rainAhead(here.latitude, here.longitude, now),
            russian = (prefs.get("prefer_russian") ?: "true") == "true"
        )
    }

    private fun percent(battery: Intent?): Int {
        val level = battery?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
        val scale = battery?.getIntExtra(BatteryManager.EXTRA_SCALE, PERCENT) ?: PERCENT
        return if (level < 0 || scale <= 0) PERCENT else level * PERCENT / scale
    }

    /** Looked up by Android's own geocoder; a video call's link or "кабинет 204" finds nothing, rightly. */
    @Suppress("DEPRECATION") // the listener version needs Android 13
    private fun trip(event: CalendarEvent, latitude: Double, longitude: Double): Trip? {
        val place = event.place?.takeIf { "://" !in it && Geocoder.isPresent() } ?: return null
        return try {
            Geocoder(context, Locale.getDefault()).getFromLocationName(place, 1)?.firstOrNull()?.let {
                Trip(event, ErrandPlaces.distanceMeters(latitude, longitude, it.latitude, it.longitude))
            }
        } catch (e: IOException) {
            Log.w(TAG, "Could not place an event: ${e.message}")
            null
        }
    }

    private suspend fun rainAhead(latitude: Double, longitude: Double, now: LocalDateTime): Boolean {
        val forecast = weather.forecast(WeatherApiService.Place("", latitude, longitude), days = 1) ?: return false
        val soon = forecast.hours.filter { !it.time.isBefore(now) && it.time.isBefore(now.plusHours(RAIN_HOURS)) }
        return soon.any { (it.precipitationChance ?: 0) >= RAIN_CHANCE }
    }
}
