package com.pillreminder.android.reminder

import android.content.Context
import android.util.Log
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.phrases.PhraseCache
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.reminder.EngineCore.Effect
import com.pillreminder.android.speech.Speaker
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import java.time.Clock
import java.time.Instant
import java.time.ZoneId

/**
 * The reminder cycle, ported from macOS `ReminderEngine` onto alarms. The rules live in
 * [EngineCore] (pure, unit-tested); this object loads and saves `state.json` under [lock]
 * and carries out the side effects.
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
 *  - Corrections ([markCorrected], plan §4.8) write the state and remove the missed alert
 *    for that key. Nothing else: no reconcile, no alarms, no speech.
 */
object ReminderEngine {
    private const val TAG = "ReminderEngine"
    const val SNOOZE_MINUTES = EngineCore.SNOOZE_MINUTES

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

    private fun apply(app: Context, cfg: Config, effects: List<Effect>, allowSpeech: Boolean = true) {
        for (e in effects) when (e) {
            is Effect.Attempt -> {
                val phrase = PhraseCache.pick(app, cfg)
                Notifications.postReminder(app, phrase, e.attempt)
                if (allowSpeech) Speaker.speak(app, listOf(phrase, Phrases.CONFIRM_PROMPT))
                AlarmScheduler.scheduleNag(app, e.nextNag)
                Log.i(TAG, "Attempt ${e.attempt} for ${e.key ?: "manual"}; next nag in ${Schedule.repeatIntervalSeconds(cfg)}s")
            }
            is Effect.GiveUp -> {
                Log.w(TAG, "Gave up — dose ${e.key ?: "manual"} NOT acknowledged")
                AlarmScheduler.cancelNag(app)
                Notifications.clearReminder(app)
                Speaker.stop(app)
                Notifications.postMissed(app, e.key)
            }
            is Effect.RearmNag -> AlarmScheduler.scheduleNag(app, e.at)
            Effect.EndCycle -> {
                AlarmScheduler.cancelNag(app)
                Notifications.clearReminder(app)
            }
            is Effect.CancelMissed -> Notifications.cancelMissed(app, e.key)
        }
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
        val nowMs = clock.millis()
        Log.i(TAG, "Reconcile ($reason)")

        val step = EngineCore.tick(loadState(app, cfg, clock), cfg, nowMs, clock.zone)
        if (step.droppedUnparsable.isNotEmpty()) Log.w(TAG, "Dropped unparsable keys: ${step.droppedUnparsable}")
        if (step.firstRunMarked > 0) Log.i(TAG, "First run — ${step.firstRunMarked} earlier slot(s) marked as already handled")
        apply(app, cfg, step.effects, allowSpeech)
        save(app, cfg, clock, step.state)
        armWindow(app, cfg, step.state, nowMs, clock.zone)
        bump()
    }

    private fun armWindow(app: Context, cfg: Config, s: ReminderState, nowMs: Long, zone: ZoneId) {
        val slots = EngineCore.armed(s, cfg, nowMs, zone).map { Schedule.millisOf(it.at, zone) to it.key }
        AlarmScheduler.scheduleDoses(app, slots)
    }

    // MARK: - Acknowledge

    private fun afterAck(app: Context) {
        // News/weather briefing is not ported yet: say what macOS says when it is off.
        Speaker.speak(app, listOf(Phrases.acknowledgments.random(), Phrases.FAREWELL))
        PhraseCache.refill(app, 2, "after acknowledged reminder")
        reconcile(app, "after acknowledge")
    }

    /** Caller holds [lock]. Records the active cycle as taken; false if nothing was active. */
    private fun ackActiveLocked(app: Context, cfg: Config, clock: Clock, source: String): Boolean {
        val step = EngineCore.acknowledge(loadState(app, cfg, clock), clock.millis(), source) ?: return false
        save(app, cfg, clock, step.state)
        apply(app, cfg, step.effects)
        Log.i(TAG, "Acknowledged via $source")
        return true
    }

