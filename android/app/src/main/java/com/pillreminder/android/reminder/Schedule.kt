package com.pillreminder.android.reminder

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Pure time arithmetic (no Android types) so it can be unit-tested.
 * Slot keys use the macOS format "yyyy-MM-dd HH:mm" in local wall time (plan §4.1).
 * Every duration (lateness, give-up, minutes until) is computed on instants, so DST
 * nights are not off by an hour (AND-04). A key resolves to an instant in the current
 * zone with java.time defaults: the earlier offset in a fall-back overlap, shifted
 * forward in a spring-forward gap (plan §4.8.4).
 */
object Schedule {
    /** Days of reminders kept armed ahead of time, mirroring iOS `scheduleDays`. */
    const val WINDOW_DAYS = 14

    /** Upper bound on armed dose alarms (iOS caps at 64; Android's per-app limit is 500). */
    const val MAX_ALARMS = 64

    /** An alarm may be delivered a little early or the clock may lag; treat that as on time. */
    const val EARLY_GRACE_SECONDS = 30L

    /** Dates before today whose records are kept (plan §4.6). */
    const val RETAIN_DAYS = 3

    /** Dates before today that can be corrected (yesterday; plan §4.8.1). */
    const val CORRECTION_LOOKBACK_DAYS = 1

    private val keyFormat: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.US)

    data class Slot(val key: String, val at: LocalDateTime)

    fun slotKey(at: LocalDateTime): String = at.format(keyFormat)

    fun parseKey(key: String): LocalDateTime? =
        try { LocalDateTime.parse(key, keyFormat) } catch (e: Exception) { null }

    /** "HH:mm" part of a slot key. */
    fun keyLabel(key: String): String = key.substringAfter(' ')

    fun instantOf(at: LocalDateTime, zone: ZoneId): Instant = at.atZone(zone).toInstant()

    fun millisOf(at: LocalDateTime, zone: ZoneId): Long = instantOf(at, zone).toEpochMilli()

    fun slotsForDay(day: LocalDate, times: List<Config.DoseTime>): List<Slot> =
        times.map { t ->
            val at = day.atTime(t.hour, t.minute)
            Slot(slotKey(at), at)
        }

    // MARK: - times_log and slot existence (plan §4.6, §4.8.3)

    /** The `pill_times` set in effect at [atMs]: the newest entry with `from <= atMs`, or null. */
    fun timesAt(atMs: Long, timesLog: List<TimesEntry>): List<String>? =
        timesLog.filter { it.from <= atMs }.maxByOrNull { it.from }?.times

    /**
     * Appends [times] to `times_log` from [nowMs] unless the newest entry already has the
     * same set. New times therefore only count from the save instant (AND-18).
     */
    fun syncTimesLog(timesLog: List<TimesEntry>, times: List<String>, nowMs: Long): List<TimesEntry> {
        val newest = timesLog.maxByOrNull { it.from }
        if (newest != null && newest.times == times) return timesLog
        return (timesLog + TimesEntry(nowMs, times)).sortedBy { it.from }
    }

    /**
     * `initialized_at` as used for slot existence. An initialized state without the field
     * (hand-edited or written by another build) is treated like a recovered one:
     * `now − RETAIN_DAYS` (same rule as [StateMigration.recovered]). Not initialized: null.
     */
    fun effectiveInitializedAt(state: ReminderState, nowMs: Long): Long? =
        state.initializedAt ?: if (state.initialized) nowMs - RETAIN_DAYS * 86_400_000L else null

    /**
     * True if the slot really existed: it has a record, or it is at or after `initialized_at`
     * and its time was in the `times_log` entry effective at that instant.
     */
    fun slotExisted(key: String, state: ReminderState, zone: ZoneId, nowMs: Long): Boolean {
        if (state.handled.containsKey(key)) return true
        val at = parseKey(key) ?: return false
        val initializedAt = effectiveInitializedAt(state, nowMs) ?: return false
        val ms = millisOf(at, zone)
        if (ms < initializedAt) return false
        val times = timesAt(ms, state.timesLog) ?: return false
        return slotKey(at).substringAfter(' ') in times
    }

    /** Slots of [day] that existed according to `times_log` and `initialized_at`, earliest first. */
    fun existingSlots(day: LocalDate, state: ReminderState, zone: ZoneId, nowMs: Long): List<Slot> {
        val candidates = state.timesLog.flatMap { it.times }.mapNotNull { Config.parseTime(it) }.distinctBy { it.label }
        return slotsForDay(day, candidates)
            .filter { slotExisted(it.key, state, zone, nowMs) }
            .sortedBy { millisOf(it.at, zone) }
    }

    // MARK: - Arming, due slots, next dose

    /**
     * Dose times strictly after [now] for the next [days] days (today counts as day 0),
     * skipping already-handled slots, earliest first, capped at [max].
     * Same loop shape as iOS `topOffNotifications`.
     */
    fun upcoming(
        now: Instant,
        zone: ZoneId,
        times: List<Config.DoseTime>,
        handled: Set<String> = emptySet(),
        days: Int = WINDOW_DAYS,
        max: Int = MAX_ALARMS,
    ): List<Slot> {
        val out = ArrayList<Slot>()
        val today = now.atZone(zone).toLocalDate()
        for (offset in 0 until days) {
            for (s in slotsForDay(today.plusDays(offset.toLong()), times)) {
                if (instantOf(s.at, zone).isAfter(now) && s.key !in handled) out.add(s)
            }
        }
        return out.sortedBy { instantOf(it.at, zone) }.take(max)
    }

    /**
     * Slots from yesterday and today that are due (at or before now), still inside the
     * catch-up window, not yet handled, and that existed ([exists]). Port of
     * `ReminderEngine.dueSlots` (macOS). Candidate times are [times] plus any older
     * `times_log` times passed in by the caller.
     */
    fun dueSlots(
        now: Instant,
        zone: ZoneId,
        times: List<Config.DoseTime>,
        catchUpMinutes: Int,
        handled: Set<String>,
        exists: (Slot) -> Boolean = { true },
    ): List<Slot> {
        val today = now.atZone(zone).toLocalDate()
        val effectiveNow = now.plusSeconds(EARLY_GRACE_SECONDS)
        val out = ArrayList<Slot>()
        for (day in listOf(today.minusDays(1), today)) {
            for (s in slotsForDay(day, times)) {
                val at = instantOf(s.at, zone)
                if (at.isAfter(effectiveNow)) continue
                val lateSeconds = Duration.between(at, now).seconds
                if (lateSeconds <= catchUpMinutes * 60L && s.key !in handled && exists(s)) out.add(s)
            }
        }
        return out.sortedBy { instantOf(it.at, zone) }
    }

    /**
     * Next dose that is still to come, skipping [skip] (handled and active keys), with the
     * whole minutes until it rounded up (AND-03). Null if there is none in the window.
     */
    fun nextDose(now: Instant, zone: ZoneId, times: List<Config.DoseTime>, skip: Set<String>): Pair<String, Int>? {
        val next = upcoming(now, zone, times, skip).firstOrNull() ?: return null
        val seconds = Duration.between(now, instantOf(next.at, zone)).seconds
        val minutes = ((seconds + 59) / 60).toInt()
        return keyLabel(next.key) to minutes
    }

    /** Whether a cycle that started at [sinceMs] has run past the give-up limit. */
    fun isExpired(sinceMs: Long, nowMs: Long, giveUpMinutes: Int): Boolean =
        (nowMs - sinceMs) / 1000L > giveUpMinutes * 60L

    /** Seconds between nag attempts; macOS uses max(15, repeat_seconds). */
    fun repeatIntervalSeconds(cfg: Config): Long = maxOf(15, cfg.repeatSeconds).toLong()

    // MARK: - Pruning by slot date (plan §4.6, AND-21)

    data class PruneResult(val state: ReminderState, val droppedUnparsable: List<String>)

    /**
     * Keeps records whose slot date is on or after `today - RETAIN_DAYS` (plus the active
     * key), drops unparsable keys, keeps `times_log` entries from the horizon on plus the
     * newest one before it. `initialized_at` is never pruned.
     */
    fun pruneByDate(state: ReminderState, today: LocalDate, zone: ZoneId): PruneResult {
        val horizon = today.minusDays(RETAIN_DAYS.toLong())
        val dropped = ArrayList<String>()
        val activeKey = state.active?.key
        val handled = state.handled.filter { (k, _) ->
            val d = parseKey(k)?.toLocalDate()
            if (d == null && k != activeKey) dropped.add(k)
            k == activeKey || (d != null && !d.isBefore(horizon))
        }
        val early = state.earlyAcked.filter { (k, _) ->
            val d = parseKey(k)?.toLocalDate()
            if (d == null) dropped.add(k)
            d != null && !d.isBefore(horizon)
        }
        val horizonMs = horizon.atStartOfDay(zone).toInstant().toEpochMilli()
        val sorted = state.timesLog.sortedBy { it.from }
        val newestBefore = sorted.lastOrNull { it.from < horizonMs }
        val log = sorted.filter { it.from >= horizonMs || it === newestBefore }
        return PruneResult(state.copy(handled = handled, earlyAcked = early, timesLog = log), dropped)
    }

    // MARK: - Dose rows (Home screen model)

    /**
     * Rows for [day]: the union of records dated [day] and slots that existed that day
     * (AND-23), earliest first. Status derivation follows plan §1.2.
     */
    fun dayRows(day: LocalDate, now: Instant, zone: ZoneId, state: ReminderState, catchUpMinutes: Int): List<DoseRow> {
        val keys = LinkedHashSet<String>()
        for (k in state.handled.keys) if (parseKey(k)?.toLocalDate() == day) keys.add(k)
        for (s in existingSlots(day, state, zone, now.toEpochMilli())) keys.add(s.key)
        return keys.mapNotNull { k -> parseKey(k)?.let { k to it } }
            .sortedBy { (_, at) -> instantOf(at, zone) }
            .map { (key, at) -> DoseRow(keyLabel(key), key, statusOf(key, at, state, now, zone, catchUpMinutes)) }
    }

    /** Status of one slot (plan §1.2): the record wins, then active, upcoming, lapsed, due. */
    fun statusOf(
        key: String, at: LocalDateTime, state: ReminderState, now: Instant, zone: ZoneId, catchUpMinutes: Int,
    ): DoseStatus {
        val h = state.handled[key]
        val instant = instantOf(at, zone)
        return when {
            h != null -> when (h.outcome) {
                ReminderState.Outcome.TAKEN -> DoseStatus.TAKEN
                ReminderState.Outcome.MISSED -> DoseStatus.MISSED
                ReminderState.Outcome.SUPERSEDED -> DoseStatus.SUPERSEDED
                ReminderState.Outcome.PREINSTALL -> DoseStatus.SKIPPED
            }
            state.active?.key == key -> DoseStatus.ACTIVE
            instant.isAfter(now) -> DoseStatus.UPCOMING
            Duration.between(instant, now).seconds > catchUpMinutes * 60L -> DoseStatus.LAPSED
            else -> DoseStatus.DUE
        }
    }
}

