package com.friday.ai.data.remote

import com.friday.ai.data.remote.dto.ApiMessage
import com.friday.ai.data.remote.dto.ToolDefinition
import kotlinx.coroutines.flow.Flow

/** A model on the phone itself, for when Groq can't be reached or has had enough for this minute. */
interface ChatEngine {

    /** Downloaded, checked, and the phone is able to run it. */
    fun ready(): Boolean

    /** The reply to [messages], like [GroqApiService.streamChat]: words as they come, tool calls whole at the end. */
    fun streamChat(messages: List<ApiMessage>, tools: List<ToolDefinition>?): Flow<ChatEvent>
}
