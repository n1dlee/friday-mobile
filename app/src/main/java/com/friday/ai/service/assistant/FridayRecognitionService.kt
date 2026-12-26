package com.friday.ai.service.assistant

import android.content.Intent
import android.os.Bundle
import android.os.RemoteException
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.util.Log
import com.friday.ai.core.VoiceTurn
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.remote.GroqApiService
import com.friday.ai.service.FridayWakeWordService
import com.friday.ai.service.SpeechHints
import com.friday.ai.service.WhisperTranscriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent.get

/**
 * Speech to text for other apps, by the same Whisper Friday hears with.
 *
 * Android requires an assistant to bring one, and on older versions makes it
 * the phone's voice typing along with the assistant — so it has to work, not
 * merely exist. Android itself checks that the app asking may record audio.
 */
class FridayRecognitionService : RecognitionService() {

    private companion object {
        const val TAG = "FridayRecognition"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var transcriber: WhisperTranscriber? = null
    private var job: Job? = null

    override fun onStartListening(recognizerIntent: Intent?, listener: Callback) {
        job?.cancel()
        job = scope.launch {
            val prefs: UserPreferenceDao = get(UserPreferenceDao::class.java)
            val key = prefs.get("groq_api_key").orEmpty()
            if (key.isBlank()) {
                tell { listener.error(SpeechRecognizer.ERROR_CLIENT) }
                return@launch
            }
            val hearing = WhisperTranscriber(get(GroqApiService::class.java), cacheDir).also { transcriber = it }
            hearing.hints = get<SpeechHints>(SpeechHints::class.java)::prompt
            hearing.language = if ((prefs.get("prefer_russian") ?: "true") == "true") "ru" else null
            hearing.listener = object : WhisperTranscriber.Listener {
                override fun onRecordingStarted() = tell { listener.readyForSpeech(Bundle()) }
                override fun onSpeechDetected() = tell { listener.beginningOfSpeech() }
                override fun onRecordingFinished() = tell { listener.endOfSpeech() }
            }
            val heard = FridayWakeWordService.lendMicrophone { hearing.recordAndTranscribe(key) }
            val text = (heard as? VoiceTurn.Outcome.Heard)?.text
            tell {
                if (text.isNullOrBlank()) listener.error(SpeechRecognizer.ERROR_NO_MATCH)
                else listener.results(
                    Bundle().apply { putStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION, arrayListOf(text)) }
                )
            }
        }
    }

    override fun onStopListening(listener: Callback) {
        transcriber?.requestStop()
    }

    override fun onCancel(listener: Callback) {
        transcriber?.requestStop()
        job?.cancel()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    /** The app that asked may be gone by the time there is something to say. */
    private fun tell(say: () -> Unit) {
        try {
            say()
        } catch (e: RemoteException) {
            Log.w(TAG, "The app that asked is gone: ${e.message}")
        }
    }
}
