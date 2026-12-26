package com.friday.ai.core

import java.time.LocalDateTime
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenWhenTest {

    /** A Saturday. */
    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)

    @Test
    fun `days close by are named, the rest get a weekday and a date`() {
        fun ru(at: LocalDateTime) = SpokenWhen.of(at, now, russian = true)
        assertEquals("сегодня в 15:00", ru(now.withHour(15)))
        assertEquals("завтра в 9:05", ru(LocalDateTime.of(2026, 12, 27, 9, 5)))
        assertEquals("послезавтра в 10:00", ru(now.plusDays(2)))
        assertEquals("во вторник, 29 декабря в 10:00", ru(now.plusDays(3)))
        assertEquals("в четверг, 31 декабря в 9:30", ru(LocalDateTime.of(2026, 12, 31, 9, 30)))
    }

    @Test
    fun `english reads the same moments its own way`() {
        assertEquals("tomorrow at 9:05", SpokenWhen.of(LocalDateTime.of(2026, 12, 27, 9, 5), now, russian = false))
        assertEquals("Thursday, December 31 at 9:30", SpokenWhen.of(LocalDateTime.of(2026, 12, 31, 9, 30), now, false))
    }

    @Test
    fun `an all-day event has no hour`() {
        assertEquals("завтра", SpokenWhen.of(now.plusDays(1), now, russian = true, allDay = true))
    }

    @Test
    fun `reminder lead times take the right form`() {
        assertEquals("за час", SpokenWhen.lead(60, true))
        assertEquals("за 2 часа", SpokenWhen.lead(120, true))
        assertEquals("за 30 минут", SpokenWhen.lead(30, true))
        assertEquals("в момент начала", SpokenWhen.lead(0, true))
        assertEquals("an hour before", SpokenWhen.lead(60, false))
    }

    @Test
    fun `timer lengths are said in words, not m and s`() {
        assertEquals("10 минут", SpokenWhen.length(600, true))
        assertEquals("1 минуту 30 секунд", SpokenWhen.length(90, true))
        assertEquals("1 час 1 минуту", SpokenWhen.length(3_660, true))
        assertEquals("1 minute 30 seconds", SpokenWhen.length(90, false))
    }
}

class CalendarTimesTest {

    private val newYork = ZoneId.of("America/New_York")
    private val tashkent = ZoneId.of("Asia/Tashkent")
    private val christmasUtc = LocalDateTime.of(2026, 12, 25, 0, 0).toInstant(ZoneOffset.UTC).toEpochMilli()

    private fun at(day: Int, hour: Int, zone: ZoneId) =
        LocalDateTime.of(2026, 12, day, hour, 0).atZone(zone).toInstant().toEpochMilli()

    @Test
    fun `an all-day event stays on its own day in every zone`() {
        // Read as a moment, midnight UTC on the 25th is the evening of the 24th in New York.
        assertEquals(at(25, 0, newYork), CalendarTimes.localMidnight(christmasUtc, newYork))
        assertEquals(at(25, 0, tashkent), CalendarTimes.localMidnight(christmasUtc, tashkent))
    }

    @Test
    fun `a day holds what is on during it, not what touches its edge`() {
        fun event(from: Long, to: Long) = CalendarWriter.CalendarEvent(1, "x", from, to)
        val from = at(25, 8, newYork)
        val until = at(26, 0, newYork)
        assertTrue("going on", CalendarTimes.overlaps(event(at(25, 7, newYork), at(25, 9, newYork)), from, until))
        assertTrue(CalendarTimes.overlaps(event(at(25, 20, newYork), at(25, 21, newYork)), from, until))
        assertFalse("over", CalendarTimes.overlaps(event(at(25, 6, newYork), at(25, 8, newYork)), from, until))
        assertFalse("tomorrow", CalendarTimes.overlaps(event(at(26, 0, newYork), at(27, 0, newYork)), from, until))
    }
}
