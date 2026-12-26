package com.friday.ai.service.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.ComponentName
import android.content.Context
import android.graphics.Bitmap
import android.service.voice.VoiceInteractionService
import android.text.InputType
import android.util.Log
import android.view.View
import com.friday.ai.core.JpegEncoding
import com.friday.ai.core.screen.ScreenNode
import com.friday.ai.core.screen.ScreenText
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** What is on screen: the app it belongs to, its text, and a picture for when the text says little. */
class ScreenSnapshot(val packageName: String?, val url: String?, val text: String, val picture: Bitmap?)

/**
 * Reads the screen the way Android means an assistant to: the system hands
 * the text and a picture of the app in front to the digital assistant the
 * owner has chosen. No recording, and no consent screen each time.
 *
 * Only on request — a session is opened for one look and closed. Windows an
 * app marks as secure (banks, passwords) come back empty from Android itself.
 */
class ScreenReader(private val context: Context) {

    companion object {
        private const val TAG = "ScreenReader"

        /** Marks a session opened to look, not to listen. */
        const val KEY_LOOK = "com.friday.ai.LOOK"
        private const val TIMEOUT_MS = 5_000L

        /** The look in progress; [FridaySession] answers it. */
        internal val looking = AtomicReference<CompletableDeferred<ScreenSnapshot?>?>(null)

        /** Friday is the assistant, with this service bound: not merely the app the side button opens. */
        fun available(context: Context): Boolean = VoiceInteractionService.isActiveService(
            context, ComponentName(context, FridayInteractionService::class.java)
        )
    }

    fun available(): Boolean = available(context) && FridayInteractionService.running != null

    /** The app in front, or null when Android gave nothing in time. */
    suspend fun look(): ScreenSnapshot? {
        val service = FridayInteractionService.running ?: return null
        val answer = CompletableDeferred<ScreenSnapshot?>()
        looking.getAndSet(answer)?.complete(null)
        return try {
            withContext(Dispatchers.Main) { service.look() }
            withTimeoutOrNull(TIMEOUT_MS) { answer.await() }.also { if (it == null) Log.w(TAG, "No screen came back") }
        } finally {
            looking.compareAndSet(answer, null)
        }
    }
}

/** The picture as the vision model takes it; null when it can't be made small enough. */
internal fun ScreenSnapshot.jpegBase64(): String? {
    // A screenshot lives in graphics memory; compressing and scaling need an ordinary copy.
    val source = picture?.copy(Bitmap.Config.ARGB_8888, false) ?: return null
    val small = JpegEncoding.bounded(source)
    return try {
        JpegEncoding.base64(small)
    } finally {
        if (small !== source) small.recycle()
        source.recycle()
    }
}

/** Android's description of the app in front, reduced to [ScreenText]. */
internal fun snapshotOf(structure: AssistStructure?, content: AssistContent?, picture: Bitmap?): ScreenSnapshot {
    val roots = structure?.let { s -> (0 until s.windowNodeCount).map { node(s.getWindowNodeAt(it).rootViewNode) } }
    return ScreenSnapshot(
        packageName = structure?.activityComponent?.packageName,
        url = content?.webUri?.toString(),
        text = ScreenText.of(roots.orEmpty()),
        picture = picture
    )
}

private fun node(n: AssistStructure.ViewNode): ScreenNode = ScreenNode(
    text = n.text?.toString() ?: n.hint,
    description = n.contentDescription?.toString(),
    visible = n.visibility == View.VISIBLE,
    secret = n.isAssistBlocked || isPassword(n.inputType),
    children = (0 until n.childCount).map { node(n.getChildAt(it)) }
)

private fun isPassword(inputType: Int): Boolean {
    val variation = inputType and InputType.TYPE_MASK_VARIATION
    return when (inputType and InputType.TYPE_MASK_CLASS) {
        InputType.TYPE_CLASS_TEXT ->
            variation == InputType.TYPE_TEXT_VARIATION_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD ||
                variation == InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        InputType.TYPE_CLASS_NUMBER -> variation == InputType.TYPE_NUMBER_VARIATION_PASSWORD
        else -> false
    }
}
