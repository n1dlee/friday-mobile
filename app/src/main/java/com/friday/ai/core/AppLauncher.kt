package com.friday.ai.core

import android.Manifest
import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraManager
import android.net.Uri
import android.provider.AlarmClock
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import com.friday.ai.core.apps.AndroidApps
import com.friday.ai.core.apps.AppMatch
import com.friday.ai.core.apps.AppMatcher
import com.friday.ai.core.apps.AppOpener
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class AppLauncher(
    private val context: Context,
    private val calendarWriter: CalendarWriter
) {

    private companion object {
        /** How long a placed call may take to show up as one. */
        const val CALL_WAIT_MS = 5_000L
    }

    /**
     * The torch as the system reports it. A flag of our own went stale the
     * moment the user used the quick-settings tile, and "выключи фонарик"
     * then switched it on.
     */
    @Volatile private var torchOn = false

    private val cameraManager get() = context.getSystemService(Context.CAMERA_SERVICE) as CameraManager

    init {
        try {
            cameraManager.registerTorchCallback(
                object : CameraManager.TorchCallback() {
                    override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
                        torchOn = enabled
                    }
                },
                android.os.Handler(android.os.Looper.getMainLooper())
            )
        } catch (e: Exception) {
            Log.w("AppLauncher", "No torch callback: ${e.message}")
        }
    }

    private val opener = AppOpener(AndroidApps(context, ::roleIntent))

    /** Every reply is spoken aloud, so each exists in both of the owner's languages. */
    private fun say(russian: Boolean, ru: String, en: String) = if (russian) ru else en

    /** The app [appName] means, opened through [AppOpener]: chosen deterministically, reported truthfully. */
    fun openApp(packageHint: String?, appName: String, russian: Boolean = false): String =
        opener.open(appName, packageHint, russian)

    /**
     * Android lets no app close another. What can be done is to leave it —
     * go to the home screen — and let the system reclaim it in the
     * background; the reply says exactly that instead of "closed".
     */
    fun closeApp(packageHint: String?, appName: String, russian: Boolean): String {
        val match = AppMatcher.match(appName, AndroidApps(context, ::roleIntent).launchable(), packageHint)
        val packageName = when (match) {
            is AppMatch.Found -> match.app.packageName
            is AppMatch.Ambiguous ->
                return say(
                    russian, "«$appName» — это может быть ${match.labels.joinToString(", ")}. Скажите полное название.",
                    "\"$appName\" could be ${match.labels.joinToString(", ")} — say the full name"
                )
            AppMatch.NotFound -> return say(
                russian, "Не нашла приложение «$appName».", "App \"$appName\" not found on this device"
            )
        }
        context.startActivity(
            Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
        (context.getSystemService(Context.ACTIVITY_SERVICE) as ActivityManager).killBackgroundProcesses(packageName)
        return say(
            russian,
            "Свернула. Сам Android не даёт закрывать чужие приложения — «$appName» он остановит в фоне.",
            "Went to the home screen; Android doesn't let an assistant close $appName itself, " +
                "the system will stop it in the background"
        )
    }

    /**
     * "Браузер", "галерея", "сообщения" name a role, not an app: the intent
     * opens whatever the user has chosen for it, Samsung's or Google's alike.
     */
    private fun roleIntent(appName: String): Intent? {
        val name = AppMatcher.normalize(appName)
        return roles.firstOrNull { (words, _) -> words.any { name.startsWith(it) } }?.second?.invoke()
    }

    private fun selector(category: String): () -> Intent =
        { Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, category) }

    private val roles: List<Pair<List<String>, () -> Intent>> = listOf(
        listOf("браузер", "browser", "интернет") to selector(Intent.CATEGORY_APP_BROWSER),
        listOf("сообщени", "смс", "messages", "sms") to selector(Intent.CATEGORY_APP_MESSAGING),
        listOf("галере", "фотографи", "gallery", "photos") to selector(Intent.CATEGORY_APP_GALLERY),
        listOf("контакт", "contacts") to selector(Intent.CATEGORY_APP_CONTACTS),
        listOf("календар", "calendar") to selector(Intent.CATEGORY_APP_CALENDAR),
        listOf("карт", "maps", "навигатор") to selector(Intent.CATEGORY_APP_MAPS),
        listOf("почт", "mail", "email") to selector(Intent.CATEGORY_APP_EMAIL),
        listOf("калькулятор", "calculator") to selector(Intent.CATEGORY_APP_CALCULATOR),
        listOf("плеер", "player") to selector(Intent.CATEGORY_APP_MUSIC),
        listOf("телефон", "звонки", "phone", "dialer") to { Intent(Intent.ACTION_DIAL) },
        listOf("часы", "будильник", "clock") to { Intent(AlarmClock.ACTION_SHOW_ALARMS) },
        listOf("настройки", "settings") to { Intent(android.provider.Settings.ACTION_SETTINGS) }
    )

    /**
     * Rings [number] over the ordinary phone line. Who to call, and whether
     * a messenger call suits better, is decided by
     * [com.friday.ai.core.people.Caller].
     */
    suspend fun dial(number: String, label: String, russian: Boolean): String {
        return try {
            // ACTION_CALL places the call outright; ACTION_DIAL only fills the
            // dialer and waits for a tap, which isn't much use hands-free.
            val canCallDirectly = ContextCompat.checkSelfPermission(
                context, Manifest.permission.CALL_PHONE
            ) == PackageManager.PERMISSION_GRANTED

            val intent = Intent(
                if (canCallDirectly) Intent.ACTION_CALL else Intent.ACTION_DIAL
            ).apply {
                data = Uri.parse("tel:${Uri.encode(number)}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (!canCallDirectly) {
                context.startActivity(intent)
                return say(
                    russian, "Открыла набор номера «$label» — нажмите вызов.",
                    "Ready to call $label — the dialer is open"
                )
            }
            // A placed call puts the audio system in call mode within seconds.
            // Never sent twice: a second ACTION_CALL would be a second call.
            val placed = HandOff.run(
                send = { context.startActivity(intent) },
                happened = { CallState.inCall(context) },
                waitMs = CALL_WAIT_MS,
                retry = false
            )
            if (placed == HandOff.Result.NOT_SEEN) {
                say(
                    russian, "Попросила телефон позвонить «$label», но звонок не начался.",
                    "Asked the phone to call $label, but no call started"
                )
            } else {
                say(russian, "Звоню «$label».", "Calling $label")
            }
        } catch (e: SecurityException) {
            // Permission was revoked between the check and the call.
            Log.w("AppLauncher", "Direct call refused: ${e.message}")
            say(russian, "Не могу позвонить: нет разрешения на звонки.", "Can't place the call — permission denied")
        } catch (e: Exception) {
            say(russian, "Не смогла позвонить: ${e.message}", "Can't make call: ${e.message}")
        }
    }

    /**
     * Saves a calendar event. Writes it straight to the calendar when allowed
     * — a voice assistant that makes you tap "save" afterwards isn't
     * hands-free. Falls back to the calendar app's editor only when the
     * permission is missing.
     */
    fun createCalendarEvent(
        title: String,
        startMillis: Long,
        endMillis: Long,
        reminderMinutes: Int = DateTimeParser.DEFAULT_REMINDER_MINUTES,
        russian: Boolean
    ): String {
        val whenText = whenOf(startMillis, russian)
        calendarWriter.insert(title, startMillis, endMillis, reminderMinutes)?.let {
            val lead = SpokenWhen.lead(reminderMinutes, russian)
            return say(
                russian, "Записала: «$title», $whenText. Напомню $lead.",
                "Saved \"$title\" for $whenText, reminder $lead"
            )
        }

        return try {
            val intent = Intent(Intent.ACTION_INSERT).apply {
                data = CalendarContract.Events.CONTENT_URI
                putExtra(CalendarContract.Events.TITLE, title)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
                putExtra(CalendarContract.Reminders.HAS_ALARM, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            // Only the editor is open: nothing is in the calendar until the owner saves it.
            say(
                russian,
                "Открыла календарь: «$title», $whenText. " +
                    "Нажмите «Сохранить» — сама не могу, нет доступа к календарю.",
                "Opened the calendar with \"$title\" for $whenText — tap Save; " +
                    "I have no calendar access to do it myself"
            )
        } catch (e: Exception) {
            say(russian, "Не смогла создать событие: ${e.message}", "Can't create the event: ${e.message}")
        }
    }

    /**
     * Moves an existing event to a new time, keeping how long it lasts.
     * Finding the event is best-effort: if nothing credible matches, say so
     * rather than moving the wrong thing.
     */
    fun rescheduleEvent(titleHint: String?, newStartMillis: Long, russian: Boolean): String {
        if (!calendarWriter.hasPermission()) {
            return say(
                russian, "Чтобы переносить события, мне нужен доступ к календарю: Настройки → Доступы.",
                "I need calendar access to move events"
            )
        }
        val event = EventMatcher.findBest(titleHint, calendarWriter.upcomingEvents())
            ?: return if (titleHint != null) {
                say(russian, "Не нашла «$titleHint» в календаре.", "I couldn't find \"$titleHint\" in your calendar")
            } else {
                say(russian, "Впереди нет событий, переносить нечего.", "There's nothing upcoming to move")
            }

        val moved = calendarWriter.reschedule(event, newStartMillis)
        val name = event.title.ifBlank { say(russian, "событие", "the event") }
        val whenText = whenOf(newStartMillis, russian)
        return when {
            !moved -> say(russian, "Не смогла перенести «$name».", "Couldn't move \"$name\"")
            event.recurring -> say(
                russian, "Перенесла «$name»: $whenText. Остальные повторы на месте.",
                "Moved \"$name\" to $whenText; the other repeats stay where they are"
            )
            else -> say(russian, "Перенесла «$name»: $whenText.", "Moved \"$name\" to $whenText")
        }
    }

    private fun whenOf(millis: Long, russian: Boolean): String = SpokenWhen.of(
        LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault()), LocalDateTime.now(), russian
    )

    fun setTimer(seconds: Int, label: String?, russian: Boolean): String {
        return try {
            val intent = Intent(AlarmClock.ACTION_SET_TIMER).apply {
                putExtra(AlarmClock.EXTRA_LENGTH, seconds)
                if (label != null) putExtra(AlarmClock.EXTRA_MESSAGE, label)
                // Started without the Clock screen, like an alarm: with the UI
                // shown, a timer could sit waiting for a tap nobody makes.
                putExtra(AlarmClock.EXTRA_SKIP_UI, true)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            say(russian, "Ставлю таймер на ${SpokenWhen.length(seconds, true)}.",
                "Setting a timer for ${SpokenWhen.length(seconds, false)}")
        } catch (e: Exception) {
            say(russian, "Не смогла поставить таймер: ${e.message}", "Can't set timer: ${e.message}")
        }
    }

    /** [on] null flips it. */
    fun setFlashlight(on: Boolean?, russian: Boolean): String {
        return try {
            val cameraId = cameraManager.cameraIdList.firstOrNull()
                ?: return say(russian, "На телефоне нет камеры с фонариком.", "No camera found")
            val target = on ?: !torchOn
            cameraManager.setTorchMode(cameraId, target)
            torchOn = target
            if (target) say(russian, "Фонарик включён.", "Flashlight on")
            else say(russian, "Фонарик выключен.", "Flashlight off")
        } catch (e: Exception) {
            Log.e("AppLauncher", "Flashlight error: ${e.message}")
            say(russian, "Не смогла переключить фонарик: ${e.message}", "Can't toggle flashlight: ${e.message}")
        }
    }

    /**
     * [mapsProvider] is "auto" (default), "google" or "yandex", from Settings.
     *
     * "auto" sends a plain `geo:` link, which every maps app understands, so
     * the phone's own default answers — Google, Yandex, or anything else the
     * user chose in Android. A named provider gets its own deep link. Either
     * way the web version is the fallback when no app can take it.
     */
    fun findNearby(query: String, mapsProvider: String, russian: Boolean): String {
        return try {
            val encoded = Uri.encode(query)
            val intent = when (mapsProvider) {
                "yandex" -> Intent(Intent.ACTION_VIEW, Uri.parse("yandexmaps://maps.yandex.ru/?text=$encoded"))
                "google" -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded"))
                    .setPackage("com.google.android.apps.maps")
                else -> Intent(Intent.ACTION_VIEW, Uri.parse("geo:0,0?q=$encoded"))
            }
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

            if (intent.resolveActivity(context.packageManager) != null) {
                context.startActivity(intent)
            } else {
                val fallbackUrl = if (mapsProvider == "yandex") {
                    "https://yandex.ru/maps/?text=$encoded"
                } else {
                    "https://www.google.com/maps/search/?api=1&query=$encoded"
                }
                context.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(fallbackUrl))
                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
            say(russian, "Ищу рядом: $query.", "Looking for $query nearby")
        } catch (e: Exception) {
            say(russian, "Не смогла открыть карты: ${e.message}", "Can't search maps: ${e.message}")
        }
    }

    fun webSearch(query: String, russian: Boolean): String {
        return try {
            val intent = Intent(Intent.ACTION_WEB_SEARCH).apply {
                putExtra("query", query)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            say(russian, "Ищу «$query».", "Searching for \"$query\"")
        } catch (e: Exception) {
            say(russian, "Не смогла открыть поиск: ${e.message}", "Can't search: ${e.message}")
        }
    }

}
