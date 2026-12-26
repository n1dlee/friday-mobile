package com.friday.ai.core

/**
 * Numbers as an offline ear writes them — in words — turned into the digits
 * the command patterns read: "на двадцать пять минут" → "на 25 минут",
 * "в семь тридцать" → "в 7:30", "на полвосьмого" → "на 7:30".
 *
 * Whisper writes digits itself; the phone's own recogniser never does.
 */
object SpokenNumbers {

    private val units = listOf(
        "ноль ноля", "один одну одна одного", "два две двух", "три трех", "четыре четырех", "пять пяти", "шесть шести",
        "семь семи", "восемь восьми", "девять девяти", "десять десяти", "одиннадцать одиннадцати",
        "двенадцать двенадцати", "тринадцать тринадцати", "четырнадцать четырнадцати", "пятнадцать пятнадцати",
        "шестнадцать шестнадцати", "семнадцать семнадцати", "восемнадцать восемнадцати", "девятнадцать девятнадцати"
    ).flatMapIndexed { n, forms -> forms.split(' ').map { it to n } }.toMap()

    private val tens = listOf(
        "двадцать двадцати", "тридцать тридцати", "сорок сорока", "пятьдесят пятидесяти", "шестьдесят шестидесяти",
        "семьдесят семидесяти", "восемьдесят восьмидесяти", "девяносто девяноста"
    ).flatMapIndexed { i, forms -> forms.split(' ').map { it to (i + 2) * TEN } }.toMap()

    /** "Половина восьмого" is half past seven: the hour that is under way is named. */
    private val ofHour = listOf(
        "первого", "второго", "третьего", "четвертого", "пятого", "шестого", "седьмого", "восьмого", "девятого",
        "десятого", "одиннадцатого", "двенадцатого"
    ).withIndex().associate { it.value to it.index + 1 }

    private val half = Regex("(?:пол\\s?|половин[аеу]\\s+)(${ofHour.keys.joinToString("|")})(?!\\p{L})")

    /** "Без пятнадцати восемь", "без четверти восемь" → 7:45. */
    private val before = Regex("без\\s+(\\d+|четверти)(?:\\s+минут)?\\s+(\\d+)")

    /** An hour and minutes side by side after "в", "на" or "к": "в 7 30", "на 8 0 5". */
    private val clock = Regex(
        "(^|\\s)(в|на|к)\\s+(\\d{1,2})\\s+(?:0\\s+)?(\\d{1,2})(?!\\d|\\s*(?:минут|мин|час|секунд|процент))"
    )

    fun digits(text: String): String {
        val plain = text.lowercase().replace('ё', 'е')
        val halved = half.replace(plain) { "${hourBefore(ofHour.getValue(it.groupValues[1]))}:30" }
        val written = words(halved)
        val counted = before.replace(written) { m ->
            val minutes = m.groupValues[1].toIntOrNull() ?: QUARTER
            "${hourBefore(m.groupValues[2].toInt())}:${"%02d".format(HOUR - minutes)}"
        }
        return clock.replace(counted) { m ->
            val (lead, preposition, hour) = m.destructured
            val minute = m.groupValues.last().toInt()
            if (hour.toInt() >= DAY || minute >= HOUR) m.value
            else "$lead$preposition $hour:${"%02d".format(minute)}"
        }
    }

    private fun hourBefore(hour: Int) = if (hour <= 1) NOON else hour - 1

    private fun words(text: String): String {
        val out = mutableListOf<String>()
        val parts = text.split(' ').filter { it.isNotEmpty() }
        var i = 0
        while (i < parts.size) {
            val ten = tens[parts[i]]
            val unit = units[parts.getOrNull(i + 1)]?.takeIf { it in 1 until TEN }
            when {
                // "Двадцать пять" is one number, "двадцать" on its own another.
                ten != null && unit != null -> out += (ten + unit).toString().also { i++ }
                ten != null -> out += ten.toString()
                else -> out += units[parts[i]]?.toString() ?: parts[i]
            }
            i++
        }
        return out.joinToString(" ")
    }

    private const val TEN = 10
    private const val NOON = 12
    private const val QUARTER = 15
    private const val DAY = 24
    private const val HOUR = 60
}
