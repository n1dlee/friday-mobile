package com.friday.ai.agent

import android.util.Log
import com.friday.ai.command.CommandExecutor
import com.friday.ai.core.capabilities.FridayCapabilities
import com.friday.ai.core.capabilities.ToolRequirements
import com.friday.ai.data.remote.ChatEngine
import com.friday.ai.data.remote.ChatEvent
import com.friday.ai.data.remote.GroqApiException
import com.friday.ai.data.remote.GroqApiService
import com.friday.ai.data.remote.dto.ApiMessage
import com.friday.ai.data.remote.dto.ToolCall
import com.friday.ai.data.remote.groqJson
import java.io.IOException
import java.time.LocalDateTime
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * Friday answering with her hands free: the model may use [AgentTools] while
 * it answers, and is told what each one actually did before it speaks.
 *
 * Before this the model could only talk. Anything the phrase patterns did not
 * recognise reached it as conversation, and it either said it could not help
 * or — worse — said "готово" with nothing done. Now "закинь будильник на
 * полвосьмого", "поставь будильник и напиши маме, что опоздаю" or "сколько
 * будет 17 на 23" are carried out, and the reply is written from the results.
 */
@Suppress("LongParameterList") // the models, the hands and what each needs to know; grouping them would only hide that
class FridayAgent(
    private val groq: GroqApiService,
    private val commands: CommandExecutor,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    /** Where a phrase the model worked out is kept, to be carried out directly next time. */
    private val learned: LearnedCommands? = null,
    /** A fresh snapshot of what works right now; null means nothing is held back. */
    private val capabilities: suspend () -> FridayCapabilities? = { null },
    /** A model on the phone, used with no internet and when every Groq model is at its limit. */
    private val local: ChatEngine? = null,
    private val offline: () -> Boolean = { false }
) {

    internal companion object {
        private const val TAG = "FridayAgent"

        /**
         * What a tool call leaves in logcat: the tool and whether it worked —
         * never its arguments or result, which carry names, numbers and the
         * text of messages.
         */
        fun toolLog(tool: String, done: Boolean): String = "Tool $tool: ${if (done) "done" else "not done"}"

        /**
         * Tools whose own reply is the answer, word for word. A model retelling
         * them once said "Сообщение отправлено" for a message that never left —
         * the contact had not even been found. Their replies are already in the
         * user's language and say exactly what happened ("кого именно?",
         * "готово — нажмите «Отправить»"), so nothing is lost by not retelling.
         */
        private val SAYS_ITSELF = setOf("send_message", "call", "reply_message", "use_app")

        /**
         * Model turns per answer. Two cover "do it, then say so"; the rest are
         * for a request with several steps or a corrected argument. The last
         * turn is offered no tools, so it has to answer in words.
         */
        const val MAX_ROUNDS = 4

        /** One retry when Groq rejects a malformed tool call; the next attempt is usually fine. */
        const val TOOL_FORMAT_RETRIES = 1

        /**
         * A rate limit often lifts within a second or two ("try again in
         * 855ms"). Waiting that long beats a weaker model — the small one
         * read "полвосьмого" as 8:30. Longer waits go to the backup instead.
         */
        const val WORTH_WAITING_MS = 2_500L
        const val WAIT_MARGIN_MS = 150L
    }

    /**
     * The model in use. Groq's free tier allows each model a few thousand
     * tokens a minute, and the tool list alone is over a thousand; when the
     * main model's minute is used up, the rest of the answer comes from
     * [backup], which has its own allowance.
     */
    private class Models(var current: String, private val backup: String?) {
        /** Set once this answer has moved to the phone's own model; it stays there to the end. */
        var onPhone = false

        fun fallBack(): Boolean {
            if (backup == null || backup == current) return false
            current = backup
            return true
        }
    }

    /**
     * How to reach Groq for one answer.
     *
     * @param backupModel used once [model] hits its rate limit; null to just fail.
     */
    data class Settings(val apiKey: String, val model: String, val maxTokens: Int, val backupModel: String? = null)

    /**
     * The reply to [messages], streamed as text. Tool calls in between are
     * carried out silently; only words reach the collector.
     */
    fun reply(settings: Settings, messages: List<ApiMessage>, russian: Boolean): Flow<String> = flow {
        val conversation = messages.toMutableList()
        val models = Models(settings.model, settings.backupModel)
        models.onPhone = local?.ready() == true && offline()
        val said = messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val languageNote = languageNote(said)
        // Only the tools the message is about; the rest when the model asks for them.
        var kit = ToolKit.forText(said)
        val caps = capabilities()
        val progress = Progress(said, caps)
        repeat(MAX_ROUNDS) { round ->
            val calls = turn(settings, models, conversation, kit.takeIf { round < MAX_ROUNDS - 1 }, caps)
            if (calls == null) {
                learnFrom(said, progress.done)
                return@flow
            }
            if (kit != ToolKit.Kit.FULL && calls.any { it.function.name == ToolKit.ESCALATE }) {
                // The guess was wrong: the same turn again, with the phone's tools.
                Log.i(TAG, "Model asked for the phone's tools")
                kit = ToolKit.Kit.FULL
                return@repeat
            }
            conversation += ApiMessage(role = "assistant", content = "", toolCalls = calls)
            val own = mutableListOf<String>()
            calls.forEach { call ->
                val result = perform(call, progress, russian)
                if (call.function.name in SAYS_ITSELF && !result.startsWith("Error:")) own += result
                conversation += ApiMessage(role = "tool", content = result + languageNote, toolCallId = call.id)
            }
            // What was done to or for someone else is said exactly as it happened.
            if (own.size == calls.size) {
                emit(own.joinToString(" "))
                learnFrom(said, progress.done)
                return@flow
            }
        }
    }

    /** What has happened so far while answering one request. */
    private class Progress(val said: String, val caps: FridayCapabilities?) {
        val done = mutableListOf<Pair<ToolCall, Boolean>>()

        /** What tools brought in that others wrote; null while there is nothing of the kind. */
        var foreign: String? = null
    }

    /** Runs [call] if it may run, and says what came of it. */
    private suspend fun perform(call: ToolCall, progress: Progress, russian: Boolean): String {
        val tool = call.function.name
        val blocked = unavailable(call, progress.caps)
            ?: ForeignWords.blocked(tool, progress.said, heardOthers = progress.foreign != null)
            ?: ungrounded(call, progress.said, progress.foreign)
        val (output, ok) = blocked?.let { it to false } ?: carryOut(call, russian)
        progress.done += call to ok
        if (!ok || tool !in ForeignWords.SOURCES) return output
        progress.foreign = listOfNotNull(progress.foreign, output).joinToString("\n")
        return ForeignWords.wrap(tool, output)
    }

    /**
     * One phrase, one successful call: worth remembering. Several calls mean
     * a request in parts, which the phrase alone does not describe.
     */
    private fun learnFrom(said: String, done: List<Pair<ToolCall, Boolean>>) {
        val (call, ok) = done.singleOrNull() ?: return
        if (ok) learned?.learn(said, call.function.name, call.function.arguments)
    }

    /**
     * One model turn: its words are passed on as they come. Returns the
     * tools it asked for, or null when it simply answered.
     */
    @Suppress("ThrowsCount") // each a failure nothing here can mend
    private suspend fun FlowCollector<String>.turn(
        settings: Settings,
        models: Models,
        conversation: List<ApiMessage>,
        kit: ToolKit.Kit?,
        caps: FridayCapabilities?
    ): List<ToolCall>? {
        var retries = TOOL_FORMAT_RETRIES
        var waited = false
        while (true) {
            var calls: List<ToolCall>? = null
            var spoke = false
            try {
                events(settings, models, conversation, kit, caps)
                    .collect { event ->
                        when (event) {
                            is ChatEvent.Text -> {
                                spoke = true
                                emit(event.token)
                            }
                            is ChatEvent.ToolCalls -> calls = event.calls
                        }
                    }
                return calls
            } catch (e: GroqApiException) {
                // Retrying after words were already said would say them twice.
                val wait = e.retryAfterMs?.takeIf { e.rateLimited && !waited && it <= WORTH_WAITING_MS }
                when {
                    spoke -> throw e
                    wait != null -> {
                        waited = true
                        Log.w(TAG, "Rate limited, waiting ${wait}ms")
                        delay(wait + WAIT_MARGIN_MS)
                    }
                    e.rateLimited && models.fallBack() -> Log.w(TAG, "Rate limited, switching to ${models.current}")
                    e.rateLimited && moveToPhone(models) -> Log.w(TAG, "Rate limited, thinking on the phone")
                    e.toolUseFailed && retries-- > 0 -> Log.w(TAG, "Malformed tool call, retrying: ${e.message}")
                    else -> throw e
                }
            } catch (e: IOException) {
                // The connection went away before a word was said: the phone can still answer.
                if (spoke || !moveToPhone(models)) throw e
                Log.w(TAG, "Groq can't be reached, thinking on the phone")
            }
        }
    }

    private fun moveToPhone(models: Models): Boolean {
        if (models.onPhone || local?.ready() != true) return false
        models.onPhone = true
        return true
    }

    /** One request to whichever model is answering; [kit] null offers no tools. */
    private fun events(
        settings: Settings,
        models: Models,
        conversation: List<ApiMessage>,
        kit: ToolKit.Kit?,
        caps: FridayCapabilities?
    ): Flow<ChatEvent> {
        val phone = local.takeIf { models.onPhone }
            ?: return groq.streamChat(
                settings.apiKey, conversation.toList(), models.current, settings.maxTokens,
                kit?.let { AgentTools.definitions(it, caps) }
            )
        return phone.streamChat(LocalRequest.messages(conversation), kit?.let { LocalRequest.tools(it, caps) })
    }

    /**
     * Results are often English ("Opening Spotify"), and the model tends to
     * copy them word for word — a rule in the system prompt alone did not
     * stop "Alarm set for 07:30" in reply to a Russian request. A note next
     * to the result itself does. The language is the one the user just used.
     */
    private fun languageNote(said: String): String {
        val russian = said.any { it in 'а'..'я' || it in 'А'..'Я' || it == 'ё' || it == 'Ё' }
        return if (russian) "\n(Tell the user in Russian.)" else "\n(Tell the user in English.)"
    }

    /**
     * Runs one tool and describes the outcome for the model, in plain words.
     * The flag says whether a command was actually carried out.
     */
    /**
     * Why [call] can't run right now, or null if it can. Unavailable tools
     * aren't offered, but a model can still call one it saw earlier in the
     * conversation.
     */
    private fun unavailable(call: ToolCall, caps: FridayCapabilities?): String? {
        val gaps = caps?.let { ToolRequirements.missing(call.function.name, it) }.orEmpty()
        if (gaps.isEmpty()) return null
        return "Error: unavailable right now — ${gaps.joinToString { it.en }}. Nothing was done; " +
            "tell the user what to enable."
    }

    /** A message whose text is not what the owner just said (an earlier one, say) is not sent. */
    private fun ungrounded(call: ToolCall, said: String, foreign: String?): String? {
        if (call.function.name !in SAYS_ITSELF || said.isBlank()) return null
        val text = runCatching {
            groqJson.parseToJsonElement(call.function.arguments).jsonObject["text"]?.jsonPrimitive?.contentOrNull
        }.getOrNull() ?: return null
        // "Отправь маме этот адрес": the words are on the screen, and the owner still sees the message first.
        val source = if (call.function.name == "send_message") listOfNotNull(said, foreign).joinToString(" ") else said
        if (MessageGrounding.isOwnWords(text, source)) return null
        Log.w(TAG, "Message text not from this request; sent back to the model")
        return MessageGrounding.refusal(said)
    }

    private suspend fun carryOut(call: ToolCall, russian: Boolean): Pair<String, Boolean> {
        val args = try {
            groqJson.parseToJsonElement(call.function.arguments).jsonObject
        } catch (e: SerializationException) {
            return "Error: arguments are not valid JSON (${e.message})" to false
        } catch (e: IllegalArgumentException) {
            return "Error: arguments must be a JSON object (${e.message})" to false
        }
        val result = when (val interpreted = AgentTools.interpret(call.function.name, args, now())) {
            is AgentTools.Call.Invalid -> "Error: ${interpreted.reason}. Nothing was done." to false
            is AgentTools.Call.Answer -> interpreted.text to false
            // Offered only with the light kit and handled before this; harmless if it comes again.
            AgentTools.Call.Escalate -> "The phone's tools are already available." to false
            is AgentTools.Call.Command -> when (val outcome = commands.execute(interpreted.command, russian)) {
                is CommandExecutor.Outcome.Reply -> outcome.text to !CommandExecutor.isFailure(outcome.text)
                // No tool leads to these; said plainly in case one ever does.
                else -> "Nothing was done: this needs the app on screen." to false
            }
        }
        Log.i(TAG, toolLog(call.function.name, result.second))
        return result
    }
}
