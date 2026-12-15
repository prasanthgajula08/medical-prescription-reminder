package com.rxpulse.app

import android.net.Uri
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.rxpulse.app.data.RxStorage
import com.rxpulse.app.model.AppSettings
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ScanEngineMode
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.reminder.ReminderScheduler
import com.rxpulse.app.scanner.PrescriptionProcessor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

@RunWith(AndroidJUnit4::class)
class PrescriptionE2EInstrumentedTest {

    private val tag = "RxPulseE2E"

    @Test
    fun happyPathPrintedRxPlusStripsAndBillFullPipeline() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        File(context.filesDir, "rxpulse_db.json").delete()
        val processor = PrescriptionProcessor(context)
        val settings = AppSettings(scanEngineMode = ScanEngineMode.ON_DEVICE_ONLY)

        val testDir = File(context.filesDir, "RxPulseTest")
        val rxFile = File(testDir, "sample_printed_rx.jpg")
        val stripBackFile = File(testDir, "sample_strips_back.jpg")
        val billFile = File(testDir, "sample_pharmacy_bill.jpg")

        assertTrue("sample_printed_rx.jpg missing on device", rxFile.exists())
        assertTrue("sample_strips_back.jpg missing on device", stripBackFile.exists())
        assertTrue("sample_pharmacy_bill.jpg missing on device", billFile.exists())

        // 1. Scan printed prescription via REAL ML Kit OCR
        val initialResult = processor.processImageUri(Uri.fromFile(rxFile), settings)
        assertTrue("processImageUri failed: ${initialResult.exceptionOrNull()}", initialResult.isSuccess)
        val initialDraft = initialResult.getOrThrow()

        Log.i(tag, "=== PRINTED RX RAW OCR ===\n${initialDraft.rawExtractedText}")
        Log.i(tag, "Doctor=${initialDraft.doctorName}, Clinic=${initialDraft.clinicName}, Context=${initialDraft.clinicalContext}, Meds=${initialDraft.medications.size}")
        initialDraft.medications.forEachIndexed { idx, m ->
            Log.i(tag, "  Initial[$idx]: name='${m.name}' dosage='${m.dosage}' form=${m.form} times=${m.times.map { it.formatted24h() }} interval=${m.intervalDays} qty=${m.totalQuantity} dur=${m.durationDays} meal=${m.mealTiming} status=${m.verificationStatus}")
        }

        // 2. Verify with Medicine Strips Back + Pharmacy Bill (Happy Path: all evidence provided!)
        val verifiedResult = processor.verifyDraftWithStrips(
            draft = initialDraft,
            frontPaths = listOf(billFile.absolutePath),
            backPaths = listOf(stripBackFile.absolutePath),
            settings = settings
        )
        assertTrue("verifyDraftWithStrips failed: ${verifiedResult.exceptionOrNull()}", verifiedResult.isSuccess)
        val verifiedDraft = verifiedResult.getOrThrow()

        Log.i(tag, "=== VERIFIED DRAFT (RX + STRIPS + BILL) ===")
        Log.i(tag, "Unverified=${verifiedDraft.unverifiedCount}, Mismatch=${verifiedDraft.mismatchCount}, SafetyAlerts=${verifiedDraft.safetyAlerts}")
        verifiedDraft.medications.forEachIndexed { idx, m ->
            Log.i(tag, "  Verified[$idx]: name='${m.name}' dispensed='${m.dispensedBrandName}' salt='${m.genericComposition}' dosage='${m.dosage}' dur=${m.durationDays} int=${m.intervalDays} status=${m.verificationStatus} note='${m.verificationNote}'")
        }

        // 3. Also inspect real ML Kit OCR output on User's 2 Real Handwritten Prescriptions
        listOf(
            "HANDWRITTEN_RX1" to File(testDir, "real_handwritten_rx1.jpg"),
            "HANDWRITTEN_RX2" to File(testDir, "real_handwritten_rx2.jpg")
        ).forEach { (label, file) ->
            if (file.exists()) {
                val res = processor.processImageUri(Uri.fromFile(file), settings)
                val d = res.getOrNull()
                Log.i(tag, "=== $label RAW OCR ===\n${d?.rawExtractedText}")
                Log.i(tag, "$label parsed meds=${d?.medications?.size ?: 0}")
                d?.medications?.forEachIndexed { idx, m ->
                    Log.i(tag, "  $label[$idx]: name='${m.name}' dosage='${m.dosage}' times=${m.times.map { it.formatted24h() }} qty=${m.totalQuantity} dur=${m.durationDays} int=${m.intervalDays}")
                }
            }
        }

        // Assertions for Happy Path
        assertEquals("Expected 4 medications from printed Rx", 4, verifiedDraft.medications.size)

