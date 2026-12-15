package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.reminder.Schedule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime

class ScheduleTest {
    private val times = Config().parsedTimes      // 07:00 13:00 17:00 21:00
    private fun at(s: String) = LocalDateTime.parse(s)

    @Test
    fun slotKeyUsesMacFormat() {
        assertEquals("2026-12-05 07:00", Schedule.slotKey(at("2026-12-05T07:00")))
        assertEquals(at("2026-12-05T07:00"), Schedule.parseKey("2026-12-05 07:00"))
        assertNull(Schedule.parseKey("garbage"))
    }

    @Test
    fun upcomingIsFourteenDaysStrictlyAfterNow() {
        val up = Schedule.upcoming(at("2026-12-05T08:00"), times)
        assertEquals("2026-12-05 13:00", up.first().key)
        assertEquals(14 * 4 - 1, up.size)
        assertEquals("2026-12-18 21:00", up.last().key)
    }

    @Test
    fun upcomingExcludesExactNowAndHandled() {
        val up = Schedule.upcoming(at("2026-12-05T13:00"), times, handled = setOf("2026-12-05 17:00"))
        assertEquals("2026-12-05 21:00", up.first().key)
    }

    @Test
    fun upcomingIsCapped() {
        val many = Config(pillTimes = listOf("06:00", "08:00", "10:00", "12:00", "14:00", "16:00")).parsedTimes
        assertEquals(Schedule.MAX_ALARMS, Schedule.upcoming(at("2026-12-05T00:00"), many).size)
    }

    @Test
    fun dueSlotsRespectCatchUpWindow() {
        val due = Schedule.dueSlots(at("2026-12-05T13:05"), times, 180, emptySet())
        assertEquals(listOf("2026-12-05 13:00"), due.map { it.key })

        val morning = Schedule.dueSlots(at("2026-12-05T08:00"), times, 180, emptySet())
        assertEquals(listOf("2026-12-05 07:00"), morning.map { it.key })
    }

    @Test
    fun dueSlotsSeveralMissedAreSortedOldestFirst() {
        val due = Schedule.dueSlots(at("2026-12-05T17:30"), times, 700, emptySet())
        assertEquals(listOf("2026-12-05 07:00", "2026-12-05 13:00", "2026-12-05 17:00"), due.map { it.key })
    }

    @Test
    fun dueSlotsCrossMidnight() {
        val late = Config(pillTimes = listOf("23:00")).parsedTimes
        val due = Schedule.dueSlots(at("2026-12-06T00:30"), late, 180, emptySet())
        assertEquals(listOf("2026-12-05 23:00"), due.map { it.key })
    }

    @Test
    fun dueSlotsSkipHandledAndAllowSmallEarlyDelivery() {
        assertTrue(Schedule.dueSlots(at("2026-12-05T13:05"), times, 180, setOf("2026-12-05 13:00")).isEmpty())
        val early = Schedule.dueSlots(at("2026-12-05T12:59:45"), times, 180, emptySet())
        assertEquals(listOf("2026-12-05 13:00"), early.map { it.key })
    }

    @Test
    fun nextInfoMatchesMacSemantics() {
        assertEquals("17:00" to 240, Schedule.nextInfo(at("2026-12-05T13:00"), times))
        assertEquals("07:00" to 540, Schedule.nextInfo(at("2026-12-05T22:00"), times))
        assertNull(Schedule.nextInfo(at("2026-12-05T22:00"), emptyList()))
    }

    @Test
    fun giveUpAndRepeatInterval() {
        assertFalse(Schedule.isExpired(at("2026-12-05T07:00"), at("2026-12-05T08:30"), 90))
        assertTrue(Schedule.isExpired(at("2026-12-05T07:00"), at("2026-12-05T08:30:01"), 90))
        assertEquals(15L, Schedule.repeatIntervalSeconds(Config(repeatSeconds = 5)))
        assertEquals(60L, Schedule.repeatIntervalSeconds(Config()))
    }
}
