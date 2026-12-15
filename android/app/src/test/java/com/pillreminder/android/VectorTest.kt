package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.DoseRow
import com.pillreminder.android.reminder.DoseStatus
import com.pillreminder.android.reminder.EngineCore
import com.pillreminder.android.reminder.EngineCore.Effect
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import com.pillreminder.android.reminder.Schedule
import com.pillreminder.android.reminder.StateStore
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * Runs every vector in `shared/test-vectors/behavior.json` (plan §7.2) against [EngineCore],
 * [HomeModel] and [StateStore]. All vectors must pass; the B and C counts are printed.
 */
class VectorTest {
    @get:Rule val tmp = TemporaryFolder()

    private val doc: JSONObject by lazy { JSONObject(RepoFiles.find("shared/test-vectors/behavior.json").readText()) }

    private class Ctx(
        var zone: ZoneId,
        var nowMs: Long,
        var cfg: Config,
        var state: ReminderState,
        val dir: File,
    ) {
        var result: String? = null
        var target: String? = null
        var minutesUntil: Int? = null
        var windowMinutes: Int? = null
        var opensAt: Long? = null
        var message: String? = null
        var effects: List<Effect>? = null
        var delayMs: Long? = null
        var instant: Instant? = null
        var latenessMinutes: Long? = null
        var outcomesV1: Map<String, String>? = null

        fun clear() {
            result = null; target = null; minutesUntil = null; windowMinutes = null; opensAt = null
            message = null; effects = null; delayMs = null; instant = null; latenessMinutes = null; outcomesV1 = null
        }
    }

    @Test
    fun allVectorsPass() {
        val vectors = doc.getJSONArray("vectors")
        val failures = ArrayList<String>()
        var b = 0
        var c = 0
        var bPassed = 0
        var cPassed = 0
        for (i in 0 until vectors.length()) {
            val v = vectors.getJSONObject(i)
            val id = v.getString("id")
            val errs = runVector(v)
            when (id.first()) {
                'B' -> { b++; if (errs.isEmpty()) bPassed++ }
                'C' -> { c++; if (errs.isEmpty()) cPassed++ }
            }
            failures += errs.map { "$id: $it" }
        }
        println("Behaviour vectors passed: B $bPassed/$b, C $cPassed/$c")
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertEquals("B vectors", 22, b)
        assertEquals("C vectors", 24, c)
    }

    @Test
    fun vectorIdsAreCompleteAndUnique() {
        val ids = (0 until doc.getJSONArray("vectors").length()).map { doc.getJSONArray("vectors").getJSONObject(it).getString("id") }
        val expected = (1..22).map { "B%02d".format(it) } + (1..24).map { "C%02d".format(it) }
        assertEquals(expected, ids)
    }

    // MARK: - Setup

    private fun parseTime(s: String, zone: ZoneId): Long =
        if (s.endsWith("Z")) Instant.parse(s).toEpochMilli()
        else LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()

    private fun strings(a: JSONArray): List<String> = (0 until a.length()).map { a.getString(it) }

    private fun config(o: JSONObject, base: Config = Config()): Config = base.copy(
        pillTimes = o.optJSONArray("pill_times")?.let { strings(it) } ?: base.pillTimes,
        catchUpMinutes = if (o.has("catch_up_minutes")) o.getInt("catch_up_minutes") else base.catchUpMinutes,
        giveUpMinutes = if (o.has("give_up_minutes")) o.getInt("give_up_minutes") else base.giveUpMinutes,
        repeatSeconds = if (o.has("repeat_seconds")) o.getInt("repeat_seconds") else base.repeatSeconds,
        earlyAckWindowMinutes = if (o.has("early_ack_window_minutes")) o.getInt("early_ack_window_minutes") else base.earlyAckWindowMinutes,
    )

    private fun merged(given: JSONObject): JSONObject {
        val m = JSONObject(doc.getJSONObject("defaults").toString())
        for (k in given.keys()) m.put(k, given.get(k))
        return m
    }

