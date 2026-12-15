package com.pillreminder.android

import com.pillreminder.android.reminder.Notifications
import com.pillreminder.android.reminder.ReminderEngine
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.TimeZone

/** Clock injection (plan §2.1 step 1) and the missed-notification id (AND-08). */
class EngineHooksTest {
    private val savedZone: TimeZone = TimeZone.getDefault()

    @After
    fun restore() {
        ReminderEngine.clockOverride = null
        TimeZone.setDefault(savedZone)
    }

    @Test
    fun injectedClockIsUsed() {
        val fixed = Clock.fixed(Instant.parse("2026-12-15T12:30:00Z"), ZoneId.of("America/Los_Angeles"))
        ReminderEngine.clockOverride = fixed
        assertEquals(fixed.instant(), ReminderEngine.clock().instant())
        assertEquals(ZoneId.of("America/Los_Angeles"), ReminderEngine.clock().zone)
    }

    @Test
    fun systemClockFollowsZoneChanges() {
        TimeZone.setDefault(TimeZone.getTimeZone("America/New_York"))
        assertEquals(ZoneId.of("America/New_York"), ReminderEngine.clock().zone)
        TimeZone.setDefault(TimeZone.getTimeZone("Asia/Tokyo"))
        assertEquals(ZoneId.of("Asia/Tokyo"), ReminderEngine.clock().zone)
    }

    @Test
    fun cancelUsesTheSameIdAsPost() {
        val key = "2026-12-14 21:00"
        assertEquals(2000 + (key.hashCode() and 0xFFFF), Notifications.missedId(key))
        assertNotEquals(Notifications.missedId(key), Notifications.missedId("2026-12-14 17:00"))
        assertEquals(2000 + ("manual".hashCode() and 0xFFFF), Notifications.missedId(null))
    }
}
