package com.friday.ai.core

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log

object Network {

    /** True when there is no network that leads to the internet. */
    fun offline(context: Context): Boolean = try {
        val manager = context.getSystemService(ConnectivityManager::class.java)
        val caps = manager.getNetworkCapabilities(manager.activeNetwork)
        caps == null || !caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    } catch (e: SecurityException) {
        Log.w("Network", "Could not read connectivity: ${e.message}")
        false
    }
}
