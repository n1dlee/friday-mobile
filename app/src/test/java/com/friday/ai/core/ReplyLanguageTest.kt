package com.friday.ai.core

import android.app.Application
import com.friday.ai.command.CommandExecutor
import com.friday.ai.core.CalendarWriter.CalendarEvent
import com.friday.ai.domain.model.CameraMode
import com.friday.ai.service.voice.spokenReply
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * A Russian request gets a Russian answer and an English one an English
 * answer, whatever came of it. The timer, the flashlight and the calendar
 * used to answer "Setting timer for 5m 0s" to "поставь таймер на 5 минут".
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class ReplyLanguageTest {

    private val context: Application = RuntimeEnvironment.getApplication()
    private val event = CalendarEvent(1, "42", 0, 3_600_000)
    private val series = event.copy(recurring = true)

    /** Names are digits on purpose: what is left is Friday's own wording. */
    private fun replies(russian: Boolean): List<String> {
        val calendars = listOf(
            calendar(allowed = false, saved = false), calendar(allowed = true, saved = false, events = emptyList()),
            calendar(allowed = true, saved = false, events = listOf(event)),
            calendar(allowed = true, saved = true, events = listOf(event)),
            calendar(allowed = true, saved = true, events = listOf(series))
        )
        val media = MediaLauncher(context)
        val apps = AppLauncher(context, calendars.first())
        return calendars.flatMap { c ->
            val launcher = AppLauncher(context, c)
            listOf(
                launcher.createCalendarEvent("42", 0, 3_600_000, russian = russian),
                launcher.rescheduleEvent("42", 7_200_000, russian), launcher.rescheduleEvent(null, 7_200_000, russian)
            )
        } + CameraMode.entries.map { media.openCamera(it, russian) } + listOf(
            media.recordAudio(russian), media.openSettings("звук", russian), media.openSettings("экран", russian),
            apps.setTimer(300, null, russian), apps.setFlashlight(true, russian), apps.setFlashlight(false, russian),
            apps.findNearby("42", "auto", russian), apps.webSearch("42", russian), apps.closeApp(null, "42", russian),
            spokenReply(CommandExecutor.Outcome.NeedsScreen, russian),
            spokenReply(CommandExecutor.Outcome.NeedsFile(null), russian), OfflineCommands.offlineRefusal(russian)
        )
    }

    private fun calendar(allowed: Boolean, saved: Boolean, events: List<CalendarEvent> = emptyList()) =
        mockk<CalendarWriter> {
            every { hasPermission() } returns allowed
            every { insert(any(), any(), any(), any()) } returns if (saved) 1L else null
            every { upcomingEvents(any(), any()) } returns events
            every { reschedule(any(), any()) } returns saved
        }

    private fun cyrillic(text: String) = text.any { it in 'а'..'я' || it in 'А'..'Я' }

    @Test
    fun `russian requests are answered in russian`() {
        replies(russian = true).forEach { assertTrue("in English: $it", cyrillic(it)) }
    }

    @Test
    fun `english requests are answered in english`() {
        replies(russian = false).forEach { assertFalse("in Russian: $it", cyrillic(it)) }
    }

    @Test
    fun `without calendar access nothing is claimed to be saved`() {
        val reply = AppLauncher(context, calendar(allowed = false, saved = false))
            .createCalendarEvent("врач", 0, 3_600_000, russian = true)
        assertTrue(reply, reply.startsWith("Открыла календарь") && reply.contains("Нажмите «Сохранить»"))
    }
}
