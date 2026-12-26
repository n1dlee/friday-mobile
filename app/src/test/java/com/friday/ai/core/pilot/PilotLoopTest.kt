// Long lines on purpose: tables of labels and small screens, each kept on one line.
@file:Suppress("MaxLineLength")

package com.friday.ai.core.pilot

import com.friday.ai.core.pilot.PilotElement.Kind
import com.friday.ai.core.pilot.PilotLoop.Outcome
import com.friday.ai.core.pilot.PilotLoop.Why
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotLoopTest {

    /** An app of a few screens: tapping an element leads where [links] says. */
    private class FakePhone(
        private val screens: Map<String, PilotScreen>, var at: String?, private val links: Map<Pair<String, String>, String>
    ) : PilotHands {
        val did = mutableListOf<String>()
        override suspend fun look() = at?.let(screens::get)
        override suspend fun tap(id: Int): Boolean {
            val label = look()!!.elements[id].label
            did += "tap $label"
            links[at!! to label]?.let { at = it }
            return true
        }
        override suspend fun type(id: Int, text: String) = true.also { did += "type $text" }
        override suspend fun enter() = true.also { did += "enter" }
        override suspend fun scroll(down: Boolean) = true.also { did += "scroll" }
        override suspend fun back() = true.also { did += "back" }
        override suspend fun open(app: String) = true.also { did += "open $app"; if (app == "chat") at = "chat" }
    }

    private fun button(label: String) = PilotElement(Kind.BUTTON, label)

    private val feed = PilotScreen("social", "Соцсеть", listOf(button("Профиль"), button("Нравится")))
    private val liked = PilotScreen("social", "Соцсеть", listOf(button("Профиль"), button("Больше не нравится")))
    private val chat = PilotScreen("chat", "Чат", listOf(PilotElement(Kind.FIELD, "буду в семь"), button("Отправить")))
    private val sent = PilotScreen("chat", "Чат", listOf(PilotElement(Kind.FIELD, "Сообщение", empty = true), button("Микрофон")))
    private val bank = PilotScreen("com.somebank", "Банк", listOf(button("Далее")))
    private val login = PilotScreen("social", "Соцсеть", listOf(PilotElement(Kind.FIELD, "", secret = true)))

    private fun phone(at: String?) = FakePhone(
        mapOf("feed" to feed, "liked" to liked, "chat" to chat, "sent" to sent, "bank" to bank, "login" to login), at,
        mapOf(("feed" to "Нравится") to "liked", ("chat" to "Отправить") to "sent", ("feed" to "Профиль") to "bank")
    )

    /** Says [plan] one reply at a time, and remembers what it was told. */
    private class Script(vararg plan: List<PilotStep>) : PilotMind {
        private val left = ArrayDeque(plan.toList())
        val told = mutableListOf<List<String>>()
        override suspend fun next(task: String, done: List<String>, screen: String): List<PilotStep> {
            told += done
            return left.removeFirstOrNull() ?: listOf(PilotStep.Wait)
        }
    }

    @Test
    fun `an ordinary task is simply done`() = runTest {
        val phone = phone("feed")
        val loop = PilotLoop("лайк", phone, Script(listOf(PilotStep.Tap(1)), listOf(PilotStep.Finish("Лайк стоит."))))
        assertEquals(Outcome.Done("Лайк стоит."), loop.run())
        assertEquals(listOf("tap Нравится"), phone.did)
    }

    @Test
    fun `sending waits for a yes, and then taps that very button`() = runTest {
        val phone = phone("chat")
        val loop = PilotLoop("напиши", phone, Script(listOf(PilotStep.Tap(1)), listOf(PilotStep.Finish("Отправлено."))))
        assertEquals(Outcome.Confirm("Отправить", "Чат", listOf("буду в семь")), loop.run())
        assertEquals("nothing tapped yet", emptyList<String>(), phone.did)
        assertEquals(Outcome.Done("Отправлено."), loop.answer(yes = true))
        assertEquals(listOf("tap Отправить"), phone.did)
    }

    @Test
    fun `a no taps nothing`() = runTest {
        val phone = phone("chat")
        val loop = PilotLoop("напиши", phone, Script(listOf(PilotStep.Tap(1))))
        loop.run()
        assertEquals(Outcome.Stopped(Why.BY_OWNER), loop.answer(yes = false))
        assertTrue(phone.did.isEmpty())
    }

    @Test
    fun `a yes given elsewhere goes back to the app it was about`() = runTest {
        val phone = phone("chat")
        val loop = PilotLoop("напиши", phone, Script(listOf(PilotStep.Tap(1)), listOf(PilotStep.Finish("ок"))))
        loop.run()
        phone.at = "feed"
        loop.answer(yes = true)
        assertEquals(listOf("open chat", "tap Отправить"), phone.did)
    }

    @Test
    fun `a yes is not spent on a screen that has changed`() = runTest {
        val phone = phone("chat")
        val mind = Script(listOf(PilotStep.Tap(1)), listOf(PilotStep.Finish("Уже отправлено.")))
        val loop = PilotLoop("напиши", phone, mind)
        loop.run()
        phone.at = "sent"
        loop.answer(yes = true)
        assertTrue("tapped: ${phone.did}", phone.did.none { it.startsWith("tap") })
        assertTrue(mind.told.last().last().contains("no longer on the screen"))
    }

    @Test
    fun `a bank is not entered and a password not typed`() = runTest {
        assertEquals(Outcome.Stopped(Why.OFF_LIMITS), PilotLoop("x", phone("bank"), Script()).run())
        // Led there by a tap, it stops as well.
        assertEquals(Outcome.Stopped(Why.OFF_LIMITS), PilotLoop("x", phone("feed"), Script(listOf(PilotStep.Tap(0)))).run())
        val phone = phone("login")
        val loop = PilotLoop("войди", phone, Script(listOf(PilotStep.Type(0, "hunter2"))))
        assertEquals(Outcome.Stopped(Why.PASSWORD), loop.run())
        assertTrue(phone.did.isEmpty())
    }

    @Test
    fun `enter in a message field may send, so it is asked about`() = runTest {
        val loop = PilotLoop("x", phone("chat"), Script(listOf(PilotStep.Type(0, "привет")), listOf(PilotStep.Enter)))
        assertEquals("Enter", (loop.run() as Outcome.Confirm).label)
    }

    @Test
    fun `going nowhere ends it, and a wrong number is reported back`() = runTest {
        val mind = Script(listOf(PilotStep.Tap(42)))
        assertEquals(Outcome.Stopped(Why.STUCK), PilotLoop("x", phone("feed"), mind).run())
        assertTrue(mind.told[1].single().contains("no such element"))
    }

    @Test
    fun `stop is obeyed before the next step, a locked phone too`() = runTest {
        val phone = phone("feed")
        lateinit var loop: PilotLoop
        loop = PilotLoop("x", phone, { _, _, _ -> loop.stop(); listOf(PilotStep.Tap(1)) })
        assertEquals(Outcome.Stopped(Why.BY_OWNER), loop.run())
        assertTrue(phone.did.isEmpty())
        assertEquals(Outcome.Stopped(Why.NO_SCREEN), PilotLoop("x", phone(null), Script()).run())
    }

    @Test
    fun `a long task asks before going on`() = runTest {
        val a = PilotScreen("app", "App", listOf(button("a")))
        val b = PilotScreen("app", "App", listOf(button("b")))
        val phone = FakePhone(mapOf("a" to a, "b" to b), "a", mapOf(("a" to "a") to "b", ("b" to "b") to "a"))
        val loop = PilotLoop("x", phone, { _, _, _ -> listOf(PilotStep.Tap(0)) })
        assertEquals(Outcome.Longer, loop.run())
        assertEquals(PilotLoop.STEPS, phone.did.size)
        assertEquals(Outcome.Longer, loop.answer(yes = true))
    }
}
