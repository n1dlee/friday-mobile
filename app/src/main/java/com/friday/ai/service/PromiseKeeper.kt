package com.friday.ai.service

import com.friday.ai.core.SpokenWhen
import com.friday.ai.core.memory.Promises
import com.friday.ai.data.local.dao.PromiseDao
import com.friday.ai.data.local.entity.PromiseEntity
import com.friday.ai.domain.model.CommandResult
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Remembers what the owner promised, so they don't have to.
 *
 * A promise in a message counts once the message has gone out or been handed
 * to the messenger; one the owner decided not to send was never made.
 */
class PromiseKeeper(
    private val dao: PromiseDao,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val zone: () -> ZoneId = ZoneId::systemDefault
) {

    /** The promise in a message still waiting for "да". */
    @Volatile
    private var waiting: Promises.Promise? = null

    /** The owner had [command] carried out; with [awaitingYes] its message has not gone yet. */
    suspend fun dictated(command: CommandResult, awaitingYes: Boolean) {
        val found = when (command) {
            is CommandResult.SendMessage -> command.body?.let { Promises.inMessage(command.target, it, now()) }
            is CommandResult.ReplyMessage -> Promises.inMessage(command.to, command.body, now())
            else -> null
        }
        waiting = found.takeIf { awaitingYes }
        if (!awaitingYes) found?.let { save(it) }
    }

    /** Something was said next: [sent] if it let the message go, [stillAsking] if another question follows. */
    suspend fun answered(sent: Boolean, stillAsking: Boolean) {
        val promise = waiting ?: return
        if (sent && stillAsking) return
        waiting = null
        if (sent) save(promise)
    }

    /** "Я обещал Андрею прислать договор": kept straight from the owner's words. */
    suspend fun told(said: String) {
        Promises.told(said, now())?.let { save(it) }
    }

    private suspend fun save(p: Promises.Promise): Long = dao.insert(
        PromiseEntity(who = p.who, what = p.what, dueAt = p.due?.atZone(zone())?.toInstant()?.toEpochMilli())
    )

    suspend fun open(): List<PromiseEntity> = dao.open()

    /** Ticks off what "я перезвонил маме" finishes; null when nothing like it was promised. */
    suspend fun keep(words: String, russian: Boolean): String? {
        val kept = dao.open().firstOrNull { Promises.matches(words, it.who, it.what) } ?: return null
        dao.markDone(kept.id)
        return if (russian) "Отлично, вычёркиваю: ${describe(kept, true)}."
        else "Good, ticked off: ${describe(kept, false)}."
    }

    suspend fun tell(russian: Boolean): String {
        val open = dao.open()
        if (open.isEmpty()) {
            return if (russian) "Невыполненных обещаний не помню." else "No open promises that I know of."
        }
        val list = open.take(READ).joinToString("; ") { describe(it, russian) }
        return if (russian) "Вы обещали — $list." else "You promised — $list."
    }

    /** "маме: перезвоню вечером, сегодня в 20:00". */
    fun describe(p: PromiseEntity, russian: Boolean): String {
        val due = p.dueAt?.let { LocalDateTime.ofInstant(Instant.ofEpochMilli(it), zone()) }
        return p.who?.let { "$it: " }.orEmpty() + "«${p.what}»" +
            due?.let { " (${SpokenWhen.of(it, now(), russian)})" }.orEmpty()
    }

    private companion object {
        const val READ = 5
    }
}
