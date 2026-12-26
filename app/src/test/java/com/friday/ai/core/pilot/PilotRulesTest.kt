// Long lines on purpose: tables of labels and small screens, each kept on one line.
@file:Suppress("MaxLineLength")

package com.friday.ai.core.pilot

import com.friday.ai.core.pilot.PilotElement.Kind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PilotRulesTest {

    private fun asks(label: String, codeName: String = "x:id/view") =
        PilotRules.asksFirst(PilotElement(Kind.BUTTON, label, codeName))

    @Test
    fun `what sends, pays, deletes, calls or grants is asked about`() {
        listOf(
            "Отправить", "Опубликовать", "Купить", "Купить за 299 ₽", "Оплатить", "Заказать", "Удалить", "Удалить чат",
            "Очистить историю", "Позвонить", "Разрешить", "Принять", "Подписаться", "Выйти", "Send", "Post", "Buy now",
            "Place order", "Delete", "Call", "Allow", "Subscribe", "\$4.99", "Попробовать бесплатно — пробный период",
            "Log out", "Confirm"
        ).forEach { assertTrue(it, asks(it)) }
    }

    @Test
    fun `finding one's way around is not`() {
        listOf(
            "Поиск", "Назад", "Главная", "Чаты", "Мама, привет!", "Нравится", "Like", "Настройки", "Ещё", "Воспроизвести",
            "Settings", "Display & touch", "Posts", "Sender", "Заказы", "Обновления", "7", "плюс"
        ).forEach { assertFalse(it, asks(it)) }
    }

    @Test
    fun `an icon is judged by its code name, and one with no name at all is asked about`() {
        assertTrue(asks("", "com.whatsapp:id/send_button"))
        assertTrue(asks("", "app:id/btnBuyNow"))
        assertTrue(asks("", ""))
        assertFalse(asks("", "app:id/search_icon"))
    }

    @Test
    fun `enter is free only where it searches`() {
        assertTrue(PilotRules.enterIsSafe(PilotElement(Kind.FIELD, "Поиск")))
        assertTrue(PilotRules.enterIsSafe(PilotElement(Kind.FIELD, "", "com.android.chrome:id/url_bar")))
        assertFalse(PilotRules.enterIsSafe(PilotElement(Kind.FIELD, "Сообщение")))
        assertFalse(PilotRules.enterIsSafe(null))
    }

    @Test
    fun `money, passwords and permissions are off limits, also in a browser`() {
        listOf(
            "ru.sberbankmobile" to "СберБанк", "com.google.android.apps.walletnfcrel" to "Google Wallet",
            "com.paypal.android.p2pmobile" to "PayPal", "com.google.android.permissioncontroller" to "Permission controller",
            "com.x8bit.bitwarden" to "Bitwarden", "com.samsung.android.spay" to "Samsung Pay", "com.binance.dev" to "Binance"
        ).forEach { (pkg, name) -> assertTrue(name, PilotRules.offLimits(pkg, name)) }
        listOf(
            "com.whatsapp" to "WhatsApp", "com.instagram.android" to "Instagram", "com.android.settings" to "Settings",
            "com.google.android.youtube" to "YouTube", "com.ubercab" to "Uber"
        ).forEach { (pkg, name) -> assertFalse(name, PilotRules.offLimits(pkg, name)) }

        fun page(url: String) =
            PilotScreen("com.android.chrome", "Chrome", listOf(PilotElement(Kind.FIELD, url, "com.android.chrome:id/url_bar")))
        assertTrue(PilotRules.offLimits(page("chase.com/login")))
        assertFalse(PilotRules.offLimits(page("wikipedia.org")))
    }

    @Test
    fun `the model sees numbers for what can be used, and no secrets`() {
        val screen = PilotScreen(
            "a", "Почта",
            listOf(
                PilotElement(Kind.TEXT, "Ваш код: 482913"), PilotElement(Kind.BUTTON, "Далее"),
                PilotElement(Kind.FIELD, "", secret = true), PilotElement(Kind.SWITCH, "Wi-Fi", checked = true),
                PilotElement(Kind.FIELD, "Сообщение", empty = true), PilotElement(Kind.FIELD, "Привет")
            )
        )
        assertEquals(
            "App: Почта\n\"Ваш код: [скрыто]\"\n#1 button \"Далее\"\n#2 field \"password\"\n#3 switch \"Wi-Fi\" (on)\n" +
                "#4 field \"Сообщение\" (empty)\n#5 field \"Привет\"",
            screen.describe()
        )
        assertEquals("only what is written counts as a draft", listOf("Привет"), screen.drafts)
    }
}
