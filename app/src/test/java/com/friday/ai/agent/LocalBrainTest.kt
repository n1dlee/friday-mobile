package com.friday.ai.agent

import com.friday.ai.command.CommandExecutor
import com.friday.ai.core.SystemPromptBuilder
import com.friday.ai.data.remote.ChatEngine
import com.friday.ai.data.remote.ChatEvent
import com.friday.ai.data.remote.GroqApiException
import com.friday.ai.data.remote.GroqApiService
import com.friday.ai.data.remote.dto.ApiMessage
import com.friday.ai.data.remote.dto.FunctionCall
import com.friday.ai.data.remote.dto.ToolCall
import com.friday.ai.data.remote.dto.ToolDefinition
import com.friday.ai.domain.model.CommandResult
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.mockk.verify
import java.net.UnknownHostException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LocalBrainTest {

    private class FakePhone(private val ready: Boolean, vararg turns: Flow<ChatEvent>) : ChatEngine {
        private val left = ArrayDeque(turns.toList())
        val asked = mutableListOf<Pair<List<ApiMessage>, List<ToolDefinition>?>>()
        override fun ready() = ready
        override fun streamChat(messages: List<ApiMessage>, tools: List<ToolDefinition>?): Flow<ChatEvent> {
            asked += messages to tools
            return left.removeFirst()
        }
    }

    private val groq = mockk<GroqApiService>()
    private val commands = mockk<CommandExecutor>()
    private val system = ApiMessage("system", "Persona. " + SystemPromptBuilder.TOOL_RULES + " Memory.")

    private fun groqFails(with: Exception) =
        every { groq.streamChat(any(), any(), any(), any(), any()) } returns flow { throw with }

    private suspend fun ask(phone: ChatEngine, said: String, offline: Boolean = false) =
        FridayAgent(groq, commands, local = phone, offline = { offline })
            .reply(FridayAgent.Settings("k", "big", 100, "small"), listOf(system, ApiMessage("user", said)), true)
            .toList().joinToString("")

    @Test
    fun `offline the phone answers and groq is not even tried`() = runTest {
        val phone = FakePhone(true, flowOf(ChatEvent.Text("Столица Франции — Париж.")))
        assertEquals("Столица Франции — Париж.", ask(phone, "столица франции", offline = true))
        verify(exactly = 0) { groq.streamChat(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `a tool asked for on the phone is carried out like any other`() = runTest {
        val call = ToolCall("local_0", function = FunctionCall("set_timer", """{"seconds":300}"""))
        val phone = FakePhone(true, flowOf(ChatEvent.ToolCalls(listOf(call))), flowOf(ChatEvent.Text("Таймер идёт.")))
        coEvery { commands.execute(CommandResult.SetTimer(300, null), any()) } returns
            CommandExecutor.Outcome.Reply("ok")
        assertEquals("Таймер идёт.", ask(phone, "засеки мне пять минут на чай", offline = true))
        assertTrue(phone.asked[1].first.last().role == "tool")
    }

    @Test
    fun `every groq model at its limit, or no connection, moves the answer to the phone`() = runTest {
        groqFails(GroqApiException(429, "limit", retryAfterMs = 60_000))
        assertEquals("да", ask(FakePhone(true, flowOf(ChatEvent.Text("да"))), "вопрос"))
        groqFails(UnknownHostException("api.groq.com"))
        assertEquals("да", ask(FakePhone(true, flowOf(ChatEvent.Text("да"))), "вопрос"))
    }

    @Test(expected = UnknownHostException::class)
    fun `without the model things fail as before`() = runTest {
        groqFails(UnknownHostException("api.groq.com"))
        ask(FakePhone(false), "вопрос", offline = true)
    }

    @Test
    fun `the phone gets short rules and only tools that work offline`() = runTest {
        val phone = FakePhone(true, flowOf(ChatEvent.Text("ok")))
        ask(phone, "поставь будильник и скажи погоду", offline = true)
        val (messages, tools) = phone.asked.single()
        assertFalse(messages.first().content.contains(SystemPromptBuilder.TOOL_RULES))
        assertTrue(messages.first().content.startsWith("Persona.") && "Memory." in messages.first().content)
        assertTrue("the language is named", "по-русски" in messages.first().content)
        val names = tools.orEmpty().map { it.function.name }
        assertTrue("$names", "set_alarm" in names && "weather" !in names && "web_search" !in names)
        assertTrue("fewer than all of them", names.size < AgentTools.definitions.size / 2)
    }

    @Test
    fun `an answer from a tool is never sent without its call`() {
        val long = listOf(system) + List(4) { ApiMessage("user", "q$it") } +
            ApiMessage("assistant", "", toolCalls = emptyList()) +
            List(6) { ApiMessage("tool", "r$it", toolCallId = "c") }
        assertTrue(LocalRequest.messages(long).drop(1).firstOrNull()?.role != "tool")
    }
}
