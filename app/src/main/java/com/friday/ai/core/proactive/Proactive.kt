package com.friday.ai.core.proactive

import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

/** What Friday may bring up herself. Each can be switched off on its own. */
enum class SuggestionKind(val key: String, val title: String, val about: String) {
    LEAVE("leave", "Пора выходить", "Событие с адресом: время в пути примерное, по расстоянию"),
    EVENT("event", "Скоро встреча", "За четверть часа до события без адреса"),
    PROMISE("promise", "Обещания", "«Вы обещали маме перезвонить вечером»"),
    REPLY("reply", "Ждут ответа", "Вопрос в личном чате, на который вы не ответили"),
    ALARM("alarm", "Нет будильника", "Вечером, если завтра рано начинается день"),
    BATTERY("battery", "Мало заряда", "Если телефона не хватит до события");

    val pref: String get() = "proactive_off:$key"
}

/**
 * Something worth saying now.
 *
 * @param id the one thing it is about ("leave:42@…"): said once, never again
 * @param spoken what is said aloud; [text] goes on the screen
 */
data class Suggestion(
    val kind: SuggestionKind,
    val id: String,
    val text: String,
    val spoken: String = text,
    /** The row a "Готово" button finishes, for promises. */
    val promiseId: Long? = null
)

/** What was brought up before: enough to say nothing twice and not too much in a day. */
data class Said(val id: String, val kind: SuggestionKind, val at: LocalDateTime)

/** The owner's situation at this moment. */
data class Moment(
    val now: LocalDateTime,
    val doNotDisturb: Boolean = false,
    val inCall: Boolean = false,
    /** Friday is already talking with the owner. */
    val inConversation: Boolean = false,
    /** Headphones or the car: only the owner, or only the car, hears it. */
    val privateAudio: Boolean = false,
    val screenOn: Boolean = false,
    val locked: Boolean = true,
    /** Friday's voice service is running and can speak. */
    val canSpeak: Boolean = false
)

/**
 * Whether to speak, show quietly, or hold back.
 *
 * An assistant that speaks up is only welcome while it is right and rare:
 * each thing is said once, a handful a day, and aloud only when it won't
 * wake anyone or read the owner's day out to a room.
 */
object ProactivePolicy {

    enum class Way { VOICE, NOTIFICATION, NOTHING }

    const val PER_DAY = 6
    private val quietFrom = LocalTime.of(23, 0)
    private val quietUntil = LocalTime.of(8, 0)

    fun way(s: Suggestion, m: Moment, said: List<Said>, off: Set<SuggestionKind>): Way {
        val today = said.count { it.at.toLocalDate() == m.now.toLocalDate() }
        return when {
            s.kind in off || said.any { it.id == s.id } || today >= PER_DAY -> Way.NOTHING
            aloud(m) -> Way.VOICE
            else -> Way.NOTIFICATION
        }
    }

    private fun aloud(m: Moment): Boolean = welcome(m) && !isNight(m.now.toLocalTime())

    /** Speaking now disturbs no one, the hour aside: a brief the owner set for seven is wanted at seven. */
    fun welcome(m: Moment): Boolean = m.canSpeak && !m.doNotDisturb && !m.inCall && !m.inConversation &&
        (m.privateAudio || (m.screenOn && !m.locked))

    fun isNight(t: LocalTime): Boolean = !t.isBefore(quietFrom) || t.isBefore(quietUntil)

    /** What is worth keeping of [said]: older things can't come up again. */
    fun recent(said: List<Said>, today: LocalDate): List<Said> =
        said.filter { it.at.toLocalDate() >= today.minusDays(KEEP_DAYS) }

    private const val KEEP_DAYS = 7L
}
