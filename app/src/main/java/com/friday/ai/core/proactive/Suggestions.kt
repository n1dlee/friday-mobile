package com.friday.ai.core.proactive

import com.friday.ai.core.BriefComposer
import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.core.SpokenWhen
import com.friday.ai.core.messages.Conversation
import com.friday.ai.data.local.entity.PromiseEntity
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import kotlin.math.ceil
import kotlin.math.roundToInt

/** An event with a place, and how far that place is from the owner now. */
data class Trip(val event: CalendarEvent, val meters: Int)

/** Everything looked at to find something worth saying. Pure data, so each rule is tested without a phone. */
data class Facts(
    val now: LocalDateTime,
    val zone: ZoneId,
    /** From now to the end of tomorrow, soonest first. */
    val events: List<CalendarEvent> = emptyList(),
    val trips: List<Trip> = emptyList(),
    val promises: List<PromiseEntity> = emptyList(),
    /** Chats with something unread. */
    val chats: List<Conversation> = emptyList(),
    val nextAlarm: LocalDateTime? = null,
    val battery: Int = 100,
    val charging: Boolean = false,
    /** Rain or snow is likely in the next hours. */
    val wet: Boolean = false,
    val russian: Boolean = true
)

/** What there is to say at a given moment, most urgent first. */
object Suggestions {

    private const val LEAVE_MARGIN_MIN = 10L
    private const val EVENT_SOON_MIN = 15L
    private const val PROMISE_AHEAD_MIN = 30L
    private const val PROMISE_LATE_H = 12L
    private const val UNANSWERED_MIN = 60L
    private const val LOW_BATTERY = 20
    private const val BATTERY_EVENT_H = 4L
    private val eveningFrom = LocalTime.of(20, 30)
    private val earlyBefore = LocalTime.of(10, 0)

    fun of(f: Facts): List<Suggestion> =
        listOfNotNull(leave(f), eventSoon(f), promise(f), battery(f), alarm(f), reply(f))

    private fun CalendarEvent.start(f: Facts) = LocalDateTime.ofInstant(Instant.ofEpochMilli(startMillis), f.zone)

    private fun minutesTo(at: LocalDateTime, f: Facts) = Duration.between(f.now, at).toMinutes()

    private fun leave(f: Facts): Suggestion? {
        val (trip, travel) = f.trips.map { it to Travel.minutes(it.meters) }.firstOrNull { (t, minutes) ->
            val left = minutesTo(t.event.start(f), f)
            // Already there, or so far that this is another day's journey: nothing to say.
            t.meters > Travel.THERE_METERS && minutes <= Travel.MAX_MINUTES && left in 0..(minutes + LEAVE_MARGIN_MIN)
        } ?: return null
        val at = trip.event.start(f).toLocalTime()
        val title = trip.event.title
        val time = BriefComposer.timeLabel(at.hour, at.minute)
        val umbrella = if (!f.wet) "" else if (f.russian) " Возьмите зонт: обещают осадки." else " Take an umbrella."
        val way = SpokenWhen.length(travel * MIN, f.russian)
        val text = if (f.russian) "Пора выходить: «$title» в $time, ехать примерно $way.$umbrella"
        else "Time to leave: \"$title\" at $time, about $way away.$umbrella"
        return Suggestion(SuggestionKind.LEAVE, "leave:${trip.event.id}@${trip.event.startMillis}", text)
    }

    private fun eventSoon(f: Facts): Suggestion? {
        val withTrip = f.trips.map { it.event.id }.toSet()
        val event = f.events.firstOrNull {
            !it.allDay && it.id !in withTrip && minutesTo(it.start(f), f) in 0..EVENT_SOON_MIN
        } ?: return null
        val left = SpokenWhen.length(minutesTo(event.start(f), f).toInt().coerceAtLeast(1) * MIN, f.russian)
        return Suggestion(
            SuggestionKind.EVENT, "event:${event.id}@${event.startMillis}",
            if (f.russian) "Через $left: «${event.title}»." else "In $left: \"${event.title}\"."
        )
    }

