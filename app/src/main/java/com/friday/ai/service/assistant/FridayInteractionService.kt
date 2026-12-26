package com.friday.ai.service.assistant

import android.app.assist.AssistContent
import android.app.assist.AssistStructure
import android.content.Context
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.util.Log
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.service.FridayWakeWordService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Friday as the phone's digital assistant.
 *
 * Android keeps the chosen assistant's service running by itself: from the
 * moment the phone is unlocked after a restart, and again after an update.
 * It is also the one kind of app allowed to start a microphone service from
 * the background. So this is what brings the wake word back — before it,
 * Friday was deaf after every reboot until someone opened her.
 *
 * It stays light, as Android asks: listening, speaking and thinking live in
 * [FridayWakeWordService].
 */
class FridayInteractionService : VoiceInteractionService() {

    companion object {
        private const val TAG = "FridayAssistant"

        /** The bound service while Friday is the assistant; null otherwise. */
        @Volatile
        internal var running: FridayInteractionService? = null
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onReady() {
        super.onReady()
        running = this
        Log.i(TAG, "Ready as the phone's assistant")
        scope.launch {
            val prefs: UserPreferenceDao = org.koin.java.KoinJavaComponent.get(UserPreferenceDao::class.java)
            if (prefs.get("wake_word_enabled") == "true") {
                FridayWakeWordService.start(this@FridayInteractionService)
            }
        }
    }

    override fun onShutdown() {
        // Android may bind a new one before the old is gone.
        if (running === this) running = null
        super.onShutdown()
    }

    override fun onDestroy() {
        if (running === this) running = null
        scope.cancel()
        super.onDestroy()
    }

    /** The assistant gesture on the lock screen. What a locked phone lets through is LockPolicy's to say. */
    override fun onLaunchVoiceAssistFromKeyguard() = FridayWakeWordService.invoke(this)

    /** Opens a session for one look at the screen; [ScreenReader] waits for what it brings. */
    internal fun look() {
        showSession(
            Bundle().apply { putBoolean(ScreenReader.KEY_LOOK, true) },
            VoiceInteractionSession.SHOW_WITH_ASSIST or VoiceInteractionSession.SHOW_WITH_SCREENSHOT
        )
    }
}

class FridaySessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = FridaySession(this)
}

/**
 * What Android opens for the side button, the corner swipe, or a look at the
 * screen. It draws nothing: the voice panel Friday already has is the
 * interface, and a window here would cover the app she is asked about.
 */
class FridaySession(context: Context) : VoiceInteractionSession(context) {

    private companion object {
        /** The text and the picture come separately; the second is waited for this long. */
        const val SECOND_HALF_MS = 1_500L
    }

    private val handler = Handler(Looper.getMainLooper())
    private var looking = false
    private var structure: AssistStructure? = null
    private var content: AssistContent? = null
    private var picture: Bitmap? = null
    private var textCame = false
    private var pictureCame = false

    override fun onPrepareShow(args: Bundle?, showFlags: Int) {
        super.onPrepareShow(args, showFlags)
        setUiEnabled(false)
    }

    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        looking = args?.getBoolean(ScreenReader.KEY_LOOK) == true
        textCame = false
        pictureCame = false
        if (!looking) {
            // The owner pressed the button: the same as hearing "Пятница".
            FridayWakeWordService.invoke(context)
            hide()
        }
    }

    // The one overload every version calls: newer ones reach it from onHandleAssist(AssistState).
    @Deprecated("Deprecated in Java")
    override fun onHandleAssist(data: Bundle?, structure: AssistStructure?, content: AssistContent?) {
        if (!looking) return
        this.structure = structure
        this.content = content
        textCame = true
        settle()
    }

    override fun onHandleScreenshot(screenshot: Bitmap?) {
        if (!looking) return
        picture = screenshot
        pictureCame = true
        settle()
    }

    private fun settle() {
        handler.removeCallbacksAndMessages(null)
        if (textCame && pictureCame) finishLook() else handler.postDelayed(::finishLook, SECOND_HALF_MS)
    }

    private fun finishLook() {
        if (!looking) return
        looking = false
        ScreenReader.looking.get()?.complete(snapshotOf(structure, content, picture))
        structure = null
        content = null
        picture = null
        hide()
    }

    override fun onHide() {
        handler.removeCallbacksAndMessages(null)
        super.onHide()
    }
}
