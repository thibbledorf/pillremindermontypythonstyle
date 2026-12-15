package com.pillreminder.android.reminder

import com.pillreminder.android.config.Config
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure time arithmetic (no Android types) so it can be unit-tested.
 * Slot keys use the macOS format "yyyy-MM-dd HH:mm".
 */
object Schedule {
    /** Days of reminders kept armed ahead of time, mirroring iOS `scheduleDays`. */
    const val WINDOW_DAYS = 14

    /** Upper bound on armed dose alarms (iOS caps at 64; Android's per-app limit is 500). */
    const val MAX_ALARMS = 64

    /** An alarm may be delivered a little early or the clock may lag; treat that as on time. */
    const val EARLY_GRACE_SECONDS = 30L

    private val keyFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    data class Slot(val key: String, val at: LocalDateTime)

    fun slotKey(at: LocalDateTime): String = at.format(keyFormat)

    fun parseKey(key: String): LocalDateTime? =
        try { LocalDateTime.parse(key, keyFormat) } catch (e: Exception) { null }

    fun slotsForDay(day: LocalDate, times: List<Config.DoseTime>): List<Slot> =
        times.map { t ->
            val at = day.atTime(t.hour, t.minute)
            Slot(slotKey(at), at)
        }

    /**
     * Dose times strictly after [now] for the next [days] days (today counts as day 0),
     * skipping already-handled slots, earliest first, capped at [max].
     * Same loop shape as iOS `topOffNotifications`.
     */
    fun upcoming(
        now: LocalDateTime,
        times: List<Config.DoseTime>,
        handled: Set<String> = emptySet(),
        days: Int = WINDOW_DAYS,
        max: Int = MAX_ALARMS,
    ): List<Slot> {
        val out = ArrayList<Slot>()
        val today = now.toLocalDate()
        for (offset in 0 until days) {
            for (s in slotsForDay(today.plusDays(offset.toLong()), times)) {
                if (s.at.isAfter(now) && s.key !in handled) out.add(s)
            }
        }
        return out.sortedBy { it.at }.take(max)
    }

    /**
     * Slots from yesterday and today that are due (at or before now), still inside the
     * catch-up window, and not yet handled. Port of `ReminderEngine.dueSlots` (macOS).
     */
    fun dueSlots(
        now: LocalDateTime,
        times: List<Config.DoseTime>,
        catchUpMinutes: Int,
        handled: Set<String>,
    ): List<Slot> {
        val today = now.toLocalDate()
        val effectiveNow = now.plusSeconds(EARLY_GRACE_SECONDS)
        val out = ArrayList<Slot>()
        for (day in listOf(today.minusDays(1), today)) {
            for (s in slotsForDay(day, times)) {
                if (s.at.isAfter(effectiveNow)) continue
                val lateSeconds = Duration.between(s.at, now).seconds
                if (lateSeconds <= catchUpMinutes * 60L && s.key !in handled) out.add(s)
            }
        }
        return out.sortedBy { it.at }
    }

    /** Next dose time and minutes until it. Port of `ReminderEngine.nextInfo` (macOS). */
    fun nextInfo(now: LocalDateTime, times: List<Config.DoseTime>): Pair<String, Int>? {
        val nowMin = now.hour * 60 + now.minute
        return times.map { t ->
            var diff = t.hour * 60 + t.minute - nowMin
            if (diff <= 0) diff += 1440
            t.label to diff
        }.minByOrNull { it.second }
    }

    /** Whether a cycle that started at [since] has run past the give-up limit. */
    fun isExpired(since: LocalDateTime, now: LocalDateTime, giveUpMinutes: Int): Boolean =
        Duration.between(since, now).seconds > giveUpMinutes * 60L

    /** Seconds between nag attempts; macOS uses max(15, repeat_seconds). */
    fun repeatIntervalSeconds(cfg: Config): Long = maxOf(15, cfg.repeatSeconds).toLong()
}
