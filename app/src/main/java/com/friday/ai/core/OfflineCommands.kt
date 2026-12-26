package com.friday.ai.core

import com.friday.ai.domain.model.CommandResult

/**
 * The phrase list Friday can understand with no network at all.
 *
 * Speech recognition normally goes through Groq Whisper, so losing signal
 * currently makes the assistant completely mute — no alarm, no torch, nothing,
 * exactly when you might be underground or on a plane. Device actions don't
 * need the internet to *run*, only to be *heard*, so the on-device recogniser
 * is given a small closed grammar of them.
 *
 * Deliberately narrow: a constrained grammar is far more accurate than open
 * transcription, and anything that genuinely needs the network (a question for
 * the model) is better refused clearly than half-understood.
 */
object OfflineCommands {

    /**
     * Phrases the offline decoder is allowed to return. Cyrillic only — the
     * on-device model is Russian and a word outside its vocabulary can break
     * the recogniser.
     */
    val GRAMMAR: List<String> = listOf(
        // torch
        "включи фонарик", "выключи фонарик", "фонарик", "фонарь",
        // volume
        "громче", "тише", "выключи звук", "включи звук",
        // Alarms and timers are deliberately absent: they are only meaningful
        // with a time ("будильник на 7:30"), and a closed grammar can't carry
        // arbitrary numbers. Recognising a bare "будильник" would look like it
        // worked while doing nothing.
        // apps
        "открой камеру", "открой камера", "открой музыку", "открой телефон",
        "открой сообщения", "открой браузер",
        // camera modes and the recorder — all of these are pure intents, so
        // they work with no signal at all
        "сделай фото", "сфотографируй", "селфи", "запиши видео", "диктофон",
        // settings screens
        "открой настройки", "открой вайфай", "открой блютус", "открой нфс",
        "открой экран", "открой звук", "открой батарею", "открой геолокацию",
        // do not disturb
        "не беспокоить", "включи не беспокоить", "выключи не беспокоить",
        // ending the conversation
        "стоп", "хватит", "пока", "отбой"
    )

    /**
     * True when [text] is something the device can carry out by itself.
     *
     * Used to decide whether an offline transcription is worth acting on, or
     * whether the user should simply be told there's no connection.
     */
    fun isOfflineCapable(command: Any?): Boolean = when (command) {
        is CommandResult.Sequence -> command.steps.all(::isOfflineCapable)
        // A call or an SMS goes over the phone line; the chats, notes, calendar and modes are on the phone.
        is CommandResult.Phone -> command !is CommandResult.UseApp && command !is CommandResult.PlayMedia &&
            command !is CommandResult.WebSearch && command !is CommandResult.FindNearby
        is CommandResult.Planner -> true
        is CommandResult.Personal -> command !is CommandResult.Recall
        is CommandResult.Mode -> command !is CommandResult.Mode.Create && command !is CommandResult.Mode.AddTo
        CommandResult.TellTime, is CommandResult.ReadMessages, CommandResult.WhatDidIMiss -> true
        else -> false
    }

    /**
     * What [heard] asks for. The phone's own ear writes numbers in words, so
     * what depends on a time or an amount is read again with digits; the rest
     * is kept as it was said — "скажи, что я один" is not about the number 1.
     */
    fun route(heard: String, route: (String) -> CommandResult): CommandResult {
        val digits = SpokenNumbers.digits(heard)
        val asSaid = route(heard)
        val counted = if (digits.equals(heard, ignoreCase = true)) asSaid else route(digits)
        val command = if (asSaid is CommandResult.ChatMessage || hasNumbers(counted)) counted else asSaid
        return if (command is CommandResult.ChatMessage) asSms(heard) ?: command else command
    }

    /** "Напиши маме, что еду": online the model picks a messenger; with no internet only an SMS can go. */
    private fun asSms(heard: String): CommandResult? =
        write.find(heard)?.let { MessageRequest.parse("${it.value} смс" + heard.substring(it.range.last + 1)) }

    private val write = Regex("^(?:напиши|отправь|скинь|text|message)(?=\\s)", RegexOption.IGNORE_CASE)

    private fun hasNumbers(c: CommandResult): Boolean = when (c) {
        is CommandResult.SetAlarm, is CommandResult.SetTimer, is CommandResult.CreateEvent,
        is CommandResult.RescheduleEvent -> true
        is CommandResult.DeviceControl -> c.level != null
        is CommandResult.Mode.Schedule -> true
        else -> false
    }

    /** The better of two hearings: free speech, unless only the short list of phrases made sense of it. */
    fun choose(free: String?, phrase: String?, route: (String) -> CommandResult): String? = when {
        free.isNullOrBlank() -> phrase?.ifBlank { null }
        phrase.isNullOrBlank() || isOfflineCapable(route(free, route)) -> free
        isOfflineCapable(route(phrase)) -> phrase
        else -> free
    }

    /** What Friday says when it heard something it can't do without a network. */
    fun offlineRefusal(russian: Boolean): String =
        if (russian) "Нет сети. Могу управлять телефоном, звонить, писать SMS, вести заметки и календарь."
        else "No connection. I can still run the phone, call, text, and keep notes and the calendar."
}
