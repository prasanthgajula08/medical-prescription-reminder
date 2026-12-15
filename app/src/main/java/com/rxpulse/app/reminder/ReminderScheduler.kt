package com.rxpulse.app.reminder

import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import com.rxpulse.app.R
import com.rxpulse.app.model.DoseKeys
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.ui.MainActivity
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

object ReminderScheduler {

    const val CHANNEL_ID = "rxpulse_med_reminders"
    const val EXTRA_MED_ID = "extra_med_id"
    const val EXTRA_MED_NAME = "extra_med_name"
    const val EXTRA_MED_DOSAGE = "extra_med_dosage"
    const val EXTRA_MEAL_HINT = "extra_meal_hint"
    const val EXTRA_HOUR = "extra_hour"
    const val EXTRA_MINUTE = "extra_minute"
    const val EXTRA_EPOCH_DAY = "extra_epoch_day"
    const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    const val EXTRA_IS_SNOOZE = "extra_is_snooze"

    const val ACTION_MARK_TAKEN = "com.rxpulse.app.action.MARK_TAKEN"
    const val ACTION_SKIP_DOSE = "com.rxpulse.app.action.SKIP_DOSE"
    const val ACTION_SNOOZE_DOSE = "com.rxpulse.app.action.SNOOZE_DOSE"

    fun ensureNotificationChannel(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val existing = manager.getNotificationChannel(CHANNEL_ID)
        if (existing != null) return

        val channel = NotificationChannel(
            CHANNEL_ID,
            "Medication Reminders",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Scheduled prescription medication alarms with Taken and Snooze actions"
            enableVibration(true)
            vibrationPattern = longArrayOf(0, 250, 150, 250)
        }
        manager.createNotificationChannel(channel)
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    fun rescheduleAll(context: Context, medications: List<Medication>) {
        medications.forEach { med ->
            if (med.isActive && !med.isAsNeeded) {
                scheduleMedication(context, med)
            } else {
                cancelMedication(context, med)
            }
        }
    }

    fun scheduleMedication(context: Context, medication: Medication) {
        cancelMedication(context, medication)
        if (!medication.isActive || medication.isAsNeeded) return

        val now = LocalDateTime.now()
        val zone = ZoneId.systemDefault()
        medication.times.forEach { time ->
            val nextDateTime = computeNextTriggerDateTime(medication, time, now) ?: return@forEach
            val triggerMillis = nextDateTime.atZone(zone).toInstant().toEpochMilli()
            scheduleSingleAlarm(
                context = context,
                medication = medication,
                time = time,
                epochDay = nextDateTime.toLocalDate().toEpochDay(),
                triggerAtMillis = triggerMillis,
                isSnooze = false
            )
        }
    }

    fun scheduleSnooze(
        context: Context,
        medication: Medication,
        time: ReminderTime,
        epochDay: Long,
        snoozeMinutes: Int
    ) {
        val triggerAtMillis = System.currentTimeMillis() + snoozeMinutes.coerceIn(5, 60) * 60_000L
        scheduleSingleAlarm(
            context = context,
            medication = medication,
            time = time,
            epochDay = epochDay,
            triggerAtMillis = triggerAtMillis,
            isSnooze = true
        )
    }

    fun cancelMedication(context: Context, medication: Medication) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        medication.times.forEach { time ->
            val reqCode = DoseKeys.alarmRequestCode(medication.id, time)
            val pi = buildAlarmPendingIntent(
                context = context,
                requestCode = reqCode,
                medication = medication,
                time = time,
                epochDay = LocalDate.now().toEpochDay(),
                isSnooze = false
            )
            alarmManager.cancel(pi)
            pi.cancel()
        }
    }

    internal fun computeNextTriggerDateTime(
        medication: Medication,
        time: ReminderTime,
        now: LocalDateTime
    ): LocalDateTime? {
        if (!medication.isActive || medication.isAsNeeded) return null
        val startDate = LocalDate.ofEpochDay(medication.startDateEpochDay)
        val endDateExclusive = medication.durationDays?.let { startDate.plusDays(it.toLong()) }
        val interval = medication.safeIntervalDays.toLong()

        var candidateDate = if (now.toLocalDate().isBefore(startDate)) startDate else now.toLocalDate()

        // Align candidateDate onto the medication's intervalDays grid (e.g. alternate days = every 2 days)
        val daysOffset = candidateDate.toEpochDay() - startDate.toEpochDay()
        val remainder = daysOffset % interval
        if (remainder != 0L) {
            candidateDate = candidateDate.plusDays(interval - remainder)
        }

        var candidate = candidateDate.atTime(time.hour.coerceIn(0, 23), time.minute.coerceIn(0, 59))
        if (!candidate.isAfter(now)) {
            candidateDate = candidateDate.plusDays(interval)
            candidate = candidateDate.atTime(time.hour.coerceIn(0, 23), time.minute.coerceIn(0, 59))
        }

        if (endDateExclusive != null && !candidateDate.isBefore(endDateExclusive)) {
            return null
        }
        return candidate
    }

