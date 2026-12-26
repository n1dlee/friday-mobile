package com.friday.ai.core

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

/**
 * A moment the way a person would say it: "сегодня в 15:00", "завтра",
 * "в четверг, 31 декабря в 9:30". The system's short format ("31.12.26, 9:30")
 * reads badly aloud and hides the one thing worth checking — the day.
 */
object SpokenWhen {

    private val time = DateTimeFormatter.ofPattern("H:mm", Locale.US)
    private val dateRu = DateTimeFormatter.ofPattern("d MMMM", Locale.forLanguageTag("ru"))
    private val dateEn = DateTimeFormatter.ofPattern("EEEE, MMMM d", Locale.US)

    /** "во вторник" but "в среду": the accusative, with the preposition it takes. */
    private val weekdayRu = listOf(
        "в понедельник", "во вторник", "в среду", "в четверг", "в пятницу", "в субботу", "в воскресенье"
    )

    /** [allDay]: the date alone — such an event has no hour to name. */
    fun of(at: LocalDateTime, now: LocalDateTime, russian: Boolean, allDay: Boolean = false): String {
        val day = day(at.toLocalDate(), now.toLocalDate(), russian)
        if (allDay) return day
        val hour = at.format(time)
        return if (russian) "$day в $hour" else "$day at $hour"
    }

    fun day(date: LocalDate, today: LocalDate, russian: Boolean): String =
        when (ChronoUnit.DAYS.between(today, date)) {
            0L -> if (russian) "сегодня" else "today"
            1L -> if (russian) "завтра" else "tomorrow"
            2L -> if (russian) "послезавтра" else date.format(dateEn)
            else ->
                if (russian) "${weekdayRu[date.dayOfWeek.value - 1]}, ${date.format(dateRu)}" else date.format(dateEn)
        }

    /** A past moment for a label on screen: "сегодня, 9:05", "31 декабря 2026, 9:05". */
    fun stamp(at: LocalDateTime, now: LocalDateTime): String {
        val date = at.toLocalDate()
        val day = when (ChronoUnit.DAYS.between(date, now.toLocalDate())) {
            0L -> "сегодня"
            1L -> "вчера"
            else -> date.format(dateRu) + if (date.year == now.year) "" else " ${date.year}"
        }
        return "$day, ${at.format(time)}"
    }

    /** How long before an event its reminder rings: "за час", "за 30 минут". */
    fun lead(minutes: Int, russian: Boolean): String {
        val hours = minutes / MINUTES_PER_HOUR
        val whole = minutes > 0 && minutes % MINUTES_PER_HOUR == 0
        return when {
            minutes <= 0 -> if (russian) "в момент начала" else "when it starts"
            whole && hours == 1 -> if (russian) "за час" else "an hour before"
            whole -> if (russian) "за $hours ${BriefComposer.pluralRu(hours, "час", "часа", "часов")}"
            else "$hours hours before"
            russian -> "за $minutes ${BriefComposer.pluralRu(minutes, "минуту", "минуты", "минут")}"
            else -> "$minutes ${if (minutes == 1) "minute" else "minutes"} before"
        }
    }

    /** A length of time: "10 минут", "1 час 30 минут", "45 секунд". */
    fun length(totalSeconds: Int, russian: Boolean): String {
        val hours = totalSeconds / SECONDS_PER_HOUR
        val minutes = totalSeconds % SECONDS_PER_HOUR / SECONDS_PER_MINUTE
        val seconds = totalSeconds % SECONDS_PER_MINUTE
        fun part(n: Int, one: String, few: String, many: String, en: String): String? = when {
            n == 0 -> null
            russian -> "$n ${BriefComposer.pluralRu(n, one, few, many)}"
            else -> "$n $en${if (n == 1) "" else "s"}"
        }
        return listOfNotNull(
            part(hours, "час", "часа", "часов", "hour"),
            part(minutes, "минуту", "минуты", "минут", "minute"),
            part(seconds, "секунду", "секунды", "секунд", "second")
        ).joinToString(" ")
    }

    private const val MINUTES_PER_HOUR = 60
    private const val SECONDS_PER_MINUTE = 60
    private const val SECONDS_PER_HOUR = 3_600
}