    private fun buildState(g: JSONObject, cfg: Config, zone: ZoneId): ReminderState {
        val initialized = g.optBoolean("initialized", true)
        val initAt = if (initialized) parseTime(g.getString("initialized_at"), zone) else null
        val log = g.optJSONArray("times_log")?.let { a ->
            (0 until a.length()).map { a.getJSONObject(it) }.map { TimesEntry(parseTime(it.getString("from"), zone), strings(it.getJSONArray("times"))) }
        } ?: if (initAt != null) listOf(TimesEntry(initAt, cfg.parsedTimes.map { it.label })) else emptyList()
        val handled = linkedMapOf<String, Handled>()
        g.optJSONObject("handled")?.let { h ->
            for (k in h.keys()) {
                val e = h.getJSONObject(k)
                handled[k] = Handled(
                    at = parseTime(e.getString("at"), zone),
                    outcome = Outcome.from(e.getString("outcome")),
                    source = e.optString("source").ifEmpty { null },
                    correctedFrom = e.optString("corrected_from").ifEmpty { null },
                    originalAt = if (e.has("original_at") && !e.isNull("original_at")) parseTime(e.getString("original_at"), zone) else null,
                )
            }
        }
        val early = linkedMapOf<String, Long>()
        g.optJSONObject("early_acked")?.let { e -> for (k in e.keys()) early[k] = parseTime(e.getString(k), zone) }
        val active = g.optJSONObject("active")?.let {
            ActiveCycle(it.getString("key"), parseTime(it.getString("since"), zone), it.getInt("attempt"), parseTime(it.getString("next_nag"), zone))
        }
        return ReminderState(
            handled = handled, initialized = initialized, initializedAt = initAt, timesLog = log,
            earlyAcked = early, active = active,
        )
    }

    // MARK: - Run

    private fun runVector(v: JSONObject): List<String> {
        val g = merged(v.optJSONObject("given") ?: JSONObject())
        val zone = ZoneId.of(g.getString("zone"))
        val cfg = config(g)
        val ctx = Ctx(zone, parseTime(g.getString("now"), zone), cfg, buildState(g, cfg, zone), tmp.newFolder())
        val errs = ArrayList<String>()
        val steps = v.getJSONArray("steps")
        for (i in 0 until steps.length()) {
            val step = steps.getJSONObject(i)
            step.optString("at").takeIf { it.isNotEmpty() }?.let { ctx.nowMs = parseTime(it, ctx.zone) }
            val beforeJson = ctx.state.toJson()
            val beforeState = ctx.state
            val beforeArmed = EngineCore.armed(ctx.state, ctx.cfg, ctx.nowMs, ctx.zone)
            ctx.clear()
            try {
                act(ctx, step)
            } catch (e: Exception) {
                errs += "step $i (${step.getString("action")}): threw $e"
                continue
            }
            step.optJSONObject("expect")?.let { exp ->
                check(ctx, exp, beforeJson, beforeState, beforeArmed).forEach { errs += "step $i (${step.getString("action")}): $it" }
            }
        }
        return errs
    }

