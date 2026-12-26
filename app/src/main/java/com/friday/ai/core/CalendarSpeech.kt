// Long lines on purpose: a table of regexes, each kept on one line so it can be read whole.
@file:Suppress("MaxLineLength")

package com.friday.ai.core

import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.domain.model.CommandResult
import java.time.DayOfWeek
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.temporal.TemporalAdjusters

/** "Что у меня завтра?", "какие встречи в четверг", "планы на неделю": a stretch of the calendar, asked for in words. */
object CalendarQuestion {

    private val i = RegexOption.IGNORE_CASE
    private const val DAY = "(сегодня|завтра|послезавтра|понедельник|вторник|сред[ау]|четверг|пятниц[ау]|суббот[ау]|" +
        "воскресенье|выходны[ех]|(?:эт[уо]й?\\s+|следующ\\p{L}+\\s+)?недел[юе])"
    private const val DAY_EN = "(today|tomorrow|monday|tuesday|wednesday|thursday|friday|saturday|sunday|" +
        "(?:this|next)\\s+week|the\\s+weekend)"

    private val patterns = listOf(
        Regex("^что\\s+у\\s+меня\\s+(?:запланировано\\s+|в\\s+календаре\\s+)?(?:на\\s+|в\\s+|во\\s+)?$DAY[?.!]*$", i),
        Regex(
            "^(?:какие|есть\\s+ли|покажи|мои)?\\s*(?:у\\s+меня\\s+)?(?:планы|встречи|события|дела|расписание)\\s+" +
                "(?:у\\s+меня\\s+)?(?:на\\s+|в\\s+|во\\s+)?$DAY[?.!]*$", i
        ),
        Regex("^что\\s+(?:запланировано|в\\s+календаре)\\s+(?:на\\s+|в\\s+|во\\s+)?$DAY[?.!]*$", i),
        Regex("^what(?:'s|\\s+is|\\s+do\\s+i\\s+have)\\s+(?:on\\s+)?(?:my\\s+)?(?:calendar|schedule)?\\s*(?:for\\s+|on\\s+)?$DAY_EN[?.!]*$", i)
    )

    fun parse(text: String, today: LocalDate): CommandResult.LookUpCalendar? {
        val day = patterns.firstNotNullOfOrNull { it.find(text.trim())?.groupValues?.get(1) }?.lowercase() ?: return null
        val (from, until) = range(day, today)
        return CommandResult.LookUpCalendar(from, until)
    }

    /** First day and last day, both included. */
    private fun range(day: String, today: LocalDate): Pair<LocalDate, LocalDate> {
        val sunday = today.with(TemporalAdjusters.nextOrSame(DayOfWeek.SUNDAY))
        return when {
            "недел" in day && "следующ" in day || day.startsWith("next") -> sunday.plusDays(1) to sunday.plusDays(WEEK)
            "недел" in day || day.endsWith("week") -> today to sunday
            "выходн" in day || "weekend" in day -> {
                val saturday = if (today.dayOfWeek == DayOfWeek.SUNDAY) today else sunday.minusDays(1)
                maxOf(saturday, today) to sunday
            }
            else -> {
                // The parser reads a weekday as the coming one; asked on a Thursday, "четверг" is today.
                val named = DateTimeParser.parse(day, today.atStartOfDay())?.instant?.toLocalDate() ?: today
                val one = if (named == today.plusDays(WEEK)) today else named
                one to one
            }
        }
    }

    private const val WEEK = 7L
}

/** "Отмени встречу с врачом завтра": which event, and on which day if one was named. */
object CalendarCancel {

    private val i = RegexOption.IGNORE_CASE
    private val patterns = listOf(
        Regex("^(?:отмени|удали|убери)\\s+(?:встречу|событие|напоминание|запись|созвон)(?:\\s+(.+?))?[.!]*$", i),
        Regex("^(?:cancel|delete)\\s+(?:the\\s+|my\\s+)?(?:event|meeting|appointment|reminder)(?:\\s+(?:called\\s+|with\\s+)?(.+?))?[.!]*$", i)
    )
    private val dayWords = Regex(
        "(?:^|\\s)(?:на\\s+|в\\s+|во\\s+|on\\s+)?(?:сегодня|завтра|послезавтра|понедельник|вторник|сред[ау]|четверг|" +
            "пятниц[ау]|суббот[ау]|воскресенье|today|tomorrow|(?:mon|tues|wednes|thurs|fri|satur|sun)day)(?=\\s|$)", i
    )

    fun parse(text: String, today: LocalDate): CommandResult.CancelEvent? {
        val match = patterns.firstNotNullOfOrNull { it.find(text.trim()) } ?: return null
        val rest = match.groupValues[1]
        val day = dayWords.find(rest)?.let { DateTimeParser.parse(it.value, today.atStartOfDay())?.instant?.toLocalDate() }
        val title = rest.replace(dayWords, " ").trim().ifBlank { null }
        return CommandResult.CancelEvent(title, day)
    }
}

/** The calendar read aloud: a day in one breath, several days one after another. */
object CalendarSpeech {

    private const val PER_DAY = 6

    @Suppress("LongParameterList") // the stretch asked about, the moment it is asked, and how to say it
    fun tell(
        events: List<CalendarEvent>,
        from: LocalDate,
        until: LocalDate,
        now: LocalDateTime,
        russian: Boolean,
        zone: ZoneId = ZoneId.systemDefault()
    ): String {
        fun start(e: CalendarEvent) = LocalDateTime.ofInstant(Instant.ofEpochMilli(e.startMillis), zone)
        if (events.isEmpty()) return empty(from, until, now, russian)
        // Something already going on when the stretch begins belongs to its first day.
        return events.groupBy { maxOf(start(it).toLocalDate(), from) }.toSortedMap().map { (day, onDay) ->
            val items = onDay.take(PER_DAY).joinToString(", ") { e ->
                val title = e.title.ifBlank { if (russian) "событие" else "an event" }
                val at = start(e).let { BriefComposer.timeLabel(it.hour, it.minute) }
                title + if (e.allDay) "" else if (russian) " в $at" else " at $at"
            }
            val more = onDay.size - PER_DAY
            val rest = if (more <= 0) "" else if (russian) " и ещё $more" else " and $more more"
            val label = SpokenWhen.day(day, now.toLocalDate(), russian).replaceFirstChar { it.uppercase() }
            "$label: $items$rest."
        }.joinToString(" ")
    }

    private fun empty(from: LocalDate, until: LocalDate, now: LocalDateTime, russian: Boolean): String {
        val day = SpokenWhen.day(from, now.toLocalDate(), russian)
        return when {
            from != until -> if (russian) "На эти дни в календаре пусто." else "Nothing in the calendar for those days."
            russian -> "${day.replaceFirstChar { it.uppercase() }} в календаре пусто."
            else -> "Nothing in the calendar $day."
        }
    }
}
