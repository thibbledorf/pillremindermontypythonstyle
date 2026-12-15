package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduleTest {
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val times = Config().parsedTimes      // 07:00 13:00 17:00 21:00
    private fun at(s: String) = LocalDateTime.parse(s)
    private fun inst(s: String): Instant = at(s).atZone(zone).toInstant()
    private fun ms(s: String): Long = inst(s).toEpochMilli()

    @Test
    fun slotKeyUsesMacFormat() {
        assertEquals("2026-12-05 07:00", Schedule.slotKey(at("2026-12-05T07:00")))
        assertEquals(at("2026-12-05T07:00"), Schedule.parseKey("2026-12-05 07:00"))
        assertNull(Schedule.parseKey("garbage"))
        assertEquals("07:00", Schedule.keyLabel("2026-12-05 07:00"))
    }

    @Test
    fun upcomingIsFourteenDaysStrictlyAfterNow() {
        val up = Schedule.upcoming(inst("2026-12-05T08:00"), zone, times)
        assertEquals("2026-12-05 13:00", up.first().key)
        assertEquals(14 * 4 - 1, up.size)
        assertEquals("2026-12-18 21:00", up.last().key)
    }

    @Test
    fun upcomingExcludesExactNowAndHandled() {
        val up = Schedule.upcoming(inst("2026-12-05T13:00"), zone, times, handled = setOf("2026-12-05 17:00"))
        assertEquals("2026-12-05 21:00", up.first().key)
    }

    @Test
    fun upcomingIsCapped() {
        val many = Config(pillTimes = listOf("06:00", "08:00", "10:00", "12:00", "14:00", "16:00")).parsedTimes
        assertEquals(Schedule.MAX_ALARMS, Schedule.upcoming(inst("2026-12-05T00:00"), zone, many).size)
    }

    @Test
    fun dueSlotsRespectCatchUpWindow() {
        val due = Schedule.dueSlots(inst("2026-12-05T13:05"), zone, times, 180, emptySet())
        assertEquals(listOf("2026-12-05 13:00"), due.map { it.key })

        val morning = Schedule.dueSlots(inst("2026-12-05T08:00"), zone, times, 180, emptySet())
        assertEquals(listOf("2026-12-05 07:00"), morning.map { it.key })
    }

    @Test
    fun dueSlotsSeveralMissedAreSortedOldestFirst() {
        val due = Schedule.dueSlots(inst("2026-12-05T17:30"), zone, times, 700, emptySet())
        assertEquals(listOf("2026-12-05 07:00", "2026-12-05 13:00", "2026-12-05 17:00"), due.map { it.key })
    }

    @Test
    fun dueSlotsCrossMidnight() {
        val late = Config(pillTimes = listOf("23:00")).parsedTimes
        val due = Schedule.dueSlots(inst("2026-12-06T00:30"), zone, late, 180, emptySet())
        assertEquals(listOf("2026-12-05 23:00"), due.map { it.key })
    }

    @Test
    fun dueSlotsSkipHandledAndAllowSmallEarlyDelivery() {
        assertTrue(Schedule.dueSlots(inst("2026-12-05T13:05"), zone, times, 180, setOf("2026-12-05 13:00")).isEmpty())
        val early = Schedule.dueSlots(inst("2026-12-05T12:59:45"), zone, times, 180, emptySet())
        assertEquals(listOf("2026-12-05 13:00"), early.map { it.key })
    }

    @Test
    fun dueSlotsHonourExistenceFilter() {
        val due = Schedule.dueSlots(inst("2026-12-05T13:05"), zone, times, 700, emptySet()) { it.key != "2026-12-05 13:00" }
        assertEquals(listOf("2026-12-05 07:00"), due.map { it.key })
    }

    @Test
    fun giveUpAndRepeatInterval() {
        assertFalse(Schedule.isExpired(ms("2026-12-05T07:00"), ms("2026-12-05T08:30"), 90))
        assertTrue(Schedule.isExpired(ms("2026-12-05T07:00"), ms("2026-12-05T08:30:01"), 90))
        assertEquals(15L, Schedule.repeatIntervalSeconds(Config(repeatSeconds = 5)))
        assertEquals(60L, Schedule.repeatIntervalSeconds(Config()))
    }

    // AND-03: next dose skips handled/active slots and is measured on instants.

    @Test
    fun nextDoseSkipsTakenDose() {
        val next = Schedule.nextDose(inst("2026-12-05T12:00"), zone, times, skip = setOf("2026-12-05 13:00"))
        assertEquals("17:00" to 300, next)
    }

    @Test
    fun nextDoseAtTheDoseMinuteIsNotTwentyFourHoursAway() {
        // Old code showed "in 24 h" at 13:00:30; the 13:00 slot is active then.
        val next = Schedule.nextDose(inst("2026-12-05T13:00:30"), zone, times, skip = setOf("2026-12-05 13:00"))
        assertEquals("17:00" to 240, next)
    }

    @Test
    fun nextDoseRoundsUpAndWrapsToTomorrow() {
        assertEquals("17:00" to 1, Schedule.nextDose(inst("2026-12-05T16:59:30"), zone, times, emptySet()))
        assertEquals("07:00" to 540, Schedule.nextDose(inst("2026-12-05T22:00"), zone, times, emptySet()))
        assertNull(Schedule.nextDose(inst("2026-12-05T22:00"), zone, emptyList(), emptySet()))
    }

    // AND-04: durations on DST nights are computed on instants.

    @Test
    fun springForwardLatenessIsRealElapsedTime() {
        // 2026-03-08: 02:00 EST jumps to 03:00 EDT. 01:00 -> 03:30 local is 1 h 30 min real time.
        val one = Config(pillTimes = listOf("01:00")).parsedTimes
        val due = Schedule.dueSlots(inst("2026-03-08T03:30"), zone, one, 120, emptySet())
        assertEquals(listOf("2026-03-08 01:00"), due.map { it.key })
        val tooLate = Schedule.dueSlots(inst("2026-03-08T04:30"), zone, one, 120, emptySet())
        assertTrue("2 h 30 min real time is past a 120 min catch-up", tooLate.isEmpty())
    }

    @Test
    fun fallBackLatenessIsRealElapsedTime() {
        // 2026-11-01: 02:00 EDT falls back to 01:00 EST. 00:30 -> 02:00 EST is 2 h 30 min real time.
        val half = Config(pillTimes = listOf("00:30")).parsedTimes
        val now = LocalDateTime.parse("2026-11-01T02:00").atZone(zone).toInstant()
        assertTrue(Schedule.dueSlots(now, zone, half, 120, emptySet()).isEmpty())
        assertEquals(1, Schedule.dueSlots(now, zone, half, 150, emptySet()).size)
    }

    @Test
    fun giveUpAcrossFallBackUsesRealTime() {
        // Cycle started 00:50 EDT; at 01:30 EST (second pass) 1 h 40 min have passed.
        val since = LocalDateTime.parse("2026-11-01T00:50").atZone(zone).toInstant().toEpochMilli()
        val now = LocalDateTime.parse("2026-11-01T01:30").atZone(zone).withLaterOffsetAtOverlap().toInstant().toEpochMilli()
        assertTrue(Schedule.isExpired(since, now, 90))
    }

    @Test
    fun ambiguousKeyResolvesToEarlierInstantAndGapShiftsForward() {
        val overlap = Schedule.instantOf(at("2026-11-01T01:30"), zone)
        assertEquals(Instant.parse("2026-11-01T05:30:00Z"), overlap)  // 01:30 EDT
        val gap = Schedule.instantOf(at("2026-03-08T02:30"), zone)
        assertEquals(Instant.parse("2026-03-08T07:30:00Z"), gap)      // 03:30 EDT
    }

    @Test
    fun fallBackSlotFiresOnceAndIsNotDueAgainInTheRepeatedHour() {
        val t = Config(pillTimes = listOf("01:30")).parsedTimes
        // Second 01:10 (EST) is after the 01:30 EDT instant: due once, same key.
        val now = LocalDateTime.parse("2026-11-01T01:10").atZone(zone).withLaterOffsetAtOverlap().toInstant()
        val due = Schedule.dueSlots(now, zone, t, 180, emptySet())
        assertEquals(listOf("2026-11-01 01:30"), due.map { it.key })
        assertTrue(Schedule.dueSlots(now, zone, t, 180, setOf("2026-11-01 01:30")).isEmpty())
    }
}
