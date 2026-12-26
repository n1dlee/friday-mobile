package com.friday.ai.service.proactive

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.PowerManager
import android.util.Log
import com.friday.ai.core.CallState
import com.friday.ai.core.proactive.Moment
import com.friday.ai.core.proactive.ProactivePolicy
import com.friday.ai.core.proactive.ProactivePolicy.Way
import com.friday.ai.core.proactive.Said
import com.friday.ai.core.proactive.Suggestion
import com.friday.ai.core.proactive.SuggestionKind
import com.friday.ai.core.proactive.Suggestions
import com.friday.ai.data.local.dao.PromiseDao
import com.friday.ai.service.FridayWakeWordService
import com.friday.ai.service.messages.Announcement
import com.friday.ai.service.messages.Announcer
import com.friday.ai.service.voice.VoiceUi
import java.time.LocalDateTime
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Friday speaking up by herself. Looks at the facts now and then, takes the
 * most urgent thing there is to say, and lets [ProactivePolicy] decide
 * whether to say it, show it, or keep it.
 */
class ProactiveEngine(
    private val context: Context,
    private val facts: FactFinder,
    private val log: ProactiveLog,
    private val promises: PromiseDao,
    private val announcer: Announcer
) {

    private companion object {
        const val TAG = "Proactive"

        /** "Не напоминай об этом" means what was said in the last few minutes. */
        const val ABOUT_LAST_MINUTES = 15L

        val PRIVATE_AUDIO = setOf(
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_USB_HEADSET
        )
    }

    /** The service's clock and the background worker may both ask; one look at a time. */
    private val looking = Mutex()

    /** One look around; at most one thing is brought up. */
    suspend fun check() = looking.withLock {
        if (!log.enabled()) return@withLock
        val found = facts.find()
        val said = log.said()
        val off = log.off()
        val moment = moment(found.now)
        val next = Suggestions.of(found).firstOrNull { ProactivePolicy.way(it, moment, said, off) != Way.NOTHING }
            ?: return@withLock
        val way = ProactivePolicy.way(next, moment, said, off)
        bringUp(next, way, found.russian)
        log.add(Said(next.id, next.kind, found.now))
        next.promiseId?.let { promises.markReminded(it, System.currentTimeMillis()) }
        Log.i(TAG, "Brought up ${next.kind.key} by $way")
    }

    private fun bringUp(s: Suggestion, way: Way, russian: Boolean) {
        // Listening afterwards, so "да, прочитай" or "поставь на семь" needs no "Пятница".
        if (way == Way.VOICE) announcer.say(Announcement(s.spoken, listenAfter = true))
        else ProactiveNotification.show(context, s, russian)
    }

    /** Whether the morning brief may be read aloud instead of only shown. */
    suspend fun mayReadBrief(): Boolean =
        log.enabled() && ProactivePolicy.welcome(moment(LocalDateTime.now()))

    /** "Не напоминай об этом": the kind of thing last brought up is not brought up again; null when it was long ago. */
    suspend fun muteLast(): SuggestionKind? {
        val last = log.said().lastOrNull()
            ?.takeIf { it.at.plusMinutes(ABOUT_LAST_MINUTES).isAfter(LocalDateTime.now()) } ?: return null
        log.mute(last.kind, muted = true)
        return last.kind
    }

    private fun moment(now: LocalDateTime): Moment {
        val notifications = context.getSystemService(NotificationManager::class.java)
        val audio = context.getSystemService(AudioManager::class.java)
        return Moment(
            now = now,
            doNotDisturb = notifications.currentInterruptionFilter > NotificationManager.INTERRUPTION_FILTER_ALL,
            inCall = CallState.holdsMicrophone(CallState.mode(context)),
            inConversation = VoiceUi.store.state.value != null,
            privateAudio = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in PRIVATE_AUDIO },
            screenOn = context.getSystemService(PowerManager::class.java).isInteractive,
            locked = context.getSystemService(KeyguardManager::class.java).isKeyguardLocked,
            canSpeak = FridayWakeWordService.running
        )
    }
}