    /**
     * Global "I took them" (notification, active card): the active cycle only. Returns false
     * if nothing was active (`no_active_reminder`); never falls through to an early ack.
     */
    fun acknowledge(context: Context, source: String): Boolean {
        val app = context.applicationContext
        val acked = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            ackActiveLocked(app, cfg, clock(), source)
        }
        if (acked) afterAck(app)
        return acked
    }

    /**
     * "I took them" on a Due or Reminding-now row. The active key is a normal acknowledge;
     * a Due row is recorded as taken (source "app"); anything else is refused.
     */
    fun ackDue(context: Context, key: String): EngineCore.AckDueResult {
        val app = context.applicationContext
        val result = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val s = loadState(app, cfg, clock)
            val (r, step) = EngineCore.ackDue(s, key, cfg, clock.millis(), clock.zone, "app")
            when (r) {
                EngineCore.AckDueResult.IS_ACTIVE ->
                    if (ackActiveLocked(app, cfg, clock, "app")) r else EngineCore.AckDueResult.NOT_DUE
                EngineCore.AckDueResult.ACKNOWLEDGED -> {
                    save(app, cfg, clock, step!!.state)
                    apply(app, cfg, step.effects)
                    Log.i(TAG, "Due dose $key marked taken")
                    r
                }
                EngineCore.AckDueResult.NOT_DUE -> r
            }
        }
        when (result) {
            EngineCore.AckDueResult.IS_ACTIVE -> afterAck(app)
            EngineCore.AckDueResult.ACKNOWLEDGED -> reconcile(app, "due dose $key marked taken")
            EngineCore.AckDueResult.NOT_DUE -> bump()
        }
        return result
    }

    /**
     * "I took them" before the dose (D8, D9). [key] null is the global entry (the active
     * cycle if any, else the next slot); a key is one Today row. See [EngineCore.acknowledgeEarly].
     */
    fun acknowledgeEarly(context: Context, key: String? = null, source: String = "app"): EngineCore.EarlyAck {
        val app = context.applicationContext
        val result = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val (r, step) = EngineCore.acknowledgeEarly(loadState(app, cfg, clock), cfg, clock.millis(), clock.zone, key, source)
            if (step != null) {
                save(app, cfg, clock, step.state)
                apply(app, cfg, step.effects)
            }
            Log.i(TAG, "Early acknowledge (${key ?: "next"}): $r")
            r
        }
        when (result) {
            is EngineCore.EarlyAck.Acknowledged -> afterAck(app)
            is EngineCore.EarlyAck.Acked -> {
                // One short line (plan §4.3); Undo stays silent.
                EngineCore.earlyAckSpeech(result)?.let { Speaker.speak(app, it) }
                // Drops that dose's alarm.
                reconcile(app, "early ack ${result.key}")
            }
            else -> bump()
        }
        return result
    }

    /** Undoes an early ack while its dose time is still ahead; the alarm is re-armed. */
    fun undoEarlyAck(context: Context, key: String? = null): EngineCore.Undo {
        val app = context.applicationContext
        val result = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val (r, step) = EngineCore.undoEarlyAck(loadState(app, cfg, clock), clock.millis(), clock.zone, key)
            if (step != null) save(app, cfg, clock, step.state)
            Log.i(TAG, "Undo early acknowledge (${key ?: "next"}): $r")
            r
        }
        if (result is EngineCore.Undo.Undone) reconcile(app, "early ack ${result.key} undone") else bump()
        return result
    }

    /**
     * Records a Missed, Superseded or Lapsed dose (today or yesterday) as taken (plan §4.8).
     * Writes under [lock], removes the missed alert for [key], bumps [version]. Does not
     * reconcile, arm alarms, notify or speak. There is no Undo.
     */
    fun markCorrected(context: Context, key: String, source: String = ReminderState.SOURCE_CORRECTION): EngineCore.CorrectionResult {
        val app = context.applicationContext
        val result = synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val (r, step) = EngineCore.markCorrected(loadState(app, cfg, clock), key, cfg, clock.millis(), clock.zone, source)
            if (step != null) {
                save(app, cfg, clock, step.state)
                apply(app, cfg, step.effects)
            }
            Log.i(TAG, "Correction for $key: ${r.json}")
            r
        }
        bump()
        return result
    }

    /** True if [markCorrected] would record a correction for [key] now. */
    fun correctable(context: Context, key: String): Boolean {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        return EngineCore.correctable(key, loadState(app, cfg, clock), cfg, clock.millis(), clock.zone)
    }

    /** Delays the next nag by [SNOOZE_MINUTES]. The give-up clock keeps running. */
    fun snooze(context: Context) {
        val app = context.applicationContext
        synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val step = EngineCore.snooze(loadState(app, cfg, clock), clock.millis()) ?: return
            save(app, cfg, clock, step.state)
            apply(app, cfg, step.effects)
            // The notification stays up so "I took them" is still one tap away.
            Speaker.stop(app)
            Log.i(TAG, "Snoozed ${step.state.active?.key ?: "manual"} for $SNOOZE_MINUTES min")
        }
        bump()
    }

    /** Full test cycle with no dose slot (macOS `triggerNow`). False if a cycle is already running. */
    fun triggerNow(context: Context): Boolean {
        val app = context.applicationContext
        synchronized(lock) {
            val cfg = ConfigStore.current(app)
            val clock = clock()
            val step = EngineCore.triggerNow(loadState(app, cfg, clock), cfg, clock.millis())
            if (step == null) {
                Log.i(TAG, "Trigger ignored — reminder already active")
                return false
            }
            Log.i(TAG, "Firing reminder for manual trigger")
            apply(app, cfg, step.effects)
            save(app, cfg, clock, step.state)
        }
        bump()
        return true
    }

    fun state(context: Context): ReminderState {
        val app = context.applicationContext
        return loadState(app, ConfigStore.current(app), clock())
    }

    // MARK: - Home screen model

    /** Everything the Home screen shows. Reads files: call it off the main thread (AND-17). */
    fun homeModel(context: Context): HomeUiState {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        val s = loadState(app, cfg, clock)
        return HomeModel.build(
            s, cfg, clock.millis(), clock.zone,
            stateCorruptBackup = StateStore.lastCorruptBackup,
            configCorruptBackup = ConfigStore.lastCorruptBackup,
        )
    }

    /** Today's rows: records and slots that existed today (AND-23). */
    fun today(context: Context): List<DoseRow> {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        return EngineCore.todayRows(loadState(app, cfg, clock), cfg, clock.millis(), clock.zone)
    }

    /** Yesterday's rows (plan §4.8.2); before-install rows hidden. */
    fun yesterdayRows(context: Context): List<DoseRow> {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        return EngineCore.yesterdayRows(loadState(app, cfg, clock), cfg, clock.millis(), clock.zone)
    }

    /** Next dose still to come, skipping handled and active slots, and minutes until it (AND-03). */
    fun nextDose(context: Context): Pair<String, Int>? {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        val clock = clock()
        val s = loadState(app, cfg, clock)
        val skip = s.handled.keys + listOfNotNull(s.active?.key)
        return Schedule.nextDose(Instant.ofEpochMilli(clock.millis()), clock.zone, cfg.parsedTimes, skip)
    }

    private fun bump() {
        _version.value = _version.value + 1
    }
}