    private fun act(ctx: Ctx, step: JSONObject) {
        val key = step.optString("key").ifEmpty { null }
        when (val action = step.getString("action")) {
            "tick" -> {
                val s = EngineCore.tick(ctx.state, ctx.cfg, ctx.nowMs, ctx.zone)
                ctx.state = s.state
                ctx.effects = s.effects
            }
            "ack" -> {
                val s = EngineCore.acknowledge(ctx.state, ctx.nowMs, "app")
                ctx.result = if (s == null) "no_active_reminder" else "acknowledged"
                s?.let { ctx.state = it.state; ctx.effects = it.effects }
            }
            "early_ack" -> {
                val (r, s) = EngineCore.acknowledgeEarly(ctx.state, ctx.cfg, ctx.nowMs, ctx.zone, key)
                ctx.result = when (r) {
                    is EngineCore.EarlyAck.Acknowledged -> { ctx.target = r.key; "acknowledged" }
                    is EngineCore.EarlyAck.Acked -> { ctx.target = r.key; ctx.minutesUntil = r.minutesUntil; "acked" }
                    is EngineCore.EarlyAck.Already -> { ctx.target = r.key; "already" }
                    is EngineCore.EarlyAck.OutsideWindow -> {
                        ctx.target = r.key; ctx.minutesUntil = r.minutesUntil; ctx.windowMinutes = r.windowMinutes; ctx.opensAt = r.opensAt
                        "outside_window"
                    }
                    EngineCore.EarlyAck.Disabled -> "disabled"
                    EngineCore.EarlyAck.NoUpcomingSlot -> "no_upcoming_slot"
                    is EngineCore.EarlyAck.NotUpcoming -> "not_upcoming"
                }
                s?.let { ctx.state = it.state; ctx.effects = it.effects }
            }
            "undo" -> {
                val (r, s) = EngineCore.undoEarlyAck(ctx.state, ctx.nowMs, ctx.zone, key)
                ctx.result = when (r) {
                    is EngineCore.Undo.Undone -> { ctx.target = r.key; "undone" }
                    EngineCore.Undo.NothingToUndo -> "nothing_to_undo"
                }
                s?.let { ctx.state = it.state; ctx.effects = it.effects }
            }
            "snooze" -> {
                val s = EngineCore.snooze(ctx.state, ctx.nowMs)
                ctx.result = if (s == null) "no_active_reminder" else "snoozed"
                s?.let { ctx.state = it.state; ctx.effects = it.effects }
            }
            "correct" -> {
                val (r, s) = EngineCore.markCorrected(ctx.state, key!!, ctx.cfg, ctx.nowMs, ctx.zone)
                ctx.result = r.json
                ctx.message = HomeModel.correctionMessage(r)
                ctx.effects = s?.effects ?: emptyList()
                s?.let { ctx.state = it.state }
            }
            "correctable" -> ctx.result = EngineCore.correctable(key!!, ctx.state, ctx.cfg, ctx.nowMs, ctx.zone).toString()
            "render" -> Unit
            "prune" -> {
                val today = Instant.ofEpochMilli(ctx.nowMs).atZone(ctx.zone).toLocalDate()
                ctx.state = Schedule.pruneByDate(ctx.state, today, ctx.zone).state
            }
            "set_zone" -> ctx.zone = ZoneId.of(step.getString("zone"))
            "set_config" -> ctx.cfg = config(step.getJSONObject("config"), ctx.cfg)
            "load" -> {
                ctx.dir.listFiles()?.forEach { it.delete() }
                File(ctx.dir, StateStore.FILE_NAME).writeText(step.getString("file"))
                ctx.state = StateStore.loadIn(ctx.dir, ctx.nowMs, ctx.zone, ctx.cfg.parsedTimes.map { it.label })
            }
            "reload" -> {
                File(ctx.dir, StateStore.FILE_NAME).writeText(ctx.state.toJson())
                ctx.state = StateStore.loadIn(ctx.dir, ctx.nowMs, ctx.zone, ctx.cfg.parsedTimes.map { it.label })
            }
            "v1_decode" -> {
                // What the v1 Android decoder did with each entry (StateStore v1).
                val h = JSONObject(ctx.state.toJson()).getJSONObject("handled")
                ctx.outcomesV1 = h.keys().asSequence().associateWith { k ->
                    val e = h.getJSONObject(k)
                    e.optLong("at")
                    Outcome.from(e.optString("outcome")).json
                }
            }
            "resolve" -> {
                val at = Schedule.instantOf(Schedule.parseKey(key!!)!!, ctx.zone)
                ctx.instant = at
                ctx.latenessMinutes = Duration.between(at, Instant.ofEpochMilli(ctx.nowMs)).toMinutes()
            }
            "refresh_delay" -> ctx.delayMs = HomeModel.millisUntilRefresh(ctx.nowMs, ctx.zone)
            else -> error("unknown action $action")
        }
    }

