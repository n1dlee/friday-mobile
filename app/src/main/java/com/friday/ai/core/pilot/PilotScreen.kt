package com.friday.ai.core.pilot

import com.friday.ai.core.screen.Redaction

/**
 * One thing on screen that can be read or used.
 *
 * @param label its own words: text, or the description made for screen readers
 * @param codeName the name its developer gave it ("send_button"), a second hint of what it does
 * @param empty a field nothing is written in; [label] is then what it is for
 */
data class PilotElement(
    val kind: Kind,
    val label: String,
    val codeName: String = "",
    val checked: Boolean? = null,
    val secret: Boolean = false,
    val empty: Boolean = false
) {
    enum class Kind(val word: String) {
        BUTTON("button"), FIELD("field"), SWITCH("switch"), LIST("list"), TEXT("text")
    }

    val usable: Boolean get() = kind != Kind.TEXT
}

/** What Pilot sees of the app in front: its elements, in reading order. An element's number is its place here. */
data class PilotScreen(val packageName: String, val appName: String, val elements: List<PilotElement>) {

    companion object {
        private const val MAX_LINES = 90
        private const val MAX_LABEL = 110
    }

    /** As the model reads it: usable things with a number, plain text without. No codes, no card numbers. */
    fun describe(): String {
        val lines = elements.withIndex().filter { it.value.label.isNotBlank() || it.value.usable }
        val shown = lines.take(MAX_LINES).joinToString("\n") { (i, e) ->
            val label = if (e.secret) "password" else Redaction.hide(e.label).take(MAX_LABEL)
            val state = when {
                e.empty -> " (empty)"
                e.checked == true -> " (on)"
                e.checked == false -> " (off)"
                else -> ""
            }
            if (e.usable) "#$i ${e.kind.word} \"$label\"$state" else "\"$label\""
        }
        val more = lines.size - MAX_LINES
        return "App: $appName\n$shown" + if (more > 0) "\n(+$more more below; scroll to see them)" else ""
    }

    /** What has been typed on this screen and not sent yet. */
    val drafts: List<String> get() = elements
        .filter { it.kind == PilotElement.Kind.FIELD && !it.secret && !it.empty && it.label.isNotBlank() }
        .map { it.label }

    /** The usable things alone: if these are the same, a tap did not lead anywhere new. */
    internal val controls: List<String>
        get() = elements.filter { it.usable }.map { it.codeName + "|" + it.label + "|" + it.checked }
}
