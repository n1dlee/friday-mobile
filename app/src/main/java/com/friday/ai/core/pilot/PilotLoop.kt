package com.friday.ai.core.pilot

/** One thing to do on the screen, as the model asked for it. */
sealed interface PilotStep {
    data class Tap(val id: Int) : PilotStep
    data class Type(val id: Int, val text: String) : PilotStep

    /** The keyboard's Enter, in the field last typed into. */
    data object Enter : PilotStep
    data class Scroll(val down: Boolean) : PilotStep
    data object Back : PilotStep
    data class Open(val app: String) : PilotStep

    /** The screen is still loading. */
    data object Wait : PilotStep

    /** The task is done, or can't be; [summary] is what to tell the owner. */
    data class Finish(val summary: String) : PilotStep
}

/** The phone's screen, to look at and to touch. */
interface PilotHands {
    /** The app in front, once it has stopped moving; null when the phone is locked or shows nothing. */
    suspend fun look(): PilotScreen?
    suspend fun tap(id: Int): Boolean
    suspend fun type(id: Int, text: String): Boolean
    suspend fun enter(): Boolean
    suspend fun scroll(down: Boolean): Boolean
    suspend fun back(): Boolean

    /** Opens an app by name, or by package; false when there is none. */
    suspend fun open(app: String): Boolean
}

/** Chooses the next steps from the task, what has been done and what is on screen. */
fun interface PilotMind {
    suspend fun next(task: String, done: List<String>, screen: String): List<PilotStep>
}

/**
 * Uses an app for the owner: look, choose a step, do it, look again.
 *
 * It can stop half way with a question — before anything that sends, pays
 * or deletes, and after [STEPS] steps — and go on once it is answered. Each
 * request to the model carries the task, a short list of what really
 * happened and the present screen; not a growing conversation, so a long
 * task costs no more per step than a short one.
 */
class PilotLoop(private val task: String, private val hands: PilotHands, private val mind: PilotMind) {

    sealed interface Outcome {
        data class Done(val summary: String) : Outcome

        /** Waiting for a yes to tap [label] in [app]; [drafts] is what is written on that screen. */
        data class Confirm(val label: String, val app: String, val drafts: List<String>) : Outcome

        /** [STEPS] steps and not finished: go on? */
        data object Longer : Outcome
        data class Stopped(val why: Why) : Outcome
    }

    enum class Why { OFF_LIMITS, NO_SCREEN, PASSWORD, STUCK, BY_OWNER }

    companion object {
        const val STEPS = 15

        /** The same screen after this many steps: it is not getting anywhere. */
        private const val STUCK_AFTER = 4
        private const val REMEMBERED = 12
    }

    private class Waiting(val element: PilotElement?, val packageName: String)

    private val done = mutableListOf<String>()
    private var left = STEPS
    private var idle = 0
    private var waiting: Waiting? = null
    private var typedInto: PilotElement? = null

    /** Set from another thread by the Stop button, "стоп" or a locked screen. */
    @Volatile
    private var stopped = false

    fun stop() {
        stopped = true
    }

    @Suppress("ReturnCount") // every return is a way for the run to end
    suspend fun run(): Outcome {
        while (left > 0) {
            val screen = usable(hands.look())
            if (screen is Seen.Refused) return Outcome.Stopped(screen.why)
            val now = (screen as Seen.Screen).screen
            // The model may plan several taps on one screen (a calculator); they go on while it stays the same.
            for (step in mind.next(task, done.takeLast(REMEMBERED), now.describe())) {
                left--
                act(step, now)?.let { return it }
                val after = hands.look() ?: break
                note(moved = after.controls != now.controls || after.packageName != now.packageName)
                if (idle >= STUCK_AFTER) return Outcome.Stopped(Why.STUCK)
                if (after.controls != now.controls || left == 0) break
            }
        }
        return Outcome.Longer
    }

