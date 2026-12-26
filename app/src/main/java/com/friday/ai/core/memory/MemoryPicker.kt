package com.friday.ai.core.memory

import com.friday.ai.core.WordMatch
import com.friday.ai.data.local.entity.MemoryEntity

/**
 * Which of the things Friday knows go with a question.
 *
 * It used to be the thirty newest, whatever was asked: a parking level told
 * last month was gone while thirty newer trifles were paid for on every
 * round. Now the question chooses. Who the owner is and what they corrected
 * always go; then what shares words with the question; a few of the newest
 * fill what is left, for questions that name nothing.
 */
object MemoryPicker {

    const val LIMIT = 18
    private const val CORRECTIONS = 5
    private const val NEWEST = 6

    /** Keys that say who the owner is. */
    private val always = setOf("name", "full_name", "home_city", "city", "language")

    /** @param all newest first */
    fun pick(question: String, all: List<MemoryEntity>, limit: Int = LIMIT): List<MemoryEntity> {
        val picked = LinkedHashSet<MemoryEntity>()
        picked += all.filter { it.key in always }
        picked += all.filter { it.category == CORRECTION }.take(CORRECTIONS)
        picked += about(question, all)
        picked += all.take(NEWEST)
        return picked.take(limit)
    }

    /** Facts that share words with [question], the closest first. */
    fun about(question: String, all: List<MemoryEntity>): List<MemoryEntity> {
        val asked = WordMatch.stems(question)
        if (asked.isEmpty()) return emptyList()
        return all.map { it to WordMatch.stems(it.key.replace('_', ' ') + " " + it.value).count(asked::contains) }
            .filter { it.second > 0 }.sortedByDescending { it.second }.map { it.first }
    }

    const val CORRECTION = "correction"
}
