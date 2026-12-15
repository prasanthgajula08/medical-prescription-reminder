package com.rxpulse.app

import com.rxpulse.app.model.Medication
import com.rxpulse.app.model.ReminderTime
import com.rxpulse.app.reminder.ReminderScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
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
}
