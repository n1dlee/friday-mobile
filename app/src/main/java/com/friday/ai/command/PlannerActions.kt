package com.friday.ai.command

import com.friday.ai.core.AppLauncher
import com.friday.ai.core.BriefComposer
import com.friday.ai.core.DateTimeParser
import com.friday.ai.core.WordMatch
import com.friday.ai.data.local.dao.ErrandDao
import com.friday.ai.data.local.entity.ErrandEntity
import com.friday.ai.domain.model.CommandResult
import com.friday.ai.service.NoteStore
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeParseException

/** Commands that write something down for later — calendar, errands, notes — and read it back. */
class PlannerActions(
    private val apps: AppLauncher,
    private val errandDao: ErrandDao,
    private val notes: NoteStore,
    /** Starts the location watcher that raises errands; must be safe to call repeatedly. */
    private val watchErrands: () -> Unit,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {

    private companion object {
        /** An event gets a one-hour slot unless the user says otherwise. */
        const val DEFAULT_EVENT_MS = 60 * 60 * 1000L

        /** Notes read out at once; a longer list is for the screen, not the ear. */
        const val NOTES_READ = 3
    }

    suspend fun run(c: CommandResult.Planner, russian: Boolean): String = when (c) {
        is CommandResult.CreateEvent -> createEvent(c, russian)
        is CommandResult.RescheduleEvent -> reschedule(c, russian)
        is CommandResult.CreateErrand -> {
            errandDao.insert(ErrandEntity(what = c.what))
            watchErrands()
            if (russian) "Напомню, когда будете рядом" else "I'll remind you when you're nearby"
        }
        is CommandResult.ListErrands -> listErrands(russian)
        is CommandResult.FinishErrand ->
            finishErrand(c, russian) ?: if (russian) "Такого в списке нет." else "That isn't on the list."
        is CommandResult.CreateNote -> {
            notes.save(c.text)
            if (russian) "Записала." else "Noted."
        }
        is CommandResult.FindNotes -> findNotes(c.query, russian)
        is CommandResult.DeleteNote -> deleteNote(c.query, russian)
    }

    /** Ticks off the errands [c] names; null when none of the open ones is meant. */
    suspend fun finishErrand(c: CommandResult.FinishErrand, russian: Boolean): String? {
        // Every word must agree one way or the other: "купил новый телефон"
        // is not the errand "новый чехол".
        val finished = errandDao.allOpen().filter {
            WordMatch.score(it.what, c.what) == 1.0 || WordMatch.score(c.what, it.what) == 1.0
        }
        if (finished.isEmpty()) return null
        finished.forEach { errandDao.markDone(it.id) }
        val names = finished.joinToString(", ") { it.what }
        return if (russian) "Вычеркнула: $names." else "Ticked off: $names."
    }

    private suspend fun listErrands(russian: Boolean): String {
        val open = errandDao.allOpen()
        return when {
            open.isEmpty() -> if (russian) "Список пуст." else "Nothing on the list."
            russian -> "В списке: ${open.joinToString(", ") { it.what }}."
            else -> "On the list: ${open.joinToString(", ") { it.what }}."
        }
    }

    private suspend fun findNotes(query: String?, russian: Boolean): String {
        val found = notes.find(query)
        val read = found.take(NOTES_READ).joinToString("; ") { "«${it.text}»" }
        val more = found.size - NOTES_READ
        return when {
            found.isEmpty() && query != null ->
                if (russian) "Не нашла заметок про «$query»." else "No notes about \"$query\"."
            found.isEmpty() -> if (russian) "Заметок пока нет." else "No notes yet."
            more <= 0 -> "$read."
            russian -> "$read. И ещё $more ${BriefComposer.pluralRu(more, "заметка", "заметки", "заметок")}."
            else -> "$read. And $more more."
        }
    }

    /** A note can't be brought back, so an unclear request deletes nothing. */
    private suspend fun deleteNote(query: String?, russian: Boolean): String {
        val found = notes.find(query).let { if (query == null) it.take(1) else it }
        val note = found.singleOrNull()
        return when {
            note != null -> {
                notes.delete(note)
                if (russian) "Удалила заметку «${note.text}»." else "Deleted the note \"${note.text}\"."
            }
            found.isEmpty() -> if (russian) "Такой заметки нет." else "There's no such note."
            russian -> "Таких заметок ${found.size} — уточните или удалите нужную на экране «Заметки»."
            else -> "${found.size} notes match — be more specific, or delete it on the Notes screen."
        }
    }

    private fun createEvent(c: CommandResult.CreateEvent, russian: Boolean): String {
        val local = parseWhen(c.whenText)
            ?: return if (russian) "Не поняла, на какое время это записать."
            else "I couldn't work out when that should be"
        val start = millis(local)
        return apps.createCalendarEvent(
            title = c.title,
            startMillis = start,
            endMillis = start + DEFAULT_EVENT_MS,
            reminderMinutes = DateTimeParser.parseReminderLeadMinutes(c.whenText)
                ?: DateTimeParser.DEFAULT_REMINDER_MINUTES,
            russian = russian
        )
    }

    private fun reschedule(c: CommandResult.RescheduleEvent, russian: Boolean): String {
        val local = parseWhen(c.whenText)
            ?: return if (russian) "Не поняла, на какое время перенести." else "I couldn't work out the new time"
        return apps.rescheduleEvent(c.titleHint, millis(local), russian)
    }

    /** The agent sends "2026-10-07T15:00"; a spoken phrase goes through the parser. */
    private fun parseWhen(text: String): LocalDateTime? =
        try {
            LocalDateTime.parse(text)
        } catch (_: DateTimeParseException) {
            DateTimeParser.parse(text, zone())?.instant
        }

    private fun millis(local: LocalDateTime): Long = local.atZone(zone()).toInstant().toEpochMilli()
}
