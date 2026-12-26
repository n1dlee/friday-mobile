package com.friday.ai.core

import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.domain.model.CommandResult
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CalendarSpeechTest {

    /** A Saturday. */
    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)
    private val today: LocalDate = now.toLocalDate()

    private fun ask(text: String) =
        (CommandRouter { now }.route(text) as CommandResult.LookUpCalendar).let { it.from to it.until }

    @Test
    fun `a day is asked for in many ways`() {
        val tomorrow = today.plusDays(1)
        listOf(
            "что у меня завтра?", "какие у меня планы на завтра", "мои встречи завтра", "что запланировано на завтра"
        ).forEach { assertEquals(it, tomorrow to tomorrow, ask(it)) }
        val thursday = LocalDate.of(2026, 12, 31)
        assertEquals(thursday to thursday, ask("какие встречи в четверг?"))
    }

    @Test
    fun `today's own weekday means today, weeks and weekends are stretches`() {
        assertEquals(today to today, ask("что у меня в субботу"))
        assertEquals(today to today.plusDays(1), ask("планы на выходные"))
        assertEquals(today.plusDays(2) to today.plusDays(8), ask("планы на следующую неделю"))
    }

    @Test
    fun `other questions are left to the rest of friday`() {
        assertNull(CalendarQuestion.parse("что сегодня", today))
        assertNull(CalendarQuestion.parse("какая погода завтра", today))
        assertNull(CalendarQuestion.parse("что у меня с рукой", today))
    }

    @Test
    fun `cancelling names the event and maybe the day`() {
        fun cancel(text: String) = CommandRouter { now }.route(text)
        assertEquals(CommandResult.CancelEvent("с врачом", today.plusDays(1)), cancel("отмени встречу с врачом завтра"))
        assertEquals(CommandResult.CancelEvent("планёрка", null), cancel("удали событие планёрка"))
        assertEquals(CommandResult.CancelEvent(null, null), cancel("отмени встречу"))
        assertEquals(CommandResult.CancelEvent("dentist", null), cancel("cancel the meeting with dentist"))
    }

    private fun event(title: String, day: Int, hour: Int, allDay: Boolean = false): CalendarEvent {
        val at = LocalDateTime.of(2026, 12, day, hour, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        return CalendarEvent(1, title, at, at + 3_600_000, allDay)
    }

    private fun tell(events: List<CalendarEvent>, from: LocalDate, until: LocalDate, russian: Boolean = true) =
        CalendarSpeech.tell(events, from, until, now, russian, ZoneOffset.UTC)

    @Test
    fun `days are read one after another`() {
        val events = listOf(event("врач", 27, 15), event("праздник", 28, 0, allDay = true), event("планёрка", 28, 10))
        assertEquals(
            "Завтра: врач в 15:00. Послезавтра: праздник, планёрка в 10:00.", tell(events, today, today.plusDays(3))
        )
        assertEquals("Tomorrow: врач at 15:00.", tell(events.take(1), today, today.plusDays(1), russian = false))
    }

    @Test
    fun `an empty day is said to be empty`() {
        assertEquals("Завтра в календаре пусто.", tell(emptyList(), today.plusDays(1), today.plusDays(1)))
        assertEquals("На эти дни в календаре пусто.", tell(emptyList(), today, today.plusDays(1)))
    }

    @Test
    fun `an hour and half an hour need no number`() {
        assertEquals(now.plusHours(1), DateTimeParser.parse("через час", now)!!.instant)
        assertEquals(now.plusMinutes(30), DateTimeParser.parse("через полчаса", now)!!.instant)
        assertEquals(now.plusHours(2), DateTimeParser.parse("через 2 часа", now)!!.instant)
    }
}
