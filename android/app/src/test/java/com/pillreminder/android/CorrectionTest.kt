package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.DoseStatus
import com.pillreminder.android.reminder.EngineCore
import com.pillreminder.android.reminder.EngineCore.CorrectionResult
import com.pillreminder.android.reminder.EngineCore.Effect
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import com.pillreminder.android.reminder.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId
import java.util.Locale

/** Backward acknowledgment: every [CorrectionResult] (plan §4.8; X-01, AND-22). */
class CorrectionTest {
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val four = listOf("07:00", "13:00", "17:00", "21:00")
    private val cfg = Config(pillTimes = four)
    private fun ms(s: String): Long = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val installed = ms("2026-12-01T00:00")
    private val now = ms("2026-12-15T07:30")

    private fun state(
        handled: Map<String, Handled> = emptyMap(),
        active: ActiveCycle? = null,
        early: Map<String, Long> = emptyMap(),
        log: List<TimesEntry> = listOf(TimesEntry(installed, four)),
        initializedAt: Long = installed,
    ) = ReminderState(handled = handled, initialized = true, initializedAt = initializedAt, timesLog = log, active = active, earlyAcked = early)

    private val missedAt = ms("2026-12-14T22:30")

    @Test
    fun missedIsCorrected() {
        val s = state(mapOf("2026-12-14 21:00" to Handled(missedAt, Outcome.MISSED)))
        val (r, step) = EngineCore.markCorrected(s, "2026-12-14 21:00", cfg, now, zone)
        assertEquals(CorrectionResult.CORRECTED, r)
        assertEquals(
            Handled(now, Outcome.TAKEN, source = "correction", correctedFrom = "missed", originalAt = missedAt),
            step!!.state.handled["2026-12-14 21:00"],
        )
        assertEquals(listOf<Effect>(Effect.CancelMissed("2026-12-14 21:00")), step.effects)
    }

    @Test
    fun supersededAndLapsedAreCorrected() {
        val s = state(mapOf("2026-12-14 17:00" to Handled(missedAt, Outcome.SUPERSEDED)))
        assertEquals("superseded", EngineCore.markCorrected(s, "2026-12-14 17:00", cfg, now, zone).second!!.state.handled["2026-12-14 17:00"]!!.correctedFrom)
        val lapsed = EngineCore.markCorrected(state(), "2026-12-14 13:00", cfg, now, zone).second!!.state.handled["2026-12-14 13:00"]!!
        assertEquals("lapsed", lapsed.correctedFrom)
        assertNull(lapsed.originalAt)
    }

    @Test
    fun takenIsAlreadyWithNoWrite() {
        val s = state(mapOf("2026-12-14 21:00" to Handled(missedAt, Outcome.TAKEN, "notification")))
        assertEquals(CorrectionResult.ALREADY to null, EngineCore.markCorrected(s, "2026-12-14 21:00", cfg, now, zone))
    }

    @Test
    fun olderThanYesterdayIsOutOfRange() {
        val s = state(mapOf("2026-12-13 21:00" to Handled(missedAt, Outcome.MISSED)))
        assertEquals(CorrectionResult.OUT_OF_RANGE, EngineCore.markCorrected(s, "2026-12-13 21:00", cfg, now, zone).first)
        assertEquals(CorrectionResult.OUT_OF_RANGE, EngineCore.markCorrected(s, "2026-12-16 07:00", cfg, now, zone).first)
    }

    @Test
    fun slotThatNeverExistedIsNoSuchSlot() {
        assertEquals(CorrectionResult.NO_SUCH_SLOT, EngineCore.markCorrected(state(), "2026-12-14 15:00", cfg, now, zone).first)
        assertEquals(CorrectionResult.NO_SUCH_SLOT, EngineCore.markCorrected(state(), "garbage", cfg, now, zone).first)
        val late = state(initializedAt = ms("2026-12-14T15:00"), log = listOf(TimesEntry(ms("2026-12-14T15:00"), four)))
        assertEquals(CorrectionResult.NO_SUCH_SLOT, EngineCore.markCorrected(late, "2026-12-14 07:00", cfg, now, zone).first)
    }

    @Test
    fun preinstallUpcomingDueAndActiveAreNotCorrectable() {
        val pre = state(mapOf("2026-12-14 07:00" to Handled(installed, Outcome.PREINSTALL)))
        assertEquals(CorrectionResult.NOT_CORRECTABLE, EngineCore.markCorrected(pre, "2026-12-14 07:00", cfg, now, zone).first)
        assertEquals(CorrectionResult.NOT_CORRECTABLE, EngineCore.markCorrected(state(), "2026-12-15 13:00", cfg, now, zone).first)
        assertEquals(CorrectionResult.NOT_CORRECTABLE, EngineCore.markCorrected(state(), "2026-12-15 07:00", cfg, now, zone).first)
        val active = state(active = ActiveCycle("2026-12-15 07:00", ms("2026-12-15T07:00"), 3, ms("2026-12-15T07:31")))
        assertEquals(CorrectionResult.NOT_CORRECTABLE, EngineCore.markCorrected(active, "2026-12-15 07:00", cfg, now, zone).first)
    }

