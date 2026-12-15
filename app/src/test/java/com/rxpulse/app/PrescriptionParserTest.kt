package com.rxpulse.app

import com.rxpulse.app.model.MealTiming
import com.rxpulse.app.model.MedicationForm
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.TimeSlotPreferences
import com.rxpulse.app.scanner.PrescriptionParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrescriptionParserTest {

    @Test
    fun parsesSampleFiveDrugPrescriptionAccurately() {
        val slots = TimeSlotPreferences(
            morningHour = 8, morningMinute = 0,
            afternoonHour = 13, afternoonMinute = 0,
            eveningHour = 19, eveningMinute = 30,
            bedtimeHour = 22, bedtimeMinute = 15
        )
        val draft = PrescriptionParser.parse(PrescriptionParser.SAMPLE_PRESCRIPTION_TEXT, slots)

        assertEquals("Dr. Ananya Sharma", draft.doctorName)
        assertEquals("14 Dec 2026", draft.prescribedDateText)
        assertEquals(5, draft.medications.size)

        val amox = draft.medications[0]
        assertEquals("Amoxicillin", amox.name)
        assertEquals("500 mg", amox.dosage)
        assertEquals(MedicationForm.TABLET, amox.form)
        assertEquals(MealTiming.AFTER_FOOD, amox.mealTiming)
        assertEquals(5, amox.durationDays)
        assertEquals(listOf(ReminderTime(8, 0), ReminderTime(13, 0), ReminderTime(19, 30)), amox.times)

        val panto = draft.medications[1]
        assertEquals("Pantoprazole", panto.name)
        assertEquals("40 mg", panto.dosage)
        assertEquals(MedicationForm.CAPSULE, panto.form)
        assertEquals(MealTiming.EMPTY_STOMACH, panto.mealTiming)
        assertEquals(14, panto.durationDays)
        assertEquals(listOf(ReminderTime(8, 0)), panto.times)

        val cetirizine = draft.medications[2]
        assertEquals("Cetirizine", cetirizine.name)
        assertEquals(listOf(ReminderTime(22, 15)), cetirizine.times)
        assertEquals(7, cetirizine.durationDays)

        val syrup = draft.medications[3]
        assertEquals(MedicationForm.SYRUP, syrup.form)
        assertEquals("10 ml", syrup.dosage)
        assertEquals(listOf(ReminderTime(8, 0), ReminderTime(19, 30)), syrup.times)

        val para = draft.medications[4]
        assertEquals("Paracetamol", para.name)
        assertTrue(para.isAsNeeded)
        assertTrue(para.times.isEmpty())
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
}
