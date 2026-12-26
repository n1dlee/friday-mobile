package com.friday.ai.service.proactive

import com.friday.ai.core.proactive.ProactivePolicy
import com.friday.ai.core.proactive.Said
import com.friday.ai.core.proactive.SuggestionKind
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.UserPreferenceEntity
import java.time.LocalDateTime
import java.time.format.DateTimeParseException

/** What Friday has brought up lately, and what the owner doesn't want to hear about. */
class ProactiveLog(private val prefs: UserPreferenceDao) {

    companion object {
        /** Off for everything; on unless switched off. */
        const val PREF_ENABLED = "proactive_enabled"
        private const val PREF_SAID = "proactive_said"
        private const val SEPARATOR = "\t"
        private const val FIELDS = 3
    }

    suspend fun enabled(): Boolean = prefs.get(PREF_ENABLED) != "false"

    suspend fun enable(on: Boolean) = prefs.set(UserPreferenceEntity(PREF_ENABLED, on.toString()))

    suspend fun off(): Set<SuggestionKind> = SuggestionKind.entries.filter { prefs.get(it.pref) == "true" }.toSet()

    suspend fun mute(kind: SuggestionKind, muted: Boolean) =
        prefs.set(UserPreferenceEntity(kind.pref, muted.toString()))

    /** Oldest first. */
    suspend fun said(): List<Said> = prefs.get(PREF_SAID).orEmpty().lines().mapNotNull { line ->
        val fields = line.split(SEPARATOR, limit = FIELDS)
        if (fields.size < FIELDS) return@mapNotNull null
        val (at, kind, id) = fields
        val known = SuggestionKind.entries.firstOrNull { it.key == kind } ?: return@mapNotNull null
        try {
            Said(id, known, LocalDateTime.parse(at))
        } catch (_: DateTimeParseException) {
            null
        }
    }

    suspend fun add(said: Said) {
        val kept = ProactivePolicy.recent(said(), said.at.toLocalDate()) + said
        val lines = kept.joinToString("\n") { listOf(it.at.toString(), it.kind.key, it.id).joinToString(SEPARATOR) }
        prefs.set(UserPreferenceEntity(PREF_SAID, lines))
    }
}
