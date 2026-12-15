package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.DoseStatus
import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import com.pillreminder.android.reminder.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** `times_log`, `initialized_at`, slot existence and day rows (plan §4.6, §4.8.3; AND-18, AND-23). */
class TimesLogTest {
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val four = listOf("07:00", "13:00", "17:00", "21:00")
    private fun inst(s: String): Instant = LocalDateTime.parse(s).atZone(zone).toInstant()
    private fun ms(s: String): Long = inst(s).toEpochMilli()
    private val installed = ms("2026-12-01T12:00")
    private val now = ms("2026-12-15T12:00")

    private fun state(
        log: List<TimesEntry> = listOf(TimesEntry(installed, four)),
        handled: Map<String, Handled> = emptyMap(),
        initializedAt: Long = installed,
        active: ActiveCycle? = null,
    ) = ReminderState(handled = handled, initialized = true, initializedAt = initializedAt, timesLog = log, active = active)

    private fun rows(s: ReminderState, day: String, now: String, catchUp: Int = 180) =
        Schedule.dayRows(LocalDate.parse(day), inst(now), zone, s, catchUp)

    @Test
    fun syncAppendsOnlyWhenTimesChange() {
        val log = listOf(TimesEntry(installed, four))
        assertSame(log, Schedule.syncTimesLog(log, four, ms("2026-12-15T09:00")))
        val changed = Schedule.syncTimesLog(log, listOf("08:00"), ms("2026-12-15T09:00"))
        assertEquals(2, changed.size)
        assertEquals(listOf("08:00"), Schedule.timesAt(ms("2026-12-15T09:00"), changed))
        assertEquals(four, Schedule.timesAt(ms("2026-12-15T08:59"), changed))
        assertEquals(null, Schedule.timesAt(installed - 1, changed))
    }

    @Test
    fun timeAddedJustAfterItsMinuteIsNotDue() {
        // AND-18: at 10:05 the user adds 10:00. It counts only from the save instant.
        val saved = ms("2026-12-15T10:05")
        val log = Schedule.syncTimesLog(listOf(TimesEntry(installed, four)), four + "10:00", saved)
        val s = state(log)
        val candidates = log.flatMap { it.times }.mapNotNull { Config.parseTime(it) }.distinctBy { it.label }
        val due = Schedule.dueSlots(inst("2026-12-15T10:05"), zone, candidates, 180, s.handled.keys) {
            Schedule.slotExisted(it.key, s, zone, now)
        }
        assertTrue(due.none { it.key == "2026-12-15 10:00" })
        assertFalse(Schedule.slotExisted("2026-12-15 10:00", s, zone, now))
        assertTrue(Schedule.slotExisted("2026-12-16 10:00", s, zone, now))
        // ...and the row does not show a false "Missed (no reminder fired)" later today.
        assertTrue(rows(s, "2026-12-15", "2026-12-15T16:00").none { it.label == "10:00" })
    }

    @Test
    fun removedTimeKeepsItsRecordAndDoesNotThrow() {
        // AND-23: 21:00 removed this morning; yesterday's 21:00 record must still show.
        val log = Schedule.syncTimesLog(listOf(TimesEntry(installed, four)), listOf("07:00", "13:00", "17:00"), ms("2026-12-15T06:00"))
        val s = state(log, handled = mapOf("2026-12-14 21:00" to Handled(ms("2026-12-14T22:30"), Outcome.MISSED)))
        val yesterday = rows(s, "2026-12-14", "2026-12-15T07:30")
        assertEquals(listOf("07:00", "13:00", "17:00", "21:00"), yesterday.map { it.label })
        assertEquals(DoseStatus.MISSED, yesterday.last().status)
        // Today's 21:00 no longer exists.
        assertTrue(rows(s, "2026-12-15", "2026-12-15T07:30").none { it.label == "21:00" })
    }

    @Test
    fun handledKeyWithUnconfiguredTimeIsShownNotCrashed() {
        val s = state(handled = mapOf("2026-12-15 09:15" to Handled(ms("2026-12-15T09:20"), Outcome.TAKEN, "app")))
        val r = rows(s, "2026-12-15", "2026-12-15T12:00")
        assertEquals(listOf("07:00", "09:15", "13:00", "17:00", "21:00"), r.map { it.label })
        assertEquals(DoseStatus.TAKEN, r[1].status)
    }

