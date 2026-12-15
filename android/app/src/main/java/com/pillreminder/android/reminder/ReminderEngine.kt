package com.pillreminder.android.reminder

import android.content.Context
import android.util.Log
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.phrases.PhraseCache
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.speech.Speaker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * The reminder cycle, ported from macOS `ReminderEngine` onto alarms:
 *
 *  - [reconcile] is the Android "tick". It runs on every alarm, app open, settings change,
 *    boot and clock change. It finds due slots inside catch_up_minutes (yesterday + today),
 *    fires the most recent one and marks earlier ones superseded, exactly like macOS.
 *    On the very first run, slots that already passed are marked handled, not fired.
 *  - A cycle is persisted in state.json. Each attempt posts the notification, speaks the
 *    phrase and arms a nag alarm max(15, repeat_seconds) after the attempt started.
 *  - A nag that finds the cycle older than give_up_minutes ends it: the slot is marked
 *    missed and a "NOT acknowledged" notification is posted.
 *  - A slot is only recorded as handled on acknowledge, give-up or supersede.
 */
object ReminderEngine {
    private const val TAG = "ReminderEngine"
    const val SNOOZE_MINUTES = 10
    private const val NAG_GRACE_MS = 2_000L
    private const val PRUNE_MS = 3L * 86_400_000L

    private val lock = Any()
    private val _version = MutableStateFlow(0L)

    /** Bumped on every state change so the UI can refresh. */
    val version: StateFlow<Long> = _version

