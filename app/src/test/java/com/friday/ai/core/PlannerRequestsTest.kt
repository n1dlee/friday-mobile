package com.friday.ai.core

import com.friday.ai.domain.model.CommandResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlannerRequestsTest {

    private val router = CommandRouter()

    @Test
    fun `notes are asked for in the words people use`() {
        listOf(
            "какие у меня заметки?", "покажи мои заметки", "прочитай заметки", "мои заметки", "что в моих заметках",
            "что я записала", "read my notes"
        ).forEach { assertEquals(it, CommandResult.FindNotes(null), router.route(it)) }
    }

    @Test
    fun `a note is found by what it is about`() {
        assertEquals(CommandResult.FindNotes("отпуск"), router.route("найди заметку про отпуск"))
        assertEquals(CommandResult.FindNotes("отпуске"), router.route("прочитай заметку об отпуске"))
        assertEquals(CommandResult.FindNotes("подарки"), router.route("что я записал про подарки?"))
    }

    @Test
    fun `deleting names the last note or its subject`() {
        assertEquals(CommandResult.DeleteNote(null), router.route("удали последнюю заметку"))
        assertEquals(CommandResult.DeleteNote("отпуск"), router.route("удали заметку про отпуск"))
    }

    @Test
    fun `writing a note, and the phone's own Notes app, are untouched`() {
        assertEquals(CommandResult.CreateNote("идея для проекта"), router.route("запиши идея для проекта"))
        assertFalse(router.route("открой заметки") is CommandResult.FindNotes)
    }

    @Test
    fun `the shopping list is read and ticked off`() {
        assertEquals(CommandResult.ListErrands, router.route("что мне нужно купить?"))
        assertEquals(CommandResult.ListErrands, router.route("список покупок"))
        listOf("молоко купил", "я уже купила молоко", "купил молоко", "вычеркни молоко").forEach {
            assertEquals(it, "молоко", (router.route(it) as CommandResult.FinishErrand).what.lowercase())
        }
        assertTrue(router.route("напомни купить молоко") is CommandResult.CreateErrand)
    }

    @Test
    fun `words match in any case`() {
        assertEquals(1.0, WordMatch.score("отпуск", "Идеи для отпуска"), 0.0)
        assertEquals(0.0, WordMatch.score("отпуск", "купить хлеб"), 0.0)
        assertEquals(listOf("чай и мёд"), WordMatch.best("мед", listOf("чай и мёд", "хлеб")) { it })
    }
}
