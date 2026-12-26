// Long lines on purpose: a table of regexes, each kept on one line so it can be read whole.
@file:Suppress("MaxLineLength")

package com.friday.ai.core.memory

import com.friday.ai.core.DateTimeParser
import com.friday.ai.core.WordMatch
import java.time.LocalDateTime
import java.time.LocalTime

/**
 * What the owner said they would do: "перезвоню вечером" in a message to
 * mum, "я обещал Андрею прислать договор завтра" said to Friday.
 *
 * Read only from the owner's own words, and only when they name an action
 * towards someone. "Буду в семь" and "еду" are news, not promises.
 */
object Promises {

    /** @param due the moment it should be done by; the evening of the day named when no hour was. */
    data class Promise(val who: String?, val what: String, val due: LocalDateTime?)

    private val i = RegexOption.IGNORE_CASE

    private const val VERBS = "перезвоню|позвоню|наберу|напишу|отпишусь|отвечу|пришлю|вышлю|отправлю|скину|перешлю|" +
        "передам|верну|отдам|привезу|принесу|куплю|закажу|забронирую|узнаю|уточню|подготовлю|доделаю|оплачу|переведу"
    private const val VERBS_EN = "call|text|write|send|email|bring|return|buy|book|order|find out|check|finish|pay|reply"

    private val inMessage = Regex("(?:^|[^\\p{L}])(?:$VERBS)(?!\\p{L})", i)
    private val inMessageEn = Regex("\\b(?:i'll|i will)\\s+(?:$VERBS_EN)\\b", i)

    /** "Я обещал(а) маме перезвонить завтра". */
    private val told = Regex("^(?:я\\s+)?(?:по)?обещал(?:а)?\\s+(?:(\\p{L}+)\\s+)?(\\p{L}+(?:ть|ти|чь)(?:ся)?(?:\\s+.+)?)$", i)
    private val toldEn = Regex("^i\\s+promised\\s+(?:(?!to\\b)(\\p{L}+)\\s+)?to\\s+(.+)$", i)

    /** "Не перезвоню", "если успею, пришлю": nothing was promised. */
    private val notReally = Regex("(?:^|\\s)(?:не|если|может|наверное|won't|not|if|maybe)(?:\\s|,|$)", i)

    /** Said by hour of the day when only a part of it was named. */
    private val evening = LocalTime.of(20, 0)
    private val dayParts = listOf(
        listOf("утром", "in the morning") to LocalTime.of(11, 0),
        listOf("днём", "днем", "после обеда", "in the afternoon") to LocalTime.of(16, 0),
        listOf("вечером", "tonight", "in the evening") to evening
    )

    /** From a message the owner dictated to [who]. */
    fun inMessage(who: String?, body: String, now: LocalDateTime): Promise? {
        val text = body.trim().trimEnd('.', '!')
        val promised = inMessage.containsMatchIn(text) || inMessageEn.containsMatchIn(text)
        if (!promised || notReally.containsMatchIn(text) || text.endsWith("?")) return null
        return Promise(who, text, due(text, now))
    }

    /** From what the owner told Friday outright. */
    fun told(said: String, now: LocalDateTime): Promise? {
        val m = (told.find(said.trim().trimEnd('.', '!')) ?: toldEn.find(said.trim().trimEnd('.', '!'))) ?: return null
        return Promise(m.groupValues[1].ifBlank { null }, m.groupValues[2].trim(), due(said, now))
    }

    internal fun due(text: String, now: LocalDateTime): LocalDateTime? {
        val lower = text.lowercase()
        val part = dayParts.firstOrNull { (words, _) -> words.any { it in lower } }?.second
        val parsed = DateTimeParser.parse(text, now)
        return when {
            parsed?.hadExplicitTime == true -> parsed.instant
            parsed != null -> parsed.instant.toLocalDate().atTime(part ?: evening)
            part != null -> now.toLocalDate().atTime(part).let { if (it.isBefore(now)) it.plusDays(1) else it }
            else -> null
        }
    }

    private val done = Regex(
        "^(?:я\\s+)?(?:уже\\s+)?(?:перезвонил|позвонил|написал|ответил|прислал|выслал|отправил|скинул|переслал|передал|" +
            "вернул|отдал|привёз|привез|принёс|принес|заказал|забронировал|узнал|уточнил|подготовил|доделал|оплатил|" +
            "перевёл|перевел)(?:а)?\\s+(.+?)[.!]*$",
        i
    )

    /** "Я перезвонил маме" → "маме"; whether that was promised is for the list to say. */
    fun kept(said: String): String? = done.find(said.trim())?.groupValues?.get(1)

    /** Whether "я перезвонил [words]" can mean this promise: the person, or all of what was to be done, is named. */
    fun matches(words: String, who: String?, what: String): Boolean =
        (who != null && WordMatch.score(who, words) == 1.0) || WordMatch.score(words, what) == 1.0
}
