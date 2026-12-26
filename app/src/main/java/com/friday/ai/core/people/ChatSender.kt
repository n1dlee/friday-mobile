package com.friday.ai.core.people

/** Presses "Send" in a messenger whose chat is already open; Pilot on a real phone. */
interface ChatSender {

    enum class Result { SENT, NOT_CONFIRMED, WRONG_SCREEN }

    fun available(): Boolean

    /**
     * Sends [text] in the chat with [name] in front. [typed]: the messenger
     * already has the text in its field; otherwise it is typed first.
     */
    suspend fun send(packageName: String, name: String, text: String, typed: Boolean): Result
}