    private fun promise(f: Facts): Suggestion? {
        val p = f.promises.firstOrNull { p ->
            p.dueAt != null && p.remindedAt == 0L &&
                minutesTo(LocalDateTime.ofInstant(Instant.ofEpochMilli(p.dueAt), f.zone), f)
                    .let { it <= PROMISE_AHEAD_MIN && it >= -PROMISE_LATE_H * MIN }
        } ?: return null
        val to = p.who?.let { " ($it)" }.orEmpty()
        return Suggestion(
            SuggestionKind.PROMISE, "promise:${p.id}",
            if (f.russian) "Вы обещали$to: «${p.what}»." else "You promised$to: \"${p.what}\".", promiseId = p.id
        )
    }

    private fun battery(f: Facts): Suggestion? {
        if (f.charging || f.battery > LOW_BATTERY) return null
        val event = f.events.firstOrNull { !it.allDay && minutesTo(it.start(f), f) in 0..BATTERY_EVENT_H * MIN }
            ?: return null
        val at = event.start(f)
        val time = BriefComposer.timeLabel(at.hour, at.minute)
        return Suggestion(
            SuggestionKind.BATTERY, "battery:${f.now.toLocalDate()}",
            if (f.russian) "Заряда ${f.battery} %, а в $time «${event.title}». Поставьте телефон на зарядку."
            else "The battery is at ${f.battery}%, and \"${event.title}\" is at $time. Put the phone on charge."
        )
    }

    private fun alarm(f: Facts): Suggestion? {
        if (f.now.toLocalTime().isBefore(eveningFrom)) return null
        val tomorrow = f.now.toLocalDate().plusDays(1)
        val first = f.events.firstOrNull { !it.allDay && it.start(f).toLocalDate() == tomorrow } ?: return null
        val at = first.start(f)
        val covered = f.nextAlarm != null && f.nextAlarm.isAfter(f.now) && f.nextAlarm.isBefore(at)
        if (!at.toLocalTime().isBefore(earlyBefore) || covered) return null
        val time = BriefComposer.timeLabel(at.hour, at.minute)
        return Suggestion(
            SuggestionKind.ALARM, "alarm:$tomorrow",
            if (f.russian) "Завтра в $time «${first.title}», а будильника нет. Скажите, на сколько поставить."
            else "Tomorrow at $time there's \"${first.title}\" and no alarm. Tell me when to set one."
        )
    }

    /** A person, not a group, who asked something and has waited an hour. */
    private fun reply(f: Facts): Suggestion? {
        val chat = f.chats.firstOrNull { c ->
            val waited = -minutesTo(LocalDateTime.ofInstant(Instant.ofEpochMilli(c.updatedAt), f.zone), f)
            !c.isGroup && c.canReply && waited >= UNANSWERED_MIN && c.messages.lastOrNull()?.text?.contains('?') == true
        } ?: return null
        return Suggestion(
            SuggestionKind.REPLY, "reply:${chat.key}@${chat.updatedAt}",
            // Who, not what: the words are read when the owner asks.
            if (f.russian) "${chat.title} ждёт ответа в ${chat.app}. Прочитать?"
            else "${chat.title} is waiting for an answer on ${chat.app}. Shall I read it?"
        )
    }

    private const val MIN = 60
}

/** A rough time on the way from the distance alone; it is always said to be approximate. */
object Travel {

    const val THERE_METERS = 300
    const val MAX_MINUTES = 180

    private const val WALK_UP_TO = 1_500
    private const val CITY_UP_TO = 25_000

    /** Streets are longer than the straight line between two points. */
    private const val DETOUR = 1.35
    private const val WALK_M_PER_MIN = 80.0
    private const val CITY_M_PER_MIN = 420.0
    private const val ROAD_M_PER_MIN = 1_150.0

    /** Getting to the car or the stop, and from it. */
    private const val EXTRA_MIN = 7
    private const val ROUND_TO = 5.0

    fun minutes(meters: Int): Int {
        val way = meters * DETOUR
        val exact = when {
            meters <= WALK_UP_TO -> way / WALK_M_PER_MIN
            meters <= CITY_UP_TO -> way / CITY_M_PER_MIN + EXTRA_MIN
            else -> way / ROAD_M_PER_MIN + EXTRA_MIN
        }
        // To five minutes: more would pretend to know the traffic.
        return (ceil(exact / ROUND_TO) * ROUND_TO).roundToInt()
    }
}
