package com.rxpulse.app.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.rxpulse.app.RxPulseApplication
import java.time.LocalDate

class MedicationAlarmReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val app = context.applicationContext as? RxPulseApplication ?: return
        val storage = app.storage
        val snapshot = storage.reloadFromDisk()

        val medId = intent.getStringExtra(ReminderScheduler.EXTRA_MED_ID).orEmpty()
        val hour = intent.getIntExtra(ReminderScheduler.EXTRA_HOUR, 8)
        val minute = intent.getIntExtra(ReminderScheduler.EXTRA_MINUTE, 0)
        val epochDay = intent.getLongExtra(ReminderScheduler.EXTRA_EPOCH_DAY, LocalDate.now().toEpochDay())
        val notificationId = intent.getIntExtra(ReminderScheduler.EXTRA_NOTIFICATION_ID, medId.hashCode())
        val isSnooze = intent.getBooleanExtra(ReminderScheduler.EXTRA_IS_SNOOZE, false)

        val med = snapshot.medications.firstOrNull { it.id == medId }
        val medName = med?.name ?: intent.getStringExtra(ReminderScheduler.EXTRA_MED_NAME).orEmpty().ifBlank { "Medication" }
        val dosage = med?.dosage ?: intent.getStringExtra(ReminderScheduler.EXTRA_MED_DOSAGE).orEmpty()
        val mealHint = med?.mealTiming?.label ?: intent.getStringExtra(ReminderScheduler.EXTRA_MEAL_HINT).orEmpty()

        if (med == null || med.isActive) {
            ReminderScheduler.showReminderNotification(
                context = context,
                notificationId = notificationId,
                medicationId = medId,
                medicationName = medName,
                dosage = dosage,
                mealHint = mealHint,
                hour = hour,
                minute = minute,
                epochDay = epochDay,
                snoozeMinutes = snapshot.settings.snoozeMinutes,
                genericComposition = med?.genericComposition.orEmpty(),
                bodyAreaOrRoute = med?.bodyAreaOrRoute.orEmpty(),
                stripImagePath = med?.stripImagePath
            )
        }

        if (med != null && med.isActive && !isSnooze) {
            ReminderScheduler.scheduleMedication(context, med)
        }
    }
}
