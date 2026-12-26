package com.friday.ai.core

import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.provider.CalendarContract.Events
import com.friday.ai.core.CalendarWriter.CalendarEvent
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

/**
 * Changes one occurrence of a repeating event and leaves the others alone.
 *
 * Android has an "exception" for that, but it only works for an event the
 * server already knows: made on one that has not been synced — or that
 * lives in the phone's own calendar and never will be — it hides the whole
 * series (seen on Android 15). For those the day is excluded from the
 * series instead, and a moved occurrence becomes an event of its own.
 */
internal class CalendarSeries(private val resolver: ContentResolver) {

    private class Master(val synced: Boolean, val row: ContentValues)

    private companion object {
        const val MS_PER_SECOND = 1000L
        val utc: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'").withZone(ZoneOffset.UTC)

        /** What decides when the series happens; Android recounts it only when these are written too. */
        val TIMING = arrayOf(Events.DTSTART, Events.DURATION, Events.EVENT_TIMEZONE, Events.RRULE, Events.RDATE)

        /** What a moved occurrence keeps. */
        val KEPT = arrayOf(Events.CALENDAR_ID, Events.TITLE, Events.EVENT_LOCATION, Events.DESCRIPTION)
    }

    fun move(event: CalendarEvent, start: Long, duration: Long, zone: String): Boolean {
        val master = master(event.id) ?: return false
        val time = ContentValues().apply {
            put(Events.DTSTART, start)
            put(Events.EVENT_TIMEZONE, zone)
            put(Events.ALL_DAY, 0)
        }
        if (master.synced) {
            time.put(Events.DURATION, "P${duration / MS_PER_SECOND}S")
            return except(event, time)
        }
        KEPT.forEach { column -> master.row.getAsString(column)?.let { time.put(column, it) } }
        time.put(Events.DTEND, start + duration)
        // The new one first: if the day could not be excluded, it is taken back and nothing has changed.
        val moved = resolver.insert(Events.CONTENT_URI, time)
        val excluded = moved != null && exclude(event, master)
        if (moved != null && !excluded) resolver.delete(moved, null, null)
        return excluded
    }

    fun cancel(event: CalendarEvent): Boolean {
        val master = master(event.id) ?: return false
        return if (master.synced) {
            except(event, ContentValues().apply { put(Events.STATUS, Events.STATUS_CANCELED) })
        } else {
            exclude(event, master)
        }
    }

    private fun except(event: CalendarEvent, change: ContentValues): Boolean {
        change.put(Events.ORIGINAL_INSTANCE_TIME, event.originalStart)
        return resolver.insert(ContentUris.withAppendedId(Events.CONTENT_EXCEPTION_URI, event.id), change) != null
    }

    private fun exclude(event: CalendarEvent, master: Master): Boolean {
        val day = utc.format(Instant.ofEpochMilli(event.originalStart))
        val before = master.row.getAsString(Events.EXDATE)?.ifBlank { null }
        val change = ContentValues().apply {
            TIMING.forEach { column -> master.row.getAsString(column)?.let { put(column, it) } }
            put(Events.EXDATE, listOfNotNull(before, day).joinToString(","))
        }
        return resolver.update(ContentUris.withAppendedId(Events.CONTENT_URI, event.id), change, null, null) > 0
    }

    private fun master(id: Long): Master? {
        val columns = TIMING + KEPT + arrayOf(Events.EXDATE, Events._SYNC_ID)
        val uri = ContentUris.withAppendedId(Events.CONTENT_URI, id)
        return resolver.query(uri, columns, null, null, null)?.use { c ->
            if (!c.moveToFirst()) return null
            val row = ContentValues()
            columns.forEachIndexed { i, column -> c.getString(i)?.let { row.put(column, it) } }
            Master(synced = !row.getAsString(Events._SYNC_ID).isNullOrBlank(), row = row)
        }
    }
}
