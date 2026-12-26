package com.friday.ai.core

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import java.util.TimeZone

/**
 * Writes calendar events straight to the provider, without bouncing the user
 * through the calendar app's "save?" screen.
 *
 * Opening the editor for confirmation is the safe default, but it defeats the
 * point of a voice assistant — you say "напомни завтра в 15:00" and then still
 * have to pick up the phone and tap save. Bixby just saves it. So does this,
 * when the permission is there; otherwise it falls back to the editor.
 */
@Suppress("TooManyFunctions") // one per thing that can be done to a calendar
class CalendarWriter(private val context: Context) {

    private companion object {
        const val TAG = "CalendarWriter"
        const val HOUR_MS = 60 * 60 * 1000L
        const val DAY_MS = 24 * HOUR_MS

        /** How far ahead "upcoming" looks; a repeating event has no end of its own to stop at. */
        const val HORIZON_MS = 60 * DAY_MS

        val INSTANCE_COLUMNS = arrayOf(
            CalendarContract.Instances.EVENT_ID,
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.RRULE,
            CalendarContract.Instances.RDATE,
            CalendarContract.Instances.EVENT_LOCATION
        )

        /** Shown calendars only; nothing declined or cancelled. */
        const val INSTANCE_FILTER = "${CalendarContract.Instances.VISIBLE} = 1 AND " +
            "(${CalendarContract.Instances.SELF_ATTENDEE_STATUS} IS NULL OR " +
            "${CalendarContract.Instances.SELF_ATTENDEE_STATUS} != " +
            "${CalendarContract.Attendees.ATTENDEE_STATUS_DECLINED}) AND " +
            "(${CalendarContract.Instances.STATUS} IS NULL OR " +
            "${CalendarContract.Instances.STATUS} != ${CalendarContract.Events.STATUS_CANCELED})"
    }

    /**
     * One occurrence of an event in the calendar.
     *
     * @param originalStart when the calendar itself says this occurrence
     *   begins; names one repeat of a series. Differs from [startMillis] only
     *   for all-day events, which are stored in UTC.
     */
    data class CalendarEvent(
        val id: Long,
        val title: String,
        val startMillis: Long,
        val endMillis: Long,
        val allDay: Boolean = false,
        val recurring: Boolean = false,
        val originalStart: Long = startMillis,
        /** Where it is, as written in the calendar. */
        val place: String? = null
    ) {
        val durationMillis: Long get() = (endMillis - startMillis).coerceAtLeast(0L)
    }

    private val series by lazy { CalendarSeries(context.contentResolver) }

    fun hasPermission(): Boolean =
        ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
                PackageManager.PERMISSION_GRANTED

