package com.friday.ai.core.people

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import com.friday.ai.core.ContactMatcher
import com.friday.ai.core.ContactsReader
import com.friday.ai.core.DeviceContext
import com.friday.ai.core.mail.Confirmation
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.UserPreferenceEntity

/**
 * Finds people in the phone book, digits and spoken names alike — and
 * remembers a "кого именно?" so the answer picks from the people just named.
 */
class PeopleDirectory(
    private val contacts: ContactsReader,
    private val device: DeviceContext,
    private val clock: () -> Long = System::currentTimeMillis
) {

    companion object {
        /** Fewer digits than this is a name with a number in it, not a phone number. */
        private const val MIN_NUMBER_DIGITS = 5

        /** An answer to "кого именно?" comes within this, or it is something else. */
        const val CHOICE_TTL_MS = 60_000L

        private val ORDINALS = listOf(
            listOf("перв", "first", "1"), listOf("втор", "second", "2"), listOf("трет", "third", "3")
        )

        /**
         * Which of [candidates] [answer] names: "первый"/"second", or the name
         * matched against these few people only. Null when it names none of
         * them, or two equally.
         */
        fun pick(answer: String, candidates: List<Person>): Person? {
            val lowered = answer.lowercase()
            ORDINALS.indexOfFirst { forms -> forms.any { lowered.contains(it) } }
                .takeIf { it in candidates.indices }
                ?.let { return candidates[it] }
            return byName(answer, candidates)
        }

        /** The one of [candidates] whose name [words] match best, by name only; null on a tie or none. */
        fun byName(words: String, candidates: List<Person>): Person? {
            val ranked = ContactMatcher.ranked(words, candidates) { it.name }
            val best = ranked.firstOrNull() ?: return null
            return best.first.takeIf { ranked.getOrNull(1)?.second != best.second }
        }
    }

    private class Pending(val candidates: List<Person>, val at: Long, val then: suspend (Person) -> String)

    @Volatile private var pending: Pending? = null

    val asking: Boolean get() = pending != null

    /** Forgets a "кого именно?"; true when there was one. */
    fun drop(): Boolean = pending.also { pending = null } != null

    /** After "кого именно?": [then] runs for the person the next answer names. */
    fun ask(candidates: List<Person>, then: suspend (Person) -> String) {
        pending = Pending(candidates, clock(), then)
    }

    /**
     * The answer to the last "кого именно?", carried out — or null when
     * [text] is not one. One answer only: whatever comes next, the question
     * is closed, so a later sentence with the name in it sends nothing.
     */
    suspend fun answerPending(text: String): String? {
        val asked = pending ?: return null
        pending = null
        if (clock() - asked.at > CHOICE_TTL_MS) return null
        return pick(text, asked.candidates)?.let { asked.then(it) }
    }

    val hasPermission: Boolean get() = contacts.hasPermission()

    fun find(target: String): PeopleResolver.Result {
        val digits = target.count { it.isDigit() } >= MIN_NUMBER_DIGITS &&
            target.all { it.isDigit() || it in "+-() " }
        val home = device.homeRegion()
        return if (digits) {
            PeopleResolver.Result.Found(Person(target, listOf(PhoneNumbers.inspect(target, home))))
        } else {
            PeopleResolver.resolve(target, contacts.loadPeople(home))
        }
    }

    /** "Кого именно: Мамуля или Мамед?" — or why nobody was found. */
    fun notFound(target: String, result: PeopleResolver.Result, russian: Boolean): String = when {
        result is PeopleResolver.Result.Ambiguous && result.candidates.size == 1 ->
            result.candidates.single().name.let {
                if (russian) "Не нашла «$target». Вы про «$it»? Скажите имя ещё раз."
                else "No \"$target\". Did you mean $it? Say the name again."
            }
        result is PeopleResolver.Result.Ambiguous ->
            result.candidates.joinToString(if (russian) " или " else " or ") { it.name }
                .let { if (russian) "Кого именно: $it?" else "Which one: $it?" }
        !hasPermission -> if (russian) "Нужен доступ к контактам" else "I need access to your contacts"
        russian -> "Не нашла «$target» в контактах"
        else -> "No contact called \"$target\""
    }
}

