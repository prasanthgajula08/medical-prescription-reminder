package com.rxpulse.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rxpulse.app.RxPulseApplication

class BootRescheduleReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        if (
            action == Intent.ACTION_BOOT_COMPLETED ||
            action == Intent.ACTION_TIME_CHANGED ||
            action == Intent.ACTION_TIMEZONE_CHANGED ||
            action == Intent.ACTION_MY_PACKAGE_REPLACED
        ) {
            val app = context.applicationContext as? RxPulseApplication ?: return
            val snapshot = app.storage.reloadFromDisk()
            ReminderScheduler.ensureNotificationChannel(context)
            ReminderScheduler.rescheduleAll(context, snapshot.medications)
        }
    }
}
