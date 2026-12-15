package com.rxpulse.app

import android.app.Application
import com.rxpulse.app.data.RxStorage
import com.rxpulse.app.reminder.ReminderScheduler

class RxPulseApplication : Application() {

    lateinit var storage: RxStorage
        private set

    override fun onCreate() {
        super.onCreate()
        storage = RxStorage(this)
        ReminderScheduler.ensureNotificationChannel(this)
        ReminderScheduler.rescheduleAll(this, storage.currentSnapshot.medications)
    }
}
