package com.friday.ai.command

import com.friday.ai.core.CalendarWriter
import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.data.local.dao.PromiseDao
import com.friday.ai.data.local.entity.MemoryEntity
import com.friday.ai.data.local.entity.PromiseEntity
import com.friday.ai.domain.model.CommandResult
import com.friday.ai.service.FridayMemory
import com.friday.ai.service.PromiseKeeper
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.time.LocalDateTime
import java.time.ZoneOffset
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PersonalActionsTest {

    private var now = LocalDateTime.of(2026, 12, 26, 10, 0)
    private val calendar = mockk<CalendarWriter>(relaxed = true) { every { hasPermission() } returns true }
    private val memory = mockk<FridayMemory>(relaxed = true)
    private val promises = mockk<PromiseKeeper>(relaxed = true)
    private val actions = PersonalActions(calendar, memory, promises, { now }, { ZoneOffset.UTC })

    private val doctor = LocalDateTime.of(2026, 12, 27, 15, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        .let { CalendarEvent(7, "врач", it, it + 3_600_000) }

    @Test
    fun `nothing is deleted before a yes`() = runTest {
        every { calendar.upcomingEvents(any(), any()) } returns listOf(doctor)
        every { calendar.cancel(doctor) } returns true
        assertEquals(
            "Удалить «врач», завтра в 15:00? Да или нет.",
            actions.run(CommandResult.CancelEvent("врач", null), russian = true)
        )
        verify(exactly = 0) { calendar.cancel(any()) }
        assertEquals("Удалила «врач».", actions.answerPending("да", russian = true))
        assertNull("one yes, one event", actions.answerPending("да", russian = true))
    }

    @Test
    fun `no, silence, another request or a late yes delete nothing`() = runTest {
        every { calendar.upcomingEvents(any(), any()) } returns listOf(doctor)
        val ask = suspend { actions.run(CommandResult.CancelEvent("врач", null), russian = true) }
        ask(); assertEquals("Оставляю.", actions.answerPending("нет", russian = true))
        ask(); assertNull(actions.answerPending("какая погода", russian = true))
        ask(); actions.dropPending(); assertNull(actions.answerPending("да", russian = true))
        ask(); now = now.plusMinutes(5); assertNull(actions.answerPending("да", russian = true))
        verify(exactly = 0) { calendar.cancel(any()) }
    }

    @Test
    fun `card numbers are not kept in memory`() = runTest {
        val reply = actions.run(CommandResult.Remember("карта 4111 1111 1111 1111"), russian = true)
        assertTrue(reply, reply.contains("не запоминаю"))
        coVerify(exactly = 0) { memory.remember(any()) }
        assertEquals("Запомнила.", actions.run(CommandResult.Remember("машина на третьем уровне"), russian = true))
        coVerify { memory.remember("машина на третьем уровне") }
    }

    @Test
    fun `forgetting says what was forgotten, and too much is asked about first`() = runTest {
        fun fact(id: Long) = MemoryEntity(id, "told", "k$id", "машина $id", "owner")
        coEvery { memory.about("машину") } returns listOf(fact(1))
        assertEquals("Забыла: «машина 1».", actions.run(CommandResult.Forget("машину"), russian = true))
        coVerify { memory.deleteMemory(1) }
        coEvery { memory.about("всё") } returns List(4) { fact(it + 10L) }
        actions.run(CommandResult.Forget("всё"), russian = true)
        coVerify(exactly = 1) { memory.deleteMemory(any()) }
    }
}

class PromiseKeeperTest {

    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)
    private val dao = mockk<PromiseDao>(relaxed = true)
    private val keeper = PromiseKeeper(dao, { now }, { ZoneOffset.UTC })
    private val message = CommandResult.SendMessage("маме", "перезвоню вечером")

    @Test
    fun `a promise counts when the message is handed over`() = runTest {
        keeper.dictated(message, awaitingYes = false)
        coVerify { dao.insert(match { it.who == "маме" && it.dueAt != null }) }
    }

    @Test
    fun `a message waiting for a yes promises nothing until it goes`() = runTest {
        keeper.dictated(message, awaitingYes = true)
        coVerify(exactly = 0) { dao.insert(any()) }
        keeper.answered(sent = false, stillAsking = false)
        keeper.answered(sent = true, stillAsking = false)
        coVerify(exactly = 0) { dao.insert(any()) }

        keeper.dictated(message, awaitingYes = true)
        keeper.answered(sent = true, stillAsking = true) // the person was chosen, the yes is still to come
        coVerify(exactly = 0) { dao.insert(any()) }
        keeper.answered(sent = true, stillAsking = false)
        coVerify(exactly = 1) { dao.insert(any()) }
    }

    @Test
    fun `a kept promise is ticked off, other news is not`() = runTest {
        coEvery { dao.open() } returns listOf(PromiseEntity(3, "мама", "перезвоню вечером", null))
        assertNull(keeper.keep("Андрею", russian = true))
        assertTrue(keeper.keep("маме", russian = true)!!.startsWith("Отлично, вычёркиваю"))
        coVerify(exactly = 1) { dao.markDone(3) }
    }
}
