package com.friday.ai.agent

import com.friday.ai.core.SystemPromptBuilder
import com.friday.ai.core.capabilities.FridayCapabilities
import com.friday.ai.data.remote.dto.ApiMessage
import com.friday.ai.data.remote.dto.ToolDefinition

/**
 * A request cut down to what a small model on the phone can hold and do
 * well: short rules instead of the long ones, the last few exchanges, and
 * only tools that work without the internet.
 */
object LocalRequest {

    /** Messages kept besides the instructions: about two exchanges and what tools have answered. */
    private const val KEPT = 6

    private const val RULES = "You act on the phone only by calling the provided tools. When the user asks for " +
        "something a tool does, call it. Say something is done only if a tool result says so. You are offline: for " +
        "news, weather or anything on the internet, say you can't look it up right now."

    /** Without the internet these can only fail. */
    private val online = setOf("web_search", "weather", "play", "find_nearby", "mail", "use_app", "read_screen")

    /** With no hint of what is wanted, the everyday things rather than all thirty tools. */
    private val everyday = ToolKit.Kit.Focused(
        setOf(ToolKit.Group.TIME, ToolKit.Group.PHONE, ToolKit.Group.PLANS, ToolKit.Group.MEMORY)
    )

    fun messages(conversation: List<ApiMessage>): List<ApiMessage> {
        val system = conversation.firstOrNull { it.role == "system" }
        val rest = conversation.filter { it.role != "system" }.takeLast(KEPT)
            // A tool's answer without the call before it means nothing to the model.
            .dropWhile { it.role == "tool" }
        val short = system?.copy(
            content = system.content.replace(SystemPromptBuilder.TOOL_RULES, RULES).trimEnd() + "\n" + language(rest)
        )
        return listOfNotNull(short) + rest
    }

    /** Named outright and last: told to "answer in the user's language", the small model answered in English. */
    private fun language(messages: List<ApiMessage>): String {
        val said = messages.lastOrNull { it.role == "user" }?.content.orEmpty()
        val russian = said.any { it in 'а'..'я' || it in 'А'..'Я' }
        return if (russian) "Отвечай только по-русски, одним-двумя короткими предложениями."
        else "Answer in English, in one or two short sentences."
    }

    fun tools(kit: ToolKit.Kit, capabilities: FridayCapabilities?): List<ToolDefinition> =
        AgentTools.definitions(if (kit == ToolKit.Kit.FULL) everyday else kit, capabilities)
            .filter { it.function.name !in online && it.function.name != ToolKit.ESCALATE }
}
