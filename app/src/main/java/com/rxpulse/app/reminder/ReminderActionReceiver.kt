package com.rxpulse.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import com.rxpulse.app.RxPulseApplication
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.ReminderTime
import java.time.LocalDate

class ReminderActionReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? RxPulseApplication ?: return
        val storage = app.storage
        val snapshot = storage.reloadFromDisk()

        val medId = intent.getStringExtra(ReminderScheduler.EXTRA_MED_ID).orEmpty()
        val hour = intent.getIntExtra(ReminderScheduler.EXTRA_HOUR, 8)
        val minute = intent.getIntExtra(ReminderScheduler.EXTRA_MINUTE, 0)
        val epochDay = intent.getLongExtra(ReminderScheduler.EXTRA_EPOCH_DAY, LocalDate.now().toEpochDay())
        val notificationId = intent.getIntExtra(ReminderScheduler.EXTRA_NOTIFICATION_ID, -1)
        val time = ReminderTime(hour, minute)

        when (intent.action) {
            ReminderScheduler.ACTION_MARK_TAKEN -> {
                if (medId.isNotBlank()) {
                    storage.setDoseStatus(medId, epochDay, time, DoseStatus.TAKEN)
                }
            }

            ReminderScheduler.ACTION_SKIP_DOSE -> {
                if (medId.isNotBlank()) {
                    storage.setDoseStatus(medId, epochDay, time, DoseStatus.SKIPPED)
                }
            }

            ReminderScheduler.ACTION_SNOOZE_DOSE -> {
                val med = snapshot.medications.firstOrNull { it.id == medId }
                if (med != null) {
                    storage.setDoseStatus(medId, epochDay, time, DoseStatus.SNOOZED)
                    ReminderScheduler.scheduleSnooze(
                        context = context,
                        medication = med,
                        time = time,
                        epochDay = epochDay,
                        snoozeMinutes = snapshot.settings.snoozeMinutes
                    )
                }
            }
        }

        if (notificationId != -1) {
            runCatching { NotificationManagerCompat.from(context).cancel(notificationId) }
        }
    }
}
