package com.friday.ai.service.voice

import android.util.Log
import com.friday.ai.command.CommandExecutor
import com.friday.ai.core.Acknowledgements
import com.friday.ai.core.ConversationControl
import com.friday.ai.core.OfflineCommands
import com.friday.ai.core.VoiceTurn
import com.friday.ai.core.WakePhrases
import com.friday.ai.domain.model.CommandResult
import com.friday.ai.service.EdgeTtsSpeaker
import com.friday.ai.service.FridayOverlayManager
import com.friday.ai.service.OfflineCommandRecognizer
import com.friday.ai.service.WhisperTranscriber
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

/** Everything the conversation hears through and speaks through. */
// A holder: one field per device the conversation uses, nothing to group.
@Suppress("LongParameterList")
class VoiceIO(
    val overlay: FridayOverlayManager,
    val speaker: EdgeTtsSpeaker,
    val transcriber: WhisperTranscriber,
    val offline: OfflineCommandRecognizer,
    val wake: WakeListener,
    val notifier: ServiceNotifier,
    /** Pauses other audio for the length of a conversation; released when the panel closes. */
    val focus: AudioFocusHold? = null,
    /** True while a phone or VoIP call is in progress. */
    val inCall: () -> Boolean = { false }
)

/**
 * One spoken exchange after the wake word, from greeting to goodbye.
 *
 * All state changes run on [scope], which in the service is the main thread.
 * That replaces a tangle of `mainHandler.post`: callbacks from the speaker and
 * the wake listener arrive on other threads and are funnelled through here one
 * at a time. Blocking work stays inside the components that own it, so nothing
 * here holds the thread.
 *
 * Every wake starts a new *turn*, and anything still in flight from an older
 * one is ignored when it lands. Interrupting Friday stops her speech, and a
 * stopped utterance still reports itself finished — without the turn check
 * that report reopened the microphone alongside the new turn, so one spoken
 * command was recorded, and carried out, twice.
 */