    private fun zone(): ZoneId = ZoneId.systemDefault()
    private fun toMillis(t: LocalDateTime): Long = t.atZone(zone()).toInstant().toEpochMilli()
    private fun toLocal(ms: Long): LocalDateTime = LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), zone())

    // MARK: - Tick

    /**
     * [allowSpeech] is false when called from BOOT_COMPLETED: Android 15 forbids starting a
     * media-playback foreground service from that broadcast, so a catch-up reminder found at
     * boot is notification-only until its first nag alarm.
     */
    fun reconcile(context: Context, reason: String, allowSpeech: Boolean = true) = synchronized(lock) {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val nowMs = System.currentTimeMillis()
        val now = toLocal(nowMs)
        Log.i(TAG, "Reconcile ($reason)")

        var s = StateStore.load(app)
        s = s.copy(handled = s.handled.filterValues { it.at > nowMs - PRUNE_MS })

        val active = s.active
        if (active != null) {
            if (Schedule.isExpired(toLocal(active.since), now, cfg.giveUpMinutes)) {
                s = giveUp(app, s, active, nowMs)
            } else if (active.nextNag <= nowMs + NAG_GRACE_MS) {
                s = runAttempt(app, cfg, s, active, nowMs, allowSpeech)
            } else {
                // Re-arm after a reboot or app update; harmless if already armed.
                AlarmScheduler.scheduleNag(app, active.nextNag)
            }
        }

        if (s.active == null) {
            val due = Schedule.dueSlots(now, cfg.parsedTimes, cfg.catchUpMinutes, s.handled.keys)
            if (!s.initialized) {
                // First run ever: don't nag about doses that passed before install.
                val h = s.handled.toMutableMap()
                for (d in due) h[d.key] = Handled(nowMs, Outcome.PREINSTALL)
                s = s.copy(handled = h, initialized = true)
                Log.i(TAG, "First run — ${due.size} earlier slot(s) marked as already handled")
            } else if (due.isNotEmpty()) {
                val latest = due.last()
                val h = s.handled.toMutableMap()
                // Several missed (long sleep / phone off): remind once, for the most recent.
                for (d in due.dropLast(1)) {
                    h[d.key] = Handled(nowMs, Outcome.SUPERSEDED)
                    Log.w(TAG, "Slot ${d.key} superseded by later missed slot ${latest.key}")
                }
                s = s.copy(handled = h)
                s = startCycle(app, cfg, s, latest.key, nowMs, allowSpeech)
            }
        }

        save(app, s)
        armWindow(app, cfg, s, now)
        bump()
    }

    private fun armWindow(app: Context, cfg: Config, s: ReminderState, now: LocalDateTime) {
        val skip = s.handled.keys + listOfNotNull(s.active?.key)
        val slots = Schedule.upcoming(now, cfg.parsedTimes, skip).map { toMillis(it.at) to it.key }
        AlarmScheduler.scheduleDoses(app, slots)
    }

    // MARK: - Cycle

    private fun startCycle(
        app: Context, cfg: Config, s: ReminderState, key: String?, nowMs: Long, allowSpeech: Boolean = true,
    ): ReminderState {
        Log.i(TAG, "Firing reminder for ${key ?: "manual trigger"}")
        val active = ActiveCycle(key = key, since = nowMs, attempt = 0, nextNag = nowMs)
        return runAttempt(app, cfg, s.copy(lastFire = nowMs), active, nowMs, allowSpeech)
    }

    private fun runAttempt(
        app: Context, cfg: Config, s: ReminderState, active: ActiveCycle, nowMs: Long, allowSpeech: Boolean = true,
    ): ReminderState {
        val attempt = active.attempt + 1
        val nextNag = nowMs + Schedule.repeatIntervalSeconds(cfg) * 1000L
        val phrase = PhraseCache.pick(app, cfg)
        Notifications.postReminder(app, phrase, attempt)
        if (allowSpeech) Speaker.speak(app, listOf(phrase, Phrases.CONFIRM_PROMPT))
        AlarmScheduler.scheduleNag(app, nextNag)
        Log.i(TAG, "Attempt $attempt for ${active.key ?: "manual"}; next nag in ${Schedule.repeatIntervalSeconds(cfg)}s")
        return s.copy(active = active.copy(attempt = attempt, nextNag = nextNag))
    }

    private fun giveUp(app: Context, s: ReminderState, active: ActiveCycle, nowMs: Long): ReminderState {
        Log.w(TAG, "Gave up after ${active.attempt} attempts — dose ${active.key ?: "manual"} NOT acknowledged")
        AlarmScheduler.cancelNag(app)
        Notifications.clearReminder(app)
        Speaker.stop(app)
        Notifications.postMissed(app, active.key)
        val h = s.handled.toMutableMap()
        if (active.key != null) h[active.key] = Handled(nowMs, Outcome.MISSED)
        return s.copy(handled = h, active = null, lastGiveUp = nowMs)
    }

    // MARK: - Public API

    /** "I took them" from the notification or the app. Returns false if nothing was active. */
    fun acknowledge(context: Context, source: String): Boolean {
        val app = context.applicationContext
        synchronized(lock) {
            val s = StateStore.load(app)
            val active = s.active ?: return false
            val nowMs = System.currentTimeMillis()
            val h = s.handled.toMutableMap()
            if (active.key != null) h[active.key] = Handled(nowMs, Outcome.TAKEN)
            save(app, s.copy(handled = h, active = null, lastAck = nowMs, lastAckSource = source))
            AlarmScheduler.cancelNag(app)
            Notifications.clearReminder(app)
            Log.i(TAG, "Acknowledged via $source after ${active.attempt} attempt(s)")
        }
        // News/weather briefing is not ported yet: say what macOS says when it is off.
        Speaker.speak(app, listOf(Phrases.acknowledgments.random(), Phrases.FAREWELL))
        PhraseCache.refill(app, 2, "after acknowledged reminder")
        reconcile(app, "after acknowledge")
        return true
    }

    /** Marks one of today's doses taken from the Home screen (early, or after a give-up). */
    fun markTaken(context: Context, key: String) {
        val app = context.applicationContext
        val activeKey = StateStore.load(app).active?.key
        if (activeKey == key) {
            acknowledge(app, "app")
            return
        }
        synchronized(lock) {
            val s = StateStore.load(app)
            val h = s.handled.toMutableMap()
            h[key] = Handled(System.currentTimeMillis(), Outcome.TAKEN)
            save(app, s.copy(handled = h))
        }
        reconcile(app, "dose $key marked taken")
    }

    /** Delays the next nag by [SNOOZE_MINUTES]. The give-up clock keeps running. */
    fun snooze(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            val s = StateStore.load(app)
            val active = s.active ?: return
            val next = System.currentTimeMillis() + SNOOZE_MINUTES * 60_000L
            save(app, s.copy(active = active.copy(nextNag = next)))
            AlarmScheduler.scheduleNag(app, next)
            // The notification stays up so "I took them" is still one tap away.
            Speaker.stop(app)
            Log.i(TAG, "Snoozed ${active.key ?: "manual"} for $SNOOZE_MINUTES min")
        }
        bump()
    }

    /** Full test cycle with no dose slot (macOS `triggerNow`). False if a cycle is already running. */
    fun triggerNow(context: Context): Boolean {
        val app = context.applicationContext
        synchronized(lock) {
            val s = StateStore.load(app)
            if (s.active != null) {
                Log.i(TAG, "Trigger ignored — reminder already active")
                return false
            }
            save(app, startCycle(app, ConfigStore.current(app), s, null, System.currentTimeMillis()))
        }
        bump()
        return true
    }

    fun state(context: Context): ReminderState = StateStore.load(context.applicationContext)

    // MARK: - Home screen model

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

    data class TodayDose(val label: String, val key: String, val status: DoseStatus)

    fun today(context: Context): List<TodayDose> {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val s = StateStore.load(app)
        val now = LocalDateTime.now()
        return Schedule.slotsForDay(now.toLocalDate(), cfg.parsedTimes).map { slot ->
            val label = cfg.parsedTimes.first { t -> slot.at.hour == t.hour && slot.at.minute == t.minute }.label
            val h = s.handled[slot.key]
            val status = when {
                h != null -> when (h.outcome) {
                    Outcome.TAKEN -> DoseStatus.TAKEN
                    Outcome.MISSED -> DoseStatus.MISSED
                    Outcome.SUPERSEDED -> DoseStatus.SUPERSEDED
                    Outcome.PREINSTALL -> DoseStatus.SKIPPED
                }
                s.active?.key == slot.key -> DoseStatus.ACTIVE
                slot.at.isAfter(now) -> DoseStatus.UPCOMING
                java.time.Duration.between(slot.at, now).toMinutes() > cfg.catchUpMinutes -> DoseStatus.LAPSED
                else -> DoseStatus.DUE
            }
            TodayDose(label, slot.key, status)
        }
    }

    private fun save(app: Context, s: ReminderState) {
        StateStore.update(app) { s }
    }

    private fun bump() {
        _version.value = _version.value + 1
    }
}
