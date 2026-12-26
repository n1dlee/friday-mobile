package com.friday.ai.core

/**
 * Whether a text is about the words someone used, whatever case Russian put
 * them in: "заметка про отпуск" finds "Идеи для отпуска".
 */
object WordMatch {

    private val split = Regex("[^\\p{L}\\p{N}]+")

    /** Words shorter than this ("я", "в", "на") say nothing about the subject. */
    private const val MIN_WORD = 3

    fun stems(text: String): Set<String> =
        text.lowercase().replace('ё', 'е').split(split).filter { it.length >= MIN_WORD || it.any(Char::isDigit) }
            .map { ContactMatcher.stem(it) }.filter { it.isNotBlank() }.toSet()

    /** The share of [query]'s words found in [text], 0..1; 0 when the query has none. */
    fun score(query: String, text: String): Double {
        val wanted = stems(query)
        if (wanted.isEmpty()) return 0.0
        val there = stems(text)
        return wanted.count { it in there }.toDouble() / wanted.size
    }

    /** Those of [items] that hold every word of [query]; failing that, the ones that hold the most. */
    fun <T> best(query: String, items: List<T>, text: (T) -> String): List<T> {
        val scored = items.map { it to score(query, text(it)) }.filter { it.second > 0 }
        val top = scored.maxOfOrNull { it.second } ?: return emptyList()
        return scored.filter { it.second == top }.map { it.first }
    }
}
