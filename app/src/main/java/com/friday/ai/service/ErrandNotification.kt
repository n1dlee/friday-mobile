package com.friday.ai.service

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.friday.ai.core.ErrandPlaces
import com.friday.ai.data.local.dao.ErrandDao
import com.friday.ai.data.local.entity.ErrandEntity
import com.friday.ai.data.remote.NearbyPlacesService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

/** "Тут рядом магазин": the prompt for one errand, with a way to finish it, put it off, or go there. */
object ErrandNotification {

    private const val TAG = "ErrandNotification"
    private const val CHANNEL_ID = "friday_errands"
    private const val NOTIFICATION_BASE_ID = 3000

    const val ACTION_DONE = "com.friday.ai.ERRAND_DONE"
    const val ACTION_LATER = "com.friday.ai.ERRAND_LATER"
    const val EXTRA_ID = "errand"

    fun show(
        context: Context,
        errand: ErrandEntity,
        nearest: NearbyPlacesService.Place,
        count: Int,
        russian: Boolean
    ) {
        fun say(ru: String, en: String) = if (russian) ru else en
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_ID, say("Дела рядом", "Errand reminders"), NotificationManager.IMPORTANCE_DEFAULT
                )
            )
        }
        val text = ErrandPlaces.nearbyPrompt(errand.what, nearest.distanceMeters, count, russian)
        val map = map(context, errand.id, nearest)
        val notification = NotificationCompat.Builder(context, CHANNEL_ID)
            .setContentTitle("Friday")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setSmallIcon(android.R.drawable.ic_dialog_map)
            .setContentIntent(map)
            .addAction(0, say("Готово", "Done"), act(context, errand.id, ACTION_DONE))
            .addAction(0, say("Позже", "Later"), act(context, errand.id, ACTION_LATER))
            .addAction(0, say("На карте", "Map"), map)
            .setAutoCancel(true)
            .build()
        manager.notify(notificationId(errand.id), notification)
        Log.i(TAG, "Prompted about an errand, nearest ${nearest.distanceMeters} m")
    }

    fun dismiss(context: Context, errandId: Long) {
        (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager).cancel(notificationId(errandId))
    }

    private fun notificationId(errandId: Long) = NOTIFICATION_BASE_ID + errandId.toInt()

    private fun act(context: Context, errandId: Long, action: String): PendingIntent = PendingIntent.getBroadcast(
        context, errandId.toInt(),
        Intent(context, ErrandActionReceiver::class.java).setAction(action).putExtra(EXTRA_ID, errandId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )

    /** The place itself, in whatever maps app the owner uses. */
    private fun map(context: Context, errandId: Long, place: NearbyPlacesService.Place): PendingIntent {
        val at = "${place.latitude},${place.longitude}"
        val uri = Uri.parse("geo:$at?q=$at(${Uri.encode(place.name)})")
        return PendingIntent.getActivity(
            context, errandId.toInt(), Intent(Intent.ACTION_VIEW, uri),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/** "Готово" and "Позже" on an errand's notification. */
class ErrandActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val id = intent.getLongExtra(ErrandNotification.EXTRA_ID, 0L)
        if (id == 0L) return
        ErrandNotification.dismiss(context, id)
        val pending = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val errands: ErrandDao = org.koin.java.KoinJavaComponent.get(ErrandDao::class.java)
                when (intent.action) {
                    ErrandNotification.ACTION_DONE -> errands.markDone(id)
                    ErrandNotification.ACTION_LATER -> errands.snooze(id, System.currentTimeMillis() + LATER_MS)
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        const val LATER_MS = 4 * 60 * 60 * 1000L
    }
}
