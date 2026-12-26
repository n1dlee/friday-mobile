package com.friday.ai.core.screen

/**
 * One element of what is on screen, free of Android classes so that what is
 * kept of it can be tested.
 *
 * @param secret a password field: never read, whatever it holds
 */
data class ScreenNode(
    val text: String? = null,
    val description: String? = null,
    val visible: Boolean = true,
    val secret: Boolean = false,
    val children: List<ScreenNode> = emptyList()
)

/** Turns a screen into the text a person would read off it, top to bottom. */
object ScreenText {

    /** About 1,500 tokens of Russian: a full screen of text fits, an endless page is cut. */
    const val MAX_CHARS = 4_500

    /** Less than this says nothing about the screen: a picture, a video, a game. */
    const val THIN_CHARS = 40

    fun of(roots: List<ScreenNode>, limit: Int = MAX_CHARS): String {
        val lines = LinkedHashSet<String>()
        roots.forEach { collect(it, lines) }
        val text = lines.joinToString("\n", transform = Redaction::hide)
        return if (text.length <= limit) text else text.take(limit).trimEnd() + "…"
    }

    fun thin(text: String): Boolean = text.count { it.isLetterOrDigit() } < THIN_CHARS

    private fun collect(node: ScreenNode, into: MutableSet<String>) {
        // A hidden parent hides everything in it.
        if (!node.visible || node.secret) return
        val own = node.text.clean() ?: node.description.clean()
        // The set drops repeats: a button is often described by the text inside it.
        own?.let { into += it }
        node.children.forEach { collect(it, into) }
    }

    private val blank = Regex("[ \\t\\u00A0]+")

    private fun String?.clean(): String? = this?.replace(blank, " ")?.trim()?.takeIf { it.isNotEmpty() }
}

/** What never leaves the phone even when the owner asks about the screen: card numbers and one-time codes. */
object Redaction {

    private const val HIDDEN = "[скрыто]"
    private const val CARD_MIN = 13
    private const val CARD_MAX = 19

    private val digits = Regex("(?<!\\d)\\d(?:[ -]?\\d){12,18}(?!\\d)")
    private val code = Regex(
        "(код\\p{L}*|пароль|пин|code|password|passcode|pin|otp|cvv|cvc)" +
            "([^\\d\\n]{0,40}?)(?<!\\d)(\\d[\\d -]{2,7}\\d)(?!\\d)",
        RegexOption.IGNORE_CASE
    )
    private val codeFirst = Regex(
        "(?<!\\d)(\\d{4,8})(?!\\d)([^\\d\\n]{0,25}?(?:ваш код|код подтвержд|is your|verification code))",
        RegexOption.IGNORE_CASE
    )

    fun hide(text: String): String {
        val cards = digits.replace(text) { m ->
            val number = m.value.filter(Char::isDigit)
            if (number.length in CARD_MIN..CARD_MAX && luhn(number)) HIDDEN else m.value
        }
        val codes = code.replace(cards) { m -> m.groupValues[1] + m.groupValues[2] + HIDDEN }
        return codeFirst.replace(codes) { m -> HIDDEN + m.groupValues[2] }
    }

    /** The check digit every card number has; a phone or order number almost never passes. */
    private fun luhn(number: String): Boolean = number.reversed().mapIndexed { i, c ->
        val d = c - '0'
        if (i % 2 == 0) d else (d * 2).let { if (it > MAX_DIGIT) it - MAX_DIGIT else it }
    }.sum() % MODULUS == 0

    private const val MAX_DIGIT = 9
    private const val MODULUS = 10
}
