package com.lotus.homedrop

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Restarts background receiving after the phone reboots, if the user had it switched on. */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        try {
            ReceiveMode.restore(context)
        } catch (e: Exception) {
            // Nothing sensible to do at boot if storage is unreadable.
        }
    }
}
