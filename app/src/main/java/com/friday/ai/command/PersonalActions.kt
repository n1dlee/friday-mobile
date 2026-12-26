package com.friday.ai.command

import com.friday.ai.core.CalendarSpeech
import com.friday.ai.core.CalendarWriter
import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.core.EventMatcher
import com.friday.ai.core.SpokenWhen
import com.friday.ai.core.mail.Confirmation
import com.friday.ai.core.screen.Redaction
import com.friday.ai.domain.model.CommandResult
import com.friday.ai.service.FridayMemory
import com.friday.ai.service.PromiseKeeper
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** What Friday knows about the owner's own life: their calendar, what they told her, what they promised. */
@Suppress("TooManyFunctions") // one per kind of request
class PersonalActions(
    private val calendar: CalendarWriter,
    private val memory: FridayMemory,
    private val promises: PromiseKeeper,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault,
    /** Switches off the kind of thing Friday last brought up herself; its name, or null when there was nothing. */
    private val muteLast: suspend () -> String? = { null }
) {

    private companion object {
        /** An unanswered "Удалить …?" expires: a stray "да" later must not delete it. */
        const val PENDING_MINUTES = 2L

        /** More facts than this at once is not "forget about the car", it is a misheard word. */
        const val FORGET_AT_ONCE = 3
    }

    private class Pending(val event: CalendarEvent, val at: LocalDateTime)

    @Volatile
    private var cancelling: Pending? = null

    suspend fun run(c: CommandResult.Personal, russian: Boolean): String = when (c) {
        is CommandResult.LookUpCalendar -> lookUp(c, russian)
        is CommandResult.CancelEvent -> askToCancel(c, russian)
        is CommandResult.Remember -> remember(c.text, russian)
        is CommandResult.Forget -> forget(c.about, russian)
        is CommandResult.Recall -> memory.recall(c.about, c.day)
            ?: if (russian) "Ничего такого не помню." else "I don't remember anything like that."
        is CommandResult.StopReminding -> muteLast()?.let {
            if (russian) "Хорошо, больше не буду: «$it». Вернуть можно в настройках."
            else "All right, no more of those."
        } ?: if (russian) "Я ни о чём не напоминала." else "I haven't reminded you of anything."
        is CommandResult.ListPromises -> promises.tell(russian)
        is CommandResult.KeepPromise ->
            keepPromise(c, russian) ?: if (russian) "Такого обещания не помню." else "I don't recall that promise."
    }

    /** Null when nothing like it was promised: then "я ответил Андрею" was just something said. */
    suspend fun keepPromise(c: CommandResult.KeepPromise, russian: Boolean): String? = promises.keep(c.words, russian)

    private fun lookUp(c: CommandResult.LookUpCalendar, russian: Boolean): String {
        if (!calendar.hasPermission()) return noAccess(russian)
        return CalendarSpeech.tell(between(c.from, c.until), c.from, c.until, now(), russian, zone())
    }

    /** Events from the start of [from] to the end of [until]; of today, only what isn't over yet. */
    private fun between(from: LocalDate, until: LocalDate): List<CalendarEvent> {
        val start = maxOf(from.atStartOfDay(), now().takeIf { it.toLocalDate() == from } ?: from.atStartOfDay())
        return calendar.events(millis(start), millis(until.plusDays(1).atStartOfDay()))
    }

    private fun askToCancel(c: CommandResult.CancelEvent, russian: Boolean): String {
        if (!calendar.hasPermission()) return noAccess(russian)
        val pool = c.day?.let { between(it, it) } ?: calendar.upcomingEvents()
        val event = EventMatcher.findBest(c.title, pool)
            ?: return if (russian) "Не нашла такого события." else "I couldn't find that event."
        cancelling = Pending(event, now())
        val at = LocalDateTime.ofInstant(Instant.ofEpochMilli(event.startMillis), zone())
        val whenText = SpokenWhen.of(at, now(), russian, event.allDay)
        return if (russian) "Удалить «${event.title}», $whenText? Да или нет."
        else "Delete \"${event.title}\", $whenText? Yes or no."
    }

    /** The answer to "Удалить …?"; null when nothing was asked or [text] is a new request. */
    fun answerPending(text: String, russian: Boolean): String? {
        val asked = cancelling ?: return null
        cancelling = null
        if (asked.at.plusMinutes(PENDING_MINUTES).isBefore(now())) return null
        return when (Confirmation.classify(text)) {
            Confirmation.Answer.OTHER -> null
            Confirmation.Answer.NO -> if (russian) "Оставляю." else "Keeping it."
            Confirmation.Answer.YES -> when {
                !calendar.cancel(asked.event) ->
                    if (russian) "Не смогла удалить «${asked.event.title}»."
                    else "Couldn't delete \"${asked.event.title}\"."
                asked.event.recurring ->
                    if (russian) "Удалила «${asked.event.title}» на этот раз. Остальные повторы на месте."
                    else "Deleted \"${asked.event.title}\" this once; the other repeats stay."
                else -> if (russian) "Удалила «${asked.event.title}»." else "Deleted \"${asked.event.title}\"."
            }
        }
    }

    fun dropPending() {
        cancelling = null
    }

    private suspend fun remember(text: String, russian: Boolean): String {
        // Memory goes to the model along with questions; a card number has no business there.
        if (Redaction.hide(text) != text) {
            return if (russian) "Коды и номера карт не запоминаю: память уходит в ИИ вместе с вопросами. " +
                "Для них лучше менеджер паролей."
            else "I don't keep codes or card numbers: my memory goes to the AI along with questions. " +
                "A password manager is the place for them."
        }
        memory.remember(text)
        return if (russian) "Запомнила." else "I'll remember."
    }

    private suspend fun forget(about: String, russian: Boolean): String {
        val facts = memory.about(about)
        if (facts.isEmpty()) return if (russian) "Я такого и не помню." else "I don't remember that anyway."
        if (facts.size > FORGET_AT_ONCE) {
            return if (russian) "Об этом я помню ${facts.size} вещей — уточните, что забыть, или уберите в «Памяти»."
            else "I remember ${facts.size} things about that — say which, or remove them under Memory."
        }
        facts.forEach { memory.deleteMemory(it.id) }
        val what = facts.joinToString("; ") { "«${it.value}»" }
        return if (russian) "Забыла: $what." else "Forgotten: $what."
    }

    private fun millis(at: LocalDateTime) = at.atZone(zone()).toInstant().toEpochMilli()

    private fun noAccess(russian: Boolean) =
        if (russian) "Мне нужен доступ к календарю: Настройки → Доступы."
        else "I need calendar access: Settings → Access."
}
