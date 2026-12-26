package com.friday.ai.service.proactive

import android.app.NotificationManager
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.provider.CalendarContract.Calendars
import android.provider.CalendarContract.Events
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.friday.ai.core.proactive.SuggestionKind
import java.util.TimeZone
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.koin.java.KoinJavaComponent.get

/**
 * An event in twelve minutes, in Android's own calendar, is found and
 * brought up once. Needs calendar access and a calendar to write to; run
 * with the app kept (`am instrument --no-restart`).
 */
@RunWith(AndroidJUnit4::class)
class ProactiveEngineTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val engine: ProactiveEngine = get(ProactiveEngine::class.java)
    private val log: ProactiveLog = get(ProactiveLog::class.java)
    private var event = 0L

    private fun calendar(): Long? = context.contentResolver.query(
        Calendars.CONTENT_URI, arrayOf(Calendars._ID), null, null, null
    )?.use { if (it.moveToFirst()) it.getLong(0) else null }

    @After
    fun removeEvent() {
        if (event != 0L) context.contentResolver.delete(ContentUris.withAppendedId(Events.CONTENT_URI, event), null, null)
    }

    @Test
    fun anUpcomingEventIsBroughtUpOnce() = runBlocking {
        val calendar = calendar()
        assumeTrue("no calendar on this phone", calendar != null)
        val start = System.currentTimeMillis() + IN_MS
        val values = ContentValues().apply {
            put(Events.CALENDAR_ID, calendar)
            put(Events.TITLE, "friday test call")
            put(Events.DTSTART, start)
            put(Events.DTEND, start + IN_MS)
            put(Events.EVENT_TIMEZONE, TimeZone.getDefault().id)
        }
        event = ContentUris.parseId(context.contentResolver.insert(Events.CONTENT_URI, values)!!)
        val before = log.said().size

        engine.check()
        val said = log.said().drop(before)
        Log.i("ProactiveEngineTest", "said: $said; found: " + get<FactFinder>(FactFinder::class.java).find().events)
        assertEquals(listOf(SuggestionKind.EVENT), said.map { it.kind })
        assertTrue(said.single().id.startsWith("event:$event@"))

        engine.check()
        assertEquals("brought up again", 1, log.said().drop(before).count { it.id == said.single().id })
        context.getSystemService(NotificationManager::class.java).activeNotifications
            .forEach { Log.i("ProactiveEngineTest", "shown: " + it.notification.extras.getCharSequence("android.text")) }
    }

    private companion object {
        const val IN_MS = 12 * 60 * 1000L
    }
}
