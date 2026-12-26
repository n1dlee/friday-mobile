package com.friday.ai

import android.app.Application
import com.friday.ai.data.local.dao.UserPreferenceDao
import com.friday.ai.data.local.entity.UserPreferenceEntity
import com.friday.ai.di.appModule
import com.friday.ai.service.MorningBriefWorker
import com.friday.ai.service.SessionSummarizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.android.ext.koin.androidContext
import org.koin.android.ext.koin.androidLogger
import org.koin.core.context.startKoin
import org.koin.core.logger.Level

class FridayApp : Application() {

    private val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onCreate() {
        super.onCreate()
        startKoin {
            androidLogger(Level.ERROR)
            androidContext(this@FridayApp)
            modules(appModule)
        }
        prefillDefaults()
        scheduleMorningBrief()
        wireSessionSummaries()
        learnOwnerFromDevice()
        bookModeSchedules()
        publishModeShortcuts()
        recoverNotes()
        com.friday.ai.service.proactive.ProactiveWorker.schedule(this)
    }

    /** Notes said before 0.19 were never kept; the log still has them. Looked for once. */
    private fun recoverNotes() {
        appScope.launch {
            val notes: com.friday.ai.service.NoteStore =
                org.koin.java.KoinJavaComponent.get(com.friday.ai.service.NoteStore::class.java)
            runCatching {
                notes.recover(
                    org.koin.java.KoinJavaComponent.get(com.friday.ai.data.local.dao.InteractionDao::class.java),
                    org.koin.java.KoinJavaComponent.get(UserPreferenceDao::class.java)
                )
            }.onFailure { android.util.Log.w("FridayApp", "Could not look for lost notes: ${it.message}") }
        }
    }

    /** Long press on the icon offers the most used modes; kept in step as modes change. */
    private fun publishModeShortcuts() {
        appScope.launch {
            val store: com.friday.ai.core.modes.ModeStore =
                org.koin.java.KoinJavaComponent.get(com.friday.ai.core.modes.ModeStore::class.java)
            store.observe().collect { com.friday.ai.service.ModeShortcuts.publish(this@FridayApp, it) }
        }
    }

    /** Alarms don't survive an app update or a force-stop; booking again is cheap and idempotent. */
    private fun bookModeSchedules() {
        appScope.launch {
            val schedules: com.friday.ai.core.modes.ModeSchedules =
                org.koin.java.KoinJavaComponent.get(com.friday.ai.core.modes.ModeSchedules::class.java)
            com.friday.ai.service.ModeAlarms(this@FridayApp).rebook(schedules.all(), emptySet())
        }
    }

    /**
     * Reads the phone's own contact card so "как меня зовут?" is answerable
     * without the user ever having said it. Runs on every start because
     * contacts permission may only have been granted after the first one.
     */
    private fun learnOwnerFromDevice() {
        appScope.launch {
            val owner = com.friday.ai.core.OwnerProfile.read(this@FridayApp) ?: return@launch
            val memory: com.friday.ai.service.FridayMemory =
                org.koin.java.KoinJavaComponent.get(com.friday.ai.service.FridayMemory::class.java)
            owner.givenName?.let { memory.saveOrUpdate("fact", "name", it, "device") }
            owner.displayName
                ?.takeIf { it != owner.givenName }
                ?.let { memory.saveOrUpdate("fact", "full_name", it, "device") }
        }
    }

    /** The briefing only counts as proactive if it arrives unprompted. */
    private fun scheduleMorningBrief() {
        appScope.launch {
            val prefDao: UserPreferenceDao =
                org.koin.java.KoinJavaComponent.get(UserPreferenceDao::class.java)
            if (prefDao.get(MorningBriefWorker.PREF_ENABLED) == "false") return@launch
            val hour = prefDao.get(MorningBriefWorker.PREF_HOUR)?.toIntOrNull()
                ?: MorningBriefWorker.DEFAULT_HOUR
            MorningBriefWorker.schedule(this@FridayApp, hour)
        }
    }

    /** A finished conversation gets a written summary for the dashboard. */
    private fun wireSessionSummaries() {
        val memory: com.friday.ai.service.FridayMemory =
            org.koin.java.KoinJavaComponent.get(com.friday.ai.service.FridayMemory::class.java)
        val summarizer: SessionSummarizer =
            org.koin.java.KoinJavaComponent.get(SessionSummarizer::class.java)
        memory.onSessionClosed = { sessionId -> summarizer.summarizeInBackground(sessionId) }
    }

    private fun prefillDefaults() {
        appScope.launch {
            sealStoredKeys()
            // What works right now, before the first request needs to know.
            org.koin.java.KoinJavaComponent.get<com.friday.ai.core.DeviceContext>(
                com.friday.ai.core.DeviceContext::class.java
            ).refresh()
            // No key is built in: anything compiled into an APK can be read
            // back out of it. The user enters their own in Settings.
            // Groq retires models; picking from the live list every start
            // replaces a retired one before the user ever hits it.
            org.koin.java.KoinJavaComponent.get<com.friday.ai.service.ModelCatalog>(
                com.friday.ai.service.ModelCatalog::class.java
            ).refresh()
        }
    }

    /**
     * Encrypts API keys an older version stored in plain text. Overwriting a
     * row leaves the old bytes in SQLite's free pages, so after sealing
     * anything the file is rebuilt once to drop them.
     */
    private suspend fun sealStoredKeys() {
        val prefs = org.koin.java.KoinJavaComponent.get<com.friday.ai.data.local.secure.SecurePreferenceDao>(
            com.friday.ai.data.local.secure.SecurePreferenceDao::class.java
        )
        if (prefs.migrate() == 0) return
        runCatching {
            org.koin.java.KoinJavaComponent.get<com.friday.ai.data.local.FridayDatabase>(
                com.friday.ai.data.local.FridayDatabase::class.java
            ).openHelper.writableDatabase.execSQL("VACUUM")
        }.onFailure { android.util.Log.w("FridayApp", "VACUUM after sealing keys failed: ${it.message}") }
    }
}