        val cefpo = verifiedDraft.medications.firstOrNull { it.name.contains("Cefpo", ignoreCase = true) }
        val acenext = verifiedDraft.medications.firstOrNull { it.name.contains("Acenext", ignoreCase = true) }
        val pantrat = verifiedDraft.medications.firstOrNull { it.name.contains("Pantrat", ignoreCase = true) || it.genericComposition.contains("Pantoprazole", ignoreCase = true) }
        val zitblow = verifiedDraft.medications.firstOrNull { it.name.contains("Zitblow", ignoreCase = true) }

        assertNotNull("Cefpo CV missing", cefpo)
        assertNotNull("Acenext-P missing", acenext)
        assertNotNull("Pantrat/Pantoprazole missing", pantrat)
        assertNotNull("Zitblow missing", zitblow)

        assertEquals(VerificationStatus.VERIFIED_EXACT, cefpo!!.verificationStatus)
        assertEquals("325 mg", cefpo.dosage)
        assertTrue(
            "Expected exact salt strengths for Cefpo CV, got: ${cefpo.genericComposition}",
            cefpo.genericComposition.contains("200 mg", ignoreCase = true) &&
                cefpo.genericComposition.contains("125 mg", ignoreCase = true)
        )
        assertEquals(3, cefpo.durationDays)

        assertEquals(VerificationStatus.VERIFIED_EXACT, acenext!!.verificationStatus)
        assertEquals("100 mg + 325 mg", acenext.dosage)
        assertTrue(
            "Expected exact salt concentrations for Acenext-P, got: ${acenext.genericComposition}",
            acenext.genericComposition.contains("100 mg", ignoreCase = true) &&
                acenext.genericComposition.contains("325 mg", ignoreCase = true)
        )
        assertEquals(5, acenext.durationDays)

        assertEquals(VerificationStatus.VERIFIED_SUBSTITUTE, pantrat!!.verificationStatus)
        assertEquals("40 mg", pantrat.dosage)
        assertTrue(
            "Expected Pantoprazole 40 mg composition, got: ${pantrat.genericComposition}",
            pantrat.genericComposition.contains("Pantoprazole", ignoreCase = true) &&
                pantrat.genericComposition.contains("40 mg", ignoreCase = true)
        )
        assertEquals(5, pantrat.durationDays)

        assertEquals(VerificationStatus.VERIFIED_EXACT, zitblow!!.verificationStatus)
        assertEquals("20 mg", zitblow.dosage)
        assertTrue(
            "Expected Isotretinoin 20 mg composition, got: ${zitblow.genericComposition}",
            zitblow.genericComposition.contains("Isotretinoin", ignoreCase = true) &&
                zitblow.genericComposition.contains("20 mg", ignoreCase = true)
        )
        assertEquals(2, zitblow.intervalDays)
        assertEquals(60, zitblow.durationDays)

        // 4. Verify end-to-end Daily Schedule + Alternate-Day Alarm calculation
        val today = LocalDate.of(2026, 12, 14)
        val savedMeds = verifiedDraft.medications.map { d ->
            Medication(
                name = d.name,
                prescribedName = d.prescribedName,
                dispensedBrandName = d.dispensedBrandName,
                genericComposition = d.genericComposition,
                dosage = d.dosage,
                form = d.form,
                times = d.times,
                intervalDays = d.intervalDays,
                mealTiming = d.mealTiming,
                durationDays = d.durationDays,
                totalQuantity = d.totalQuantity,
                startDateEpochDay = today.toEpochDay(),
                verificationStatus = d.verificationStatus,
                stripImagePath = d.stripImagePath
            )
        }
        val storage = RxStorage(context)
        val db = storage.savePrescriptionWithMedications(null, savedMeds)
        val day1Schedule = RxStorage.buildDailySchedule(db, today.toEpochDay())
        val day2Schedule = RxStorage.buildDailySchedule(db, today.plusDays(1).toEpochDay())
        Log.i(tag, "Day 1 scheduled doses=${day1Schedule.size}, Day 2 scheduled doses=${day2Schedule.size}")
        // Day 1: Cefpo(2) + Acenext(2) + Pantrat(1) + Zitblow(1) = 6 doses
        // Day 2: Cefpo(2) + Acenext(2) + Pantrat(1) + Zitblow(0 - alternate day!) = 5 doses
        assertEquals(6, day1Schedule.size)
        assertEquals(5, day2Schedule.size)

        val zitMed = savedMeds.first { it.name.contains("Zitblow", ignoreCase = true) }
        val nextZitAlarm = ReminderScheduler.computeNextTriggerDateTime(
            zitMed,
            zitMed.times.first(),
            LocalDateTime.of(2026, 12, 14, 23, 0)
        )
        assertEquals(LocalDate.of(2026, 12, 16), nextZitAlarm?.toLocalDate())
    }
}
