package com.friday.ai.service.pilot

import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.util.Log
import com.friday.ai.core.apps.AndroidApps
import com.friday.ai.core.apps.AppMatch
import com.friday.ai.core.apps.AppMatcher
import com.friday.ai.core.apps.AppVisibility
import com.friday.ai.core.mail.Confirmation
import com.friday.ai.core.pilot.PilotLoop
import com.friday.ai.core.pilot.PilotMind
import com.friday.ai.core.pilot.PilotRules
import com.friday.ai.data.remote.GroqApiException
import java.io.IOException

/**
 * Pilot for the rest of Friday: "закажи такси до дома", "поставь лайк
 * последнему посту". Runs a [PilotLoop] with the real screen, puts its
 * questions to the owner, and goes on with their answer.
 */
@Suppress("TooManyFunctions") // one per thing it does, and one per way of saying how it went
class PilotAssistant(private val context: Context, private val mind: PilotMind) {

    private companion object {
        const val TAG = "PilotAssistant"

        /** An unanswered "Нажать «Отправить»?" expires with this. */
        const val PENDING_TTL_MS = 2 * 60 * 1000L
    }

    private class Paused(val loop: PilotLoop, val fromChat: Boolean, val at: Long)

    @Volatile
    private var active: PilotLoop? = null

    @Volatile
    private var paused: Paused? = null

    @Volatile
    private var silenced = false

    /** Pilot has begun to work: the voice service listens for "Пятница" meanwhile, so it can be stopped by voice. */
    var onWorking: (() -> Unit)? = null

    private val hands: PilotService? get() = PilotService.running

    suspend fun use(task: String, app: String?, russian: Boolean): String {
        val service = hands ?: return off(russian)
        if (locked()) return if (russian) "Сначала разблокируйте телефон." else "Unlock the phone first."
        service.opener = ::launch
        val fromChat = AppVisibility.foreground.value
        if (app != null && !service.open(app)) {
            return if (russian) "Не нашла приложение «$app», или в него мне нельзя."
            else "I couldn't find $app, or I'm not allowed in it."
        }
        val loop = PilotLoop(task, service, mind)
        return go(loop, fromChat, russian) { loop.run() }
    }

    /** The answer to Pilot's question; null when it asked nothing, or [text] is a new request — which ends the task. */
    suspend fun answerPending(text: String, russian: Boolean): String? {
        val p = paused ?: return null
        paused = null
        if (System.currentTimeMillis() - p.at > PENDING_TTL_MS) return null
        return when (Confirmation.classify(text)) {
            Confirmation.Answer.OTHER -> null
            Confirmation.Answer.NO -> if (russian) "Хорошо, не нажимаю." else "All right, I won't."
            Confirmation.Answer.YES -> go(p.loop, p.fromChat, russian) { p.loop.answer(yes = true) }
        }
    }

    /** Something is waiting for the owner's yes. */
    val asking: Boolean get() = paused != null

    fun dropPending() {
        paused = null
    }

    /** Stops at the next step at the latest. The owner is already saying something else, so nothing is said. */
    fun stop() {
        paused = null
        silenced = active != null
        active?.stop()
    }

    private suspend fun go(
        loop: PilotLoop,
        fromChat: Boolean,
        russian: Boolean,
        work: suspend () -> PilotLoop.Outcome
    ): String {
        active = loop
        silenced = false
        onWorking?.invoke()
        val outcome = try {
            work()
        } catch (e: GroqApiException) {
            return failed(e, e.rateLimited, russian)
        } catch (e: IOException) {
            return failed(e, limited = false, russian)
        } finally {
            active = null
        }
        // Asked for in the chat: the question or the result is read there.
        if (fromChat) launch(context.packageName)
        if (outcome is PilotLoop.Outcome.Confirm || outcome is PilotLoop.Outcome.Longer) {
            paused = Paused(loop, fromChat, System.currentTimeMillis())
        }
        return if (silenced) "" else tell(outcome, russian)
    }

    private fun tell(o: PilotLoop.Outcome, russian: Boolean): String = when (o) {
        is PilotLoop.Outcome.Done -> o.summary.ifBlank { if (russian) "Готово." else "Done." }
        is PilotLoop.Outcome.Confirm -> {
            val written = o.drafts.joinToString("; ") { "«$it»" }
            if (russian) {
                (if (o.label.isBlank()) "Нажать кнопку без подписи" else "Нажать «${o.label}»") + " в ${o.app}?" +
                    (if (written.isBlank()) "" else " На экране написано: $written.") + " Да или нет."
            } else {
                (if (o.label.isBlank()) "Tap an unnamed button" else "Tap \"${o.label}\"") + " in ${o.app}?" +
                    (if (written.isBlank()) "" else " It says: $written.") + " Yes or no."
            }
        }
        PilotLoop.Outcome.Longer ->
            if (russian) "Сделала ${PilotLoop.STEPS} шагов, но ещё не закончила. Продолжать?"
            else "I've taken ${PilotLoop.STEPS} steps and I'm not done yet. Go on?"
        is PilotLoop.Outcome.Stopped -> stopped(o.why, russian)
    }

    private fun stopped(why: PilotLoop.Why, russian: Boolean): String = when (why) {
        PilotLoop.Why.OFF_LIMITS ->
            if (russian) "Остановилась: это приложение про деньги, пароли или разрешения, туда я не захожу."
            else "I stopped: that app is about money, passwords or permissions, and I stay out of those."
        PilotLoop.Why.PASSWORD ->
            if (russian) "Здесь нужен пароль. Введите его сами и попросите продолжить."
            else "It wants a password. Enter it yourself, then ask me to go on."
        PilotLoop.Why.STUCK ->
            if (russian) "Застряла: нажимаю, а экран не меняется. Дальше лучше вам."
            else "I'm stuck: I tap and nothing changes. Better if you take it from here."
        PilotLoop.Why.NO_SCREEN ->
            if (russian) "Не вижу экрана приложения — остановилась." else "I can't see the app's screen, so I stopped."
        PilotLoop.Why.BY_OWNER -> if (russian) "Остановилась." else "Stopped."
    }

    private fun failed(e: Exception, limited: Boolean, russian: Boolean): String {
        Log.w(TAG, "Pilot stopped: ${e.message}")
        return when {
            limited && russian ->
                "Упёрлась в минутный лимит Groq и остановилась на полпути. Попросите ещё раз через минуту."
            limited -> "I hit Groq's per-minute limit half way. Ask again in a minute."
            russian -> "ИИ не ответил — остановилась на полпути."
            else -> "The AI didn't answer, so I stopped half way."
        }
    }

    private fun off(russian: Boolean) =
        if (russian) "Чтобы пользоваться приложениями за вас, мне нужен Pilot: Настройки → Доступы → Pilot."
        else "To use apps for you I need Pilot switched on: Settings → Access → Pilot."

    private fun locked() = context.getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    /** Opens an app by package or by the name the owner used; never one that is off limits. */
    @Suppress("ReturnCount") // each a reason not to open it
    private fun launch(name: String): Boolean {
        val installed = AndroidApps(context) { null }.launchable()
        val app = installed.firstOrNull { it.packageName == name }
            ?: (AppMatcher.match(name, installed) as? AppMatch.Found)?.app ?: return false
        if (PilotRules.offLimits(app.packageName, app.label)) return false
        val intent = context.packageManager.getLaunchIntentForPackage(app.packageName) ?: return false
        return runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
    }
}
