package com.pillreminder.android.reminder

import com.pillreminder.android.config.Config
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

/**
 * The reminder rules as pure functions: state in, new state plus side effects out. No
 * Android types, so every rule runs in JVM unit tests and in the shared behaviour vectors
 * (plan §7.2). [ReminderEngine] loads and saves the state under its lock and carries out
 * the [Effect]s (notifications, alarms, speech).
 */
object EngineCore {
    const val SNOOZE_MINUTES = 10
    const val NAG_GRACE_MS = 2_000L

    /** Side effects for [ReminderEngine] to carry out, in order. */
    sealed interface Effect {
        /** Post the reminder notification, speak, and arm the next nag at [nextNag]. */
        data class Attempt(val key: String?, val attempt: Int, val nextNag: Long) : Effect

        /** Give-up: cancel the nag, clear the reminder, stop speech, post the missed alert. */
        data class GiveUp(val key: String?) : Effect

        /** Re-arm the pending nag alarm (after a reboot or update). */
        data class RearmNag(val at: Long) : Effect

        /** An acknowledgment ended the cycle: cancel the nag and clear the reminder. */
        data object EndCycle : Effect

        /** Remove a lingering missed-dose alert for [key] (AND-08). */
        data class CancelMissed(val key: String) : Effect
    }

    data class Step(
        val state: ReminderState,
        val effects: List<Effect> = emptyList(),
        val droppedUnparsable: List<String> = emptyList(),
        val firstRunMarked: Int = 0,
    )

    // MARK: - Tick (plan §1.5)

    /**
     * One reconcile: sync `times_log`, prune by date, run the active cycle (give up, attempt
     * or re-arm), then on first run mark passed slots `preinstall`, otherwise supersede all
     * but the latest due slot and start a cycle for it.
     */
    fun tick(s0: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): Step {
        val now = Instant.ofEpochMilli(nowMs)
        val times = cfg.parsedTimes.map { it.label }
        val fx = ArrayList<Effect>()
        var s = s0
        if (s.initialized) s = s.copy(timesLog = Schedule.syncTimesLog(s.timesLog, times, nowMs))
        val pruned = Schedule.pruneByDate(s, now.atZone(zone).toLocalDate(), zone)
        s = pruned.state

        val active = s.active
        if (active != null) {
            if (Schedule.isExpired(active.since, nowMs, cfg.giveUpMinutes)) {
                val h = s.handled.toMutableMap()
                if (active.key != null) h[active.key] = Handled(nowMs, Outcome.MISSED)
                s = s.copy(handled = h, active = null, lastGiveUp = nowMs)
                fx += Effect.GiveUp(active.key)
            } else if (active.nextNag <= nowMs + NAG_GRACE_MS) {
                s = attempt(s, active, cfg, nowMs, fx)
            } else {
                fx += Effect.RearmNag(active.nextNag)
            }
        }

        var marked = 0
        if (s.active == null) {
            if (!s.initialized) {
                // First run ever: don't nag about doses that passed before install.
                val due = Schedule.dueSlots(now, zone, cfg.parsedTimes, cfg.catchUpMinutes, s.handled.keys)
                val h = s.handled.toMutableMap()
                for (d in due) h[d.key] = Handled(nowMs, Outcome.PREINSTALL)
                marked = due.size
                s = s.copy(
                    handled = h,
                    initialized = true,
                    initializedAt = nowMs,
                    timesLog = listOf(ReminderState.TimesEntry(nowMs, times)),
                )
            } else {
                val candidates = s.timesLog.flatMap { it.times }.mapNotNull { Config.parseTime(it) }.distinctBy { it.label }
                val snapshot = s
                val due = Schedule.dueSlots(now, zone, candidates, cfg.catchUpMinutes, s.handled.keys) {
                    Schedule.slotExisted(it.key, snapshot, zone, nowMs)
                }
                if (due.isNotEmpty()) {
                    val latest = due.last()
                    val h = s.handled.toMutableMap()
                    // Several missed (long sleep / phone off): remind once, for the most recent.
                    for (d in due.dropLast(1)) h[d.key] = Handled(nowMs, Outcome.SUPERSEDED)
                    s = startCycle(s.copy(handled = h), latest.key, cfg, nowMs, fx)
                }
            }
        }
        return Step(s, fx, pruned.droppedUnparsable, marked)
    }

    /** Manual test reminder (macOS `triggerNow`). Null if a cycle is already running. */
    fun triggerNow(s: ReminderState, cfg: Config, nowMs: Long): Step? {
        if (s.active != null) return null
        val fx = ArrayList<Effect>()
        return Step(startCycle(s, null, cfg, nowMs, fx), fx)
    }

