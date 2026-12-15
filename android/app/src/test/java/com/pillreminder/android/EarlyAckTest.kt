package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.DoseStatus
import com.pillreminder.android.reminder.EngineCore
import com.pillreminder.android.reminder.EngineCore.EarlyAck
import com.pillreminder.android.reminder.EngineCore.Undo
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** Early ack and Undo (D8, D9, plan §4.3; AND-02). */
class EarlyAckTest {
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val four = listOf("07:00", "13:00", "17:00", "21:00")
    private val cfg = Config(pillTimes = four)
    private fun ms(s: String): Long = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val installed = ms("2026-12-01T00:00")

    private fun state(
        handled: Map<String, Handled> = emptyMap(),
        early: Map<String, Long> = emptyMap(),
        active: ActiveCycle? = null,
        times: List<String> = four,
    ) = ReminderState(
        handled = handled, initialized = true, initializedAt = installed,
        timesLog = listOf(TimesEntry(installed, times)), earlyAcked = early, active = active,
    )

    @Test
    fun insideWindowWritesHandledAndEarlyAcked() {
        val now = ms("2026-12-15T12:00")
        val (r, step) = EngineCore.acknowledgeEarly(state(), cfg, now, zone)
        assertEquals(EarlyAck.Acked("2026-12-15 13:00", 60), r)
        val s = step!!.state
        assertEquals(now, s.earlyAcked["2026-12-15 13:00"])
        assertEquals(Handled(now, Outcome.TAKEN, source = "early"), s.handled["2026-12-15 13:00"])
        // The alarm for that dose is dropped; 17:00 is next.
        assertEquals("2026-12-15 17:00", EngineCore.armed(s, cfg, now, zone).first().key)
    }

    @Test
    fun outsideWindowReportsWhenItOpens() {
        val (r, step) = EngineCore.acknowledgeEarly(state(), cfg, ms("2026-12-15T08:00"), zone)
        assertNull(step)
        assertEquals(EarlyAck.OutsideWindow("2026-12-15 13:00", 300, 120, ms("2026-12-15T11:00")), r)
    }

    @Test
    fun windowEdgeIsInclusive() {
        assertTrue(EngineCore.acknowledgeEarly(state(), cfg, ms("2026-12-15T10:59"), zone).first is EarlyAck.OutsideWindow)
        assertTrue(EngineCore.acknowledgeEarly(state(), cfg, ms("2026-12-15T11:00"), zone).first is EarlyAck.Acked)
    }

    @Test
    fun repeatIsAlreadyAndNeverRollsOn() {
        val now = ms("2026-12-15T12:30")
        val s = state(
            handled = mapOf("2026-12-15 13:00" to Handled(ms("2026-12-15T12:00"), Outcome.TAKEN, "early")),
            early = mapOf("2026-12-15 13:00" to ms("2026-12-15T12:00")),
        )
        val (r, step) = EngineCore.acknowledgeEarly(s, cfg, now, zone)
        assertEquals(EarlyAck.Already("2026-12-15 13:00"), r)
        assertNull(step)
    }

    @Test
    fun targetCanBeTomorrow() {
        val c = Config(pillTimes = listOf("00:30"))
        val (r, _) = EngineCore.acknowledgeEarly(state(times = listOf("00:30")), c, ms("2026-12-15T22:45"), zone)
        assertEquals(EarlyAck.Acked("2026-12-16 00:30", 105), r)
    }

    @Test
    fun windowZeroIsDisabledAndLargeValuesAreClamped() {
        val now = ms("2026-12-15T07:00")
        assertEquals(EarlyAck.Disabled, EngineCore.acknowledgeEarly(state(), cfg.copy(earlyAckWindowMinutes = 0), now, zone).first)
        val c = Config(pillTimes = listOf("19:00"), earlyAckWindowMinutes = 5000)
        assertEquals(720, c.earlyAckWindow)
        assertTrue(EngineCore.acknowledgeEarly(state(times = listOf("19:00")), c, now, zone).first is EarlyAck.Acked)
        assertTrue(EngineCore.acknowledgeEarly(state(times = listOf("19:00")), c, now - 60_000, zone).first is EarlyAck.OutsideWindow)
    }

    @Test
    fun activeCycleMakesItANormalAck() {
        val s = state(active = ActiveCycle("2026-12-15 13:00", ms("2026-12-15T13:00"), 2, ms("2026-12-15T13:21")))
        val (r, step) = EngineCore.acknowledgeEarly(s, cfg, ms("2026-12-15T13:20"), zone)
        assertEquals(EarlyAck.Acknowledged("2026-12-15 13:00"), r)
        assertNull(step!!.state.active)
        assertEquals("app", step.state.handled.getValue("2026-12-15 13:00").source)
        assertTrue(step.state.earlyAcked.isEmpty())
    }

