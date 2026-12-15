package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.reminder.EngineCore
import com.pillreminder.android.reminder.EngineCore.EarlyAck
import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/** The early-ack spoken line (plan §4.3, approved text 2026-12-15). */
class EarlyAckSpeechTest {
    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val four = listOf("07:00", "13:00", "17:00", "21:00")
    private val cfg = Config(pillTimes = four)
    private fun ms(s: String): Long = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val installed = ms("2026-12-01T00:00")
    private fun state(active: ActiveCycle? = null) = ReminderState(
        initialized = true, initializedAt = installed,
        timesLog = listOf(TimesEntry(installed, four)), active = active,
    )

    @Test
    fun earlyAckLineIsExactApprovedText() {
        assertEquals(
            "Early! Splendid! The Knights Who Say Ni shall leave you in peace until the next dose.",
            Phrases.EARLY_ACK,
        )
        assertFalse(Phrases.EARLY_ACK.contains(Phrases.CONDITION_TOKEN))
    }

    @Test
    fun successfulEarlyAckSpeaksTheLineOnce() {
        val (r, _) = EngineCore.acknowledgeEarly(state(), cfg, ms("2026-12-15T12:00"), zone)
        assertTrue(r is EarlyAck.Acked)
        assertEquals(listOf(Phrases.EARLY_ACK), EngineCore.earlyAckSpeech(r))
    }

    @Test
    fun repeatEarlyAckIsAlreadyAndSilent() {
        val now = ms("2026-12-15T12:00")
        val (_, step) = EngineCore.acknowledgeEarly(state(), cfg, now, zone)
        val (r, _) = EngineCore.acknowledgeEarly(step!!.state, cfg, now + 60_000, zone, "2026-12-15 13:00")
        assertTrue(r is EarlyAck.Already)
        assertNull(EngineCore.earlyAckSpeech(r))
    }

    @Test
    fun outsideWindowIsSilent() {
        val (r, _) = EngineCore.acknowledgeEarly(state(), cfg, ms("2026-12-15T10:00"), zone)
        assertTrue(r is EarlyAck.OutsideWindow)
        assertNull(EngineCore.earlyAckSpeech(r))
    }

    @Test
    fun activeCycleAcknowledgeDoesNotUseEarlyLine() {
        val now = ms("2026-12-15T13:05")
        val active = ActiveCycle(key = "2026-12-15 13:00", since = ms("2026-12-15T13:00"), attempt = 1, nextNag = now + 60_000)
        val (r, _) = EngineCore.acknowledgeEarly(state(active), cfg, now, zone)
        assertTrue(r is EarlyAck.Acknowledged)
        assertNull(EngineCore.earlyAckSpeech(r))
    }

    @Test
    fun otherRefusalsAreSilent() {
        assertNull(EngineCore.earlyAckSpeech(EarlyAck.Disabled))
        assertNull(EngineCore.earlyAckSpeech(EarlyAck.NoUpcomingSlot))
        assertNull(EngineCore.earlyAckSpeech(EarlyAck.NotUpcoming("2026-12-15 07:00")))
    }
}