    private fun startCycle(s: ReminderState, key: String?, cfg: Config, nowMs: Long, fx: MutableList<Effect>): ReminderState {
        val active = ActiveCycle(key = key, since = nowMs, attempt = 0, nextNag = nowMs)
        return attempt(s.copy(lastFire = nowMs), active, cfg, nowMs, fx)
    }

    private fun attempt(s: ReminderState, active: ActiveCycle, cfg: Config, nowMs: Long, fx: MutableList<Effect>): ReminderState {
        val attempt = active.attempt + 1
        val nextNag = nowMs + Schedule.repeatIntervalSeconds(cfg) * 1000L
        fx += Effect.Attempt(active.key, attempt, nextNag)
        return s.copy(active = active.copy(attempt = attempt, nextNag = nextNag))
    }

    /** Dose slots to arm: upcoming, skipping handled (incl. early-acked) and active keys. */
    fun armed(s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): List<Schedule.Slot> =
        Schedule.upcoming(Instant.ofEpochMilli(nowMs), zone, cfg.parsedTimes, s.handled.keys + listOfNotNull(s.active?.key))

    // MARK: - Acknowledge (plan §4.2)

    /** Global "I took them": the active cycle only. Null if nothing is active (`no_active_reminder`). */
    fun acknowledge(s: ReminderState, nowMs: Long, source: String): Step? {
        val active = s.active ?: return null
        val h = s.handled.toMutableMap()
        if (active.key != null) h[active.key] = Handled(nowMs, Outcome.TAKEN, source = source)
        val fx = mutableListOf<Effect>(Effect.EndCycle)
        if (active.key != null) fx += Effect.CancelMissed(active.key)
        return Step(s.copy(handled = h, active = null, lastAck = nowMs, lastAckSource = source), fx)
    }

    enum class AckDueResult { ACKNOWLEDGED, IS_ACTIVE, NOT_DUE }

    /**
     * "I took them" on a Due row (status Due, not the active one). [AckDueResult.IS_ACTIVE]
     * tells the caller to use [acknowledge] instead; anything that is not Due is refused.
     */
    fun ackDue(s: ReminderState, key: String, cfg: Config, nowMs: Long, zone: ZoneId, source: String): Pair<AckDueResult, Step?> {
        if (s.active != null && s.active.key == key) return AckDueResult.IS_ACTIVE to null
        val at = Schedule.parseKey(key) ?: return AckDueResult.NOT_DUE to null
        if (!Schedule.slotExisted(key, s, zone, nowMs)) return AckDueResult.NOT_DUE to null
        val status = Schedule.statusOf(key, at, s, Instant.ofEpochMilli(nowMs), zone, cfg.catchUpMinutes)
        if (status != DoseStatus.DUE) return AckDueResult.NOT_DUE to null
        val h = s.handled + (key to Handled(nowMs, Outcome.TAKEN, source = source))
        return AckDueResult.ACKNOWLEDGED to Step(
            s.copy(handled = h, lastAck = nowMs, lastAckSource = source),
            listOf(Effect.CancelMissed(key)),
        )
    }

    // MARK: - Early ack and Undo (D8, D9; plan §4.3)

    sealed interface EarlyAck {
        /** A cycle was active: it was a normal acknowledge of that cycle. */
        data class Acknowledged(val key: String?) : EarlyAck
        data class Acked(val key: String, val minutesUntil: Int) : EarlyAck
        data class Already(val key: String) : EarlyAck
        data class OutsideWindow(val key: String, val minutesUntil: Int, val windowMinutes: Int, val opensAt: Long) : EarlyAck
        data object Disabled : EarlyAck
        data object NoUpcomingSlot : EarlyAck

        /** A row key that is not an upcoming slot (already past, or not a valid key). */
        data class NotUpcoming(val key: String) : EarlyAck
    }

