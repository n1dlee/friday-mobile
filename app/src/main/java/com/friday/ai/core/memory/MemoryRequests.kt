// Long lines on purpose: a table of regexes, each kept on one line so it can be read whole.
@file:Suppress("MaxLineLength")

package com.friday.ai.core.memory

import com.friday.ai.domain.model.CommandResult

/**
 * "Запомни, что машина на третьем уровне", "забудь про машину", "что я
 * обещал?", "я перезвонил маме": the owner's memory, managed directly — no
 * model, so nothing is reworded on the way in.
 */
object MemoryRequests {

    private val i = RegexOption.IGNORE_CASE

    private val remember = listOf(
        Regex("^(?:запомни|запомните)(?!\\s+заметку)[,:]?\\s+(?:что\\s+)?(.+?)[.!]*$", i),
        Regex("^remember[,:]?\\s+(?:that\\s+)?(.+?)[.!]*$", i)
    )

    /** "Забудь" and "забудь это" alone undo nothing definite, so they are not here. */
    private val forget = listOf(
        Regex("^забудь[,:]?\\s+(?:про|о|об|что)\\s+(.+?)[.!]*$", i),
        Regex("^forget\\s+(?:about|that)\\s+(.+?)[.!]*$", i)
    )
    private val promises = listOf(
        Regex("^что\\s+я\\s+(?:по)?обещал(?:а)?(?:\\s+сделать)?[?.!]*$", i),
        Regex("^(?:какие\\s+у\\s+меня|мои)\\s+обещания[?.!]*$", i),
        Regex("^what\\s+(?:did\\s+i|have\\s+i)\\s+promised?[?.!]*$", i)
    )

    private val stopReminding = listOf(
        Regex("^(?:больше\\s+)?не\\s+напоминай(?:\\s+(?:мне|больше|об\\s+этом|про\\s+это|о\\s+таком))*[.!]*$", i),
        Regex("^(?:don't|do\\s+not|stop)\\s+remind(?:ing)?(?:\\s+me)?(?:\\s+(?:about|of)\\s+(?:this|that|it))?[.!]*$", i)
    )

    fun parse(text: String): CommandResult? {
        val t = text.trim()
        fun first(patterns: List<Regex>) = patterns.firstNotNullOfOrNull { it.find(t)?.groupValues?.get(1)?.trim() }
        return when {
            promises.any { it.matches(t) } -> CommandResult.ListPromises
            stopReminding.any { it.matches(t) } -> CommandResult.StopReminding(t)
            else -> first(remember)?.let { CommandResult.Remember(it) } ?: first(forget)?.let { CommandResult.Forget(it) }
                ?: Promises.kept(t)?.let { CommandResult.KeepPromise(it, said = t) }
        }
    }
}
