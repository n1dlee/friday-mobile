package com.friday.ai.service

import com.friday.ai.core.CommandRouter
import com.friday.ai.core.WordMatch
import com.friday.ai.data.local.dao.InteractionDao
import com.friday.ai.data.local.dao.NoteDao
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.InteractionEntity
import com.friday.ai.data.local.entity.NoteEntity
import com.friday.ai.data.local.entity.UserPreferenceEntity
import com.friday.ai.domain.model.CommandResult
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch

/**
 * The owner's notes, kept on this phone.
 *
 * Notes used to go only to Lazuri; without it Friday answered "Saved
 * locally" and saved nothing. Now the phone is where a note lives, and
 * Lazuri, when connected, gets a copy that nobody waits for.
 */
class NoteStore(
    private val notes: NoteDao,
    /** Sends a copy elsewhere, best effort. */
    private val copy: suspend (String) -> Unit = {},
    private val scope: CoroutineScope? = null
) {

    companion object {
        /** Set once the notes lost before 0.19 have been looked for. */
        const val PREF_RECOVERED = "notes_recovered"

        /**
         * Notes said to an older Friday, read back out of the log of what was
         * said: the request itself was logged even though the note was not kept.
         */
        fun lost(log: List<InteractionEntity>, router: CommandRouter = CommandRouter()): List<NoteEntity> =
            log.sortedBy { it.timestamp }.mapNotNull { row ->
                (router.route(row.userInput) as? CommandResult.CreateNote)
                    ?.let { NoteEntity(text = it.text, createdAt = row.timestamp) }
            }.distinctBy { it.text.lowercase() }
    }

    fun observe(): Flow<List<NoteEntity>> = notes.observe()

    /** Returns once the note is in the database; the copy follows on its own. */
    suspend fun save(text: String) {
        notes.insert(NoteEntity(text = text.trim()))
        scope?.launch { runCatching { copy(text) } }
    }

    /** All notes, newest first, or those about [query]. */
    suspend fun find(query: String? = null): List<NoteEntity> {
        val all = notes.all()
        return if (query.isNullOrBlank()) all else WordMatch.best(query, all) { it.text }
    }

    suspend fun delete(note: NoteEntity) = notes.delete(note.id)

    /** Brings back what [lost] finds, once. */
    suspend fun recover(log: InteractionDao, prefs: UserPreferenceDao) {
        if (prefs.get(PREF_RECOVERED) == "true") return
        val known = notes.all().map { it.text.lowercase() }.toSet()
        lost(log.getByType(CommandResult.CreateNote::class.java.simpleName, limit = MAX_RECOVERED))
            .filter { it.text.lowercase() !in known }
            .forEach { notes.insert(it) }
        prefs.set(UserPreferenceEntity(PREF_RECOVERED, "true"))
    }
}

private const val MAX_RECOVERED = 1_000