    // MARK: - Expectations

    private fun statusName(s: DoseStatus): String = when (s) {
        DoseStatus.TAKEN -> "taken"
        DoseStatus.MISSED -> "missed"
        DoseStatus.SUPERSEDED -> "superseded"
        DoseStatus.SKIPPED -> "before_install"
        DoseStatus.ACTIVE -> "reminding_now"
        DoseStatus.DUE -> "due"
        DoseStatus.UPCOMING -> "upcoming"
        DoseStatus.LAPSED -> "lapsed"
    }

    private fun effectName(e: Effect): String = when (e) {
        is Effect.Attempt -> "attempt:${e.key ?: "manual"}"
        is Effect.GiveUp -> "give_up:${e.key ?: "manual"}"
        is Effect.RearmNag -> "rearm_nag"
        Effect.EndCycle -> "end_cycle"
        is Effect.CancelMissed -> "cancel_missed:${e.key}"
    }

    private fun rowErrors(name: String, rows: List<DoseRow>, exp: JSONArray, zone: ZoneId, exact: Boolean): List<String> {
        val errs = ArrayList<String>()
        if (exact && rows.size != exp.length()) {
            errs += "$name: expected ${exp.length()} rows, got ${rows.map { "${it.label} ${statusName(it.status)}" }}"
            return errs
        }
        for (i in 0 until exp.length()) {
            val e = exp.getJSONObject(i)
            val r = if (exact) rows[i] else rows.firstOrNull { it.label == e.getString("label") }
            if (r == null) { errs += "$name: no row ${e.getString("label")}"; continue }
            if (r.label != e.getString("label")) errs += "$name[$i]: label ${r.label} != ${e.getString("label")}"
            if (e.has("status") && statusName(r.status) != e.getString("status")) errs += "$name ${r.label}: status ${statusName(r.status)} != ${e.getString("status")}"
            if (e.has("text") && HomeModel.statusText(r, zone) != e.getString("text")) errs += "$name ${r.label}: text '${HomeModel.statusText(r, zone)}' != '${e.getString("text")}'"
            if (e.has("correctable") && r.correctable != e.getBoolean("correctable")) errs += "$name ${r.label}: correctable ${r.correctable}"
        }
        return errs
    }

