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
import java.time.Clock
import java.time.Instant
import java.time.LocalDate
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
 *  - Only slots that existed count (`times_log` and `initialized_at`, plan §4.6), so a
 *    time added just after its minute does not fire at once (AND-18).
 */
object ReminderEngine {
    private const val TAG = "ReminderEngine"
    const val SNOOZE_MINUTES = 10
    private const val NAG_GRACE_MS = 2_000L

    private val lock = Any()
    private val _version = MutableStateFlow(0L)

    /** Bumped on every state change so the UI can refresh. */
    val version: StateFlow<Long> = _version

    /** Test hook: a fixed clock. Null means the system clock in the *current* default zone. */
    @Volatile internal var clockOverride: Clock? = null

    /** Built per call so a time-zone change is picked up immediately. */
    fun clock(): Clock = clockOverride ?: Clock.system(ZoneId.systemDefault())

    private fun loadState(app: Context, cfg: Config, clock: Clock): ReminderState =
        StateStore.load(app, clock.millis(), clock.zone, cfg.parsedTimes.map { it.label })

    private fun save(app: Context, cfg: Config, clock: Clock, s: ReminderState) {
        StateStore.update(app, clock.millis(), clock.zone, cfg.parsedTimes.map { it.label }) { s }
    }

    // MARK: - Tick

    /**
     * [allowSpeech] is false when called from BOOT_COMPLETED: Android 15 forbids starting a
     * media-playback foreground service from that broadcast, so a catch-up reminder found at
     * boot is notification-only until its first nag alarm.
     */
    fun reconcile(context: Context, reason: String, allowSpeech: Boolean = true) = synchronized(lock) {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        val zone = clock.zone
        val nowMs = clock.millis()
        val now = Instant.ofEpochMilli(nowMs)
        val times = cfg.parsedTimes.map { it.label }
        Log.i(TAG, "Reconcile ($reason)")

        var s = loadState(app, cfg, clock)
        if (s.initialized) s = s.copy(timesLog = Schedule.syncTimesLog(s.timesLog, times, nowMs))
        val pruned = Schedule.pruneByDate(s, now.atZone(zone).toLocalDate(), zone)
        if (pruned.droppedUnparsable.isNotEmpty()) Log.w(TAG, "Dropped unparsable keys: ${pruned.droppedUnparsable}")
        s = pruned.state

        val active = s.active
        if (active != null) {
            if (Schedule.isExpired(active.since, nowMs, cfg.giveUpMinutes)) {
                s = giveUp(app, s, active, nowMs)
            } else if (active.nextNag <= nowMs + NAG_GRACE_MS) {
                s = runAttempt(app, cfg, s, active, nowMs, allowSpeech)
            } else {
                // Re-arm after a reboot or app update; harmless if already armed.
                AlarmScheduler.scheduleNag(app, active.nextNag)
            }
        }

        if (s.active == null) {
            if (!s.initialized) {
                // First run ever: don't nag about doses that passed before install.
                val due = Schedule.dueSlots(now, zone, cfg.parsedTimes, cfg.catchUpMinutes, s.handled.keys)
                val h = s.handled.toMutableMap()
                for (d in due) h[d.key] = Handled(nowMs, Outcome.PREINSTALL)
                s = s.copy(
                    handled = h,
                    initialized = true,
                    initializedAt = nowMs,
                    timesLog = listOf(ReminderState.TimesEntry(nowMs, times)),
                )
                Log.i(TAG, "First run — ${due.size} earlier slot(s) marked as already handled")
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
                    for (d in due.dropLast(1)) {
                        h[d.key] = Handled(nowMs, Outcome.SUPERSEDED)
                        Log.w(TAG, "Slot ${d.key} superseded by later missed slot ${latest.key}")
                    }
                    s = s.copy(handled = h)
                    s = startCycle(app, cfg, s, latest.key, nowMs, allowSpeech)
                }
            }
        }