    /** The owner's answer to [Outcome.Confirm] or [Outcome.Longer]. */
    @Suppress("ReturnCount")
    suspend fun answer(yes: Boolean): Outcome {
        val asked = waiting
        waiting = null
        if (!yes) return Outcome.Stopped(Why.BY_OWNER)
        if (asked == null) {
            left = STEPS
            return run()
        }
        // The answer took a while and may have been given elsewhere: back to that app, and to that very button.
        var screen = hands.look()
        if (screen?.packageName != asked.packageName && hands.open(asked.packageName)) screen = hands.look()
        val seen = usable(screen)
        if (seen is Seen.Refused) return Outcome.Stopped(seen.why)
        val now = (seen as Seen.Screen).screen
        val id = now.elements.indexOfFirst { it == asked.element }
        when {
            now.packageName != asked.packageName -> return Outcome.Stopped(Why.NO_SCREEN)
            asked.element == null -> record("press enter", hands.enter())
            id < 0 -> done += "the user agreed to \"${asked.element.label}\", but it is no longer on the screen"
            else -> record("tap \"${asked.element.label}\" (the user agreed)", hands.tap(id))
        }
        return run()
    }

    private sealed interface Seen {
        class Screen(val screen: PilotScreen) : Seen
        class Refused(val why: Why) : Seen
    }

    private fun usable(screen: PilotScreen?): Seen = when {
        stopped -> Seen.Refused(Why.BY_OWNER)
        screen == null -> Seen.Refused(Why.NO_SCREEN)
        PilotRules.offLimits(screen) -> Seen.Refused(Why.OFF_LIMITS)
        else -> Seen.Screen(screen)
    }

    /** Does one step; an outcome when the run ends or pauses here. */
    @Suppress("ReturnCount")
    private suspend fun act(step: PilotStep, screen: PilotScreen): Outcome? {
        if (stopped) return Outcome.Stopped(Why.BY_OWNER)
        when (step) {
            is PilotStep.Finish -> return Outcome.Done(step.summary)
            is PilotStep.Tap -> return tap(step.id, screen)
            is PilotStep.Type -> return type(step, screen)
            PilotStep.Enter -> {
                if (!PilotRules.enterIsSafe(typedInto)) return confirm(null, "Enter", screen)
                record("press enter", hands.enter())
            }
            is PilotStep.Scroll -> record(if (step.down) "scroll down" else "scroll up", hands.scroll(step.down))
            PilotStep.Back -> record("back", hands.back())
            is PilotStep.Open -> record("open ${step.app}", hands.open(step.app))
            PilotStep.Wait -> done += "waited"
        }
        return null
    }

    private suspend fun tap(id: Int, screen: PilotScreen): Outcome? {
        val element = screen.elements.getOrNull(id)?.takeIf { it.usable }
        if (element == null) {
            done += "tap #$id: there is no such element"
            return null
        }
        if (PilotRules.asksFirst(element)) return confirm(element, element.label, screen)
        record("tap \"${element.label}\"", hands.tap(id))
        return null
    }

    private suspend fun type(step: PilotStep.Type, screen: PilotScreen): Outcome? {
        val field = screen.elements.getOrNull(step.id)?.takeIf { it.kind == PilotElement.Kind.FIELD }
        when {
            field == null -> done += "type into #${step.id}: it is not a field"
            field.secret -> return Outcome.Stopped(Why.PASSWORD)
            else -> {
                typedInto = field
                record("type \"${step.text}\" into \"${field.label}\"", hands.type(step.id, step.text))
            }
        }
        return null
    }

    private fun confirm(element: PilotElement?, label: String, screen: PilotScreen): Outcome {
        waiting = Waiting(element, screen.packageName)
        return Outcome.Confirm(label, screen.appName, screen.drafts)
    }

    private fun record(what: String, ok: Boolean) {
        done += if (ok) "$what: ok" else "$what: did NOT work"
    }

    private fun note(moved: Boolean) {
        idle = if (moved) 0 else idle + 1
        if (!moved && done.isNotEmpty()) done[done.lastIndex] = done.last() + ", nothing changed on the screen"
    }
}
