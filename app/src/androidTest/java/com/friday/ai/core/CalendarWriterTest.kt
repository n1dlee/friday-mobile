package com.friday.ai.core

import android.Manifest
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.provider.CalendarContract
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.time.LocalDate
import java.time.ZoneId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * One repeat is moved or deleted in Android's real calendar, and the rest of
 * the series is still there. Works in a calendar of its own and removes it.
 */
@RunWith(AndroidJUnit4::class)
class CalendarWriterTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val writer = CalendarWriter(context)
    private val zone = ZoneId.systemDefault()
    private val first = LocalDate.now().plusDays(1)
    private var calendar = 0L

    /** Only a sync adapter may make a calendar or give an event a server id. */
    private fun asSync(uri: Uri): Uri = uri.buildUpon()
        .appendQueryParameter(CalendarContract.CALLER_IS_SYNCADAPTER, "true")
        .appendQueryParameter(Calendars.ACCOUNT_NAME, ACCOUNT)
        .appendQueryParameter(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL).build()

    @Before
    fun makeCalendar() {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
            .forEach { automation.grantRuntimePermission(context.packageName, it) }
        val values = ContentValues().apply {
            put(Calendars.ACCOUNT_NAME, ACCOUNT)
            put(Calendars.ACCOUNT_TYPE, CalendarContract.ACCOUNT_TYPE_LOCAL)
            put(Calendars.OWNER_ACCOUNT, ACCOUNT)
            put(Calendars.NAME, ACCOUNT)
            put(Calendars.CALENDAR_DISPLAY_NAME, ACCOUNT)
            put(Calendars.CALENDAR_COLOR, 1)
            put(Calendars.CALENDAR_ACCESS_LEVEL, Calendars.CAL_ACCESS_OWNER)
            put(Calendars.VISIBLE, 1)
            put(Calendars.SYNC_EVENTS, 1)
        }
        calendar = ContentUris.parseId(context.contentResolver.insert(asSync(Calendars.CONTENT_URI), values)!!)
    }

    @After
    fun removeCalendar() {
        context.contentResolver.delete(asSync(ContentUris.withAppendedId(Calendars.CONTENT_URI, calendar)), null, null)
    }

    private fun at(day: Int, hour: Int) = first.plusDays(day.toLong()).atTime(hour, 0).atZone(zone).toInstant().toEpochMilli()

    private fun daily(syncId: String?) {
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendar)
            put(Events.TITLE, TITLE)
            put(Events.DTSTART, at(0, 9))
            put(Events.DURATION, "P1800S")
            put(Events.RRULE, "FREQ=DAILY")
            put(Events.EVENT_TIMEZONE, zone.id)
            syncId?.let { put(Events._SYNC_ID, it) }
        }
        context.contentResolver.insert(asSync(Events.CONTENT_URI), values)
    }

    private fun starts() = writer.events(at(0, 0), at(4, 0)).filter { it.title == TITLE }.map { it.startMillis }

    private fun oneRepeatChangesAlone(syncId: String?) {
        daily(syncId)
        assertEquals((0..3).map { at(it, 9) }, starts())

        val second = writer.events(at(1, 0), at(2, 0)).single { it.title == TITLE }
        assertTrue(second.recurring)
        assertTrue(writer.reschedule(second, at(1, 14)))
        assertEquals("only the second day moved", listOf(at(0, 9), at(1, 14), at(2, 9), at(3, 9)), starts())

        val third = writer.events(at(2, 0), at(3, 0)).single { it.title == TITLE }
        assertTrue(writer.cancel(third))
        assertEquals("only the third day is gone", listOf(at(0, 9), at(1, 14), at(3, 9)), starts())
    }

    @Test
    fun aRepeatOfAnEventOnlyOnThisPhone() = oneRepeatChangesAlone(syncId = null)

    @Test
    fun aRepeatOfASyncedEvent() = oneRepeatChangesAlone(syncId = "server-1")

    private companion object {
        const val ACCOUNT = "friday-test"
        const val TITLE = "friday test standup"
    }
}
