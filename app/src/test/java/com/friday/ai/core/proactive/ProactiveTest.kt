// Long lines on purpose: fixtures and spoken sentences are kept whole.
@file:Suppress("MaxLineLength")

package com.friday.ai.core.proactive

import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.core.messages.Conversation
import com.friday.ai.core.messages.InboxMessage
import com.friday.ai.core.proactive.ProactivePolicy.Way
import com.friday.ai.data.local.entity.PromiseEntity
import java.time.LocalDateTime
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactivePolicyTest {

    private val noon = LocalDateTime.of(2026, 12, 26, 12, 0)
    private val s = Suggestion(SuggestionKind.PROMISE, "promise:1", "Вы обещали маме перезвонить.")
    private val ready = Moment(noon, screenOn = true, locked = false, canSpeak = true)

    private fun way(m: Moment, said: List<Said> = emptyList(), off: Set<SuggestionKind> = emptySet()) = ProactivePolicy.way(s, m, said, off)

    @Test
    fun `aloud when only the owner hears it, or is looking at the phone`() {
        assertEquals(Way.VOICE, way(ready))
        assertEquals(Way.VOICE, way(ready.copy(screenOn = false, locked = true, privateAudio = true)))
        assertEquals("lying on a table", Way.NOTIFICATION, way(ready.copy(screenOn = false, locked = true)))
        assertEquals(Way.NOTIFICATION, way(ready.copy(canSpeak = false)))
    }

    @Test
    fun `at night, on a call and in do not disturb it is only shown`() {
        listOf(
            ready.copy(now = noon.withHour(23)), ready.copy(now = noon.withHour(7)), ready.copy(doNotDisturb = true),
            ready.copy(inCall = true), ready.copy(inConversation = true)
        ).forEach { assertEquals("$it", Way.NOTIFICATION, way(it.copy(privateAudio = true))) }
        assertEquals(Way.VOICE, way(ready.copy(now = noon.withHour(8))))
    }

    @Test
    fun `nothing twice, not too much in a day, and never what was switched off`() {
        assertEquals(Way.NOTHING, way(ready, said = listOf(Said("promise:1", SuggestionKind.PROMISE, noon.minusDays(3)))))
        val full = List(ProactivePolicy.PER_DAY) { Said("x$it", SuggestionKind.EVENT, noon) }
        assertEquals(Way.NOTHING, way(ready, said = full))
        assertEquals("yesterday doesn't count", Way.VOICE, way(ready, said = full.map { it.copy(at = noon.minusDays(1)) }))
        assertEquals(Way.NOTHING, way(ready, off = setOf(SuggestionKind.PROMISE)))
    }
}

class SuggestionsTest {

    private val now = LocalDateTime.of(2026, 12, 26, 14, 0)
    private fun ms(at: LocalDateTime) = at.toInstant(ZoneOffset.UTC).toEpochMilli()
    private fun event(title: String, at: LocalDateTime) = CalendarEvent(7, title, ms(at), ms(at) + 3_600_000)
    private fun facts(at: LocalDateTime = now) = Facts(at, ZoneOffset.UTC)
    private fun said(f: Facts) = Suggestions.of(f).map { it.text }

    @Test
    fun `time to leave counts the way there`() {
        val doctor = event("врач", now.plusMinutes(35))
        val f = facts().copy(events = listOf(doctor), trips = listOf(Trip(doctor, meters = 6_000)))
        assertEquals("Пора выходить: «врач» в 14:35, ехать примерно 30 минут.", said(f).first())
        assertTrue(said(f.copy(wet = true)).first().endsWith("Возьмите зонт: обещают осадки."))
        assertTrue("too early", said(f.copy(now = now.minusHours(1))).isEmpty())
        assertTrue("already there", said(f.copy(trips = listOf(Trip(doctor, meters = 100)))).isEmpty())
    }

    @Test
    fun `an event with no address is announced a quarter of an hour ahead`() {
        val call = event("созвон", now.plusMinutes(12))
        assertEquals("Через 12 минут: «созвон».", said(facts().copy(events = listOf(call))).single())
        assertTrue(said(facts().copy(events = listOf(event("созвон", now.plusMinutes(40))))).isEmpty())
    }

    @Test
    fun `a promise comes up when it is due, once`() {
        val p = PromiseEntity(3, "маме", "перезвоню вечером", dueAt = ms(now.plusMinutes(20)))
        assertEquals("Вы обещали (маме): «перезвоню вечером».", said(facts().copy(promises = listOf(p))).single())
        assertTrue(said(facts().copy(promises = listOf(p.copy(remindedAt = 1)))).isEmpty())
        assertTrue(said(facts().copy(promises = listOf(p.copy(dueAt = ms(now.plusHours(3)))))).isEmpty())
        assertTrue("no time was named", said(facts().copy(promises = listOf(p.copy(dueAt = null)))).isEmpty())
    }

    @Test
    fun `an early day without an alarm is noticed in the evening`() {
        val evening = now.withHour(21)
        val early = event("рейс", now.plusDays(1).withHour(7))
        val f = facts(evening).copy(events = listOf(early))
        assertEquals("Завтра в 7:00 «рейс», а будильника нет. Скажите, на сколько поставить.", said(f).single())
        assertTrue(said(f.copy(nextAlarm = now.plusDays(1).withHour(5))).isEmpty())
        assertFalse("an alarm after it begins is no help", said(f.copy(nextAlarm = now.plusDays(1).withHour(9))).isEmpty())
        assertTrue("not at lunch", said(f.copy(now = now)).isEmpty())
    }

    @Test
    fun `a person who asked and waits is named, their words are not read out`() {
        fun chat(text: String, group: Boolean = false, hours: Long = 2) = Conversation(
            "k", "com.whatsapp", "WhatsApp", "Мама", listOf(InboxMessage("Мама", text, 0)), canReply = true,
            updatedAt = ms(now.minusHours(hours)), isGroup = group
        )
        assertEquals("Мама ждёт ответа в WhatsApp. Прочитать?", said(facts().copy(chats = listOf(chat("Ты приедешь?")))).single())
        assertTrue(said(facts().copy(chats = listOf(chat("Хорошо")))).isEmpty())
        assertTrue(said(facts().copy(chats = listOf(chat("Кто идёт?", group = true)))).isEmpty())
        assertTrue(said(facts().copy(chats = listOf(chat("Ты приедешь?", hours = 0)))).isEmpty())
    }

    @Test
    fun `a low battery matters when something is coming up`() {
        val f = facts().copy(battery = 15, events = listOf(event("такси", now.plusHours(2))))
        assertEquals("Заряда 15 %, а в 16:00 «такси». Поставьте телефон на зарядку.", said(f).single())
        assertTrue(said(f.copy(charging = true)).isEmpty())
        assertTrue(said(f.copy(events = emptyList())).isEmpty())
    }

    @Test
    fun `travel time is rough and rounded up`() {
        assertEquals(10, Travel.minutes(500))
        assertEquals(30, Travel.minutes(6_000))
        assertEquals(70, Travel.minutes(50_000))
    }
}
