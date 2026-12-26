package com.friday.ai.core

import com.friday.ai.domain.model.CommandResult
import java.time.LocalDateTime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SpokenNumbersTest {

    @Test
    fun `numbers in words become digits`() {
        mapOf(
            "таймер на двадцать пять минут" to "таймер на 25 минут", "громкость сорок" to "громкость 40",
            "будильник на семь тридцать" to "будильник на 7:30", "в восемь ноль пять" to "в 8:05",
            "встреча к девяти" to "встреча к 9", "на полвосьмого" to "на 7:30", "в половине первого" to "в 12:30",
            "без пятнадцати восемь" to "7:45", "без четверти час" to "без четверти час",
            "через двадцать минут" to "через 20 минут", "в десять утра" to "в 10 утра"
        ).forEach { (said, digits) -> assertEquals(said, digits, SpokenNumbers.digits(said)) }
    }

    @Test
    fun `an amount after an hour is not taken for minutes`() {
        assertEquals("в 7 20 минут", SpokenNumbers.digits("в семь двадцать минут"))
    }
}

class OfflineRoutingTest {

    private val now = LocalDateTime.of(2026, 12, 26, 10, 0)
    private val router = CommandRouter { now }
    private fun hear(text: String) = OfflineCommands.route(text, router::route)

    @Test
    fun `what the phone can do alone is understood in spoken words`() {
        assertEquals(CommandResult.SetTimer(1_500, null), hear("поставь таймер на двадцать пять минут"))
        assertEquals(CommandResult.SetTimer(5_400, null), hear("таймер на один час тридцать минут"))
        assertEquals(CommandResult.SetTimer(1_800, null), hear("таймер на полчаса"))
        assertEquals(CommandResult.SetTimer(3_600, null), hear("поставь таймер на час"))
        val alarm = hear("поставь будильник на семь тридцать") as CommandResult.SetAlarm
        assertEquals(7 to 30, alarm.hour to alarm.minute)
        assertTrue(hear("позвони маме") is CommandResult.PhoneCall)
        val sms = hear("напиши маме что еду") as CommandResult.SendMessage
        assertEquals("маме" to "еду", sms.target to sms.body)
        assertTrue(hear("запиши купить хлеб") is CommandResult.CreateNote)
        assertTrue(hear("что у меня завтра") is CommandResult.LookUpCalendar)
        val event = hear("напомни завтра в девять позвонить врачу") as CommandResult.CreateEvent
        assertTrue(event.whenText, event.whenText.contains("в 9"))
    }

    @Test
    fun `words that are not amounts stay words`() {
        assertEquals("скажи что я один", (hear("запиши скажи что я один") as CommandResult.CreateNote).text)
    }

    @Test
    fun `these work without a network, those don't`() {
        listOf(
            "позвони маме", "напиши маме что еду", "запиши идея", "который час", "что я обещал", "какие у меня заметки"
        ).forEach { assertTrue("$it -> ${hear(it)}", OfflineCommands.isOfflineCapable(hear(it))) }
        listOf("включи believer в спотифае", "найди ближайшую аптеку", "загугли погоду", "расскажи анекдот")
            .forEach { assertFalse(it, OfflineCommands.isOfflineCapable(hear(it))) }
    }

    @Test
    fun `the short list is believed when free speech makes no sense`() {
        val route = router::route
        assertEquals("включи фонарик", OfflineCommands.choose("ключи фонари", "включи фонарик", route))
        assertEquals("запиши купить хлеб", OfflineCommands.choose("запиши купить хлеб", "запиши видео", route))
        assertEquals("нет", OfflineCommands.choose("нет", null, route))
        assertEquals("стоп", OfflineCommands.choose("", "стоп", route))
    }
}
