package com.rxpulse.app

import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
import com.rxpulse.app.model.VerificationStatus
import com.rxpulse.app.scanner.PrescriptionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrescriptionParserTest {

    @Test
    fun parsesSampleIndianClinicPrescriptionAccurately() {
        val slots = TimeSlotPreferences(
            morningHour = 8, morningMinute = 0,
            afternoonHour = 13, afternoonMinute = 0,
            eveningHour = 19, eveningMinute = 30,
            bedtimeHour = 22, bedtimeMinute = 15
        )
        val draft = PrescriptionParser.parse(PrescriptionParser.SAMPLE_PRESCRIPTION_TEXT, slots)

        assertEquals("Dr. Rajesh Kumar", draft.doctorName)
        assertEquals("15 Dec 2026", draft.prescribedDateText)
        assertTrue(draft.clinicalContext.contains("Fever", ignoreCase = true))
        assertEquals(4, draft.medications.size)

        val cefpo = draft.medications[0]
        assertEquals("Cefpo CV", cefpo.name)
        assertEquals("325 mg", cefpo.dosage)
        assertEquals(MedicationForm.TABLET, cefpo.form)
        assertEquals(6, cefpo.totalQuantity)
        assertEquals(3, cefpo.durationDays)
        assertEquals(MealTiming.AFTER_FOOD, cefpo.mealTiming)
        assertEquals(listOf(ReminderTime(8, 0), ReminderTime(19, 30)), cefpo.times)

        val acenext = draft.medications[1]
        assertEquals("Acenext-P", acenext.name)
        assertEquals(10, acenext.totalQuantity)
        assertEquals(5, acenext.durationDays)
        assertEquals(MealTiming.AFTER_FOOD, acenext.mealTiming)
        assertEquals(listOf(ReminderTime(8, 0), ReminderTime(19, 30)), acenext.times)

        val pantrat = draft.medications[2]
        assertEquals("Pantrat", pantrat.name)
        assertEquals("40 mg", pantrat.dosage)
        assertEquals(5, pantrat.totalQuantity)
        assertEquals(5, pantrat.durationDays)
        assertEquals(MealTiming.EMPTY_STOMACH, pantrat.mealTiming)
        assertEquals(listOf(ReminderTime(8, 0)), pantrat.times)

        val zitblow = draft.medications[3]
        assertEquals("Zitblow", zitblow.name)
        assertEquals("20mg", zitblow.dosage)
        assertEquals(MedicationForm.CAPSULE, zitblow.form)
        assertEquals(30, zitblow.totalQuantity)
        assertEquals(60, zitblow.durationDays)
        assertEquals(2, zitblow.intervalDays)
        assertEquals(listOf(ReminderTime(22, 15)), zitblow.times)
    }

    @Test
    fun parsesIndianClinicShorthandTopicalsAndQuantityDurationMath() {
        val slots = TimeSlotPreferences(
            morningHour = 8, morningMinute = 0,
            afternoonHour = 13, afternoonMinute = 0,
            eveningHour = 19, eveningMinute = 0,
            bedtimeHour = 22, bedtimeMinute = 0
        )
        val rx = """
            Dr. Meera Nair
            c/o Acne & viral fever
            1. T. CEFPO CV 325 (6) 1-0-1
            2. T. ACENEXT-P (10) 1-0-1
            3. T. PANTRAT 40 (5) 1-0-0
            4. Cap. ZITBLOW 20mg x 2 months (30) alternate days
            5. DEW SOFT Lotion E/A ✓ M
            6. PROPYSALIC Soap ✓ M/N
        """.trimIndent()

        val draft = PrescriptionParser.parse(rx, slots)
        assertEquals(6, draft.medications.size)

        // Quantity-to-duration math: (6) at 1-0-1 (2x/day) -> 3 days
        val cefpo = draft.medications[0]
        assertEquals(MedicationForm.TABLET, cefpo.form)
        assertEquals("325 mg", cefpo.dosage)
        assertEquals(6, cefpo.totalQuantity)
        assertEquals(3, cefpo.durationDays)
        assertEquals(listOf(ReminderTime(8, 0), ReminderTime(19, 0)), cefpo.times)

        // (10) at 1-0-1 -> 5 days
        val acenext = draft.medications[1]
        assertEquals(10, acenext.totalQuantity)
        assertEquals(5, acenext.durationDays)

        // (5) at 1-0-0 -> 5 days
        val pantrat = draft.medications[2]
        assertEquals("40 mg", pantrat.dosage)
        assertEquals(5, pantrat.totalQuantity)
        assertEquals(5, pantrat.durationDays)
        assertEquals(listOf(ReminderTime(8, 0)), pantrat.times)

        // Alternate days x 2 months (30)
        val zitblow = draft.medications[3]
        assertEquals(MedicationForm.CAPSULE, zitblow.form)
        assertEquals(60, zitblow.durationDays)
        assertEquals(30, zitblow.totalQuantity)
        assertEquals(2, zitblow.intervalDays)

        // DEW SOFT Lotion E/A ✓ M
        val dewSoft = draft.medications[4]
        assertEquals(MedicationForm.LOTION, dewSoft.form)
        assertTrue(dewSoft.bodyAreaOrRoute.contains("External application", ignoreCase = true))
        assertEquals(listOf(ReminderTime(8, 0)), dewSoft.times)

        // PROPYSALIC Soap ✓ M/N
        val propysalic = draft.medications[5]
        assertEquals(MedicationForm.SOAP, propysalic.form)
        assertTrue(propysalic.name.contains("Propysalic", ignoreCase = true))
        assertTrue(propysalic.times.contains(ReminderTime(8, 0)))

        // Also confirm M/N shorthand schedules morning + bedtime
        val mnDraft = PrescriptionParser.parse("PROPYSALIC Soap M/N", slots)
        assertEquals(1, mnDraft.medications.size)
        assertEquals(listOf(ReminderTime(8, 0), ReminderTime(22, 0)), mnDraft.medications.first().times)
    }

    @Test
    fun offlineStripTriangulationVerifiesExactBrandSubstituteAndStrengthMismatch() {
        val rx = """
            1. T. CEFPO CV 325 (6) 1-0-1
            2. T. PANTRAT 40 (5) 1-0-0
        """.trimIndent()
        val initialDraft = PrescriptionParser.parse(rx)
        assertEquals(2, initialDraft.medications.size)

        val stripOcr = """
            CEFPO CV 325
            Cefpodoxime Proxetil 200 mg + Potassium Clavulanate 125 mg Tablets

            PAN-40
            Pantoprazole Gastro-Resistant Tablets IP 40 mg
        """.trimIndent()

        val verified = PrescriptionParser.triangulateOfflineWithStripText(
            draft = initialDraft,
            stripOcrText = stripOcr,
            stripFrontPath = "/tmp/strip_front.jpg",
            stripBackPath = "/tmp/strip_back.jpg"
        )

        val cefpo = verified.medications[0]
        assertEquals(VerificationStatus.VERIFIED_EXACT, cefpo.verificationStatus)
        assertTrue(cefpo.genericComposition.contains("Cefpodoxime", ignoreCase = true))
        assertEquals("/tmp/strip_front.jpg", cefpo.stripImagePath)

        val pantrat = verified.medications[1]
        assertEquals(VerificationStatus.VERIFIED_SUBSTITUTE, pantrat.verificationStatus)
        assertTrue(pantrat.dispensedBrandName.contains("Pan", ignoreCase = true))
        assertTrue(pantrat.genericComposition.contains("Pantoprazole", ignoreCase = true))
        assertTrue(pantrat.verificationNote.contains("same", ignoreCase = true))

        // Strength mismatch test: Rx says Pantrat 40, strip shows PAN-20 (20 mg)
        val mismatchDraft = PrescriptionParser.triangulateOfflineWithStripText(
            draft = PrescriptionParser.parse("T. PANTRAT 40 (5) 1-0-0"),
            stripOcrText = "PAN-20\nPantoprazole Tablets IP 20 mg",
            stripFrontPath = "/tmp/pan20.jpg",
            stripBackPath = null
        )
        assertEquals(
            VerificationStatus.MISMATCH_ALERT,
            mismatchDraft.medications.first().verificationStatus
        )
    }

    @Test
    fun detectsDuplicateParacetamolSaltAcrossCombinationAndPlainMedications() {
        val rx = """
            1. T. ACENEXT-P (10) 1-0-1 After food
            2. Tab. Dolo 650 mg 1-1-1 After food x 3 days
        """.trimIndent()

        val draft = PrescriptionParser.parse(rx)
        assertEquals(2, draft.medications.size)
        assertTrue(
            "Expected duplicate Paracetamol safety alert, got: ${draft.safetyAlerts}",
            draft.safetyAlerts.any { alert ->
                alert.contains("Paracetamol", ignoreCase = true) &&
                    alert.contains("Duplicate", ignoreCase = true)
            }
        )
    }

    @Test
    fun parsesMultiLineContinuationAndEveryHours() {
        val rx = """
            Dr. Vikram Rao
            1. Tab. Azithromycin 500mg
               OD Before food for 3 days
            2. Cap. Cephalexin 250 mg
               Q8H for 2 weeks
            3. Eye Drops Moxifloxacin 0.5% 1-1-1-1 x 10 days
        """.trimIndent()

        val draft = PrescriptionParser.parse(rx)
        assertEquals(3, draft.medications.size)

        val azithro = draft.medications[0]
        assertEquals("Azithromycin", azithro.name)
        assertEquals(MealTiming.BEFORE_FOOD, azithro.mealTiming)
        assertEquals(3, azithro.durationDays)
        assertEquals(1, azithro.times.size)

        val ceph = draft.medications[1]
        assertEquals("Cephalexin", ceph.name)
        assertEquals(14, ceph.durationDays)
        assertEquals(3, ceph.times.size) // Every 8 hours = 3x/day
        assertFalse(ceph.isAsNeeded)

        val drops = draft.medications[2]
        assertEquals(MedicationForm.DROPS, drops.form)
        assertEquals(4, drops.times.size)
        assertEquals(10, drops.durationDays)
    }

    @Test
    fun parsesExplicitClockTimesAndOngoingDuration() {
        val rx = "Tab. Levothyroxine 50 mcg at 7:00 AM empty stomach"
        val draft = PrescriptionParser.parse(rx)

        assertEquals(1, draft.medications.size)
        val med = draft.medications.first()
        assertEquals("Levothyroxine", med.name)
        assertEquals("50 mcg", med.dosage)
        assertEquals(listOf(ReminderTime(7, 0)), med.times)
        assertEquals(MealTiming.EMPTY_STOMACH, med.mealTiming)
        assertNull(med.durationDays)
    }

    @Test
    fun backfillsComboDosageAndExactSaltConcentrationsFromStrip() {
        val rx = "1. Tab. ACENEXT-P - 1-0-1 After food (10)"
        val initial = PrescriptionParser.parse(rx)
        assertEquals("", initial.medications.first().dosage)

        val stripOcr = """
            ACENEXT-P
            Aceclofenac 100 mg + Paracetamol 325 mg Tablets IP
        """.trimIndent()

        val verified = PrescriptionParser.triangulateOfflineWithStripText(
            draft = initial,
            stripOcrText = stripOcr,
            stripFrontPath = "/tmp/acenext.jpg",
            stripBackPath = null
        )
        val med = verified.medications.first()
        assertEquals(VerificationStatus.VERIFIED_EXACT, med.verificationStatus)
        assertEquals("100 mg + 325 mg", med.dosage)
        assertEquals("Aceclofenac 100 mg + Paracetamol 325 mg", med.genericComposition)
    }

    @Test
    fun detectsTopicalAndSyrupConcentrationMismatches() {
        // 1. Topical % concentration mismatch: Rx says 0.025%, tube says 0.05% w/w
        val topicalRx = PrescriptionParser.parse("TRETIN 0.025% cream E/A ✓ N x 2 months")
        assertEquals("0.025%", topicalRx.medications.first().dosage)

        val wrongTube = PrescriptionParser.triangulateOfflineWithStripText(
            draft = topicalRx,
            stripOcrText = "TRETIN 0.05%\nTretinoin Cream IP 0.05% w/w",
            stripFrontPath = "/tmp/tretin005.jpg",
            stripBackPath = null
        )
        val wrongTretin = wrongTube.medications.first()
        assertEquals(VerificationStatus.MISMATCH_ALERT, wrongTretin.verificationStatus)
        assertTrue(
            "Expected Concentration mismatch message, got: ${wrongTretin.verificationNote}",
            wrongTretin.verificationNote.contains("Concentration mismatch", ignoreCase = true)
        )

        // Matching 0.025% w/w tube should verify cleanly
        val rightTube = PrescriptionParser.triangulateOfflineWithStripText(
            draft = topicalRx,
            stripOcrText = "TRETIN 0.025%\nTretinoin Cream IP 0.025% w/w",
            stripFrontPath = "/tmp/tretin0025.jpg",
            stripBackPath = null
        )
        assertEquals(VerificationStatus.VERIFIED_EXACT, rightTube.medications.first().verificationStatus)
        assertTrue(rightTube.medications.first().genericComposition.contains("0.025% w/w", ignoreCase = true))

        // 2. Syrup mg/5 ml concentration mismatch: Rx says 125 mg/5 ml, bottle says 250 mg/5 ml
        val syrupRx = PrescriptionParser.parse("Syp. Paracetamol 125 mg/5 ml 1-1-1 x 3 days")
        assertEquals("125 mg/5 ml", syrupRx.medications.first().dosage)

        val wrongSyrup = PrescriptionParser.triangulateOfflineWithStripText(
            draft = syrupRx,
            stripOcrText = "Calpol 250\nParacetamol Paediatric Oral Suspension IP 250 mg/5 ml",
            stripFrontPath = "/tmp/calpol250.jpg",
            stripBackPath = null
        )
        assertEquals(VerificationStatus.MISMATCH_ALERT, wrongSyrup.medications.first().verificationStatus)
        assertTrue(
            "Expected Concentration mismatch message, got: ${wrongSyrup.medications.first().verificationNote}",
            wrongSyrup.medications.first().verificationNote.contains("Concentration mismatch", ignoreCase = true)
        )
    }

    @Test
    fun detectsExtraSaltFixedDoseCombinationMismatch() {
        // Doctor prescribed plain Pantrat 40 (Pantoprazole only), pharmacy gave PAN-D (Pantoprazole + Domperidone)
        val rx = PrescriptionParser.parse("T. PANTRAT 40 (5) 1-0-0 Empty stomach")
        val wrongCombo = PrescriptionParser.triangulateOfflineWithStripText(
            draft = rx,
            stripOcrText = "PAN-D\nPantoprazole 40 mg + Domperidone 30 mg Capsules",
            stripFrontPath = "/tmp/pand.jpg",
            stripBackPath = null
        )
        val med = wrongCombo.medications.first()
        assertEquals(VerificationStatus.MISMATCH_ALERT, med.verificationStatus)
        assertTrue(
            "Expected Domperidone extra salt warning, got: ${med.verificationNote}",
            med.verificationNote.contains("Domperidone", ignoreCase = true)
        )
    }

    @Test
    fun parsesRealWorldShorthandWeeklyGuardSpacingAndPediatricDropTrap() {
        // 1. Real Indian shorthand from curated folders: C. prefix, 1x2, 10/7 fraction duration, weekly Vit D3 guard, Thyronorm + Shelcal spacing
        val rx = """
            Dr. Kaushal Kishore
            1. C. Neurokind Plus (30) 0-0-1 A/F
            2. Tab. Glizid 80 mg 1x2 10/7
            3. Cap. Uprise-D3 60000 IU (8) A/F
            4. Tab. Thyronorm 50 mcg 1-0-0 E/S 3/12
            5. Tab. Shelcal 500 mg 0-1-0 A/F x 30 days
        """.trimIndent()

        val draft = PrescriptionParser.parse(rx)
        assertEquals(5, draft.medications.size)

        val neuro = draft.medications[0]
        assertEquals(MedicationForm.CAPSULE, neuro.form)

        val glizid = draft.medications[1]
        assertEquals(2, glizid.times.size) // 1x2 = twice daily
        assertEquals(10, glizid.durationDays) // 10/7 = 10 days

        val vitD = draft.medications[2]
        assertEquals(7, vitD.intervalDays) // High-dose 60,000 IU guard: NEVER default to daily!
        assertTrue(vitD.safetyWarnings.any { it.contains("weekly", ignoreCase = true) })

        val thyro = draft.medications[3]
        assertEquals(90, thyro.durationDays) // 3/12 = 90 days

        // Levothyroxine + Calcium 4-hour spacing interaction alert
        assertTrue(
            "Expected 4-hour Levothyroxine+Calcium spacing alert, got: ${draft.safetyAlerts}",
            draft.safetyAlerts.any { it.contains("4 hours", ignoreCase = true) && it.contains("Thyronorm", ignoreCase = true) }
        )

        // 2. Pediatric denominator concentration trap: Rx says Calpol 250 mg/5 ml (50 mg/ml), bottle is Calpol Drops 100 mg/ml (2x stronger!)
        val pedRx = PrescriptionParser.parse("Syp. Calpol 250 mg/5 ml 1-1-1 x 3 days")
        val wrongDrops = PrescriptionParser.triangulateOfflineWithStripText(
            draft = pedRx,
            stripOcrText = "Calpol Paediatric Drops\nParacetamol Paediatric Oral Drops IP 100 mg/ml",
            stripFrontPath = "/tmp/calpol_drops.jpg",
            stripBackPath = null
        )
        assertEquals(VerificationStatus.MISMATCH_ALERT, wrongDrops.medications.first().verificationStatus)
        assertTrue(wrongDrops.medications.first().verificationNote.contains("Concentration mismatch", ignoreCase = true))
    }
}
