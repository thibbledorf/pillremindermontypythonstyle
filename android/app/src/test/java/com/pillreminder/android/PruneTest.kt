package com.pillreminder.android

import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import com.pillreminder.android.reminder.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** AND-21: pruning by slot date (plan §4.6, vectors C07/C19). */
class PruneTest {
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val today: LocalDate = LocalDate.parse("2026-12-15")
    private fun ms(s: String): Long = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val writtenToday = ms("2026-12-15T07:30")

    @Test
    fun retentionCoversLookbackWithTwoDayMargin() {
        assertTrue(Schedule.RETAIN_DAYS >= Schedule.CORRECTION_LOOKBACK_DAYS + 2)
    }

    @Test
    fun keepsDatesFromHorizonAndDropsOlderAndUnparsable() {
        // C19: keys dated 12-11 … 12-16; horizon is 12-12.
        val keys = (11..16).map { "2026-12-%02d 21:00".format(it) }
        val handled = keys.associateWith { Handled(writtenToday, Outcome.TAKEN, "app") } +
            ("not a key" to Handled(writtenToday, Outcome.TAKEN))
        val r = Schedule.pruneByDate(ReminderState(handled = handled), today, zone)
        assertEquals(keys.drop(1).toSet(), r.state.handled.keys)
        assertEquals(listOf("not a key"), r.droppedUnparsable)
    }

    @Test
    fun prunesBySlotDateNotWriteTime() {
        // C07: an old slot written today (for example a correction) is still pruned.
        val s = ReminderState(handled = mapOf("2026-12-11 21:00" to Handled(writtenToday, Outcome.TAKEN, "correction", "missed", null)))
        assertTrue(Schedule.pruneByDate(s, today, zone).state.handled.isEmpty())
        // ...and a recent slot written long ago is kept.
        val t = ReminderState(handled = mapOf("2026-12-12 07:00" to Handled(0L, Outcome.MISSED)))
        assertEquals(1, Schedule.pruneByDate(t, today, zone).state.handled.size)
    }

    @Test
    fun activeKeyIsKeptRegardless() {
        val active = ActiveCycle("2026-12-01 07:00", ms("2026-12-15T07:00"), 1, ms("2026-12-15T07:01"))
        val s = ReminderState(
            handled = mapOf("2026-12-01 07:00" to Handled(0L, Outcome.SUPERSEDED), "2026-12-01 13:00" to Handled(0L, Outcome.MISSED)),
            active = active,
        )
        assertEquals(setOf("2026-12-01 07:00"), Schedule.pruneByDate(s, today, zone).state.handled.keys)
    }

    @Test
    fun earlyAckedIsPrunedByDate() {
        val s = ReminderState(earlyAcked = mapOf("2026-12-11 17:00" to 0L, "2026-12-15 17:00" to 0L, "bad" to 0L))
        val r = Schedule.pruneByDate(s, today, zone)
        assertEquals(setOf("2026-12-15 17:00"), r.state.earlyAcked.keys)
        assertEquals(listOf("bad"), r.droppedUnparsable)
    }

    @Test
    fun timesLogKeepsNewestEntryBeforeHorizon() {
        val log = listOf(
            TimesEntry(ms("2026-12-01T09:00"), listOf("07:00")),
            TimesEntry(ms("2026-12-05T09:00"), listOf("08:00")),
            TimesEntry(ms("2026-12-13T09:00"), listOf("09:00")),
        )
        val r = Schedule.pruneByDate(ReminderState(timesLog = log, initializedAt = 1L), today, zone)
        assertEquals(log.drop(1), r.state.timesLog)
        assertEquals(1L, r.state.initializedAt)
    }

    @Test
    fun followsTheCurrentZonesDate() {
        // 2026-12-12 07:00 is on the horizon date in any zone; 12-11 is not.
        val s = ReminderState(handled = mapOf("2026-12-12 07:00" to Handled(0L, Outcome.TAKEN), "2026-12-11 23:00" to Handled(0L, Outcome.TAKEN)))
        val tokyo = Schedule.pruneByDate(s, today, ZoneId.of("Asia/Tokyo"))
        assertEquals(setOf("2026-12-12 07:00"), tokyo.state.handled.keys)
    }
}
