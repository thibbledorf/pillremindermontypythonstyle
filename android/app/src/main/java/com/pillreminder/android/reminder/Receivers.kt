package com.pillreminder.android.reminder

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** Dose and nag alarms. Both just run the engine tick; it decides what is due. */
class AlarmReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_DOSE = "com.pillreminder.android.DOSE"
        const val ACTION_NAG = "com.pillreminder.android.NAG"
        const val EXTRA_SLOT = "slot"
    }

    override fun onReceive(context: Context, intent: Intent) {
        val reason = when (intent.action) {
            ACTION_DOSE -> "dose alarm ${intent.getStringExtra(EXTRA_SLOT) ?: ""}".trim()
            ACTION_NAG -> "nag alarm"
            else -> return
        }
        ReminderEngine.reconcile(context, reason)
    }
}

/** Notification actions: "I took them" and "Snooze". */
class ActionReceiver : BroadcastReceiver() {
    companion object {
        const val ACTION_ACK = "com.pillreminder.android.ACK"
        const val ACTION_SNOOZE = "com.pillreminder.android.SNOOZE"
    }

    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ACTION_ACK -> {
                if (!ReminderEngine.acknowledge(context, "notification")) {
                    // Stale notification with no active cycle: just remove it.
                    Notifications.clearReminder(context)
                }
            }
            ACTION_SNOOZE -> ReminderEngine.snooze(context)
        }
    }
}

/** Re-arms the window after boot, clock/time-zone changes, app updates and permission changes. */
class SystemEventReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val isBoot = action == Intent.ACTION_BOOT_COMPLETED
        ReminderEngine.reconcile(context, "system event $action", allowSpeech = !isBoot)
    }
}