    @Test
    fun rowKeyAppliesToThatSlotOnly() {
        val now = ms("2026-12-15T15:30")
        val (r, step) = EngineCore.acknowledgeEarly(state(), cfg, now, zone, key = "2026-12-15 17:00")
        assertEquals(EarlyAck.Acked("2026-12-15 17:00", 90), r)
        assertFalse(step!!.state.handled.containsKey("2026-12-15 21:00"))
        // A past slot is never an early ack.
        assertTrue(EngineCore.acknowledgeEarly(state(), cfg, now, zone, key = "2026-12-15 13:00").first is EarlyAck.NotUpcoming)
    }

    @Test
    fun undoBeforeDoseTimeRemovesBothAndRearms() {
        val s = state(
            handled = mapOf("2026-12-15 13:00" to Handled(ms("2026-12-15T12:00"), Outcome.TAKEN, "early")),
            early = mapOf("2026-12-15 13:00" to ms("2026-12-15T12:00")),
        )
        val now = ms("2026-12-15T12:40")
        val (r, step) = EngineCore.undoEarlyAck(s, now, zone)
        assertEquals(Undo.Undone("2026-12-15 13:00"), r)
        assertFalse(step!!.state.handled.containsKey("2026-12-15 13:00"))
        assertTrue(step.state.earlyAcked.isEmpty())
        assertEquals("2026-12-15 13:00", EngineCore.armed(step.state, cfg, now, zone).first().key)
    }

    @Test
    fun undoAfterDoseTimeIsRefused() {
        val s = state(
            handled = mapOf("2026-12-15 13:00" to Handled(ms("2026-12-15T12:00"), Outcome.TAKEN, "early")),
            early = mapOf("2026-12-15 13:00" to ms("2026-12-15T12:00")),
        )
        assertEquals(Undo.NothingToUndo to null, EngineCore.undoEarlyAck(s, ms("2026-12-15T13:05"), zone))
    }

    @Test
    fun rowsShowWindowAndUndo() {
        val now = ms("2026-12-15T12:00")
        val s = EngineCore.acknowledgeEarly(state(), cfg, ms("2026-12-15T11:30"), zone).second!!.state
        val rows = EngineCore.todayRows(s, cfg, now, zone)
        val r13 = rows.single { it.label == "13:00" }
        assertEquals(DoseStatus.TAKEN, r13.status)
        assertTrue(r13.canUndo)
        assertEquals("Taken early (11:30)", HomeModel.statusText(r13, zone))
        val r17 = rows.single { it.label == "17:00" }
        assertFalse(r17.inEarlyWindow)
        assertEquals("from 15:00", HomeModel.fromText(r17, zone))
        // Inside the window: button, no "from" line.
        val at1530 = EngineCore.todayRows(s, cfg, ms("2026-12-15T15:30"), zone).single { it.label == "17:00" }
        assertTrue(at1530.inEarlyWindow)
        assertNull(HomeModel.fromText(at1530, zone))
        // After 13:00 the early ack stays but Undo is gone.
        assertFalse(EngineCore.todayRows(s, cfg, ms("2026-12-15T13:01"), zone).single { it.label == "13:00" }.canUndo)
    }

    @Test
    fun ackDueOnlyForDueRows() {
        val now = ms("2026-12-15T13:30")
        val (r, step) = EngineCore.ackDue(state(), "2026-12-15 13:00", cfg, now, zone, "app")
        assertEquals(EngineCore.AckDueResult.ACKNOWLEDGED, r)
        assertEquals(Handled(now, Outcome.TAKEN, source = "app"), step!!.state.handled["2026-12-15 13:00"])
        assertEquals(EngineCore.AckDueResult.NOT_DUE, EngineCore.ackDue(state(), "2026-12-15 07:00", cfg, now, zone, "app").first)
        assertEquals(EngineCore.AckDueResult.NOT_DUE, EngineCore.ackDue(state(), "2026-12-15 17:00", cfg, now, zone, "app").first)
        val active = state(active = ActiveCycle("2026-12-15 13:00", ms("2026-12-15T13:00"), 1, now))
        assertEquals(EngineCore.AckDueResult.IS_ACTIVE, EngineCore.ackDue(active, "2026-12-15 13:00", cfg, now, zone, "app").first)
    }
}