    /**
     * Inserts the event silently.
     *
     * @return the new event id, or null if it couldn't be written (no
     *         permission, no writable calendar, provider refused).
     */
    fun insert(
        title: String,
        startMillis: Long,
        endMillis: Long,
        reminderMinutes: Int = DateTimeParser.DEFAULT_REMINDER_MINUTES
    ): Long? {
        if (!hasPermission()) {
            Log.w(TAG, "Calendar permission not granted")
            return null
        }

        val calendarId = findWritableCalendarId() ?: run {
            Log.w(TAG, "No writable calendar on this device")
            return null
        }

        return try {
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, title)
                put(CalendarContract.Events.DTSTART, startMillis)
                put(CalendarContract.Events.DTEND, endMillis)
                put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
                put(CalendarContract.Events.HAS_ALARM, 1)
            }
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
                ?: return null
            val eventId = ContentUris.parseId(uri)
            setReminder(eventId, reminderMinutes)
            Log.i(TAG, "Saved event $eventId to calendar $calendarId")
            eventId
        } catch (e: Exception) {
            Log.e(TAG, "Insert failed: ${e.message}")
            null
        }
    }

    /**
     * Moves [event] to [newStartMillis], keeping how long it lasts. Returns
     * false if the event is gone or the provider refused.
     *
     * Of a repeating event only this occurrence moves: "перенеси планёрку на
     * 11" is about the next one, not every Monday from now on.
     */
    fun reschedule(event: CalendarEvent, newStartMillis: Long): Boolean {
        if (!hasPermission()) return false
        // Given an hour, an all-day event becomes an ordinary one of an hour.
        val duration = event.durationMillis.takeIf { it > 0 && !event.allDay } ?: HOUR_MS
        return try {
            if (event.recurring) series.move(event, newStartMillis, duration, TimeZone.getDefault().id)
            else moveSingle(event, newStartMillis, duration)
        } catch (e: Exception) {
            Log.e(TAG, "Reschedule failed: ${e.message}")
            false
        }
    }

    private fun moveSingle(event: CalendarEvent, start: Long, duration: Long): Boolean {
        val values = ContentValues().apply {
            put(CalendarContract.Events.DTSTART, start)
            put(CalendarContract.Events.DTEND, start + duration)
            put(CalendarContract.Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
            put(CalendarContract.Events.ALL_DAY, 0)
        }
        val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id)
        val rows = context.contentResolver.update(uri, values, null, null)
        Log.i(TAG, "Rescheduled event ${event.id} (rows=$rows)")
        return rows > 0
    }

    /** Deletes [event]; of a repeating event only this occurrence. */
    fun cancel(event: CalendarEvent): Boolean {
        if (!hasPermission()) return false
        return try {
            if (event.recurring) {
                series.cancel(event)
            } else {
                val uri = ContentUris.withAppendedId(CalendarContract.Events.CONTENT_URI, event.id)
                context.contentResolver.delete(uri, null, null) > 0
            }
        } catch (e: Exception) {
            Log.e(TAG, "Delete failed: ${e.message}")
            false
        }
    }

    /**
     * Replaces the event's reminders with a single one [minutesBefore] ahead.
     * Replacing rather than adding avoids stacking duplicate alerts each time
     * the user changes their mind about the lead time.
     */
    fun setReminder(eventId: Long, minutesBefore: Int): Boolean {
        if (!hasPermission()) return false
        return try {
            context.contentResolver.delete(
                CalendarContract.Reminders.CONTENT_URI,
                "${CalendarContract.Reminders.EVENT_ID}=?",
                arrayOf(eventId.toString())
            )
            val values = ContentValues().apply {
                put(CalendarContract.Reminders.EVENT_ID, eventId)
                put(CalendarContract.Reminders.MINUTES, minutesBefore.coerceAtLeast(0))
                put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
            }
            context.contentResolver.insert(CalendarContract.Reminders.CONTENT_URI, values) != null
        } catch (e: Exception) {
            Log.w(TAG, "Could not set the reminder: ${e.message}")
            false
        }
    }

    /** Events that have yet to begin, soonest first — the pool a "move it" command searches. */
    fun upcomingEvents(fromMillis: Long = System.currentTimeMillis(), limit: Int = 25): List<CalendarEvent> =
        events(fromMillis, fromMillis + HORIZON_MS).filter { it.startMillis >= fromMillis }.take(limit)

    /**
     * Everything on between [from] and [until], soonest first, each repeat of
     * a repeating event on its own.
     *
     * Read from Instances, not Events: an Events row holds only the first day
     * of a series, so a weekly meeting begun last year was never "today" and
     * was missing from every briefing. Calendars the owner has hidden and
     * invitations they declined are left out.
     */
    fun events(from: Long, until: Long): List<CalendarEvent> {
        if (!hasPermission()) return emptyList()
        // Asked for a day more on each side: all-day events are stored in UTC
        // and may only land in the window once they are put in local time.
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().let {
            ContentUris.appendId(it, from - DAY_MS)
            ContentUris.appendId(it, until + DAY_MS)
            it.build()
        }
        return try {
            context.contentResolver.query(uri, INSTANCE_COLUMNS, INSTANCE_FILTER, null, null)?.use { c ->
                val found = mutableListOf<CalendarEvent>()
                while (c.moveToNext()) found += instance(c)
                found.filter { CalendarTimes.overlaps(it, from, until) }.sortedBy { it.startMillis }
            }.orEmpty()
        } catch (e: Exception) {
            Log.e(TAG, "Could not list events: ${e.message}")
            emptyList()
        }
    }

    private fun instance(c: Cursor): CalendarEvent {
        fun text(column: String): String? = c.getString(c.getColumnIndexOrThrow(column))
        fun number(column: String): Long = c.getLong(c.getColumnIndexOrThrow(column))
        val begin = number(CalendarContract.Instances.BEGIN)
        val end = number(CalendarContract.Instances.END).takeIf { it > begin } ?: (begin + HOUR_MS)
        val allDay = number(CalendarContract.Instances.ALL_DAY) == 1L
        return CalendarEvent(
            id = number(CalendarContract.Instances.EVENT_ID),
            title = text(CalendarContract.Instances.TITLE)?.trim().orEmpty(),
            startMillis = if (allDay) CalendarTimes.localMidnight(begin) else begin,
            endMillis = if (allDay) CalendarTimes.localMidnight(end) else end,
            allDay = allDay,
            recurring = !text(CalendarContract.Instances.RRULE).isNullOrBlank() ||
                !text(CalendarContract.Instances.RDATE).isNullOrBlank(),
            originalStart = begin,
            place = text(CalendarContract.Instances.EVENT_LOCATION)?.trim()?.ifEmpty { null }
        )
    }

    /**
     * Picks a calendar the app is actually allowed to write to, preferring the
     * primary one so events land where the user expects to see them.
     */
    private fun findWritableCalendarId(): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL,
            CalendarContract.Calendars.VISIBLE
        )
        return try {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI, projection, null, null, null
            )?.use { cursor ->
                var fallback: Long? = null
                val idIdx = cursor.getColumnIndex(CalendarContract.Calendars._ID)
                val primaryIdx = cursor.getColumnIndex(CalendarContract.Calendars.IS_PRIMARY)
                val accessIdx = cursor.getColumnIndex(CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL)

                while (cursor.moveToNext()) {
                    val access = if (accessIdx >= 0) cursor.getInt(accessIdx) else 0
                    if (access < CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR) continue

                    val id = cursor.getLong(idIdx)
                    val isPrimary = primaryIdx >= 0 && cursor.getInt(primaryIdx) == 1
                    if (isPrimary) return@use id
                    if (fallback == null) fallback = id
                }
                fallback
            }
        } catch (e: Exception) {
            Log.e(TAG, "Could not list calendars: ${e.message}")
            null
        }
    }
}

/** The calendar's times put in the phone's own zone. Free of Android calls, so it can be tested. */
object CalendarTimes {

    /**
     * An all-day event is stored as midnight UTC of its day. Read as a moment
     * it is the evening before in New York; what is meant is that day, here.
     */
    fun localMidnight(utcMillis: Long, zone: ZoneId = ZoneId.systemDefault()): Long =
        Instant.ofEpochMilli(utcMillis).atZone(ZoneOffset.UTC).toLocalDate()
            .atStartOfDay(zone).toInstant().toEpochMilli()

    /** Whether [e] is on at any moment from [from] up to, but not including, [until]. */
    fun overlaps(e: CalendarWriter.CalendarEvent, from: Long, until: Long): Boolean =
        e.startMillis < until && e.endMillis > from
}