    /**
     * "I took them" before the dose. Forward only, idempotent (plan §4.3).
     *  - [key] == null (global entry): the active cycle if there is one (a normal ack);
     *    otherwise the earliest slot with `at > now` across today and tomorrow, not skipping
     *    handled slots.
     *  - [key] given (a Today row): that slot only.
     * Eligible when `ceil(minutes_until) <= window`. Writes `handled` (taken, source
     * "early") and `early_acked`.
     */
    fun acknowledgeEarly(
        s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId, key: String? = null, source: String = "app",
    ): Pair<EarlyAck, Step?> {
        val now = Instant.ofEpochMilli(nowMs)
        if (key == null && s.active != null) {
            return EarlyAck.Acknowledged(s.active.key) to acknowledge(s, nowMs, source)
        }
        val window = cfg.earlyAckWindow
        val target: Schedule.Slot
        if (key == null) {
            if (window == 0) return EarlyAck.Disabled to null
            target = Schedule.upcoming(now, zone, cfg.parsedTimes, emptySet(), days = 2).firstOrNull()
                ?: return EarlyAck.NoUpcomingSlot to null
        } else {
            val at = Schedule.parseKey(key) ?: return EarlyAck.NotUpcoming(key) to null
            if (!Schedule.instantOf(at, zone).isAfter(now)) return EarlyAck.NotUpcoming(key) to null
            if (!Schedule.slotExisted(key, s, zone, nowMs)) return EarlyAck.NotUpcoming(key) to null
            if (window == 0) return EarlyAck.Disabled to null
            target = Schedule.Slot(key, at)
        }
        if (target.key in s.earlyAcked || s.handled.containsKey(target.key)) return EarlyAck.Already(target.key) to null
        val at = Schedule.instantOf(target.at, zone)
        val minutes = minutesUntil(now, at)
        if (minutes > window) {
            val opensAt = at.minusSeconds(window * 60L).toEpochMilli()
            return EarlyAck.OutsideWindow(target.key, minutes, window, opensAt) to null
        }
        val next = s.copy(
            handled = s.handled + (target.key to Handled(nowMs, Outcome.TAKEN, source = "early")),
            earlyAcked = s.earlyAcked + (target.key to nowMs),
            lastAck = nowMs,
            lastAckSource = "early",
        )
        return EarlyAck.Acked(target.key, minutes) to Step(next)
    }

    /**
     * What to speak after [acknowledgeEarly] (plan §4.3): the one early-ack line, only when
     * the early ack was recorded ([EarlyAck.Acked]). Null for every other result; an active
     * cycle acknowledged through the global entry speaks the normal acknowledgment instead.
     */
    fun earlyAckSpeech(result: EarlyAck): List<String>? =
        if (result is EarlyAck.Acked) listOf(Phrases.EARLY_ACK) else null

    sealed interface Undo {
        data class Undone(val key: String) : Undo
        data object NothingToUndo : Undo
    }

    /**
     * Undoes an early ack whose dose time is still ahead: [key], or the earliest one when
     * [key] is null. Refused after the dose time (`nothing_to_undo`). Corrections have no Undo.
     */
    fun undoEarlyAck(s: ReminderState, nowMs: Long, zone: ZoneId, key: String? = null): Pair<Undo, Step?> {
        val now = Instant.ofEpochMilli(nowMs)
        val k = s.earlyAcked.keys
            .filter { key == null || it == key }
            .mapNotNull { kk -> Schedule.parseKey(kk)?.let { kk to Schedule.instantOf(it, zone) } }
            .filter { (_, at) -> at.isAfter(now) }
            .minByOrNull { (_, at) -> at }?.first
            ?: return Undo.NothingToUndo to null
        return Undo.Undone(k) to Step(s.copy(handled = s.handled - k, earlyAcked = s.earlyAcked - k))
    }

    /** Whole minutes from [now] to [at], rounded up (plan §4.2). */
    fun minutesUntil(now: Instant, at: Instant): Int = ((Duration.between(now, at).seconds + 59) / 60).toInt()

    // MARK: - Snooze (D10)

    /** Moves only the next nag by [SNOOZE_MINUTES]; the give-up clock keeps running. */
    fun snooze(s: ReminderState, nowMs: Long): Step? {
        val active = s.active ?: return null
        val next = nowMs + SNOOZE_MINUTES * 60_000L
        return Step(s.copy(active = active.copy(nextNag = next)), listOf(Effect.RearmNag(next)))
    }

    // MARK: - Corrections (plan §4.8)

    enum class CorrectionResult(val json: String) {
        CORRECTED("corrected"),
        ALREADY("already"),
        NOT_CORRECTABLE("not_correctable"),
        OUT_OF_RANGE("out_of_range"),
        NO_SUCH_SLOT("no_such_slot"),
    }

    /**
     * What [markCorrected] would return for [key] now (plan §4.8.1), and the status it
     * would correct from. Checks, in order: parsable key; date is today or yesterday in
     * the current zone (`out_of_range`); the slot existed (`no_such_slot`); not the active
     * key; then the status (Taken → `already`, Missed / Superseded / Lapsed → `corrected`,
     * anything else → `not_correctable`).
     */
    fun checkCorrection(key: String, s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): Pair<CorrectionResult, DoseStatus?> {
        val at = Schedule.parseKey(key) ?: return CorrectionResult.NO_SUCH_SLOT to null
        val now = Instant.ofEpochMilli(nowMs)
        val today = now.atZone(zone).toLocalDate()
        val date = at.toLocalDate()
        if (date.isAfter(today) || date.isBefore(today.minusDays(Schedule.CORRECTION_LOOKBACK_DAYS.toLong()))) {
            return CorrectionResult.OUT_OF_RANGE to null
        }
        if (!Schedule.slotExisted(key, s, zone, nowMs)) return CorrectionResult.NO_SUCH_SLOT to null
        if (s.active?.key == key) return CorrectionResult.NOT_CORRECTABLE to DoseStatus.ACTIVE
        val status = Schedule.statusOf(key, at, s, now, zone, cfg.catchUpMinutes)
        val result = when (status) {
            DoseStatus.TAKEN -> CorrectionResult.ALREADY
            DoseStatus.MISSED, DoseStatus.SUPERSEDED, DoseStatus.LAPSED -> CorrectionResult.CORRECTED
            else -> CorrectionResult.NOT_CORRECTABLE
        }
        return result to status
    }

