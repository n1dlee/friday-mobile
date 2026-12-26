package com.friday.ai.core.screen

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScreenTextTest {

    @Test
    fun `text is read top to bottom, once`() {
        val screen = ScreenNode(
            children = listOf(
                ScreenNode(text = "Мама"),
                ScreenNode(description = "Позвонить", children = listOf(ScreenNode(text = "Позвонить"))),
                ScreenNode(text = "  Купи\u00A0 хлеба ")
            )
        )
        assertEquals("Мама\nПозвонить\nКупи хлеба", ScreenText.of(listOf(screen)))
    }

    @Test
    fun `password fields and hidden parts are never read`() {
        val screen = ScreenNode(
            children = listOf(
                ScreenNode(text = "hunter2", secret = true),
                ScreenNode(visible = false, children = listOf(ScreenNode(text = "скрытая вкладка"))),
                ScreenNode(text = "Войти")
            )
        )
        assertEquals("Войти", ScreenText.of(listOf(screen)))
    }

    @Test
    fun `an endless page is cut`() {
        val page = ScreenNode(children = List(1_000) { ScreenNode(text = "строка номер $it") })
        val text = ScreenText.of(listOf(page))
        assertTrue(text.length <= ScreenText.MAX_CHARS + 1 && text.endsWith("…"))
    }

    @Test
    fun `a photo on screen counts as next to no text`() {
        assertTrue(ScreenText.thin("Назад\nПоделиться"))
        assertFalse(ScreenText.thin("Встреча переносится на четверг, адрес прежний, захватите договор"))
    }
}

class RedactionTest {

    @Test
    fun `card numbers are hidden, phones and prices stay`() {
        assertEquals("Карта [скрыто]", Redaction.hide("Карта 4111 1111 1111 1111"))
        assertEquals("+1 415 555 0132, 1 299 ₽", Redaction.hide("+1 415 555 0132, 1 299 ₽"))
    }

    @Test
    fun `one-time codes are hidden wherever they stand`() {
        assertEquals("Ваш код: [скрыто]. Никому не говорите", Redaction.hide("Ваш код: 482913. Никому не говорите"))
        assertEquals("[скрыто] is your verification code", Redaction.hide("482913 is your verification code"))
    }

    @Test
    fun `ordinary numbers are left alone`() {
        listOf("Встреча в 15:30, кабинет 204", "Заказ 10045 собран", "Рейс SU 1402 в 2026 году").forEach {
            assertEquals(it, Redaction.hide(it))
        }
    }
}
