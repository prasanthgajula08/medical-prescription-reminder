package com.rxpulse.app.data

import android.content.Context
import com.rxpulse.app.model.AdherenceSummary
import com.rxpulse.app.model.AppSettings
import com.rxpulse.app.model.DoseKeys
import com.rxpulse.app.model.DoseLogEntry
import com.rxpulse.app.model.DoseStatus
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.PrescriptionRecord
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.RxDatabaseSnapshot
import com.rxpulse.app.model.ScheduledDoseItem
import com.rxpulse.app.model.VerificationStatus
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.LocalTime

class RxStorage(context: Context) {

    private val appContext = context.applicationContext
    private val dbFile = File(appContext.filesDir, "rxpulse_db.json")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = false
    }

    private val lock = Any()
    private val _state = MutableStateFlow(loadFromDisk())
    val state: StateFlow<RxDatabaseSnapshot> = _state.asStateFlow()

    val currentSnapshot: RxDatabaseSnapshot
        get() = _state.value

    private fun loadFromDisk(): RxDatabaseSnapshot {
        if (!dbFile.exists()) return RxDatabaseSnapshot()
        return runCatching {
            val raw = dbFile.readText()
            if (raw.isBlank()) RxDatabaseSnapshot()
            else {
                val parsed = json.decodeFromString<RxDatabaseSnapshot>(raw)
                // Auto-migrate deprecated gemini-2.5-flash default to gemini-4-hydrogen
                if (parsed.settings.geminiModel.trim().equals("gemini-2.5-flash", ignoreCase = true)) {
                    parsed.copy(settings = parsed.settings.copy(geminiModel = "gemini-4-hydrogen"))
                } else {
                    parsed
                }
            }
        }.getOrDefault(RxDatabaseSnapshot())
    }

    private fun updateAndPersist(transform: (RxDatabaseSnapshot) -> RxDatabaseSnapshot): RxDatabaseSnapshot {
        synchronized(lock) {
            val updated = transform(_state.value)
            _state.value = updated
            runCatching {
                val temp = File(appContext.filesDir, "rxpulse_db.json.tmp")
                temp.writeText(json.encodeToString(updated))
                if (!temp.renameTo(dbFile)) {
                    temp.copyTo(dbFile, overwrite = true)
                    temp.delete()
                }
            }
            return updated
        }
    }

    fun updateSettings(transform: (AppSettings) -> AppSettings): AppSettings {
        return updateAndPersist { db ->
            db.copy(settings = transform(db.settings))
        }.settings
    }

    fun savePrescriptionWithMedications(
        prescription: PrescriptionRecord?,
        medications: List<Medication>
    ): RxDatabaseSnapshot {
        return updateAndPersist { db ->
            val updatedPrescriptions = if (prescription != null) {
                listOf(prescription) + db.prescriptions.filterNot { it.id == prescription.id }
            } else {
                db.prescriptions
            }
            val newIds = medications.map { it.id }.toSet()
            val updatedMeds = medications + db.medications.filterNot { it.id in newIds }
            db.copy(
                prescriptions = updatedPrescriptions,
                medications = updatedMeds
            )
        }
    }

    fun updateMedicationsAndPrescription(
        prescription: PrescriptionRecord?,
        updatedMedications: List<Medication>
    ): RxDatabaseSnapshot {
        return updateAndPersist { db ->
            val byId = updatedMedications.associateBy { it.id }
            val mergedMeds = db.medications.map { med -> byId[med.id] ?: med }
            val extraNew = updatedMedications.filter { m -> db.medications.none { it.id == m.id } }
            val updatedPrescriptions = if (prescription != null) {
                db.prescriptions.map { rx -> if (rx.id == prescription.id) prescription else rx }
            } else {
                db.prescriptions
            }
            db.copy(
                prescriptions = updatedPrescriptions,
                medications = extraNew + mergedMeds
            )
        }
    }

    fun upsertMedication(medication: Medication): RxDatabaseSnapshot {
        return updateAndPersist { db ->
            val existingIndex = db.medications.indexOfFirst { it.id == medication.id }
            val updatedMeds = if (existingIndex >= 0) {
                db.medications.toMutableList().apply { set(existingIndex, medication) }
            } else {
                listOf(medication) + db.medications
            }
            db.copy(medications = updatedMeds)
        }
    }

    fun toggleMedicationActive(medicationId: String): Medication? {
        var result: Medication? = null
        updateAndPersist { db ->
            val updatedMeds = db.medications.map { med ->
                if (med.id == medicationId) {
                    med.copy(isActive = !med.isActive).also { result = it }
                } else {
                    med
                }
            }
            db.copy(medications = updatedMeds)
        }
        return result
    }

    fun deleteMedication(medicationId: String): RxDatabaseSnapshot {
        return updateAndPersist { db ->
            db.copy(
                medications = db.medications.filterNot { it.id == medicationId },
                doseLogs = db.doseLogs.filterNot { it.medicationId == medicationId }
            )
        }
    }

    fun deletePrescription(prescriptionId: String, alsoDeleteLinkedMeds: Boolean): RxDatabaseSnapshot {
        return updateAndPersist { db ->
            val target = db.prescriptions.firstOrNull { it.id == prescriptionId }
            target?.let { rx ->
                rx.imagePath?.let { path -> runCatching { File(path).delete() } }
                rx.stripFrontPaths.forEach { path -> runCatching { File(path).delete() } }
                rx.stripBackPaths.forEach { path -> runCatching { File(path).delete() } }
            }
            val remainingMeds = if (alsoDeleteLinkedMeds) {
                db.medications.filterNot { it.prescriptionId == prescriptionId }
            } else {
                db.medications.map { med ->
                    if (med.prescriptionId == prescriptionId) med.copy(prescriptionId = null) else med
                }
            }
            val remainingMedIds = remainingMeds.map { it.id }.toSet()
            db.copy(
                prescriptions = db.prescriptions.filterNot { it.id == prescriptionId },
                medications = remainingMeds,
                doseLogs = db.doseLogs.filter { it.medicationId in remainingMedIds }
            )
        }
    }

    fun setDoseStatus(
        medicationId: String,
        epochDay: Long,
        time: ReminderTime,
        status: DoseStatus
    ): RxDatabaseSnapshot {
        val key = DoseKeys.build(medicationId, epochDay, time)
        return updateAndPersist { db ->
            val filtered = db.doseLogs.filterNot { it.doseKey == key }
            val cutoffDay = epochDay - 60L
            val trimmed = filtered.filter { it.epochDay >= cutoffDay }
            val nextLogs = if (status == DoseStatus.PENDING) {
                trimmed
            } else {
                trimmed + DoseLogEntry(
                    doseKey = key,
                    medicationId = medicationId,
                    epochDay = epochDay,
                    hour = time.hour,
                    minute = time.minute,
                    status = status,
                    updatedAtEpochMs = System.currentTimeMillis()
                )
            }
            db.copy(doseLogs = nextLogs)
        }
    }

    fun reloadFromDisk(): RxDatabaseSnapshot {
        synchronized(lock) {
            val fresh = loadFromDisk()
            _state.value = fresh
            return fresh
        }
    }

    companion object {
        fun buildDailySchedule(
            snapshot: RxDatabaseSnapshot,
            epochDay: Long = LocalDate.now().toEpochDay()
        ): List<ScheduledDoseItem> {
            val statusByKey = snapshot.doseLogs
                .filter { it.epochDay == epochDay }
                .associateBy { it.doseKey }

            return snapshot.medications
                .filter { it.isScheduledOn(epochDay) }
                .flatMap { med ->
                    med.times.sorted().map { time ->
                        val key = DoseKeys.build(med.id, epochDay, time)
                        val status = statusByKey[key]?.status ?: DoseStatus.PENDING
                        ScheduledDoseItem(
                            doseKey = key,
                            medication = med,
                            time = time,
                            status = status,
                            epochDay = epochDay
                        )
                    }
                }
                .sortedWith(compareBy<ScheduledDoseItem> { it.time.minutesOfDay }.thenBy { it.medication.name.lowercase() })
        }

        fun computeAdherence(
            items: List<ScheduledDoseItem>,
            allMedications: List<Medication> = emptyList(),
            nowTime: LocalTime = LocalTime.now()
        ): AdherenceSummary {
            val total = items.size
            val taken = items.count { it.status == DoseStatus.TAKEN }
            val skipped = items.count { it.status == DoseStatus.SKIPPED }
            val pending = items.count { it.status == DoseStatus.PENDING || it.status == DoseStatus.SNOOZED }
            val pct = if (total == 0) 100 else ((taken * 100f) / total).toInt().coerceIn(0, 100)
            val nowMinutes = nowTime.hour * 60 + nowTime.minute
            val nextUpcoming = items
                .filter { it.status == DoseStatus.PENDING || it.status == DoseStatus.SNOOZED }
                .firstOrNull { it.time.minutesOfDay >= nowMinutes }
                ?: items.firstOrNull { it.status == DoseStatus.PENDING || it.status == DoseStatus.SNOOZED }

            val unverified = allMedications.count {
                it.isActive && (
                    it.verificationStatus == VerificationStatus.NEEDS_STRIP_PHOTO ||
                        it.verificationStatus == VerificationStatus.MISMATCH_ALERT
                    )
            }

            return AdherenceSummary(
                totalToday = total,
                takenToday = taken,
                skippedToday = skipped,
                pendingToday = pending,
                adherencePercent = pct,
                nextDue = nextUpcoming,
                unverifiedMedicationCount = unverified
            )
        }
    }
}
