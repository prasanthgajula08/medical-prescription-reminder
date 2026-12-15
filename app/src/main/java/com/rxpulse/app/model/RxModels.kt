package com.rxpulse.app.model

import androidx.compose.runtime.Immutable
import kotlinx.serialization.Serializable
import java.time.LocalDate
import java.util.Locale
import java.util.UUID

@Serializable
enum class ThemeMode {
    SYSTEM,
    LIGHT,
    DARK
}

@Serializable
enum class ScanEngineMode {
    AUTO_AI_PREFERRED,
    ON_DEVICE_ONLY
}

@Serializable
enum class MedicationForm(val label: String) {
    TABLET("Tablet"),
    CAPSULE("Capsule"),
    SYRUP("Syrup"),
    DROPS("Drops"),
    INJECTION("Injection"),
    INHALER("Inhaler"),
    TOPICAL("Topical"),
    SOAP("Soap / Wash"),
    LOTION("Lotion"),
    OTHER("Other")
}

@Serializable
enum class MealTiming(val label: String, val shortHint: String) {
    ANYTIME("Anytime", "With or without food"),
    BEFORE_FOOD("Before food", "Take 30 min before meals"),
    AFTER_FOOD("After food", "Take after eating"),
    WITH_FOOD("With food", "Take alongside a meal"),
    EMPTY_STOMACH("Empty stomach", "Take on an empty stomach")
}

@Serializable
enum class VerificationStatus(val badgeLabel: String) {
    VERIFIED_EXACT("Verified"),
    VERIFIED_SUBSTITUTE("Verified • Same Salt"),
    NEEDS_STRIP_PHOTO("Snap Strip to Verify"),
    MISMATCH_ALERT("Check Mismatch"),
    MANUAL("Manual Entry")
}

@Serializable
enum class DoseStatus {
    PENDING,
    TAKEN,
    SKIPPED,
    SNOOZED
}

@Immutable
@Serializable
data class ReminderTime(
    val hour: Int,
    val minute: Int
) : Comparable<ReminderTime> {

    val minutesOfDay: Int
        get() = hour.coerceIn(0, 23) * 60 + minute.coerceIn(0, 59)

    override fun compareTo(other: ReminderTime): Int = minutesOfDay.compareTo(other.minutesOfDay)

    fun formatted24h(): String = String.format(Locale.US, "%02d:%02d", hour.coerceIn(0, 23), minute.coerceIn(0, 59))

    fun formatted12h(): String {
        val h = hour.coerceIn(0, 23)
        val m = minute.coerceIn(0, 59)
        val amPm = if (h < 12) "AM" else "PM"
        val displayHour = when {
            h == 0 -> 12
            h > 12 -> h - 12
            else -> h
        }
        return String.format(Locale.US, "%d:%02d %s", displayHour, m, amPm)
    }

    fun periodBucket(): DayPeriod = when (hour) {
        in 4..11 -> DayPeriod.MORNING
        in 12..16 -> DayPeriod.AFTERNOON
        in 17..20 -> DayPeriod.EVENING
        else -> DayPeriod.BEDTIME
    }
}

enum class DayPeriod(val label: String) {
    MORNING("Morning"),
    AFTERNOON("Afternoon"),
    EVENING("Evening"),
    BEDTIME("Bedtime")
}

@Immutable
@Serializable
data class TimeSlotPreferences(
    val morningHour: Int = 8,
    val morningMinute: Int = 0,
    val afternoonHour: Int = 13,
    val afternoonMinute: Int = 0,
    val eveningHour: Int = 19,
    val eveningMinute: Int = 0,
    val bedtimeHour: Int = 22,
    val bedtimeMinute: Int = 0
) {
    fun morning(): ReminderTime = ReminderTime(morningHour, morningMinute)
    fun afternoon(): ReminderTime = ReminderTime(afternoonHour, afternoonMinute)
    fun evening(): ReminderTime = ReminderTime(eveningHour, eveningMinute)
    fun bedtime(): ReminderTime = ReminderTime(bedtimeHour, bedtimeMinute)
}

@Immutable
@Serializable
data class Medication(
    val id: String = UUID.randomUUID().toString(),
    val prescriptionId: String? = null,
    val name: String,
    val prescribedName: String = "",
    val dispensedBrandName: String = "",
    val genericComposition: String = "",
    val dosage: String = "",
    val form: MedicationForm = MedicationForm.TABLET,
    val times: List<ReminderTime> = listOf(ReminderTime(8, 0)),
    val intervalDays: Int = 1,
    val mealTiming: MealTiming = MealTiming.ANYTIME,
    val bodyAreaOrRoute: String = "",
    val frequencyLabel: String = "Once daily",
    val totalQuantity: Int? = null,
    val durationDays: Int? = null,
    val startDateEpochDay: Long = LocalDate.now().toEpochDay(),
    val instructions: String = "",
    val isActive: Boolean = true,
    val isAsNeeded: Boolean = false,
    val verificationStatus: VerificationStatus = VerificationStatus.MANUAL,
    val verificationNote: String = "",
    val safetyWarnings: List<String> = emptyList(),
    val stripImagePath: String? = null
) {
    val safeIntervalDays: Int
        get() = intervalDays.coerceIn(1, 30)

    fun isScheduledOn(epochDay: Long): Boolean {
        if (!isActive || isAsNeeded || times.isEmpty()) return false
        if (epochDay < startDateEpochDay) return false
        val dur = durationDays
        if (dur != null && epochDay >= startDateEpochDay + dur) return false
        val daysSinceStart = epochDay - startDateEpochDay
        return (daysSinceStart % safeIntervalDays.toLong()) == 0L
    }

    fun remainingDays(todayEpochDay: Long): Int? {
        val dur = durationDays ?: return null
        val endDayExclusive = startDateEpochDay + dur
        return (endDayExclusive - todayEpochDay).toInt().coerceAtLeast(0)
    }

    fun intervalBadge(): String? = when (safeIntervalDays) {
        1 -> null
        2 -> "Alternate days"
        7 -> "Weekly"
        else -> "Every $safeIntervalDays days"
    }
}

