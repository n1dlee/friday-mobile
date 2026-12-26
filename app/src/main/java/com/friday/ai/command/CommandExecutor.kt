package com.friday.ai.command

import android.util.Log
import com.friday.ai.agent.LearnedCommands
import com.friday.ai.core.CommandRouter
import com.friday.ai.core.apps.AppVisibility
import com.friday.ai.core.mail.Confirmation
import com.friday.ai.core.modes.ModeEngine
import java.time.LocalDateTime
import com.friday.ai.domain.model.CommandResult
import com.friday.ai.service.PromiseKeeper
import com.friday.ai.service.assistant.ScreenAssistant
import com.friday.ai.service.links.LinkOpener
import com.friday.ai.service.links.QuickLinkStore
import com.friday.ai.service.mail.MailAssistant
import com.friday.ai.service.messages.MessageAssistant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Carries out what the user asked for, the same way whether it was typed in
 * the chat or said aloud.
 *
 * Before this existed the chat and the voice service each had their own copy
 * of every command, and the copies had drifted: the chat caught failures and
 * the voice loop did not, so one exception in a spoken command silenced
 * Friday for the rest of the turn. One implementation means one behaviour.
 */
// One collaborator per kind of command, plus the two that hold a pending
// "Отправить?"; grouping them would only hide that. One function per kind of outcome.
@Suppress("LongParameterList", "TooManyFunctions")
class CommandExecutor(
    private val router: CommandRouter,
    private val phone: PhoneActions,
    private val planner: PlannerActions,
    private val info: InfoActions,
    private val mail: MailAssistant,
    private val io: CoroutineDispatcher = Dispatchers.IO,
    private val messages: MessageAssistant? = null,
    private val learned: LearnedCommands? = null,
    private val now: () -> LocalDateTime = LocalDateTime::now,
    private val modes: ModeEngine? = null,
    /** The owner's quick links: their phrases come before everything else. */
    private val links: QuickLinkStore? = null,
    private val opener: LinkOpener? = null,
    /** Whether the phone is locked, and whether the owner's voice is verified ([LockPolicy]). */
    private val lock: suspend () -> Pair<Boolean, Boolean> = { false to true },
    /** What the owner allows on a locked phone (settings). */
    private val lockLevel: suspend () -> LockPolicy.Level = { LockPolicy.Level.VOICE },
    /** Android's own unlock screen, when a command needs the phone unlocked. */
    private val unlocker: Unlocker = Unlocker { Unlocker.Result.CANNOT_ASK },
    /** Reads the app in front; needs Friday to be the phone's assistant. */
    private val screen: ScreenAssistant? = null,
    private val personal: PersonalActions? = null,
    private val promises: PromiseKeeper? = null
) {

    /** What came of a command. Most are a reply; three need the caller. */
    sealed interface Outcome {
        data class Reply(val text: String) : Outcome

        /** Plain conversation: the caller asks the model, in its own way. */
        data class Conversation(val text: String) : Outcome

        /** Needs the screen captured, which only the app's UI can start. */
        data object NeedsScreen : Outcome

        /** Needs a file picked, which only the app's UI can start. */
        data class NeedsFile(val hint: String?) : Outcome

        /** Done, and nothing is to be said or kept: a silent quick link. */
        data object Silent : Outcome
    }

    companion object {
        private const val TAG = "CommandExecutor"
        private const val FAILED_RU = "Не получилось: "
        private const val FAILED_EN = "Couldn't do that: "

        /** Whether [reply] is this executor's report of a command that threw. */
        fun isFailure(reply: String): Boolean = reply.startsWith(FAILED_RU) || reply.startsWith(FAILED_EN)
    }

    /** True when the last [route] was answered from what the model taught, not the patterns. */
    @Volatile
    var lastRouteLearned = false
        private set

    /**
     * What [text] asks for: the phrase patterns first, then phrases the model
     * worked out before ([LearnedCommands]); anything else is conversation.
     * Each call also lets the learner hear a "нет, не то" about its last lesson.
     */
    fun route(text: String): CommandResult {
        learned?.noteReply(text)
        // The owner's own phrases for their sites, before anything else reads them.
        links?.match(text)?.let {
            lastRouteLearned = false
            return CommandResult.OpenLink(it.name, it.url, it.silent)
        }
        // The owner's own modes come first: one named "тишины" means theirs, not the DND phrase.
        modes?.route(text)?.let {
            lastRouteLearned = false
            return it
        }
        val routed = router.route(text)
        val fromLesson = if (routed is CommandResult.ChatMessage) learned?.command(text, now()) else null
        lastRouteLearned = fromLesson != null
        return fromLesson ?: routed
    }

    /**
     * An answer to a pending "Отправить?", or null if [text] is not one. Must
     * be asked before [route]: "нет" to a draft is not a request.
     */
    suspend fun answerPending(text: String, russian: Boolean): String? {
        val answer = modes?.answerPending(text, russian)
            ?: personal?.answerPending(text, russian)
            ?: mail.answerPending(text, russian)
            ?: messages?.answerPending(text, russian)
            ?: phone.answerPending(text, russian)
        val sent = answer != null && Confirmation.classify(text) != Confirmation.Answer.NO
        promises?.answered(sent, stillAsking = phone.asking)
        return answer
    }

    /**
     * The answer to a question that would send something was not heard:
     * nothing is sent on a later "да". True when such a question was waiting.
     */
    fun dropPending(): Boolean {
        personal?.dropPending()
        return phone.dropPending()
    }

    /** The owner called again or closed the panel: Pilot lets go of the phone. */
    fun stopWork() = phone.stopWork()

    /** After an answer to [answerPending]: keep listening, the owner has more to say. */
    fun awaitsMore(): Boolean = messages?.takeFollowUp() == true

    /**
     * Runs [command]. Never throws for an ordinary failure — it becomes a
     * reply the user hears or reads, rather than an exception that ends the
     * turn without a word.
     */
    suspend fun execute(command: CommandResult, russian: Boolean): Outcome =
        if (command is CommandResult.Sequence) inOrder(command.steps, russian) else single(command, russian)

    /**
     * Each step is carried out even if an earlier one failed — "не получилось"
     * for the alarm should not also cost the user the flashlight — and the
     * replies are said together.
     */
    private suspend fun inOrder(steps: List<CommandResult>, russian: Boolean): Outcome {
        val replies = steps.mapNotNull { step ->
            when (val outcome = single(step, russian)) {
                is Outcome.Reply -> outcome.text
                Outcome.Silent -> null
                // Not produced by the router inside a sequence; said rather than dropped.
                else -> if (russian) "Это нужно сделать отдельно." else "That needs doing on its own."
            }
        }.filter { it.isNotBlank() }
        return Outcome.Reply(replies.joinToString(" ") { it.trim().let { r -> if (r.last() in ".!?…") r else "$r." } })
    }

    /** With Friday's own chat in front there is nothing to look at: the app captures the screen itself, as before. */
    private suspend fun screenOr(read: suspend (ScreenAssistant) -> String): Outcome {
        val reader = screen?.takeIf { it.available() && !AppVisibility.foreground.value }
        return if (reader == null) Outcome.NeedsScreen else Outcome.Reply(read(reader))
    }

    private fun openLink(link: CommandResult.OpenLink, russian: Boolean): Outcome {
        val opened = opener?.open(link.url) == true
        return when {
            opened && link.silent -> Outcome.Silent
            opened -> Outcome.Reply(if (russian) "Открываю «${link.name}»." else "Opening ${link.name}.")
            else -> Outcome.Reply(if (russian) "Не нашла браузер, чтобы открыть ссылку." else "No browser to open it.")
        }
    }

    /** A step inside a mode always yields words. */
    private fun replyOf(outcome: Outcome, russian: Boolean): String =
        (outcome as? Outcome.Reply)?.text
            ?: if (russian) "Это нужно сделать отдельно." else "That needs doing on its own."

    private suspend fun single(command: CommandResult, russian: Boolean): Outcome {
        val (locked, verified) = lock()
        val decision = LockPolicy.decide(command, locked, verified, lockLevel())
        val refusal = LockPolicy.refusal(decision, unlocker, russian)
        return refusal?.let { Outcome.Reply(it) } ?: carryOut(command, russian)
    }

    @Suppress("CyclomaticComplexMethod") // a branch per kind of command, nothing more
    private suspend fun carryOut(command: CommandResult, russian: Boolean): Outcome = try {
        // Every action here may touch a content provider, a system service
        // or the network.
        withContext(io) {
            when (command) {
                is CommandResult.Phone -> Outcome.Reply(phone.run(command, russian)).also {
                    // A message may hold a promise; it counts once the message is on its way.
                    promises?.dictated(command, awaitingYes = phone.asking)
                }
                // "Купил новый телефон" matches no errand: then it was just something to talk about.
                is CommandResult.FinishErrand -> planner.finishErrand(command, russian)?.let { Outcome.Reply(it) }
                    ?: Outcome.Conversation(command.said)
                is CommandResult.Planner -> Outcome.Reply(planner.run(command, russian))
                is CommandResult.KeepPromise -> personal?.keepPromise(command, russian)?.let { Outcome.Reply(it) }
                    ?: Outcome.Conversation(command.said)
                is CommandResult.Personal ->
                    Outcome.Reply(personal?.run(command, russian) ?: if (russian) "Недоступно." else "Not available.")
                is CommandResult.Info -> Outcome.Reply(info.run(command, russian))
                is CommandResult.ChatMessage -> Outcome.Conversation(command.text)
                is CommandResult.OpenLink -> openLink(command, russian)
                is CommandResult.AnalyzeScreen -> screenOr { it.describe(russian) }
                is CommandResult.ReadScreen -> screenOr { it.content() ?: "The screen is empty or the app hides it." }
                is CommandResult.AnalyzeFile -> Outcome.NeedsFile(command.fileHint)
                is CommandResult.Sequence -> inOrder(command.steps, russian)
                is CommandResult.Mode -> Outcome.Reply(
                    modes?.handle(command, russian, router = { router.route(it) }) { step ->
                        replyOf(single(step, russian), russian)
                    }
                        ?: if (russian) "Режимы недоступны." else "Modes aren't available."
                )
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Log.e(TAG, "${command::class.simpleName} failed: ${e.message}")
        Outcome.Reply(if (russian) "$FAILED_RU${e.message}" else "$FAILED_EN${e.message}")
    }
}
