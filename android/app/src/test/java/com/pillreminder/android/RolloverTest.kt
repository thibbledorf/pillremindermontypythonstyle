package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.DoseStatus
import com.pillreminder.android.reminder.EngineCore
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Clock
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** Midnight rollover and zone changes with a fixed, stepped [Clock] (plan §4.8.4, §4.8.5; AND-26). */
class RolloverTest {
    private val ny: ZoneId = ZoneId.of("America/New_York")
    private val four = listOf("07:00", "13:00", "17:00", "21:00")
    private val cfg = Config(pillTimes = four)
    private fun clock(local: String, zone: ZoneId): Clock = Clock.fixed(LocalDateTime.parse(local).atZone(zone).toInstant(), zone)
    private val installed = LocalDateTime.parse("2026-12-01T00:00").atZone(ny).toInstant().toEpochMilli()
    private val missedAt = LocalDateTime.parse("2026-12-14T22:30").atZone(ny).toInstant().toEpochMilli()
    private val state = ReminderState(
        handled = mapOf("2026-12-14 21:00" to Handled(missedAt, Outcome.MISSED)),
        initialized = true, initializedAt = installed, timesLog = listOf(TimesEntry(installed, four)),
    )

    private fun home(c: Clock) = HomeModel.build(state, cfg, c.millis(), c.zone)

    @Test
    fun rowsMoveToYesterdayAtMidnight() {
        var c = clock("2026-12-14T23:59:59", ny)
        val before = home(c)
        assertEquals(LocalDate.parse("2026-12-14"), before.todayDate)
        assertEquals(DoseStatus.MISSED, before.today.single { it.label == "21:00" }.status)
        assertEquals(2_000L, HomeModel.millisUntilRefresh(c.millis(), c.zone))

        c = Clock.offset(c, Duration.ofSeconds(2))
        val after = home(c)
        assertEquals(LocalDate.parse("2026-12-15"), after.todayDate)
        assertTrue(after.today.all { it.status == DoseStatus.UPCOMING })
        val row = after.yesterday.single { it.label == "21:00" }
        assertEquals(DoseStatus.MISSED, row.status)
        assertTrue(row.correctable)
        // The next refresh is a full day away (00:00:01 tomorrow).
        assertEquals(Duration.ofDays(1).toMillis(), HomeModel.millisUntilRefresh(c.millis(), c.zone))
    }

    @Test
    fun yesterdayLeavesTheScreenAfterTheNextMidnight() {
        val c = clock("2026-12-16T00:00:01", ny)
        assertTrue(home(c).yesterday.none { it.key == "2026-12-14 21:00" })
        assertEquals(EngineCore.CorrectionResult.OUT_OF_RANGE, EngineCore.markCorrected(state, "2026-12-14 21:00", cfg, c.millis(), c.zone).first)
    }

    @Test
    fun zoneChangeRecomputesTheDates() {
        // 07:30 on Dec 15 in Los Angeles: the New York 21:00 key is still yesterday (C11).
        val la = clock("2026-12-15T07:30", ZoneId.of("America/Los_Angeles"))
        assertTrue(home(la).yesterday.any { it.key == "2026-12-14 21:00" && it.correctable })
        // Same instant seen from Tokyo is Dec 16 00:30: Dec 14 is out of range.
        val tokyo = Clock.fixed(la.instant(), ZoneId.of("Asia/Tokyo"))
        assertEquals(LocalDate.parse("2026-12-16"), home(tokyo).todayDate)
        assertTrue(home(tokyo).yesterday.none { it.key == "2026-12-14 21:00" })
        // The refresh delay follows the new zone's midnight.
        assertEquals(
            Duration.ofHours(23).plusMinutes(30).plusSeconds(1).toMillis(),
            HomeModel.millisUntilRefresh(tokyo.millis(), tokyo.zone),
        )
    }

    @Test
    fun midnightRefreshDelayOnDstNights() {
        // 2026-03-08 has 23 hours in New York; the delay is real elapsed time.
        val c = clock("2026-03-08T00:00", ny)
        assertEquals(Duration.ofHours(23).plusSeconds(1).toMillis(), HomeModel.millisUntilRefresh(c.millis(), c.zone))
    }
}
