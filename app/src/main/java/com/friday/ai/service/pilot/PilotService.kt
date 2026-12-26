package com.friday.ai.service.pilot

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.friday.ai.core.pilot.PilotElement
import com.friday.ai.core.pilot.PilotHands
import com.friday.ai.core.pilot.PilotScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * Pilot's eyes and hands: reads the app in front and taps, types and scrolls
 * in it through Android's accessibility service.
 *
 * The owner switches it on once, in Accessibility settings. It does nothing
 * by itself — no event is looked at beyond noting that the screen moved —
 * and acts only while [PilotAssistant] is carrying out a request.
 */
@Suppress("TooManyFunctions") // looking and doing are one thing here: what was seen is what is touched
class PilotService : AccessibilityService(), PilotHands {

    companion object {
        private const val TAG = "PilotService"

        /** Bound while the owner has Pilot switched on. */
        @Volatile
        var running: PilotService? = null
            private set

        private const val MAX_ELEMENTS = 220
        private const val MAX_LABEL = 160

        /** Quiet for this long: the screen has settled. */
        private const val QUIET_MS = 450L
        private const val SETTLE_MAX_MS = 4_000L
        private const val STEP_MS = 100L
        private const val OPEN_WAIT_MS = 1_200L
        private const val TAP_MS = 60L
        private const val CLICKABLE_ABOVE = 4
        private const val ROWS_ABOVE = 3
        private const val SYSTEM_UI = "com.android.systemui"
    }

    /** What the screen last shown was made of; an element's number is its place here. */
    private var nodes: List<AccessibilityNodeInfo> = emptyList()

    @Volatile
    private var movedAt = 0L

    /** Opens an app; set by [PilotAssistant], which knows how names are matched. */
    var opener: (String) -> Boolean = { false }

    override fun onServiceConnected() {
        running = this
        Log.i(TAG, "Pilot is on")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        movedAt = SystemClock.uptimeMillis()
    }

    override fun onInterrupt() = Unit

    override fun onDestroy() {
        // Android may bind a new one before the old is gone.
        if (running === this) running = null
        super.onDestroy()
    }

    // --- looking --------------------------------------------------------------

    override suspend fun look(): PilotScreen? {
        settle()
        return withContext(Dispatchers.Default) { if (locked()) null else appInFront()?.let(::read) }
    }

    private fun locked() = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** Waits until the screen has been still for a moment; an animation that never ends is not waited out. */
    private suspend fun settle() {
        val until = SystemClock.uptimeMillis() + SETTLE_MAX_MS
        while (SystemClock.uptimeMillis() < until && SystemClock.uptimeMillis() - movedAt < QUIET_MS) delay(STEP_MS)
    }

    /** The quick settings, pulled down for the owner; [PilotShortcuts] uses a tile there and closes them. */
    internal suspend fun lookAtQuickSettings(): PilotScreen? {
        moving()
        settle()
        return withContext(Dispatchers.Default) {
            // A panel opened from a tile is a window over the tiles; otherwise the tiles are the biggest one.
            val shade = windows.mapNotNull { w -> w.root?.let { w to it } }
                .filter { it.second.packageName == SYSTEM_UI }
            val panel = shade.firstOrNull { it.first.isActive } ?: shade.maxByOrNull { it.second.descendants() }
            panel?.second?.let(::read)
        }
    }

    internal fun openQuickSettings(): Boolean = performGlobalAction(GLOBAL_ACTION_QUICK_SETTINGS)

