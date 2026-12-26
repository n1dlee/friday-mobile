package com.friday.ai.service.local

import android.content.Context
import android.util.Log
import com.friday.ai.data.remote.ChatEngine
import com.friday.ai.data.remote.ChatEvent
import com.friday.ai.data.remote.dto.ApiMessage
import com.friday.ai.data.remote.dto.FunctionCall
import com.friday.ai.data.remote.dto.FunctionSpec
import com.friday.ai.data.remote.dto.ToolCall
import com.friday.ai.data.remote.dto.ToolDefinition
import com.friday.ai.data.remote.groqJson
import com.google.ai.edge.litertlm.Backend
import com.google.ai.edge.litertlm.Content
import com.google.ai.edge.litertlm.Contents
import com.google.ai.edge.litertlm.ConversationConfig
import com.google.ai.edge.litertlm.Engine
import com.google.ai.edge.litertlm.EngineConfig
import com.google.ai.edge.litertlm.Message
import com.google.ai.edge.litertlm.OpenApiTool
import com.google.ai.edge.litertlm.SamplerConfig
import com.google.ai.edge.litertlm.tool
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

/**
 * Gemma 4 E2B on the phone, through Google's LiteRT-LM.
 *
 * It holds a couple of gigabytes while loaded, so it is loaded when first
 * needed and let go after a few idle minutes. The graphics processor is
 * tried first; phones whose drivers can't run it fall back to the CPU.
 */
class GemmaEngine(private val context: Context, private val store: LocalModelStore) : ChatEngine {

    private companion object {
        const val TAG = "GemmaEngine"

        /** Instructions, a few messages and the reply; more room costs memory the phone needs. */
        const val CONTEXT_TOKENS = 4_096
        const val REPLY_TOKENS = 320
        const val TOP_K = 20
        const val TOP_P = 0.9
        const val TEMPERATURE = 0.2
        const val IDLE_MS = 5 * 60 * 1000L
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /** One reply at a time: the engine has a single conversation in memory. */
    private val using = Mutex()
    private var engine: Engine? = null
    private var letGo: Job? = null

    override fun ready(): Boolean = store.ready()

    override fun streamChat(messages: List<ApiMessage>, tools: List<ToolDefinition>?): Flow<ChatEvent> = flow {
        using.withLock {
            letGo?.cancel()
            try {
                val said = GemmaMessages.of(messages)
                val rules = messages.filter { it.role == "system" }.joinToString("\n") { it.content }
                val config = ConversationConfig(
                    systemInstruction = Contents.of(rules),
                    initialMessages = said.dropLast(1),
                    tools = tools.orEmpty().map { tool(Described(it.function)) },
                    // Steady rather than inventive: it is a small model, and it runs the phone.
                    samplerConfig = SamplerConfig(topK = TOP_K, topP = TOP_P, temperature = TEMPERATURE),
                    // The agent runs the tools itself, with its own checks.
                    automaticToolCalling = false,
                    maxOutputToken = REPLY_TOKENS
                )
                loaded().createConversation(config).use { conversation ->
                    val calls = mutableListOf<ToolCall>()
                    conversation.sendMessageStream(said.last()).collect { part ->
                        part.contents.contents.filterIsInstance<Content.Text>()
                            .forEach { emit(ChatEvent.Text(it.text)) }
                        part.toolCalls.forEach { call ->
                            calls += ToolCall(
                                id = "local_${calls.size}",
                                function = FunctionCall(call.name, GemmaMessages.json(call.arguments).toString())
                            )
                        }
                    }
                    if (calls.isNotEmpty()) emit(ChatEvent.ToolCalls(calls))
                }
            } finally {
                letGo = scope.launch {
                    delay(IDLE_MS)
                    release()
                }
            }
        }
    }.flowOn(Dispatchers.IO)

    private suspend fun release() = using.withLock {
        engine?.close()
        engine = null
        Log.i(TAG, "Model unloaded")
    }

    private fun loaded(): Engine {
        engine?.let { return it }
        val path = checkNotNull(store.file).absolutePath
        val started = System.currentTimeMillis()
        fun start(backend: Backend) = Engine(
            EngineConfig(path, backend, maxNumTokens = CONTEXT_TOKENS, cacheDir = context.cacheDir.path)
        ).also { it.initialize() }
        val fresh = try {
            start(Backend.GPU())
        } catch (e: Exception) {
            Log.w(TAG, "No GPU for the model, using the CPU: ${e.message}")
            start(Backend.CPU())
        }
        Log.i(TAG, "Model loaded in ${System.currentTimeMillis() - started} ms")
        engine = fresh
        return fresh
    }

    /** One of Friday's tools as the library wants it described; it is never run from here. */
    private class Described(private val spec: FunctionSpec) : OpenApiTool {
        override fun getToolDescriptionJsonString(): String =
            groqJson.encodeToString(FunctionSpec.serializer(), spec)

        override fun execute(paramsJsonString: String): String = "{}"
    }
}

/** Friday's conversation in the library's messages. */
internal object GemmaMessages {

    fun of(messages: List<ApiMessage>): List<Message> {
        val names = messages.flatMap { it.toolCalls.orEmpty() }.associate { it.id to it.function.name }
        val result = mutableListOf<Message>()
        val answers = mutableListOf<Content>()
        fun flush() {
            if (answers.isNotEmpty()) result += Message.tool(Contents.of(answers.toList()))
            answers.clear()
        }
        messages.filter { it.role != "system" }.forEach { m ->
            // Answers to several calls made together go back together.
            if (m.role == "tool") {
                answers += Content.ToolResponse(names[m.toolCallId].orEmpty(), m.content)
            } else {
                flush()
                result += if (m.role == "assistant") spoken(m) else Message.user(m.content)
            }
        }
        flush()
        return result
    }

    private fun spoken(m: ApiMessage): Message {
        val calls = m.toolCalls.orEmpty().map { call ->
            com.google.ai.edge.litertlm.ToolCall(call.function.name, arguments(call.function.arguments))
        }
        return if (calls.isEmpty()) Message.model(m.content)
        else Message.model(Contents.of(m.content), calls, emptyMap())
    }

    /**
     * The model's arguments as JSON. Built by hand: the library's numbers are
     * a class of its own, which JSONObject quietly turns into null.
     */
    fun json(arguments: Map<String, Any?>): JSONObject = JSONObject().apply {
        arguments.forEach { (name, value) -> put(name, plain(value)) }
    }

    private fun plain(value: Any?): Any = when (value) {
        null -> JSONObject.NULL
        is Boolean, is String -> value
        is Number -> value.toString().toLongOrNull()
            ?: value.toDouble().let { if (it % 1.0 == 0.0) it.toLong() else it }
        is Map<*, *> -> json(value.entries.associate { it.key.toString() to it.value })
        is Iterable<*> -> JSONArray(value.map(::plain))
        else -> value.toString()
    }

    private fun arguments(json: String): Map<String, Any> {
        val o = runCatching { JSONObject(json) }.getOrNull() ?: return emptyMap()
        return o.keys().asSequence().filterNot { o.isNull(it) }.associateWith { o.get(it) }
    }
}
