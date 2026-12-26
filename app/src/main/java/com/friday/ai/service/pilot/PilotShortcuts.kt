package com.friday.ai.service.pilot

import android.app.KeyguardManager
import android.content.Context
import com.friday.ai.core.Radio
import com.friday.ai.core.WordMatch
import com.friday.ai.core.people.ChatSender
import com.friday.ai.core.people.ChatSender.Result
import com.friday.ai.core.pilot.PilotElement
import com.friday.ai.core.pilot.PilotScreen
import kotlinx.coroutines.delay

/**
 * The few taps that need no model: flipping Wi-Fi and Bluetooth, which
 * Android lets no app do directly, and pressing "Send" in a messenger once
 * the owner has said yes. Each looks at what came of it before saying so.
 */
@Suppress("TooManyFunctions") // two shortcuts and the small steps they are made of
class PilotShortcuts(private val context: Context) : ChatSender {

    private companion object {
        const val RADIO_WAIT_MS = 5_000L

        /** Long enough for a tile that flips the radio itself; after that it must have opened a panel. */
        const val TILE_WAIT_MS = 2_000L
        const val STEP_MS = 250L
        const val REACT_MS = 700L

        /** The tile's name; Android itself writes "Wi‑Fi" with a hyphen of its own. */
        val tiles = mapOf(
            Radio.WIFI to Regex("^(?:wi.?fi|internet|интернет)", RegexOption.IGNORE_CASE),
            Radio.BLUETOOTH to Regex("^bluetooth", RegexOption.IGNORE_CASE)
        )

        /** The radio's own switch on the panel a tile may open. */
        val switches = mapOf(
            Radio.WIFI to Regex("wi.?fi", RegexOption.IGNORE_CASE),
            Radio.BLUETOOTH to Regex("bluetooth", RegexOption.IGNORE_CASE)
        )

        /** Its label in the languages the owner's messengers speak, or its code name. */
        val sendButton = Regex(
            "^(?:send|отправить|yuborish|jo.?natish)$|(?:^|[^a-z])send(?:[^a-z]|$)", RegexOption.IGNORE_CASE
        )
    }

    private val hands: PilotService? get() = PilotService.running

    override fun available(): Boolean = hands != null

    /**
     * Turns [radio] on or off by its tile in the quick settings. (The Wi-Fi
     * page of Settings can't be used: Android keeps it from apps like this.)
     * On some phones the tile flips it at once, on others it opens a small
     * panel with the switch. The answer comes from the radio itself, not from
     * the tap; null when it did not work.
     */
    suspend fun switch(radio: Radio, on: Boolean, isOn: () -> Boolean?, russian: Boolean): String? {
        val service = hands?.takeIf { !locked() && isOn() == !on } ?: return null
        if (!service.openQuickSettings()) return null
        delay(REACT_MS)
        val flipped = tapFirst(service) { it.usable && tiles.getValue(radio).containsMatchIn(it.label) } &&
            (settles(on, isOn, TILE_WAIT_MS) || flipOnPanel(service, radio, on, isOn))
        service.closeQuickSettings()
        return when {
            !flipped -> null
            russian -> "${radio.label} ${if (on) "включён" else "выключен"}."
            else -> "${radio.label} is ${if (on) "on" else "off"}."
        }
    }

    /** The tile opened a panel: the switch is found by its name, as there is one for mobile data too. */
    private suspend fun flipOnPanel(service: PilotService, radio: Radio, on: Boolean, isOn: () -> Boolean?): Boolean {
        val flipped = tapFirst(service) {
            it.kind == PilotElement.Kind.SWITCH && it.checked == !on &&
                switches.getValue(radio).containsMatchIn(it.label)
        } && settles(on, isOn, RADIO_WAIT_MS)
        // The panel stays up when the shade goes; the screen is left as it was found.
        service.back()
        delay(REACT_MS)
        return flipped
    }

    private suspend fun tapFirst(service: PilotService, wanted: (PilotElement) -> Boolean): Boolean {
        val at = service.lookAtQuickSettings()?.elements?.indexOfFirst(wanted) ?: -1
        return at >= 0 && service.tap(at)
    }

    private suspend fun settles(on: Boolean, isOn: () -> Boolean?, waitMs: Long): Boolean {
        repeat((waitMs / STEP_MS).toInt()) {
            if (isOn() == on) return true
            delay(STEP_MS)
        }
        return isOn() == on
    }

    override suspend fun send(packageName: String, name: String, text: String, typed: Boolean): Result {
        val service = hands ?: return Result.WRONG_SCREEN
        val chat = service.look()?.takeIf { it.packageName == packageName && belongsTo(name, it) }
        val ready = chat?.let { if (typed) it else typedInto(it, service, text) }
        // Exactly the words the owner agreed to, or nothing goes.
        val button = ready?.takeIf { holds(it, text) }?.elements?.indexOfFirst(::sends) ?: -1
        if (button < 0 || !service.tap(button)) return Result.WRONG_SCREEN
        delay(REACT_MS)
        val after = service.look()
        val gone = after != null && after.packageName == packageName && !holds(after, text)
        return if (gone) Result.SENT else Result.NOT_CONFIRMED
    }

    private suspend fun typedInto(chat: PilotScreen, service: PilotService, text: String): PilotScreen? {
        val field = chat.elements.indexOfFirst { it.kind == PilotElement.Kind.FIELD && !it.secret }
        return if (field >= 0 && service.type(field, text)) service.look() else null
    }

    private fun sends(e: PilotElement) = e.kind == PilotElement.Kind.BUTTON &&
        (sendButton.containsMatchIn(e.label) || sendButton.containsMatchIn(e.codeName.substringAfterLast('/')))

    /** The chat names the person: a messenger that could not find them leaves another chat open. */
    private fun belongsTo(name: String, screen: PilotScreen): Boolean =
        screen.elements.any { it.kind != PilotElement.Kind.FIELD && WordMatch.score(name, it.label) > 0 }

    private fun holds(screen: PilotScreen, text: String) = screen.drafts.any { bare(it) == bare(text) }

    private fun bare(text: String) = text.filterNot { it.isWhitespace() }

    private fun locked() = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true
}