    internal fun closeQuickSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        } else {
            performGlobalAction(GLOBAL_ACTION_BACK)
        }
    }

    private fun AccessibilityNodeInfo.descendants(): Int =
        1 + (0 until childCount).sumOf { i -> getChild(i)?.descendants() ?: 0 }

    private fun read(root: AccessibilityNodeInfo): PilotScreen {
        val seen = mutableListOf<Pair<AccessibilityNodeInfo, PilotElement>>()
        collect(root, seen)
        nodes = seen.map { it.first }
        val pkg = root.packageName?.toString().orEmpty()
        return PilotScreen(pkg, appName(pkg), seen.map { it.second })
    }

    /** The front app's window: not Friday's panel over it, not the keyboard or the status bar. */
    private fun appInFront(): AccessibilityNodeInfo? = windows
        .filter { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }
        .sortedWith(compareByDescending<AccessibilityWindowInfo> { it.isActive }.thenByDescending { it.layer })
        .firstNotNullOfOrNull { w -> w.root?.takeIf { it.packageName != packageName } }

    private fun appName(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun collect(node: AccessibilityNodeInfo, into: MutableList<Pair<AccessibilityNodeInfo, PilotElement>>) {
        if (!node.isVisibleToUser || into.size >= MAX_ELEMENTS) return
        val kind = kindOf(node)
        val element = element(node, kind)
        if (kind != PilotElement.Kind.TEXT || element.label.isNotBlank()) into += node to element
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            // A button's words are already its label; only what can be used separately inside it is listed again.
            if (kind != PilotElement.Kind.BUTTON || usableInside(child)) collect(child, into)
        }
    }

    private fun element(node: AccessibilityNodeInfo, kind: PilotElement.Kind): PilotElement {
        val label = when (kind) {
            PilotElement.Kind.BUTTON -> spoken(node)
            // A bare switch is named by the row it stands in: "Wi-Fi", not "the first switch on the page".
            PilotElement.Kind.SWITCH -> spoken(node).ifBlank { rowOf(node) }
            else -> own(node)
        }
        return PilotElement(
            kind = kind,
            // A field's hint is what it is for, not something written in it.
            label = label.ifBlank { node.hintText?.toString().orEmpty() }.take(MAX_LABEL),
            codeName = node.viewIdResourceName.orEmpty(),
            checked = if (node.isCheckable) node.isChecked else null,
            secret = node.isPassword,
            empty = kind == PilotElement.Kind.FIELD && (node.isShowingHintText || node.text.isNullOrBlank())
        )
    }

    private fun rowOf(node: AccessibilityNodeInfo): String = generateSequence(node.parent) { it.parent }
        .take(ROWS_ABOVE).map(::spoken).firstOrNull { it.isNotBlank() }.orEmpty()

    private fun kindOf(n: AccessibilityNodeInfo): PilotElement.Kind = when {
        n.isEditable -> PilotElement.Kind.FIELD
        n.isCheckable -> PilotElement.Kind.SWITCH
        n.isClickable -> PilotElement.Kind.BUTTON
        n.isScrollable -> PilotElement.Kind.LIST
        else -> PilotElement.Kind.TEXT
    }

    private fun usableInside(n: AccessibilityNodeInfo): Boolean =
        n.isVisibleToUser && (n.isClickable || n.isEditable || n.isCheckable ||
            (0 until n.childCount).any { i -> n.getChild(i)?.let(::usableInside) == true })

    private fun own(n: AccessibilityNodeInfo): String =
        if (n.isPassword) "" else (n.text ?: n.contentDescription)?.toString()?.replace('\n', ' ')?.trim().orEmpty()

    /** A button's words: its own, or everything written inside it. */
    private fun spoken(n: AccessibilityNodeInfo): String {
        own(n).takeIf { it.isNotBlank() }?.let { return it }
        return (0 until n.childCount).mapNotNull { i -> n.getChild(i) }.filter { it.isVisibleToUser }
            .map(::spoken).filter { it.isNotBlank() }.joinToString(", ")
    }

    // --- doing ----------------------------------------------------------------

    override suspend fun tap(id: Int): Boolean {
        val node = nodes.getOrNull(id) ?: return false
        moving()
        return clickable(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true || touch(node)
    }

    private fun clickable(node: AccessibilityNodeInfo): AccessibilityNodeInfo? =
        generateSequence(node) { it.parent }.take(CLICKABLE_ABOVE).firstOrNull { it.isClickable }

    /** A finger where the element is, for apps that draw their own controls. */
    private fun touch(node: AccessibilityNodeInfo): Boolean {
        val at = Rect().also(node::getBoundsInScreen)
        if (at.isEmpty) return false
        val path = Path().apply { moveTo(at.exactCenterX(), at.exactCenterY()) }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, TAP_MS)).build()
        return dispatchGesture(gesture, null, null)
    }

    override suspend fun type(id: Int, text: String): Boolean {
        val node = nodes.getOrNull(id)?.takeIf { it.isEditable && !it.isPassword } ?: return false
        moving()
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val words = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, words)
    }

    override suspend fun enter(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return false
        val field = appInFront()?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return false
        moving()
        return field.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    override suspend fun scroll(down: Boolean): Boolean {
        // The biggest list on the screen: the page, not a strip of pictures in it.
        val page = nodes.filter { it.isScrollable }.maxByOrNull { n ->
            Rect().also(n::getBoundsInScreen).let { it.width() * it.height() }
        } ?: return false
        moving()
        return page.performAction(
            if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        )
    }

    override suspend fun back(): Boolean {
        moving()
        return performGlobalAction(GLOBAL_ACTION_BACK)
    }

    override suspend fun open(app: String): Boolean {
        val opened = withContext(Dispatchers.Main) { opener(app) }
        if (opened) delay(OPEN_WAIT_MS)
        return opened
    }

    /** Something was just done: the next look waits for the screen to react. */
    private fun moving() {
        movedAt = SystemClock.uptimeMillis()
    }
}
