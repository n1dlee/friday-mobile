package com.friday.ai.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings

/**
 * Where the phone's digital assistant is chosen (the one the side button
 * calls). Older or unusual phones only have the voice input screen.
 */
fun openDefaultAssistantSettings(context: Context) {
    fun open(action: String) = runCatching {
        context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess
    if (!open(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)) open(Settings.ACTION_VOICE_INPUT_SETTINGS)
}

/** Where Friday is allowed to show over the lock screen (its own grant since Android 14). */
fun openFullScreenSettings(context: Context) {
    val intent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT, Uri.parse("package:${context.packageName}"))
    } else {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
    }
    context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