    private fun scheduleSingleAlarm(
        context: Context,
        medication: Medication,
        time: ReminderTime,
        epochDay: Long,
        triggerAtMillis: Long,
        isSnooze: Boolean
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val baseCode = DoseKeys.alarmRequestCode(medication.id, time)
        val reqCode = if (isSnooze) (baseCode xor 0x3F3F) and 0x7FFFFFFF else baseCode
        val pi = buildAlarmPendingIntent(
            context = context,
            requestCode = reqCode,
            medication = medication,
            time = time,
            epochDay = epochDay,
            isSnooze = isSnooze
        )

        val canExact = canScheduleExactAlarms(context)
        if (canExact) {
            runCatching {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }.onFailure {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
            }
        } else {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pi)
        }
    }

    private fun buildAlarmPendingIntent(
        context: Context,
        requestCode: Int,
        medication: Medication,
        time: ReminderTime,
        epochDay: Long,
        isSnooze: Boolean
    ): PendingIntent {
        val intent = Intent(context, MedicationAlarmReceiver::class.java).apply {
            putExtra(EXTRA_MED_ID, medication.id)
            putExtra(EXTRA_MED_NAME, medication.name)
            putExtra(EXTRA_MED_DOSAGE, medication.dosage)
            putExtra(EXTRA_MEAL_HINT, medication.mealTiming.label)
            putExtra(EXTRA_HOUR, time.hour)
            putExtra(EXTRA_MINUTE, time.minute)
            putExtra(EXTRA_EPOCH_DAY, epochDay)
            putExtra(EXTRA_NOTIFICATION_ID, requestCode)
            putExtra(EXTRA_IS_SNOOZE, isSnooze)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun showReminderNotification(
        context: Context,
        notificationId: Int,
        medicationId: String,
        medicationName: String,
        dosage: String,
        mealHint: String,
        hour: Int,
        minute: Int,
        epochDay: Long,
        snoozeMinutes: Int,
        genericComposition: String = "",
        bodyAreaOrRoute: String = "",
        stripImagePath: String? = null,
        isTest: Boolean = false
    ) {
        ensureNotificationChannel(context)
        val time = ReminderTime(hour, minute)
        val title = if (dosage.isNotBlank()) "$medicationName • $dosage" else medicationName
        val subtitle = buildString {
            append("Scheduled for ${time.formatted12h()}")
            if (bodyAreaOrRoute.isNotBlank()) append(" • $bodyAreaOrRoute")
            if (mealHint.isNotBlank() && mealHint != "Anytime") append(" • $mealHint")
            if (genericComposition.isNotBlank()) append("\nSalt: $genericComposition")
            if (isTest) append(" (Test Alert)")
        }

        val openAppIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            context,
            notificationId,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val stripBitmap = stripImagePath?.let { path ->
            val file = File(path)
            if (file.exists()) runCatching { BitmapFactory.decodeFile(file.absolutePath) }.getOrNull() else null
        }

        val builder = NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_rx_pulse)
            .setContentTitle(title)
            .setContentText(subtitle.lineSequence().firstOrNull().orEmpty())
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(contentPi)

        if (stripBitmap != null) {
            builder
                .setLargeIcon(stripBitmap)
                .setStyle(
                    NotificationCompat.BigPictureStyle()
                        .bigPicture(stripBitmap)
                        .setSummaryText(subtitle)
                )
        } else {
            builder.setStyle(NotificationCompat.BigTextStyle().bigText(subtitle))
        }

        if (!isTest) {
            val takenPi = buildActionPendingIntent(
                context, ACTION_MARK_TAKEN, notificationId + 1, notificationId,
                medicationId, hour, minute, epochDay
            )
            val snoozePi = buildActionPendingIntent(
                context, ACTION_SNOOZE_DOSE, notificationId + 2, notificationId,
                medicationId, hour, minute, epochDay
            )
            val skipPi = buildActionPendingIntent(
                context, ACTION_SKIP_DOSE, notificationId + 3, notificationId,
                medicationId, hour, minute, epochDay
            )
            builder
                .addAction(0, "Taken", takenPi)
                .addAction(0, "Snooze ${snoozeMinutes}m", snoozePi)
                .addAction(0, "Skip", skipPi)
        }

        runCatching {
            NotificationManagerCompat.from(context).notify(notificationId, builder.build())
        }
    }

    private fun buildActionPendingIntent(
        context: Context,
        action: String,
        requestCode: Int,
        notificationId: Int,
        medicationId: String,
        hour: Int,
        minute: Int,
        epochDay: Long
    ): PendingIntent {
        val intent = Intent(context, ReminderActionReceiver::class.java).apply {
            this.action = action
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
            putExtra(EXTRA_MED_ID, medicationId)
            putExtra(EXTRA_HOUR, hour)
            putExtra(EXTRA_MINUTE, minute)
            putExtra(EXTRA_EPOCH_DAY, epochDay)
        }
        return PendingIntent.getBroadcast(
            context,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}