        save(app, cfg, clock, s)
        armWindow(app, cfg, s, now, zone)
        bump()
    }

    private fun armWindow(app: Context, cfg: Config, s: ReminderState, now: Instant, zone: ZoneId) {
        val skip = s.handled.keys + listOfNotNull(s.active?.key)
        val slots = Schedule.upcoming(now, zone, cfg.parsedTimes, skip).map { Schedule.millisOf(it.at, zone) to it.key }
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

    /** Records the active cycle as taken. Caller holds [lock]. False if nothing was active. */
    private fun ackActiveLocked(app: Context, cfg: Config, clock: Clock, s: ReminderState, source: String): Boolean {
        val active = s.active ?: return false
        val nowMs = clock.millis()
        val h = s.handled.toMutableMap()
        if (active.key != null) h[active.key] = Handled(nowMs, Outcome.TAKEN, source = source)
        save(app, cfg, clock, s.copy(handled = h, active = null, lastAck = nowMs, lastAckSource = source))
        AlarmScheduler.cancelNag(app)
        Notifications.clearReminder(app)
        Log.i(TAG, "Acknowledged via $source after ${active.attempt} attempt(s)")
        return true
    }

    private fun afterAck(app: Context) {
        // News/weather briefing is not ported yet: say what macOS says when it is off.
        Speaker.speak(app, listOf(Phrases.acknowledgments.random(), Phrases.FAREWELL))
        PhraseCache.refill(app, 2, "after acknowledged reminder")
        reconcile(app, "after acknowledge")
    }

    /** "I took them" from the notification or the app. Returns false if nothing was active. */
    fun acknowledge(context: Context, source: String): Boolean {
        val app = context.applicationContext
        val acked = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            ackActiveLocked(app, cfg, clock, loadState(app, cfg, clock), source)
        }
        if (acked) afterAck(app)
        return acked
    }

    /** Marks one of today's doses taken from the Home screen (early, or after a give-up). */
    fun markTaken(context: Context, key: String) {
        val app = context.applicationContext
        // AND-07: the "is it the active one?" check and the write happen under one lock.
        val wasActive = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val s = loadState(app, cfg, clock)
            if (s.active != null && s.active.key == key) {
                ackActiveLocked(app, cfg, clock, s, "app")
            } else {
                val h = s.handled.toMutableMap()
                h[key] = Handled(clock.millis(), Outcome.TAKEN, source = "app")
                save(app, cfg, clock, s.copy(handled = h))
                false
            }
        }
        Notifications.cancelMissed(app, key)
        if (wasActive) afterAck(app) else reconcile(app, "dose $key marked taken")
    }

    /** Delays the next nag by [SNOOZE_MINUTES]. The give-up clock keeps running. */
    fun snooze(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val s = loadState(app, cfg, clock)
            val active = s.active ?: return
            val next = clock.millis() + SNOOZE_MINUTES * 60_000L
            save(app, cfg, clock, s.copy(active = active.copy(nextNag = next)))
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
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val s = loadState(app, cfg, clock)
            if (s.active != null) {
                Log.i(TAG, "Trigger ignored — reminder already active")
                return false
            }
            save(app, cfg, clock, startCycle(app, cfg, s, null, clock.millis()))
        }
        bump()
        return true
    }

    fun state(context: Context): ReminderState {
        val app = context.applicationContext
        return loadState(app, ConfigStore.current(app), clock())
    }

    // MARK: - Home screen model

    /** Today's rows: records and slots that existed today (AND-23). */
    fun today(context: Context): List<DoseRow> {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        val s = loadState(app, cfg, clock)
        val now = clock.instant()
        return Schedule.dayRows(now.atZone(clock.zone).toLocalDate(), now, clock.zone, s, cfg.catchUpMinutes)
    }

    /** Next dose still to come, skipping handled and active slots, and minutes until it (AND-03). */
    fun nextDose(context: Context): Pair<String, Int>? {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        val s = loadState(app, cfg, clock)
        val skip = s.handled.keys + listOfNotNull(s.active?.key)
        return Schedule.nextDose(clock.instant(), clock.zone, cfg.parsedTimes, skip)
    }

    private fun bump() {
        _version.value = _version.value + 1
    }
}
