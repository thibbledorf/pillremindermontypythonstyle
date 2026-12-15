package com.pillreminder.android.reminder

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.pillreminder.android.ui.MainActivity

/** Port of macOS `Notifier`: reminder banner with "I took them", plus the missed-dose alert. */
object Notifications {
    const val CHANNEL_REMINDER = "pill_reminder"
    const val CHANNEL_MISSED = "pill_missed"
    const val CHANNEL_SPEECH = "pill_speech"

    const val ID_REMINDER = 1001
    const val ID_SPEECH = 1002
    private const val ID_MISSED_BASE = 2000

    val smallIcon = android.R.drawable.ic_lock_idle_alarm

    fun createChannels(context: Context) {
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_REMINDER, "Pill reminders", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Dose-time reminders and repeat nags"
                enableVibration(true)
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_MISSED, "Missed doses", NotificationManager.IMPORTANCE_HIGH).apply {
                description = "Shown when a reminder was not acknowledged before the give-up limit"
            }
        )
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL_SPEECH, "Speaking", NotificationManager.IMPORTANCE_LOW).apply {
                description = "Shown briefly while a reminder is being read aloud"
            }
        )
    }

    fun canPost(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return false
        return NotificationManagerCompat.from(context).areNotificationsEnabled()
    }

    fun openAppIntent(context: Context): PendingIntent {
        val i = Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
        return PendingIntent.getActivity(context, 0, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent {
        val i = Intent(context, ActionReceiver::class.java).setAction(action)
        return PendingIntent.getBroadcast(context, requestCode, i, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    fun postReminder(context: Context, phrase: String, attempt: Int) {
        val title = if (attempt <= 1) "Pill O'Clock!" else "Pill O'Clock! (reminder $attempt)"
        val n = NotificationCompat.Builder(context, CHANNEL_REMINDER)
            .setSmallIcon(smallIcon)
            .setContentTitle(title)
            .setContentText(phrase)
            .setStyle(NotificationCompat.BigTextStyle().bigText(phrase))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(false)
            .setOngoing(true)
            .addAction(0, "I took them", actionIntent(context, ActionReceiver.ACTION_ACK, 1))
            .addAction(0, "Snooze ${ReminderEngine.SNOOZE_MINUTES} min", actionIntent(context, ActionReceiver.ACTION_SNOOZE, 2))
            .build()
        notify(context, ID_REMINDER, n)
    }

    fun postMissed(context: Context, slot: String?) {
        val n = NotificationCompat.Builder(context, CHANNEL_MISSED)
            .setSmallIcon(smallIcon)
            .setContentTitle("Pill reminder NOT acknowledged")
            .setContentText("No confirmation was received for the ${slot ?: "manual"} dose. Check whether it was taken.")
            .setStyle(
                NotificationCompat.BigTextStyle()
                    .bigText("No confirmation was received for the ${slot ?: "manual"} dose. Check whether it was taken.")
            )
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setContentIntent(openAppIntent(context))
            .setAutoCancel(true)
            .build()
        notify(context, missedId(slot), n)
    }

    /** Notification id of the missed alert for [slot]; shared by [postMissed] and [cancelMissed]. */
    fun missedId(slot: String?): Int = ID_MISSED_BASE + ((slot ?: "manual").hashCode() and 0xFFFF)

    /** Removes a lingering "NOT acknowledged" alert once the dose is marked taken (AND-08). */
    fun cancelMissed(context: Context, slot: String) {
        NotificationManagerCompat.from(context).cancel(missedId(slot))
    }

    fun speechNotification(context: Context): android.app.Notification =
        NotificationCompat.Builder(context, CHANNEL_SPEECH)
            .setSmallIcon(smallIcon)
            .setContentTitle("Pill Reminder")
            .setContentText("Speaking…")
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setContentIntent(openAppIntent(context))
            .setSilent(true)
            .build()

    fun clearReminder(context: Context) {
        NotificationManagerCompat.from(context).cancel(ID_REMINDER)
    }

    private fun notify(context: Context, id: Int, n: android.app.Notification) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return
        try {
            NotificationManagerCompat.from(context).notify(id, n)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the call; speech still runs.
        }
    }
}
