package com.friday.ai.core.memory

import com.friday.ai.core.CommandRouter
import com.friday.ai.data.local.entity.MemoryEntity
import com.friday.ai.domain.model.CommandResult
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPickerTest {

    private fun fact(key: String, value: String, category: String = "fact") =
        MemoryEntity(category = category, key = key, value = value, source = "test")

    private val trifles = List(40) { fact("trifle_$it", "мелочь номер $it") }

    @Test
    fun `an old fact comes back when the question is about it`() {
        val all = trifles + fact("told_1", "машина на третьем уровне парковки") + fact("name", "Дамиан")
        val picked = MemoryPicker.pick("где моя машина?", all).map { it.value }
        assertTrue("машина на третьем уровне парковки" in picked)
        assertTrue("who the owner is always goes", "Дамиан" in picked)
        assertTrue(picked.size <= MemoryPicker.LIMIT)
    }

    @Test
    fun `corrections always go, and the closest facts first`() {
        val all = trifles + fact("c1", "не пьёт кофе", MemoryPicker.CORRECTION) +
            fact("a", "любит зелёный чай") + fact("b", "любит зелёный чай с мятой по утрам")
        assertTrue(MemoryPicker.pick("привет", all).any { it.value == "не пьёт кофе" })
        assertEquals("b", MemoryPicker.about("зелёный чай с мятой", all).first().key)
    }

    @Test
    fun `a question that names nothing gets a few of the newest`() {
        assertEquals(trifles.take(6), MemoryPicker.pick("а?", trifles))
    }
}

class MemoryRequestsTest {

    private val router = CommandRouter()

    @Test
    fun `remember and forget go straight to memory, word for word`() {
        val kept = router.route("запомни, что машина на третьем уровне") as CommandResult.Remember
        assertEquals("машина на третьем уровне", kept.text)
        assertEquals(CommandResult.Forget("машину"), router.route("забудь про машину"))
        assertTrue(router.route("забудь") is CommandResult.ChatMessage)
        assertTrue(router.route("запомни заметку купить хлеб") is CommandResult.CreateNote)
    }

    @Test
    fun `promises are listed and ticked off`() {
        assertEquals(CommandResult.ListPromises, router.route("что я обещал?"))
        assertEquals("маме", (router.route("я перезвонил маме") as CommandResult.KeepPromise).words)
    }
}

class PromisesTest {

    /** A Saturday morning. */
    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)

    @Test
    fun `an action towards someone is a promise, with its time`() {
        val p = Promises.inMessage("маме", "Перезвоню вечером", now)!!
        assertEquals("маме", p.who)
        assertEquals(now.withHour(20), p.due)
        val tomorrow = LocalDateTime.of(2026, 12, 27, 20, 0)
        assertEquals(tomorrow, Promises.inMessage(null, "завтра пришлю договор", now)!!.due)
        assertEquals(now.plusHours(1), Promises.inMessage("Анна", "наберу через час", now)!!.due)
        assertNull(Promises.inMessage("Анна", "скину фото", now)!!.due)
    }

    @Test
    fun `news, conditions and refusals are not promises`() {
        listOf(
            "буду в семь", "уже еду", "не перезвоню", "если успею, пришлю", "может, позвоню", "позвоню?"
        ).forEach { assertNull(it, Promises.inMessage("маме", it, now)) }
    }

    @Test
    fun `what the owner tells friday outright`() {
        val p = Promises.told("Я обещал Андрею прислать договор завтра", now)!!
        assertEquals("Андрею", p.who)
        assertEquals("прислать договор завтра", p.what)
        assertEquals(LocalDateTime.of(2026, 12, 27, 20, 0), p.due)
        assertNull(Promises.told("Андрей обещал прислать договор", now))
        assertNull("a question", Promises.told("что я обещал", now))
    }

    @Test
    fun `done is matched to the person or the thing`() {
        assertTrue(Promises.matches("маме", "мама", "перезвоню вечером"))
        assertTrue(Promises.matches("договор", "Андрей", "прислать договор завтра"))
        assertFalse(Promises.matches("Андрею", "мама", "перезвоню вечером"))
    }
}
