package com.pillreminder.android

import android.app.Application
import com.pillreminder.android.reminder.Notifications

class PillReminderApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Notifications.createChannels(this)
    }
}
