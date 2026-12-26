package com.friday.ai.service

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.friday.ai.AssistActivity

/** Starts a conversation as the side button does, from a notification. */
object AssistLauncher {
    fun pending(context: Context): PendingIntent = PendingIntent.getActivity(
        context, 0,
        Intent(context, AssistActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    )
}