    @Test
    fun firstRunDayHasNoFalseLapsedRows() {
        // AND-23: installed at 15:00, so 07:00 and 13:00 never existed (C24).
        val at = ms("2026-12-15T15:00")
        val s = state(log = listOf(TimesEntry(at, four)), initializedAt = at)
        assertEquals(listOf("17:00", "21:00"), rows(s, "2026-12-15", "2026-12-15T16:00").map { it.label })
        assertFalse(Schedule.slotExisted("2026-12-15 07:00", s, zone, now))
        assertFalse(Schedule.slotExisted("2026-12-15 13:00", s, zone, now))
    }

    @Test
    fun preinstallRecordsStillShowAsBeforeInstall() {
        val at = ms("2026-12-15T08:00")
        val s = state(
            log = listOf(TimesEntry(at, four)), initializedAt = at,
            handled = mapOf("2026-12-15 07:00" to Handled(at, Outcome.PREINSTALL)),
        )
        val r = rows(s, "2026-12-15", "2026-12-15T09:00")
        assertEquals(DoseStatus.SKIPPED, r.first().status)
        assertEquals("07:00", r.first().label)
    }

    @Test
    fun statusDerivation() {
        val s = state(
            handled = mapOf(
                "2026-12-15 07:00" to Handled(0L, Outcome.TAKEN, "app"),
            ),
            active = ActiveCycle("2026-12-15 13:00", ms("2026-12-15T13:00"), 1, ms("2026-12-15T13:01")),
        )
        val r = rows(s, "2026-12-15", "2026-12-15T13:10")
        assertEquals(
            listOf(DoseStatus.TAKEN, DoseStatus.ACTIVE, DoseStatus.UPCOMING, DoseStatus.UPCOMING),
            r.map { it.status },
        )
        val evening = rows(state(), "2026-12-15", "2026-12-15T17:30")
        assertEquals(listOf(DoseStatus.LAPSED, DoseStatus.LAPSED, DoseStatus.DUE, DoseStatus.UPCOMING), evening.map { it.status })
    }

    @Test
    fun lapsedIsMeasuredOnInstantsAcrossDst() {
        // AND-04: 00:30 on the fall-back night, viewed at 02:00 EST, is 2 h 30 min late.
        val s = state(log = listOf(TimesEntry(ms("2026-10-01T00:00"), listOf("00:30"))), initializedAt = ms("2026-10-01T00:00"))
        val r = Schedule.dayRows(LocalDate.parse("2026-11-01"), inst("2026-11-01T02:00"), zone, s, 120)
        assertEquals(DoseStatus.LAPSED, r.single().status)
        val r2 = Schedule.dayRows(LocalDate.parse("2026-11-01"), inst("2026-11-01T02:00"), zone, s, 150)
        assertEquals(DoseStatus.DUE, r2.single().status)
    }

    @Test
    fun springForwardSlotExistsAndUnknownTimeDoesNot() {
        // C10: 02:30 is in times_log and resolves to 03:30 EDT; 02:15 never existed.
        val s = state(log = listOf(TimesEntry(ms("2026-03-01T00:00"), listOf("02:30"))), initializedAt = ms("2026-03-01T00:00"))
        assertTrue(Schedule.slotExisted("2026-03-08 02:30", s, zone, now))
        assertFalse(Schedule.slotExisted("2026-03-08 02:15", s, zone, now))
        assertEquals(1, Schedule.existingSlots(LocalDate.parse("2026-03-08"), s, zone, now).size)
    }

    @Test
    fun notInitializedMeansNoSlotsExist() {
        val s = ReminderState(timesLog = listOf(TimesEntry(installed, four)))
        assertFalse(Schedule.slotExisted("2026-12-15 07:00", s, zone, now))
        assertTrue(Schedule.slotExisted("2026-12-15 07:00", s.copy(handled = mapOf("2026-12-15 07:00" to Handled(0L, Outcome.TAKEN))), zone, now))
    }

    @Test
    fun initializedWithoutInitializedAtCountsFromNowMinusRetainDays() {
        // PR #12 review note: treat a missing initialized_at like StateMigration.recovered.
        val s = ReminderState(initialized = true, initializedAt = null, timesLog = listOf(TimesEntry(installed, four)))
        assertEquals(now - Schedule.RETAIN_DAYS * 86_400_000L, Schedule.effectiveInitializedAt(s, now))
        assertTrue(Schedule.slotExisted("2026-12-14 21:00", s, zone, now))
        assertTrue(Schedule.slotExisted("2026-12-12 13:00", s, zone, now))
        assertFalse(Schedule.slotExisted("2026-12-12 07:00", s, zone, now))
        assertEquals(null, Schedule.effectiveInitializedAt(s.copy(initialized = false), now))
    }
}
