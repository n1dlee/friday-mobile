package com.friday.ai.core.capabilities

import com.friday.ai.core.capabilities.Diagnostics.Fix

/**
 * Everything Friday needs from Android, once, in the order to ask for it.
 *
 * Android lets no app act without its owner's permission, but it only has to
 * be given one time. Asked for in the middle of a request it is a nuisance;
 * gathered here it is a few minutes on the first day and then never again.
 *
 * The ordinary permissions come first and together. The rest each have a
 * system screen of their own, and "location all the time" can only be asked
 * for once ordinary location is there.
 */
object AccessPlan {

    /** @param fix null for [BASICS], whose permissions are requested together. */
    data class Step(val id: String, val title: String, val why: String, val fix: Fix?, val done: Boolean)

    const val BASICS = "basics"

    @Suppress("LongMethod") // a list, one entry per permission
    fun steps(c: FridayCapabilities): List<Step> {
        val p = c.permissions
        val basics = listOf(
            p.microphone, p.postNotifications, p.contacts, p.phone, p.sms, p.calendar, p.location, p.nearbyDevices
        )
        return listOf(
            Step(
                BASICS, "Основные разрешения",
                "Микрофон, уведомления, контакты, звонки, SMS, календарь, геопозиция, Bluetooth. " +
                    "Android спросит о каждом по очереди.",
                fix = null, done = basics.all { it }
            ),
            Step(
                "background_location", "Геопозиция всегда",
                "Чтобы напомнить у магазина, когда телефон в кармане. Выберите «Разрешить в любом режиме».",
                Fix.BACKGROUND_LOCATION, p.backgroundLocation
            ),
            Step(
                "assistant", "Цифровой помощник",
                "Пятница будет слушать сразу после перезагрузки, видеть экран по вашей просьбе и отвечать на боковую " +
                    "кнопку. Выберите её в пункте «Цифровой помощник»; если уже выбрана — выберите заново.",
                Fix.ASSISTANT, c.assistant.seesScreen
            ),
            Step(
                "notification_access", "Доступ к уведомлениям",
                "Читать и отвечать в чатах, управлять музыкой, говорить, кто звонит.",
                Fix.NOTIFICATION_ACCESS, p.notificationListener
            ),
            Step(
                "overlay", "Поверх других приложений",
                "Панель Пятницы над открытым приложением.", Fix.OVERLAY, p.overlay
            ),
            Step(
                "battery", "Без ограничений батареи",
                "Иначе Android усыпит слово «Пятница».", Fix.BATTERY, p.batteryExempt
            ),
            Step(
                "full_screen", "Показ на экране блокировки",
                "Ответ и экран разблокировки, пока телефон заблокирован.", Fix.FULL_SCREEN, p.fullScreen
            ),
            Step(
                "dnd_access", "Режим «Не беспокоить»",
                "Включать и выключать его голосом и в режимах.", Fix.DND_ACCESS, p.dndAccess
            ),
            Step(
                "write_settings", "Яркость экрана",
                "Менять яркость голосом.", Fix.WRITE_SETTINGS, p.writeSettings
            ),
            Step(
                "keep_permissions", "Не отзывать разрешения",
                "Android сам забирает разрешения у приложений, которые давно не открывали, а Пятницу зовут голосом. " +
                    "Выключите «Приостанавливать работу, если приложение не используется».",
                Fix.KEEP_PERMISSIONS, p.keptPermissions
            ),
            Step(
                "pilot", "Pilot",
                if (p.advancedProtection) {
                    "Сейчас включена «Расширенная защита» Android: она не разрешает Pilot никому. " +
                        "Без неё Пятница могла бы сама нажимать кнопки в приложениях."
                } else {
                    "Пятница сама нажимает кнопки в приложениях и спрашивает перед отправкой, покупкой и удалением. " +
                        "Включите «Friday Pilot». Если Android пишет «Настройка ограничена»: Сведения о приложении " +
                        "Friday → ⋮ → «Разрешить ограниченные настройки», затем вернитесь сюда."
                },
                Fix.PILOT, p.pilot
            )
        )
    }

    fun next(steps: List<Step>): Step? = steps.firstOrNull { !it.done }
}
