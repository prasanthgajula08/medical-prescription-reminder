package com.rxpulse.app

import com.rxpulse.app.data.RxStorage
import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.model.RxDatabaseSnapshot
import com.rxpulse.app.reminder.ReminderScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime

class ReminderSchedulerTest {

    @Test
    fun schedulesSameDayWhenSlotIsStillAhead() {
        val day = LocalDate.of(2026, 12, 14)
        val med = Medication(
            name = "Amoxicillin",
            times = listOf(ReminderTime(19, 0)),
            startDateEpochDay = day.toEpochDay(),
            durationDays = 5
        )
        val now = LocalDateTime.of(2026, 12, 14, 10, 0)
        val next = ReminderScheduler.computeNextTriggerDateTime(med, ReminderTime(19, 0), now)
        assertEquals(LocalDateTime.of(2026, 12, 14, 19, 0), next)
    }

    @Test
    fun schedulesTomorrowWhenTodaysSlotAlreadyPassed() {
        val day = LocalDate.of(2026, 12, 14)
        val med = Medication(
            name = "Pantoprazole",
            times = listOf(ReminderTime(8, 0)),
            startDateEpochDay = day.toEpochDay(),
            durationDays = 5
        )
        val now = LocalDateTime.of(2026, 12, 14, 9, 30)
        val next = ReminderScheduler.computeNextTriggerDateTime(med, ReminderTime(8, 0), now)
        assertEquals(LocalDateTime.of(2026, 12, 15, 8, 0), next)
    }

    @Test
    fun returnsNullAfterCourseDurationExpires() {
        val start = LocalDate.of(2026, 12, 1)
        val med = Medication(
            name = "Azithromycin",
            times = listOf(ReminderTime(8, 0)),
            startDateEpochDay = start.toEpochDay(),
            durationDays = 3
        )
        val now = LocalDateTime.of(2026, 12, 4, 7, 0)
        val next = ReminderScheduler.computeNextTriggerDateTime(med, ReminderTime(8, 0), now)
        assertNull(next)
    }

    @Test
    fun alternateDaysScheduledOnStartDaySkippedNextDayAndResumesDayAfter() {
        val start = LocalDate.of(2026, 12, 14)
        val startEpoch = start.toEpochDay()
        val med = Medication(
            name = "Zitblow 20mg",
            times = listOf(ReminderTime(21, 0)),
            intervalDays = 2,
            startDateEpochDay = startEpoch,
            durationDays = 60
        )

        assertEquals("Alternate days", med.intervalBadge())
        assertTrue(med.isScheduledOn(startEpoch))
        assertFalse(med.isScheduledOn(startEpoch + 1))
        assertTrue(med.isScheduledOn(startEpoch + 2))
        assertFalse(med.isScheduledOn(startEpoch + 3))
        assertTrue(med.isScheduledOn(startEpoch + 4))

        val snapshot = RxDatabaseSnapshot(medications = listOf(med))
        assertEquals(1, RxStorage.buildDailySchedule(snapshot, startEpoch).size)
        assertEquals(0, RxStorage.buildDailySchedule(snapshot, startEpoch + 1).size)
        assertEquals(1, RxStorage.buildDailySchedule(snapshot, startEpoch + 2).size)
    }

    @Test
    fun alternateDaysNextTriggerAdvancesByTwoDays() {
        val start = LocalDate.of(2026, 12, 14)
        val med = Medication(
            name = "Zitblow 20mg",
            times = listOf(ReminderTime(20, 0)),
            intervalDays = 2,
            startDateEpochDay = start.toEpochDay(),
            durationDays = 60
        )

        // Before slot on start day -> fires same day
        val sameDayNow = LocalDateTime.of(2026, 12, 14, 18, 0)
        assertEquals(
            LocalDateTime.of(2026, 12, 14, 20, 0),
            ReminderScheduler.computeNextTriggerDateTime(med, ReminderTime(20, 0), sameDayNow)
        )

        // After slot on start day -> jumps 2 days to Dec 16
        val afterSlotStartDay = LocalDateTime.of(2026, 12, 14, 21, 0)
        assertEquals(
            LocalDateTime.of(2026, 12, 16, 20, 0),
            ReminderScheduler.computeNextTriggerDateTime(med, ReminderTime(20, 0), afterSlotStartDay)
        )

        // On an off-day (startDay + 1) -> aligns to startDay + 2
        val offDayMorning = LocalDateTime.of(2026, 12, 15, 9, 0)
        assertEquals(
            LocalDateTime.of(2026, 12, 16, 20, 0),
            ReminderScheduler.computeNextTriggerDateTime(med, ReminderTime(20, 0), offDayMorning)
        )
    }
}