    /** True if [markCorrected] would record a correction for [key] now. */
    fun correctable(key: String, s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): Boolean =
        checkCorrection(key, s, cfg, nowMs, zone).first == CorrectionResult.CORRECTED

    /**
     * Records that a Missed, Superseded or Lapsed dose was in fact taken (plan §4.8).
     * Stored as outcome "taken", [source] (default "correction"), `corrected_from` and
     * `original_at`; `at` is now. Touches nothing else: not `active`, `early_acked`,
     * `last_ack` or `last_give_up`; no alarms, notifications or speech. Its only side
     * effect is removing a lingering missed alert for the key. The date prune runs.
     * Any result other than [CorrectionResult.CORRECTED] returns no new state (no write).
     */
    fun markCorrected(
        s: ReminderState, key: String, cfg: Config, nowMs: Long, zone: ZoneId,
        source: String = ReminderState.SOURCE_CORRECTION,
    ): Pair<CorrectionResult, Step?> {
        val (result, status) = checkCorrection(key, s, cfg, nowMs, zone)
        if (result != CorrectionResult.CORRECTED) return result to null
        val prior = s.handled[key]
        val from = when (status) {
            DoseStatus.MISSED -> "missed"
            DoseStatus.SUPERSEDED -> "superseded"
            else -> "lapsed"
        }
        val entry = Handled(nowMs, Outcome.TAKEN, source = source, correctedFrom = from, originalAt = prior?.at)
        val written = s.copy(handled = s.handled + (key to entry))
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        val pruned = Schedule.pruneByDate(written, today, zone)
        return result to Step(pruned.state, listOf(Effect.CancelMissed(key)), pruned.droppedUnparsable)
    }

    // MARK: - Home screen rows (plan §1.7, §4.7, §4.8.2)

    /** Today's rows with the fields the Home screen needs. */
    fun todayRows(s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): List<DoseRow> {
        val now = Instant.ofEpochMilli(nowMs)
        return decorate(Schedule.dayRows(now.atZone(zone).toLocalDate(), now, zone, s, cfg.catchUpMinutes), s, cfg, nowMs, zone)
    }

    /**
     * Yesterday's rows (plan §4.8.2): records dated yesterday plus slots that existed
     * yesterday, earliest first. Before-install rows are hidden.
     */
    fun yesterdayRows(s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): List<DoseRow> {
        val now = Instant.ofEpochMilli(nowMs)
        val day = yesterday(nowMs, zone)
        val rows = Schedule.dayRows(day, now, zone, s, cfg.catchUpMinutes).filter { it.status != DoseStatus.SKIPPED }
        return decorate(rows, s, cfg, nowMs, zone)
    }

    fun today(nowMs: Long, zone: ZoneId): LocalDate = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()

    fun yesterday(nowMs: Long, zone: ZoneId): LocalDate =
        today(nowMs, zone).minusDays(Schedule.CORRECTION_LOOKBACK_DAYS.toLong())

    fun decorate(rows: List<DoseRow>, s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId): List<DoseRow> {
        val now = Instant.ofEpochMilli(nowMs)
        val window = cfg.earlyAckWindow
        return rows.map { r ->
            val at = Schedule.parseKey(r.key)?.let { Schedule.instantOf(it, zone) }
            val h = s.handled[r.key]
            val early = s.earlyAcked[r.key]
            val upcoming = r.status == DoseStatus.UPCOMING && at != null
            val inWindow = upcoming && window > 0 && minutesUntil(now, at!!) <= window
            r.copy(
                takenAt = h?.takeIf { it.outcome == Outcome.TAKEN }?.at,
                source = h?.source,
                earlyAckedAt = early,
                inEarlyWindow = inWindow,
                windowOpensAt = if (upcoming && window > 0) at!!.minusSeconds(window * 60L).toEpochMilli() else null,
                canUndo = early != null && r.status == DoseStatus.TAKEN && at != null && at.isAfter(now),
                correctable = r.status in CORRECTABLE && correctable(r.key, s, cfg, nowMs, zone),
            )
        }
    }

    private val CORRECTABLE = setOf(DoseStatus.MISSED, DoseStatus.SUPERSEDED, DoseStatus.LAPSED)
}