/**
 * Sends a message the way the user would have chosen: by SMS, WhatsApp or
 * Telegram, decided by [ChannelChooser] from the person's numbers, the
 * user's country and what is installed.
 *
 * It opens the conversation with the text filled in; the user taps Send.
 * Nothing goes out unseen — a wrong guess costs a tap, not a message to the
 * wrong person.
 */
@Suppress("LongParameterList") // a collaborator each; grouping them would only hide that
class Messenger(
    private val context: Context,
    private val people: PeopleDirectory,
    private val device: DeviceContext,
    private val prefDao: UserPreferenceDao,
    /** Sends an SMS itself after a spoken yes; without it (or its permission) the SMS app is opened. */
    private val sms: SmsConfirmation? = null,
    /** Presses "Send" in WhatsApp or Telegram after a spoken yes; without it the owner taps it. */
    private val sender: ChatSender? = null,
    private val clock: () -> Long = System::currentTimeMillis
) {

    /** A message lying ready in a messenger's chat, waiting for "да". */
    private class Ready(
        val name: String,
        val text: String,
        val channel: Channel,
        val packageName: String,
        val typed: Boolean,
        val at: Long
    )

    @Volatile private var ready: Ready? = null

    /** The yes or no to "Отправить SMS…?", carried out; null when nothing was asked. */
    suspend fun answerPending(text: String, russian: Boolean): String? =
        sms?.answer(text, russian) ?: answerReady(text, russian)

    private suspend fun answerReady(text: String, russian: Boolean): String? {
        val r = ready ?: return null
        ready = null
        if (clock() - r.at > SmsConfirmation.TTL_MS) return null
        val app = r.channel.label
        return when (Confirmation.classify(text)) {
            Confirmation.Answer.OTHER -> null
            Confirmation.Answer.NO -> if (russian) "Не отправляю." else "Not sending it."
            Confirmation.Answer.YES -> when (sender?.send(r.packageName, r.name, r.text, r.typed)) {
                ChatSender.Result.SENT ->
                    if (russian) "Отправила «${r.name}» в $app." else "Sent to ${r.name} on $app."
                ChatSender.Result.NOT_CONFIRMED ->
                    if (russian) "Нажала «Отправить», но не вижу, что ушло, — проверьте в $app."
                    else "I tapped Send but can't see that it went — check $app."
                else ->
                    if (russian) "Не вижу чата с «${r.name}» — ничего не отправила. Нажмите «Отправить» сами."
                    else "I can't see the chat with ${r.name}, so I sent nothing. Tap Send yourself."
            }
        }
    }

    /** Forgets an unanswered "Отправить SMS…?"; true when there was one. */
    fun dropPending(): Boolean {
        val wasReady = ready.also { ready = null } != null
        return sms?.drop() == true || wasReady
    }

    val asking: Boolean get() = sms?.asking == true || ready != null

    private companion object {
        const val TAG = "Messenger"
        const val PREF_FAVOURITE = "favourite_messenger"
        fun usualKey(person: Person) = "messenger_for:" + ContactMatcher.canonical(person.name)
    }

    suspend fun message(target: String, text: String?, requested: Channel?, russian: Boolean): String {
        val found = people.find(target)
        // "Фирдавс, Геттиспург, что …": the surname slipped into the text. If the text's first
        // word names exactly one of the candidates, that is who is meant — as a person would read it.
        val bySurname = (found as? PeopleResolver.Result.Ambiguous)?.let { a ->
            text?.trim()?.split(Regex("\\s+"))?.firstOrNull()?.let { PeopleDirectory.byName(it, a.candidates) }
        }
        if (bySurname != null) return send(bySurname, text, requested, russian)
        if (found is PeopleResolver.Result.Ambiguous) {
            people.ask(found.candidates) { send(it, text, requested, russian) }
        }
        val person = (found as? PeopleResolver.Result.Found)?.person
            ?: return people.notFound(target, found, russian)
        return send(person, text, requested, russian)
    }

    private suspend fun send(person: Person, said: String?, requested: Channel?, russian: Boolean): String {
        // What a person would actually send: not their own name or the "что" that introduced it.
        val text = said?.let { MessageText.tidy(it, person.name) }
        val choice = choose(person, requested)
            ?: return if (russian) "У «${person.name}» нет номера" else "${person.name} has no number"

        // Asked for by name: that is how this person is reached from now on.
        if (requested != null && requested == choice.channel) {
            prefDao.set(UserPreferenceEntity(usualKey(person), requested.name))
        }
        // An SMS with its text can go straight from the phone, once the owner says yes.
        val direct = sms?.takeIf { choice.channel == Channel.SMS && text != null && it.available }
        if (direct != null && text != null) {
            return direct.ask(person.name, choice.number.e164 ?: choice.number.raw, text, russian)
        }
        return try {
            val pasted = open(choice, text)
            askToSend(person, choice, text, pasted, russian) ?: reply(person, choice, text, pasted, russian)
        } catch (e: Exception) {
            Log.e(TAG, "Could not open ${choice.channel}: ${e.message}")
            if (russian) "Не смогла открыть ${choice.channel.label}" else "Couldn't open ${choice.channel.label}"
        }
    }

    /** With Pilot on, the last tap is Friday's too — after the owner's yes. Null when it can't be. */
    private fun askToSend(
        person: Person, choice: ChannelChooser.Choice, text: String?, pasted: Boolean, russian: Boolean
    ): String? {
        val app = installed(choice.channel).takeIf { choice.channel != Channel.SMS && sender?.available() == true }
        if (app == null || text == null) return null
        ready = Ready(person.name, text, choice.channel, app, typed = pasted, at = clock())
        return if (russian) "Отправить «${person.name}» в ${choice.channel.label}: «$text»? Да или нет."
        else "Send to ${person.name} on ${choice.channel.label}: \"$text\"? Yes or no."
    }

    private suspend fun choose(person: Person, requested: Channel?): ChannelChooser.Choice? {
        suspend fun channel(key: String) = prefDao.get(key)?.let { runCatching { Channel.valueOf(it) }.getOrNull() }
        return ChannelChooser.choose(
            ChannelChooser.Situation(
                person = person,
                requested = requested,
                myRegion = device.homeRegion(),
                installed = device.apps().messengers,
                usual = channel(usualKey(person)),
                favourite = channel(PREF_FAVOURITE)
            )
        )
    }

    /** Opens the conversation. Returns false when the text had to go to the clipboard instead. */
    private fun open(choice: ChannelChooser.Choice, text: String?): Boolean {
        val full = choice.number.e164 ?: choice.number.raw
        val digits = full.filter { it.isDigit() }
        val encoded = text?.let { Uri.encode(it) }
        val intent = when (choice.channel) {
            Channel.SMS -> Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:" + Uri.encode(full)))
                .apply { if (text != null) putExtra("sms_body", text) }
            Channel.WHATSAPP -> Intent(
                Intent.ACTION_VIEW,
                Uri.parse("https://api.whatsapp.com/send?phone=$digits" + (encoded?.let { "&text=$it" } ?: ""))
            ).setPackage(installed(choice.channel))
            // Telegram opens a chat by number but does not reliably take the
            // text with it, so the text waits on the clipboard.
            Channel.TELEGRAM -> Intent(Intent.ACTION_VIEW, Uri.parse("tg://resolve?phone=$digits"))
                .setPackage(installed(choice.channel))
        }
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        if (choice.channel == Channel.TELEGRAM && text != null) {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("Friday", text))
            return false
        }
        return true
    }

    private fun installed(channel: Channel): String? = channel.packages.firstOrNull { device.isInstalled(it) }

    private fun reply(
        person: Person,
        choice: ChannelChooser.Choice,
        text: String?,
        pasted: Boolean,
        russian: Boolean
    ): String {
        val why = ChannelChooser.explain(choice, russian).let { if (it.isBlank()) "" else " ($it)" }
        val via = choice.channel.label
        return when {
            text == null && russian -> "Открыла $via с «${person.name}»$why."
            text == null -> "Opened $via with ${person.name}$why."
            !pasted && russian -> "Открыла чат с «${person.name}» в $via$why. Текст скопирован — вставьте и отправьте."
            !pasted -> "Opened the ${person.name} chat in $via$why. The text is copied — paste and send."
            russian -> "Сообщение для «${person.name}» готово в $via$why — нажмите «Отправить»."
            else -> "The message to ${person.name} is ready in $via$why — tap Send."
        }
    }
}