    @Test
    fun correctionTouchesNothingElse() {
        // C20: active, early_acked, last_ack, last_give_up and the armed alarms are unchanged.
        val s = state(
            handled = mapOf(
                "2026-12-14 21:00" to Handled(missedAt, Outcome.MISSED),
                "2026-12-15 13:00" to Handled(ms("2026-12-15T07:10"), Outcome.TAKEN, "early"),
            ),
            active = ActiveCycle("2026-12-15 07:00", ms("2026-12-15T07:00"), 3, ms("2026-12-15T07:31")),
            early = mapOf("2026-12-15 13:00" to ms("2026-12-15T07:10")),
        ).copy(lastAck = ms("2026-12-14T17:05"), lastAckSource = "notification", lastGiveUp = missedAt)
        val step = EngineCore.markCorrected(s, "2026-12-14 21:00", cfg, now, zone).second!!
        val after = step.state
        assertEquals(s.active, after.active)
        assertEquals(s.earlyAcked, after.earlyAcked)
        assertEquals(s.lastAck, after.lastAck)
        assertEquals(s.lastAckSource, after.lastAckSource)
        assertEquals(s.lastGiveUp, after.lastGiveUp)
        assertEquals(EngineCore.armed(s, cfg, now, zone), EngineCore.armed(after, cfg, now, zone))
        assertTrue(step.effects.all { it is Effect.CancelMissed })
    }

    @Test
    fun noUndoAfterACorrection() {
        val s = EngineCore.markCorrected(state(mapOf("2026-12-14 21:00" to Handled(missedAt, Outcome.MISSED))), "2026-12-14 21:00", cfg, now, zone).second!!.state
        assertEquals(EngineCore.Undo.NothingToUndo to null, EngineCore.undoEarlyAck(s, now, zone))
    }

    @Test
    fun yesterdayRowsAndTexts() {
        val s = state(
            mapOf(
                "2026-12-14 07:00" to Handled(installed, Outcome.PREINSTALL),
                "2026-12-14 13:00" to Handled(ms("2026-12-14T13:04"), Outcome.TAKEN, "notification"),
                "2026-12-14 21:00" to Handled(missedAt, Outcome.MISSED),
            ),
        )
        val rows = EngineCore.yesterdayRows(s, cfg, now, zone)
        assertEquals(listOf("13:00", "17:00", "21:00"), rows.map { it.label })
        assertEquals(listOf(DoseStatus.TAKEN, DoseStatus.LAPSED, DoseStatus.MISSED), rows.map { it.status })
        assertEquals(listOf(false, true, true), rows.map { it.correctable })
        assertEquals("Taken 13:04", HomeModel.statusText(rows[0], zone))
        assertNull(HomeModel.yesterdaySummary(rows))

        val corrected = EngineCore.markCorrected(s, "2026-12-14 21:00", cfg, now, zone).second!!.state
        val row = EngineCore.yesterdayRows(corrected, cfg, now, zone).last()
        assertEquals("Taken (corrected 07:30)", HomeModel.statusText(row, zone))
        assertFalse(row.correctable)
    }

    @Test
    fun yesterdayInsideCatchUpIsDueNotCorrectable() {
        // plan §4.8.2: a yesterday slot still inside catch-up may fire. With catch-up 180,
        // 21:00 is Due up to 00:00; at 00:30 it is Lapsed and correctable (vector B14).
        val at = ms("2026-12-15T00:00")
        val row = EngineCore.yesterdayRows(state(), cfg, at, zone).single { it.label == "21:00" }
        assertEquals(DoseStatus.DUE, row.status)
        assertFalse(row.correctable)
        val late = EngineCore.yesterdayRows(state(), cfg, ms("2026-12-15T00:30"), zone).single { it.label == "21:00" }
        assertEquals(DoseStatus.LAPSED, late.status)
        assertTrue(late.correctable)
    }

    @Test
    fun summaryAndTitles() {
        assertEquals("Nothing scheduled", HomeModel.yesterdaySummary(emptyList()))
        val all = EngineCore.yesterdayRows(
            state(four.associate { "2026-12-14 $it" to Handled(installed, Outcome.TAKEN, "app") }), cfg, now, zone,
        )
        assertEquals("All doses taken", HomeModel.yesterdaySummary(all))
        val day = Schedule.parseKey("2026-12-14 21:00")!!.toLocalDate()
        assertEquals("Yesterday — Mon 14 Dec", HomeModel.yesterdayTitle(day, Locale.UK))
        assertEquals(
            "Mark the 21:00 dose on Mon 14 Dec as taken? This can't be undone.",
            HomeModel.correctionQuestion("2026-12-14 21:00", Locale.UK),
        )
        assertEquals("That day can no longer be corrected", HomeModel.correctionMessage(CorrectionResult.OUT_OF_RANGE))
        assertNull(HomeModel.correctionMessage(CorrectionResult.CORRECTED))
    }
}