@Suppress("TooManyFunctions") // one function per step of a spoken exchange
class VoiceConversation(
    private val scope: CoroutineScope,
    private val io: VoiceIO,
    private val gate: SpeakerGate,
    private val commands: CommandExecutor,
    private val answers: SpokenAnswer,
    private val session: VoiceSession
) {

    private companion object {
        const val TAG = "VoiceConversation"

        /** One retry. A third silent window is just the overlay hanging there. */
        const val MAX_LISTEN_ATTEMPTS = 2

        /** How long a final answer stays on screen before the panel closes. */
        const val RESULT_LINGER_MS = 1500L
        const val NOTICE_MS = 2000L
        const val ERROR_MS = 3000L
    }

    private val acknowledgements = Acknowledgements()

    /** Current turn. Only touched on [scope]'s thread. */
    private var turn = 0

    /**
     * What this conversation is transcribed in: Russian when the owner called
     * "Пятница", Whisper's own guess when they called "Friday".
     */
    private var language: String? = "ru"

    /** True while Friday is talking, so a wake word means "interrupt". */
    @Volatile
    var speaking = false
        private set

    /**
     * The owner said "Пятница" (already verified by the wake listener).
     *
     * With [continuing], they went straight on ("Пятница, включи музыку"):
     * no greeting — it would talk over them — and the recording starts at
     * once, with [lead] (the audio up to the name) in front so the first
     * words of the command aren't lost.
     */
    fun onWake(heard: String, continuing: Boolean = false, lead: FloatArray? = null) {
        scope.launch {
            // Said while Pilot was at work: "Пятница" is how it is stopped.
            commands.stopWork()
            // The owner called: their session, which may light the lock screen.
            io.overlay.begin(userInitiated = true)
            val mine = ++turn
            language = transcriptionLanguage(heard)
            // Music stops before anything is said or heard: the recording is
            // the user's voice, not the user's voice over a song.
            io.focus?.take()
            val bargedIn = speaking
            if (bargedIn) {
                Log.i(TAG, "Interrupted while speaking")
                io.speaker.stop()
                speaking = false
            }
            io.notifier.update("Listening...")

            // Cutting Friday off and then being greeted would be absurd —
            // that user already knows they were heard.
            if (bargedIn || continuing) {
                io.overlay.listening()
                listen(mine, isFollowUp = false, lead = lead.takeIf { continuing })
                return@launch
            }

            val greeting = acknowledgements.next(WakePhrases.detectLanguage(heard))
            // Shown before it is spoken: the panel appears at once, while the
            // voice still needs a round-trip.
            io.overlay.greet(greeting)
            speaking = true
            io.speaker.speak(greeting) {
                scope.launch {
                    if (mine != turn) return@launch
                    speaking = false
                    io.overlay.listening()
                    // Only now is the microphone opened. Under the greeting it
                    // would have Friday transcribing her own voice.
                    listen(mine, isFollowUp = false)
                }
            }
        }
    }

    /**
     * Says something unprompted — who is calling, a new message — and, if
     * [listenAfter], keeps listening so the user can answer it without the
     * wake word ("ответь, что еду"). Never cuts into a conversation already
     * under way: that one is the user's.
     */
    fun announce(text: String, listenAfter: Boolean) {
        scope.launch {
            if (speaking || io.overlay.isShowing) {
                Log.i(TAG, "Busy; announcement skipped")
                return@launch
            }
            // Friday's own announcement: shown where allowed, never lights the screen.
            io.overlay.begin(userInitiated = false)
            val mine = ++turn
            // Only when an answer is awaited: a ringing phone keeps its ringtone.
            if (listenAfter) io.focus?.take()
            speakAndContinue(mine, text, allowFollowUp = listenAfter)
        }
    }

    /**
     * Records one voice turn and handles it. A follow-up (Friday has just
     * answered and listens on, with no new wake word) ends quietly on silence
     * instead of complaining "не расслышала".
     */
    internal suspend fun listen(mine: Int, isFollowUp: Boolean, attempt: Int = 1, lead: FloatArray? = null) {
        io.transcriber.listener = overlayFeedback
        // The wake listener may still hold the microphone (it listens while
        // Friday speaks, so she can be interrupted). Two recorders at once
        // left one of them with silence: "Не расслышала" for no reason.
        io.wake.stop()
        // With no network Whisper cannot transcribe at all; fall back to the
        // on-device grammar rather than failing silently.
        if (io.offline.isOffline()) {
            offlineTurn(mine)
            return
        }
        val apiKey = session.apiKey()
        if (apiKey.isBlank()) {
            io.overlay.error("Не задан ключ Groq — откройте настройки Friday", ERROR_MS)
            return
        }

        io.transcriber.language = language
        val outcome = if (lead != null) io.transcriber.recordAndTranscribe(apiKey, gate.commandCheck(), lead)
        else io.transcriber.recordAndTranscribe(apiKey, gate.commandCheck())
        if (mine != turn) {
            // Interrupted while this was recording: the new turn owns the
            // conversation now, and this audio was its wake word anyway.
            Log.i(TAG, "Dropped a recording from an interrupted turn")
            return
        }
        // Said in one breath with the name: the transcript starts with it too.
        val command = (outcome as? VoiceTurn.Outcome.Heard)?.let { WakePhrases.stripCall(it.text) }
        // Only the name after all: greet and listen, as for a plain call.
        if (lead != null && command != null && command.isBlank()) onWake("", continuing = false)
        else next(mine, outcome, command, isFollowUp, attempt)
    }

    private suspend fun transcriptionLanguage(heard: String): String? = when (WakePhrases.detectLanguage(heard)) {
        WakePhrases.Language.ENGLISH -> null
        WakePhrases.Language.RUSSIAN -> "ru"
        // The side button, the tile: no name was said, so the owner's usual language.
        null -> if (session.russian()) "ru" else null
    }

    private suspend fun next(
        mine: Int,
        outcome: VoiceTurn.Outcome,
        command: String?,
        isFollowUp: Boolean,
        attempt: Int
    ) {
        when (VoiceTurn.next(outcome, isFollowUp, attempt, MAX_LISTEN_ATTEMPTS)) {
            VoiceTurn.Next.PROCESS -> heard(mine, command ?: (outcome as VoiceTurn.Outcome.Heard).text)
            VoiceTurn.Next.LISTEN_AGAIN -> {
                Log.i(TAG, "Attempt $attempt gave $outcome; listening again")
                io.overlay.listening()
                listen(mine, isFollowUp = false, attempt = attempt + 1)
            }
            VoiceTurn.Next.END_QUIETLY -> {
                if (outcome is VoiceTurn.Outcome.Stranger) Log.i(TAG, "Follow-up from another voice ignored")
                // "Отправить?" with no answer heard: it does not wait for a "да" said later.
                if (commands.dropPending()) {
                    io.overlay.showResult("Не расслышала ответ — ничего не отправила", NOTICE_MS)
                } else {
                    io.overlay.dismiss()
                }
            }
            // On screen only: saying it aloud adds noise to a turn that
            // already went nowhere.
            VoiceTurn.Next.SAY_NOT_HEARD -> io.overlay.showResult("Не расслышала", NOTICE_MS)
            VoiceTurn.Next.SAY_NOT_RECOGNISED -> io.overlay.showResult("Не узнала голос", NOTICE_MS)
        }
    }

    private suspend fun heard(mine: Int, text: String) {
        val russian = session.russian()
        // A pending "Отправить?" is answered before anything else — in
        // particular before "нет" can be taken for a goodbye.
        val confirmed = commands.answerPending(text, russian)
        when {
            confirmed != null -> {
                session.mirror(text, confirmed)
                // A name picked from "чьё прочитать?" is read out; "ответь …" may follow.
                speakAndContinue(mine, confirmed, allowFollowUp = commands.awaitsMore())
            }
            ConversationControl.isFarewell(text) -> endConversation()
            else -> {
                // "Открой камеру, на этом пока": done, answered, and then quiet.
                val request = ConversationControl.beforeFarewell(text)
                process(mine, request ?: text, russian, last = request != null)
            }
        }
    }

    /** @param last the owner said goodbye after this: answer, then stop listening. */
    private suspend fun process(mine: Int, text: String, russian: Boolean, last: Boolean = false) {
        val command = commands.route(text)
        // A silent quick link: opened, and nothing shown, said or kept.
        if (command is CommandResult.OpenLink && command.silent) {
            commands.execute(command, russian)
            if (mine == turn) io.overlay.dismiss()
            return
        }
        io.notifier.update("Processing...")
        io.overlay.processing(text)
        io.overlay.source(sourceLabel(command, commands.lastRouteLearned, russian))
        val outcome = commands.execute(command, russian)
        if (outcome is CommandExecutor.Outcome.Conversation) {
            when (val r = answers.answer(outcome.text)) {
                is SpokenAnswer.Result.Finished ->
                    if (mine == turn) afterSpeaking(mine, r.response, r.followUp && !last)
                is SpokenAnswer.Result.Failed -> if (mine == turn) speakAndContinue(mine, r.message, false)
            }
            return
        }
        val reply = spokenReply(outcome, russian)
        session.log(text, reply, command::class.simpleName)
        session.mirror(text, reply)
        if (mine == turn) speakAndContinue(mine, reply, allowFollowUp = !last)
    }

    /**
     * One turn with no internet. Only what the phone can do by itself is
     * possible; anything that needs the model is refused plainly.
     */
    private suspend fun offlineTurn(mine: Int) {
        val modelPath = io.wake.modelPath
        if (modelPath == null) {
            speakAndContinue(mine, OfflineCommands.offlineRefusal(session.russian()), allowFollowUp = false)
            return
        }
        io.overlay.listening()
        val heard = io.offline.listenForCommand(modelPath, gate.commandCheck())
        when {
            mine != turn -> Unit
            heard.isNullOrBlank() -> io.overlay.dismiss()
            else -> runOffline(mine, heard)
        }
    }

    @Suppress("ReturnCount") // an answer, a goodbye, a question for the phone's model, a refusal
    private suspend fun runOffline(mine: Int, heard: String) {
        io.overlay.processing(heard)
        val russian = session.russian()
        // "Отправить SMS?" is asked and answered without a network just the same.
        commands.answerPending(heard, russian)?.let {
            speakAndContinue(mine, it, allowFollowUp = commands.awaitsMore())
            return
        }
        if (ConversationControl.isFarewell(heard)) {
            endConversation()
            return
        }
        val command = OfflineCommands.route(heard, commands::route)
        if (command is CommandResult.ChatMessage && answers.worksOffline()) {
            io.overlay.source(if (russian) "ИИ на телефоне" else "AI on the phone")
            when (val r = answers.answer(command.text)) {
                is SpokenAnswer.Result.Finished -> if (mine == turn) afterSpeaking(mine, r.response, r.followUp)
                is SpokenAnswer.Result.Failed -> if (mine == turn) speakAndContinue(mine, r.message, false)
            }
            return
        }
        if (!OfflineCommands.isOfflineCapable(command)) {
            speakAndContinue(mine, OfflineCommands.offlineRefusal(russian), allowFollowUp = false)
            return
        }
        val reply = spokenReply(commands.execute(command, russian), russian)
        session.log(heard, reply, command::class.simpleName)
        speakAndContinue(mine, reply, allowFollowUp = true)
    }

    /**
     * Speaks [text], then — unless [allowFollowUp] is false — keeps listening
     * for a reply without needing the wake word again, like a real
     * conversation. The wake word stays live meanwhile, so saying "Пятница"
     * cuts the answer short instead of queueing behind it.
     */
    private fun speakAndContinue(mine: Int, text: String, allowFollowUp: Boolean) {
        // A call has just started (often one Friday placed): she doesn't talk
        // over it, and the microphone is the call's, not hers.
        if (io.inCall()) {
            speaking = false
            io.overlay.showResult(text, RESULT_LINGER_MS)
            return
        }
        io.overlay.speaking(text)
        speaking = true
        io.wake.listen()
        io.speaker.speak(text) {
            scope.launch { if (mine == turn) afterSpeaking(mine, text, allowFollowUp) }
        }
    }

    /** Either keep the conversation open, or show the answer briefly and step back. */
    private suspend fun afterSpeaking(mine: Int, spokenText: String, allowFollowUp: Boolean) {
        speaking = false
        // Never open the microphone for a follow-up during a call.
        if (allowFollowUp && !io.inCall()) {
            io.overlay.listening()
            listen(mine, isFollowUp = true)
        } else {
            io.overlay.showResult(spokenText, RESULT_LINGER_MS)
        }
    }

    /**
     * The user said they are done: stop talking and get out of the way. No
     * goodbye is spoken — the fastest way out of their way is to just go.
     */
    /** The owner closed the panel: stop talking and listening; what was done stays done. */
    fun close() {
        commands.stopWork()
        scope.launch {
            io.transcriber.requestStop()
            endConversation()
        }
    }

    private fun endConversation() {
        Log.i(TAG, "User ended the conversation")
        turn++
        io.speaker.stop()
        io.overlay.dismiss()
    }

    private val overlayFeedback = object : WhisperTranscriber.Listener {
        override fun onRecordingStarted() = io.overlay.hearing(false)
        override fun onSpeechDetected() = io.overlay.hearing(true)
        override fun onRecordingFinished() = io.overlay.processing(null)
        override fun onError(message: String) = io.overlay.error(message, ERROR_MS)
    }
}

/** The panel's note on who answers: the phone directly, a learned phrase, or the model. */
internal fun sourceLabel(command: CommandResult, learned: Boolean, russian: Boolean): String =
    when {
        command is CommandResult.ChatMessage -> if (russian) "ИИ" else "AI"
        learned -> if (russian) "команда · выучена" else "command · learned"
        else -> if (russian) "команда" else "command"
    }

/** What a spoken turn makes of an outcome that is not plain conversation. */
internal fun spokenReply(outcome: CommandExecutor.Outcome, russian: Boolean): String = when (outcome) {
    is CommandExecutor.Outcome.Reply -> outcome.text
    is CommandExecutor.Outcome.Conversation -> outcome.text
    CommandExecutor.Outcome.NeedsScreen ->
        if (russian) "Чтобы видеть экран, мне нужно быть цифровым помощником телефона: Настройки → Доступы."
        else "To see the screen I need to be the phone's digital assistant: Settings → Access."
    is CommandExecutor.Outcome.NeedsFile ->
        if (russian) "Файл выберите в чате: откройте меня и напишите «проанализируй файл»."
        else "Pick the file in the chat: open me and type \"analyze file\"."
    CommandExecutor.Outcome.Silent -> ""
}
