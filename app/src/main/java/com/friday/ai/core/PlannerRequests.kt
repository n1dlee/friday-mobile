// Long lines on purpose: a table of regexes, each kept on one line so it can be read whole.
@file:Suppress("MaxLineLength")

package com.friday.ai.core

import com.friday.ai.domain.model.CommandResult

/**
 * Asking for notes back: "какие у меня заметки", "найди заметку про отпуск",
 * "удали последнюю заметку". "Открой заметки" is left alone — that names the
 * phone's own Notes app.
 */
object NoteRequest {

    private val i = RegexOption.IGNORE_CASE
    private const val NOTE = "замет(?:к|ок)\\p{L}*"

    private val list = listOf(
        Regex("^(?:какие|покажи|прочитай|прочти|зачитай|перечисли|что)\\s+(?:мне\\s+)?(?:у\\s+меня\\s+)?(?:есть\\s+)?(?:в\\s+)?(?:мои[хм]?\\s+|все\\s+)*$NOTE(?:\\s+(?:есть|у\\s+меня))*[?.!]*$", i),
        Regex("^мои\\s+$NOTE[?.!]*$", i),
        Regex("^что\\s+(?:я\\s+записал\\p{L}*|у\\s+меня\\s+записано)[?.!]*$", i),
        Regex("^(?:show|read|list|what\\s+are)\\s+(?:me\\s+)?(?:all\\s+)?(?:my\\s+)?notes[?.!]*$", i)
    )
    private val find = listOf(
        Regex("^(?:найди|поищи|покажи|прочитай|прочти|зачитай|есть\\s+ли)\\s+(?:мне\\s+)?(?:у\\s+меня\\s+)?(?:мо[юи]\\s+)?$NOTE\\s+(?:про|о|об|обо|с|со)\\s+(.+?)[?.!]*$", i),
        Regex("^что\\s+(?:я\\s+записал\\p{L}*|у\\s+меня\\s+записано)\\s+(?:про|о|об|обо)\\s+(.+?)[?.!]*$", i),
        Regex("^(?:find|show|read)\\s+(?:me\\s+)?(?:my\\s+|the\\s+)?notes?\\s+(?:about|on|with)\\s+(.+?)[?.!]*$", i)
    )
    private val deleteLast = listOf(
        Regex("^(?:удали|сотри|убери)\\s+(?:мою\\s+)?последн\\p{L}+\\s+$NOTE[?.!]*$", i),
        Regex("^delete\\s+(?:my\\s+|the\\s+)?last\\s+note[?.!]*$", i)
    )
    private val delete = listOf(
        Regex("^(?:удали|сотри|убери)\\s+(?:мою\\s+)?$NOTE\\s+(?:про|о|об|обо|с|со)\\s+(.+?)[?.!]*$", i),
        Regex("^delete\\s+(?:my\\s+|the\\s+)?note\\s+(?:about|on|with)\\s+(.+?)[?.!]*$", i)
    )

    fun parse(text: String): CommandResult? {
        val t = text.trim()
        fun about(patterns: List<Regex>) = patterns.firstNotNullOfOrNull { it.find(t)?.groupValues?.get(1)?.trim() }
        return when {
            deleteLast.any { it.matches(t) } -> CommandResult.DeleteNote(null)
            list.any { it.matches(t) } -> CommandResult.FindNotes(null)
            else -> about(delete)?.let { CommandResult.DeleteNote(it) } ?: about(find)?.let { CommandResult.FindNotes(it) }
        }
    }
}

/**
 * Errands kept for a place: "что мне нужно купить?", "молоко купил".
 *
 * "Купил новый телефон" is news, not an errand; the words alone can't tell
 * the two apart. So [CommandResult.FinishErrand] carries what was said, and
 * it is conversation again when no open errand matches.
 */
object ErrandRequest {

    private val i = RegexOption.IGNORE_CASE
    private const val DONE = "(?:купил|забрал|взял|закупил)(?:а|и)?"

    private val list = listOf(
        Regex("^что\\s+(?:мне\\s+)?(?:ещё\\s+|еще\\s+)?(?:нужно|надо|осталось)\\s+(?:мне\\s+)?(?:купить|забрать|взять)[?.!]*$", i),
        Regex("^(?:(?:покажи|прочитай|какой|мой)\\s+)*список\\s+(?:покупок|дел\\s+рядом)[?.!]*$", i),
        Regex("^what\\s+do\\s+i\\s+(?:need|have)\\s+to\\s+(?:buy|get|pick\\s+up)[?.!]*$", i),
        Regex("^(?:show\\s+(?:me\\s+)?)?(?:my\\s+)?shopping\\s+list[?.!]*$", i)
    )
    private val done = listOf(
        Regex("^(?:я\\s+)?(?:уже\\s+)?$DONE\\s+(?:уже\\s+)?(.+?)[.!]*$", i),
        Regex("^(.+?)\\s+(?:я\\s+)?(?:уже\\s+)?$DONE[.!]*$", i),
        Regex("^(?:вычеркни|убери\\s+из\\s+списка)\\s+(.+?)[.!]*$", i),
        Regex("^(?:i\\s+)?(?:already\\s+)?(?:bought|got|picked\\s+up)\\s+(?:the\\s+)?(.+?)[.!]*$", i)
    )

    fun parse(text: String): CommandResult? {
        val t = text.trim()
        if (list.any { it.matches(t) }) return CommandResult.ListErrands
        return done.firstNotNullOfOrNull { it.find(t)?.groupValues?.get(1)?.trim() }
            ?.takeIf { it.isNotBlank() }
            ?.let { CommandResult.FinishErrand(it, said = t) }
    }
}