@Immutable
@Serializable
data class PrescriptionRecord(
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val doctorName: String = "",
    val clinicName: String = "",
    val clinicalContext: String = "",
    val prescribedDateText: String = "",
    val imagePath: String? = null,
    val stripFrontPaths: List<String> = emptyList(),
    val stripBackPaths: List<String> = emptyList(),
    val rawExtractedText: String = "",
    val engineUsed: String = "On-Device OCR",
    val createdAtEpochMs: Long = System.currentTimeMillis()
)

@Immutable
@Serializable
data class DoseLogEntry(
    val doseKey: String,
    val medicationId: String,
    val epochDay: Long,
    val hour: Int,
    val minute: Int,
    val status: DoseStatus,
    val updatedAtEpochMs: Long = System.currentTimeMillis()
)

@Immutable
@Serializable
data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val useDynamicColor: Boolean = true,
    val autoCheckUpdates: Boolean = true,
    val updateRepoSlug: String = "prasanthgajula08/medical-prescription-reminder",
    val scanEngineMode: ScanEngineMode = ScanEngineMode.AUTO_AI_PREFERRED,
    val geminiApiKey: String = "",
    val geminiModel: String = "gemini-4-hydrogen",
    val timeSlots: TimeSlotPreferences = TimeSlotPreferences(),
    val snoozeMinutes: Int = 15
)

@Immutable
@Serializable
data class RxDatabaseSnapshot(
    val prescriptions: List<PrescriptionRecord> = emptyList(),
    val medications: List<Medication> = emptyList(),
    val doseLogs: List<DoseLogEntry> = emptyList(),
    val settings: AppSettings = AppSettings()
)

@Immutable
data class DraftMedication(
    val tempId: String = UUID.randomUUID().toString(),
    val name: String,
    val prescribedName: String = "",
    val dispensedBrandName: String = "",
    val genericComposition: String = "",
    val dosage: String = "",
    val form: MedicationForm = MedicationForm.TABLET,
    val times: List<ReminderTime> = listOf(ReminderTime(8, 0)),
    val intervalDays: Int = 1,
    val mealTiming: MealTiming = MealTiming.ANYTIME,
    val bodyAreaOrRoute: String = "",
    val frequencyLabel: String = "Once daily",
    val totalQuantity: Int? = null,
    val durationDays: Int? = null,
    val instructions: String = "",
    val isAsNeeded: Boolean = false,
    val verificationStatus: VerificationStatus = VerificationStatus.NEEDS_STRIP_PHOTO,
    val verificationNote: String = "",
    val safetyWarnings: List<String> = emptyList(),
    val stripImagePath: String? = null,
    val confidenceNote: String = ""
)

@Immutable
data class ParsedPrescriptionDraft(
    val doctorName: String = "",
    val clinicName: String = "",
    val clinicalContext: String = "",
    val prescribedDateText: String = "",
    val rawExtractedText: String = "",
    val engineUsed: String = "On-Device OCR",
    val imagePath: String? = null,
    val stripFrontPaths: List<String> = emptyList(),
    val stripBackPaths: List<String> = emptyList(),
    val medications: List<DraftMedication> = emptyList(),
    val warnings: List<String> = emptyList(),
    val safetyAlerts: List<String> = emptyList()
) {
    val unverifiedCount: Int
        get() = medications.count {
            it.verificationStatus == VerificationStatus.NEEDS_STRIP_PHOTO ||
                it.verificationStatus == VerificationStatus.MISMATCH_ALERT
        }

    val mismatchCount: Int
        get() = medications.count { it.verificationStatus == VerificationStatus.MISMATCH_ALERT }
}

@Immutable
data class ScheduledDoseItem(
    val doseKey: String,
    val medication: Medication,
    val time: ReminderTime,
    val status: DoseStatus,
    val epochDay: Long
)

@Immutable
data class AdherenceSummary(
    val totalToday: Int,
    val takenToday: Int,
    val skippedToday: Int,
    val pendingToday: Int,
    val adherencePercent: Int,
    val nextDue: ScheduledDoseItem?,
    val unverifiedMedicationCount: Int = 0
)

object DoseKeys {
    fun build(medicationId: String, epochDay: Long, time: ReminderTime): String {
        return "${medicationId}_${epochDay}_${time.hour}_${time.minute}"
    }

    fun alarmRequestCode(medicationId: String, time: ReminderTime): Int {
        return ("${medicationId}_${time.hour}_${time.minute}".hashCode() and 0x7FFFFFFF)
    }
}