enum class DoseStatus(val label: String) {
    TAKEN("Taken"),
    MISSED("Missed (not acknowledged)"),
    SUPERSEDED("Missed (superseded by a later dose)"),
    SKIPPED("Before install"),
    ACTIVE("Reminding now"),
    DUE("Due"),
    UPCOMING("Upcoming"),
    LAPSED("Missed (no reminder fired)"),
}

/**
 * One dose row. [label] is "HH:mm". The extra fields are filled by [EngineCore.decorate]
 * for the Home screen (plan §4.7):
 *  - [takenAt] / [source] / [earlyAckedAt]: from the record, to show "Taken 13:02",
 *    "Taken early (12:10)" or "Taken (corrected 07:30)".
 *  - [inEarlyWindow]: an Upcoming row inside the early-ack window (D9) gets "I took them".
 *  - [windowOpensAt]: start of that window, shown as "from HH:MM" outside it.
 *  - [canUndo]: an early ack whose dose time is still ahead (D8).
 *  - [correctable]: Missed / Superseded / Lapsed and inside the lookback (plan §4.8.1).
 */
data class DoseRow(
    val label: String,
    val key: String,
    val status: DoseStatus,
    val takenAt: Long? = null,
    val source: String? = null,
    val earlyAckedAt: Long? = null,
    val inEarlyWindow: Boolean = false,
    val windowOpensAt: Long? = null,
    val canUndo: Boolean = false,
    val correctable: Boolean = false,
)
