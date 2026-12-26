package com.friday.ai.service.proactive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.friday.ai.core.proactive.Suggestion
import com.friday.ai.core.proactive.SuggestionKind
import com.friday.ai.data.local.dao.PromiseDao
import com.friday.ai.service.AssistLauncher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import org.koin.java.KoinJavaComponent.get

/** A suggestion shown instead of said, with a way to finish it or never see its kind again. */
object ProactiveNotification {

    private const val TAG = "Proactive"
    private const val CHANNEL_ID = "friday_initiative"
    private const val NOTIFICATION_BASE_ID = 5_100

    const val ACTION_DONE = "com.friday.ai.SUGGESTION_DONE"
    const val ACTION_MUTE = "com.friday.ai.SUGGESTION_MUTE"
    const val EXTRA_KIND = "kind"
    const val EXTRA_PROMISE = "promise"

    fun show(context: Context, s: Suggestion, russian: Boolean) {
        fun say(ru: String, en: String) = if (russian) ru else en
        val manager = context.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Инициатива Пятницы", NotificationManager.IMPORTANCE_DEFAULT)
                    .apply { lockscreenVisibility = Notification.VISIBILITY_PRIVATE }
            )
        }
        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle(say("Пятница", "Friday"))
            .setContentText(s.text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(s.text))
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            // It is about the owner's day: a locked phone shows only that there is something.
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            // A tap is the start of an answer: Friday listens.
            .setContentIntent(AssistLauncher.pending(context))
            .setAutoCancel(true)
        if (s.promiseId != null) builder.addAction(0, say("Готово", "Done"), act(context, s, ACTION_DONE))
        builder.addAction(0, say("Не напоминать о таком", "Don't bring this up"), act(context, s, ACTION_MUTE))
        try {
            manager.notify(id(s.kind), builder.build())
        } catch (e: SecurityException) {
            Log.w(TAG, "Notification refused: ${e.message}")
        }
    }

    fun dismiss(context: Context, kind: SuggestionKind) =
        context.getSystemService(NotificationManager::class.java).cancel(id(kind))

    private fun id(kind: SuggestionKind) = NOTIFICATION_BASE_ID + kind.ordinal

    private fun act(context: Context, s: Suggestion, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, id(s.kind),
        Intent(context, ProactiveReceiver::class.java).setAction(action)
            .putExtra(EXTRA_KIND, s.kind.key).putExtra(EXTRA_PROMISE, s.promiseId ?: 0L),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}

/** "Готово" and "Не напоминать о таком". */
class ProactiveReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val key = intent.getStringExtra(ProactiveNotification.EXTRA_KIND)
        val kind = SuggestionKind.entries.firstOrNull { it.key == key } ?: return
        ProactiveNotification.dismiss(context, kind)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val promise = intent.getLongExtra(ProactiveNotification.EXTRA_PROMISE, 0L)
                when (intent.action) {
                    ProactiveNotification.ACTION_MUTE ->
                        get<ProactiveLog>(ProactiveLog::class.java).mute(kind, muted = true)
                    ProactiveNotification.ACTION_DONE ->
                        if (promise != 0L) get<PromiseDao>(PromiseDao::class.java).markDone(promise)
                }
            } finally {
                pending.finish()
            }
        }
    }
}
