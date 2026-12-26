package com.friday.ai.service.local

import android.content.Context
import android.util.Log
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.friday.ai.agent.LocalRequest
import com.friday.ai.agent.ToolKit
import com.friday.ai.core.SystemPromptBuilder
import com.friday.ai.data.remote.ChatEvent
import com.friday.ai.data.remote.dto.ApiMessage
import com.friday.ai.domain.model.AssistantMode
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The real model on this phone: it answers, and asks for a tool. Skipped where the model isn't downloaded. */
@RunWith(AndroidJUnit4::class)
class GemmaEngineTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private val store = LocalModelStore(context)
    private val engine = GemmaEngine(context, store)

    @Before
    fun modelIsThere() = runBlocking {
        if (!store.ready() && store.file?.length() == LocalModelStore.BYTES) assertTrue("checksum", store.check())
        assumeTrue("the model isn't downloaded", store.ready())
    }

    private fun ask(said: String, kit: ToolKit.Kit): List<ChatEvent> = runBlocking {
        val system = SystemPromptBuilder().build(AssistantMode.DEFAULT, withTools = true)
        val messages = LocalRequest.messages(listOf(ApiMessage("system", system), ApiMessage("user", said)))
        val started = System.currentTimeMillis()
        engine.streamChat(messages, LocalRequest.tools(kit, null)).toList().also {
            Log.i("GemmaEngineTest", "\"$said\" -> $it in ${System.currentTimeMillis() - started} ms")
        }
    }

    @Test
    fun itAnswersAndAsksForTools() {
        val words = ask("Как называется столица Франции?", ToolKit.Kit.LIGHT)
            .filterIsInstance<ChatEvent.Text>().joinToString("") { it.token }
        assertTrue(words, words.contains("Париж"))

        val calls = ask("Поставь таймер на пять минут", ToolKit.forText("поставь таймер"))
            .filterIsInstance<ChatEvent.ToolCalls>().flatMap { it.calls }
        assertEquals(listOf("set_timer"), calls.map { it.function.name })
        assertTrue(calls.single().function.arguments, "300" in calls.single().function.arguments)
    }
}