    private fun check(
        ctx: Ctx, exp: JSONObject, beforeJson: String, before: ReminderState, beforeArmed: List<Schedule.Slot>,
    ): List<String> {
        val errs = ArrayList<String>()
        val s = ctx.state
        fun eq(name: String, expected: Any?, actual: Any?) {
            if (expected != actual) errs += "$name: expected $expected, got $actual"
        }
        val home by lazy { HomeModel.build(s, ctx.cfg, ctx.nowMs, ctx.zone) }
        for (k in exp.keys()) {
            when (k) {
                "result" -> eq(k, exp.getString(k), ctx.result)
                "target" -> eq(k, exp.getString(k), ctx.target)
                "minutes_until" -> eq(k, exp.getInt(k), ctx.minutesUntil)
                "window_minutes" -> eq(k, exp.getInt(k), ctx.windowMinutes)
                "opens_at" -> eq(k, parseTime(exp.getString(k), ctx.zone), ctx.opensAt)
                "message" -> eq(k, exp.getString(k), ctx.message)
                "initialized" -> eq(k, exp.getBoolean(k), s.initialized)
                "effects" -> eq(k, strings(exp.getJSONArray(k)), ctx.effects.orEmpty().map { effectName(it) })
                "no_attempt" -> if (ctx.effects.orEmpty().any { it is Effect.Attempt }) errs += "unexpected attempt: ${ctx.effects}"
                "state_unchanged" -> eq(k, beforeJson, s.toJson())
                "active_unchanged" -> eq(k, before.active, s.active)
                "early_acked_unchanged" -> eq(k, before.earlyAcked, s.earlyAcked)
                "armed_unchanged" -> eq(k, beforeArmed, EngineCore.armed(s, ctx.cfg, ctx.nowMs, ctx.zone))
                "armed_first" -> eq(k, exp.getString(k), EngineCore.armed(s, ctx.cfg, ctx.nowMs, ctx.zone).firstOrNull()?.key)
                "give_up_at" -> eq(k, parseTime(exp.getString(k), ctx.zone), s.active?.let { it.since + ctx.cfg.giveUpMinutes * 60_000L })
                "active" -> {
                    if (exp.isNull(k)) eq(k, null, s.active)
                    else {
                        val a = exp.getJSONObject(k)
                        val act = s.active
                        if (act == null) errs += "active: expected ${a}, got null"
                        else {
                            if (a.has("key")) eq("active.key", a.getString("key"), act.key)
                            if (a.has("attempt")) eq("active.attempt", a.getInt("attempt"), act.attempt)
                            if (a.has("next_nag")) eq("active.next_nag", parseTime(a.getString("next_nag"), ctx.zone), act.nextNag)
                        }
                    }
                }
                "handled" -> {
                    val h = exp.getJSONObject(k)
                    for (key in h.keys()) {
                        val actual = s.handled[key]
                        if (h.isNull(key)) { if (actual != null) errs += "handled[$key]: expected absent, got $actual"; continue }
                        if (actual == null) { errs += "handled[$key]: missing"; continue }
                        val e = h.getJSONObject(key)
                        if (e.has("outcome")) eq("handled[$key].outcome", e.getString("outcome"), actual.outcome.json)
                        if (e.has("source")) eq("handled[$key].source", e.getString("source"), actual.source)
                        if (e.has("corrected_from")) eq("handled[$key].corrected_from", e.getString("corrected_from"), actual.correctedFrom)
                        if (e.has("original_at")) eq(
                            "handled[$key].original_at",
                            if (e.isNull("original_at")) null else parseTime(e.getString("original_at"), ctx.zone),
                            actual.originalAt,
                        )
                        if (e.has("at")) eq("handled[$key].at", parseTime(e.getString("at"), ctx.zone), actual.at)
                    }
                }
                "early_acked" -> {
                    val e = exp.getJSONObject(k)
                    for (key in e.keys()) eq("early_acked[$key]", e.getBoolean(key), s.earlyAcked.containsKey(key))
                }
                "today" -> errs += rowErrors("today", home.today, exp.getJSONArray(k), ctx.zone, exact = true)
                "yesterday" -> errs += rowErrors("yesterday", home.yesterday, exp.getJSONArray(k), ctx.zone, exact = true)
                "today_includes" -> errs += rowErrors("today", home.today, exp.getJSONArray(k), ctx.zone, exact = false)
                "yesterday_includes" -> errs += rowErrors("yesterday", home.yesterday, exp.getJSONArray(k), ctx.zone, exact = false)
                "today_labels" -> eq(k, strings(exp.getJSONArray(k)), home.today.map { it.label })
                "yesterday_labels" -> eq(k, strings(exp.getJSONArray(k)), home.yesterday.map { it.label })
                "today_date" -> eq(k, LocalDate.parse(exp.getString(k)), home.todayDate)
                "yesterday_date" -> eq(k, LocalDate.parse(exp.getString(k)), home.yesterdayDate)
                "backup_exists" -> {
                    val prefix = exp.getString(k)
                    if (ctx.dir.listFiles()?.none { it.name.startsWith(prefix) } != false) errs += "no backup file $prefix*"
                }
                "outcome_v1" -> {
                    val o = exp.getJSONObject(k)
                    for (key in o.keys()) eq("v1[$key]", o.getString(key), ctx.outcomesV1?.get(key))
                }
                "instant" -> eq(k, Instant.parse(exp.getString(k)), ctx.instant)
                "lateness_minutes" -> eq(k, exp.getLong(k), ctx.latenessMinutes)
                "delay_ms" -> eq(k, exp.getLong(k), ctx.delayMs)
                else -> errs += "unknown expectation $k"
            }
        }
        return errs
    }
}
