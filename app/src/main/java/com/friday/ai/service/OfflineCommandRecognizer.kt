package com.friday.ai.service

import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.friday.ai.core.CommandRouter
import com.friday.ai.core.OfflineCommands
import com.friday.ai.core.RollingAudio
import com.friday.ai.core.audio.SpeechEndpointer
import com.friday.ai.domain.model.CommandResult
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.vosk.Model
import org.vosk.Recognizer

/**
 * Hears commands with no network, on the wake word's own model.
 *
 * Two ears listen to the same words: one writes down free speech, so a note,
 * a message or "таймер на двадцать пять минут" can be said at all; the other
 * only knows a short list of phrases, and is the surer one for those. Which
 * to believe is decided by which makes sense as a command.
 */
class OfflineCommandRecognizer(
    private val context: Context,
    /** The wake word's model, when it is already loaded; it takes seconds to load again. */
    private val loaded: () -> Model? = { null },
    private val route: (String) -> CommandResult = CommandRouter()::route
) {

    private companion object {
        const val TAG = "OfflineCommands"
        const val SAMPLE_RATE = 16_000
        const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        const val SPEECH_LEVEL = 250.0
        const val MIN_BUFFER = 4_096
        const val MAX_SAMPLES = (SAMPLE_RATE * SpeechEndpointer.MAX_MS / 1_000).toInt()
    }

    /** True when there's no usable internet, so Whisper would fail anyway. */
    fun isOffline(): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val caps = cm.getNetworkCapabilities(cm.activeNetwork)
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: Exception) {
        Log.w(TAG, "Could not read connectivity: ${e.message}")
        false
    }

    /**
     * Records and decodes one command.
     *
     * @param speakerCheck whether the voice is the owner's. Calls and messages
     *   work offline too, so they are guarded here as they are online.
     * @return what was said, or null if nothing usable was, or by someone else
     */
    suspend fun listenForCommand(modelPath: String, speakerCheck: ((FloatArray) -> Boolean)? = null): String? =
        withContext(Dispatchers.IO) {
            val shared = loaded()
            val model = shared ?: try {
                Model(modelPath)
            } catch (e: IOException) {
                Log.e(TAG, "No model: ${e.message}")
                return@withContext null
            }
            try {
                listen(model, speakerCheck)
            } catch (e: Exception) {
                Log.e(TAG, "Offline recognition failed: ${e.message}")
                null
            } finally {
                if (shared == null) model.close()
            }
        }

    private fun listen(model: Model, speakerCheck: ((FloatArray) -> Boolean)?): String? {
        val size = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING).coerceAtLeast(MIN_BUFFER)
        val record = openVoiceRecord(SAMPLE_RATE, size, TAG) ?: return null
        val phrases = Recognizer(model, SAMPLE_RATE.toFloat(), JSONArray(OfflineCommands.GRAMMAR + "[unk]").toString())
        val free = WordFollower.open(model)
        try {
            val end = SpeechEndpointer(ceiling = SPEECH_LEVEL)
            val voice = RollingAudio(MAX_SAMPLES)
            val buffer = ShortArray(size / 2)
            record.startRecording()
            while (end.end == null) {
                val read = record.read(buffer, 0, buffer.size)
                if (read <= 0) break
                end.push(buffer, read)
                free?.feed(buffer, read, end)
                phrases.acceptWaveForm(buffer, read)
                voice.append(buffer, read)
            }
            record.stop()
            if (!end.usable || speakerCheck?.invoke(voice.snapshot()) == false) return null
            val phrase = VoskResults.text(phrases.finalResult).replace("[unk]", "").trim()
            return OfflineCommands.choose(free?.heard(), phrase, route)
                ?.also { Log.i(TAG, "Offline heard ${it.length} characters") }
        } finally {
            record.stopAndRelease(TAG)
            free?.close()
            phrases.close()
        }
    }
}
