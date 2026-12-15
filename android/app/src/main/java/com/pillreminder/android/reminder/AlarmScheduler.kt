package com.pillreminder.android.reminder

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log

/**
 * AlarmManager wrapper.
 *
 * Window strategy (Android counterpart of the iOS 14-day rolling window):
 *  - every dose time for the next [Schedule.WINDOW_DAYS] days is armed as its own
 *    alarm, capped at [Schedule.MAX_ALARMS] (64, same as the iOS pending cap and far
 *    below Android's 500-alarm-per-app limit);
 *  - alarms use fixed request codes [REQ_DOSE_BASE]..+63, so re-arming cancels the
 *    whole set and rebuilds it from the current config;
 *  - the set is rebuilt on every alarm, every app open, every settings change, boot,
 *    time/time-zone change and app update, so the window keeps rolling forward.
 *
 * Dose alarms use setAlarmClock (exact, exempt from Doze, shows the alarm icon).
 * Nag alarms use setExactAndAllowWhileIdle (Doze may stretch them to ~9 minutes apart).
 * Without the exact-alarm permission both fall back to setAndAllowWhileIdle (inexact).
 */
object AlarmScheduler {
    private const val TAG = "AlarmScheduler"
    private const val REQ_DOSE_BASE = 1000
    private const val REQ_NAG = 900

    fun canScheduleExact(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < 31) return true
        return context.getSystemService(AlarmManager::class.java).canScheduleExactAlarms()
    }

    private fun doseIntent(context: Context, requestCode: Int, slotKey: String?, flags: Int): PendingIntent? {
        val i = Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_DOSE)
        if (slotKey != null) i.putExtra(AlarmReceiver.EXTRA_SLOT, slotKey)
        return PendingIntent.getBroadcast(context, requestCode, i, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun nagIntent(context: Context, flags: Int): PendingIntent? {
        val i = Intent(context, AlarmReceiver::class.java).setAction(AlarmReceiver.ACTION_NAG)
        return PendingIntent.getBroadcast(context, REQ_NAG, i, flags or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Replaces all armed dose alarms with [slots] (epoch millis + key). */
    fun scheduleDoses(context: Context, slots: List<Pair<Long, String>>) {
        val am = context.getSystemService(AlarmManager::class.java)
        for (i in 0 until Schedule.MAX_ALARMS) {
            doseIntent(context, REQ_DOSE_BASE + i, null, PendingIntent.FLAG_NO_CREATE)?.let {
                am.cancel(it)
                it.cancel()
            }
        }
        val exact = canScheduleExact(context)
        slots.take(Schedule.MAX_ALARMS).forEachIndexed { i, (atMillis, key) ->
            val pi = doseIntent(context, REQ_DOSE_BASE + i, key, PendingIntent.FLAG_UPDATE_CURRENT) ?: return@forEachIndexed
            try {
                if (exact) {
                    am.setAlarmClock(AlarmManager.AlarmClockInfo(atMillis, Notifications.openAppIntent(context)), pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
                }
            } catch (e: SecurityException) {
                Log.w(TAG, "Exact alarm refused, using inexact: ${e.message}")
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            }
        }
        Log.i(TAG, "Armed ${minOf(slots.size, Schedule.MAX_ALARMS)} dose alarm(s), exact=$exact")
    }

    fun scheduleNag(context: Context, atMillis: Long) {
        val am = context.getSystemService(AlarmManager::class.java)
        val pi = nagIntent(context, PendingIntent.FLAG_UPDATE_CURRENT) ?: return
        try {
            if (canScheduleExact(context)) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
            }
        } catch (e: SecurityException) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atMillis, pi)
        }
    }

    fun cancelNag(context: Context) {
        val am = context.getSystemService(AlarmManager::class.java)
        nagIntent(context, PendingIntent.FLAG_NO_CREATE)?.let {
            am.cancel(it)
            it.cancel()
        }
    }
}
