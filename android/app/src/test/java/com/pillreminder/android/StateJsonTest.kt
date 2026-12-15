package com.pillreminder.android

import com.pillreminder.android.reminder.ReminderState
import com.pillreminder.android.reminder.ReminderState.ActiveCycle
import com.pillreminder.android.reminder.ReminderState.Handled
import com.pillreminder.android.reminder.ReminderState.Outcome
import com.pillreminder.android.reminder.ReminderState.TimesEntry
import com.pillreminder.android.reminder.Schedule
import com.pillreminder.android.reminder.StateMigration
import com.pillreminder.android.reminder.StateStore
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/** State v2 schema, lenient v1 read, migration and corrupt-file handling (plan §4.6, AND-01, AND-24, AND-25). */
class StateJsonTest {
    @get:Rule val tmp = TemporaryFolder()

    private val zone: ZoneId = ZoneId.of("America/New_York")
    private val times = listOf("07:00", "13:00", "17:00", "21:00")
    private fun ms(s: String): Long = LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli()
    private val now = ms("2026-12-15T07:30")

    private val v1Initialized = """
        {
          "handled": {
            "2026-12-14 21:00": {"at": ${ms("2026-12-14T22:30")}, "outcome": "missed"},
            "2026-12-14 17:00": {"at": ${ms("2026-12-14T17:05")}, "outcome": "taken"},
            "2026-12-10 07:00": {"at": ${ms("2026-12-10T07:02")}, "outcome": "taken"}
          },
          "initialized": true,
          "last_ack": ${ms("2026-12-14T17:05")},
          "last_ack_source": "notification",
          "active": {"key": "2026-12-15 07:00", "since": ${ms("2026-12-15T07:00")}, "attempt": 2, "next_nag": ${ms("2026-12-15T07:02")}}
        }
    """.trimIndent()

    @Test
    fun v2RoundTripKeepsEveryField() {
        val s = ReminderState(
            handled = mapOf(
                "2026-12-14 13:00" to Handled(ms("2026-12-14T13:02:10"), Outcome.TAKEN, "notification"),
                "2026-12-14 21:00" to Handled(now, Outcome.TAKEN, "correction", "missed", ms("2026-12-14T22:30:05")),
                "2026-12-14 17:00" to Handled(ms("2026-12-14T18:30"), Outcome.MISSED),
            ),
            initialized = true,
            initializedAt = ms("2026-12-01T07:00"),
            timesLog = listOf(TimesEntry(ms("2026-12-01T07:00"), times)),
            earlyAcked = mapOf("2026-12-15 17:00" to ms("2026-12-15T16:10")),
            lastFire = ms("2026-12-15T07:00"),
            lastAck = ms("2026-12-14T13:02:10"),
            lastAckSource = "notification",
            lastGiveUp = ms("2026-12-14T18:30"),
            active = ActiveCycle("2026-12-15 07:00", ms("2026-12-15T07:00"), 2, ms("2026-12-15T07:02")),
        )
        val decoded = ReminderState.fromJson(s.toJson())
        assertEquals(2, decoded.schemaVersion)
        assertEquals(s, decoded.state)
    }

    @Test
    fun writesSchemaFromThePlan() {
        val s = ReminderState(
            handled = mapOf("2026-12-14 21:00" to Handled(ms("2026-12-15T07:30"), Outcome.TAKEN, "correction", "missed", null)),
            initialized = true,
            initializedAt = Instant.parse("2026-12-01T12:00:00Z").toEpochMilli(),
        )
        val o = JSONObject(s.toJson())
        assertEquals(2, o.getInt("schema_version"))
        assertEquals("2026-12-01T12:00:00Z", o.getString("initialized_at"))
        val e = o.getJSONObject("handled").getJSONObject("2026-12-14 21:00")
        assertEquals("taken", e.getString("outcome"))
        assertEquals("correction", e.getString("source"))
        assertEquals("missed", e.getString("corrected_from"))
        assertTrue("lapsed corrections keep original_at: null", e.has("original_at") && e.isNull("original_at"))
        assertEquals("2026-12-15T12:30:00Z", e.getString("at"))
    }

    @Test
    fun readsEpochMillisAndIsoStrings() {
        val text = """{"schema_version":2,"initialized":true,"initialized_at":1764590400000,
            "handled":{"2026-12-14 07:00":{"at":"2026-12-14T12:01:00Z","outcome":"taken","source":"app"}}}"""
        val s = ReminderState.fromJson(text).state
        assertEquals(1764590400000L, s.initializedAt)
        assertEquals(Instant.parse("2026-12-14T12:01:00Z").toEpochMilli(), s.handled.getValue("2026-12-14 07:00").at)
    }

    @Test
    fun unknownSourceReadsAsUnknownAndUnknownFieldsAreIgnored() {
        val text = """{"schema_version":2,"future":{"x":1},
            "handled":{"2026-12-14 07:00":{"at":0,"outcome":"taken","source":"watch","extra":true}}}"""
        assertEquals("unknown", ReminderState.fromJson(text).state.handled.getValue("2026-12-14 07:00").source)
    }

    @Test
    fun correctedFieldsOnlyCountForCorrections() {
        val text = """{"schema_version":2,
            "handled":{"2026-12-14 07:00":{"at":0,"outcome":"taken","source":"app","corrected_from":"missed","original_at":5}}}"""
        val h = ReminderState.fromJson(text).state.handled.getValue("2026-12-14 07:00")
        assertNull(h.correctedFrom)
        assertNull(h.originalAt)
    }

    @Test
    fun unknownOutcomeDecodesAsTakenSoCorrectionsMustStayTaken() {
        // AND-24: this is the v1 rule; a correction therefore never uses a new outcome value.
        assertEquals(Outcome.TAKEN, Outcome.from("corrected"))
        val corrected = ReminderState(handled = mapOf("2026-12-14 21:00" to Handled(now, Outcome.TAKEN, "correction", "missed", 1L)))
        val raw = JSONObject(corrected.toJson()).getJSONObject("handled").getJSONObject("2026-12-14 21:00")
        assertEquals("taken", raw.getString("outcome"))
    }

    @Test
    fun v2FileStaysReadableByTheV1Decoder() {
        // C18: what the v1 Android decoder did with each entry (optLong("at"), Outcome.from(optString("outcome"))).
        val v2 = ReminderState(handled = mapOf("2026-12-14 21:00" to Handled(now, Outcome.TAKEN, "correction", "missed", 1L))).toJson()
        val e = JSONObject(v2).getJSONObject("handled").getJSONObject("2026-12-14 21:00")
        assertEquals(Outcome.TAKEN, Outcome.from(e.optString("outcome")))
        e.optLong("at")  // must not throw
    }

    @Test
    fun v1IsMigrated() {
        val r = StateMigration.load(v1Initialized, now, zone, times)
        assertEquals(StateMigration.Action.MIGRATED_V1, r.action)
        val s = r.state
        assertEquals(now - Schedule.RETAIN_DAYS * 86_400_000L, s.initializedAt)
        assertEquals(listOf(TimesEntry(ms("2026-12-12T00:00"), times)), s.timesLog)
        // Entries keep their outcome; source is "unknown". 12-10 is before the horizon (12-12).
        assertEquals(setOf("2026-12-14 21:00", "2026-12-14 17:00"), s.handled.keys)
        assertEquals(Outcome.MISSED, s.handled.getValue("2026-12-14 21:00").outcome)
        assertEquals("unknown", s.handled.getValue("2026-12-14 17:00").source)
        assertEquals("2026-12-15 07:00", s.active?.key)
        assertEquals(2, s.active?.attempt)
        assertEquals("notification", s.lastAckSource)
    }

    @Test
    fun v1NotYetInitializedHasNoInitializedAt() {
        val r = StateMigration.load("""{"handled":{},"initialized":false}""", now, zone, times)
        assertEquals(StateMigration.Action.MIGRATED_V1, r.action)
        assertFalse(r.state.initialized)
        assertNull(r.state.initializedAt)
    }

    @Test
    fun missingFileIsAFirstRun() {
        val r = StateMigration.load(null, now, zone, times)
        assertEquals(StateMigration.Action.FRESH, r.action)
        assertFalse(r.state.initialized)
    }

    @Test
    fun corruptFileIsNotAFirstRun() {
        // AND-01: due doses must still fire, not be marked "Before install".
        val r = StateMigration.load("{\"handled\": {\"2026-12-1", now, zone, times)
        assertEquals(StateMigration.Action.CORRUPT, r.action)
        assertTrue(r.state.initialized)
        assertEquals(now - Schedule.RETAIN_DAYS * 86_400_000L, r.state.initializedAt)
        assertEquals(times, r.state.timesLog.single().times)
        // The recovered state makes today's 07:00 a real slot.
        assertTrue(Schedule.slotExisted("2026-12-15 07:00", r.state, zone, now))
    }

    @Test
    fun storeBacksUpV1BeforeMigrating() {
        val dir = tmp.newFolder()
        File(dir, StateStore.FILE_NAME).writeText(v1Initialized)
        val s = StateStore.loadIn(dir, now, zone, times)
        assertEquals(v1Initialized, File(dir, StateStore.V1_BACKUP_NAME).readText())
        assertEquals(2, JSONObject(File(dir, StateStore.FILE_NAME).readText()).getInt("schema_version"))
        // Second load is a plain v2 read and does not touch the backup.
        File(dir, StateStore.V1_BACKUP_NAME).writeText("sentinel")
        assertEquals(s, StateStore.loadIn(dir, now + 60_000, zone, times))
        assertEquals("sentinel", File(dir, StateStore.V1_BACKUP_NAME).readText())
    }

    @Test
    fun storeBacksUpCorruptFileAndRewritesIt() {
        val dir = tmp.newFolder()
        val garbage = "not json at all"
        File(dir, StateStore.FILE_NAME).writeText(garbage)
        val s = StateStore.loadIn(dir, now, zone, times)
        assertTrue(s.initialized)
        val backup = File(dir, "${StateStore.FILE_NAME}.corrupt-$now")
        assertEquals(garbage, backup.readText())
        assertEquals("${StateStore.FILE_NAME}.corrupt-$now", StateStore.lastCorruptBackup)
        assertEquals(s, ReminderState.fromJson(File(dir, StateStore.FILE_NAME).readText()).state)
    }

    @Test
    fun corruptBackupIsByteExact() {
        // PR #12 review note: bytes that are not valid UTF-8 must survive the backup.
        val dir = tmp.newFolder()
        val bytes = byteArrayOf(0x7B, 0xFF.toByte(), 0xFE.toByte(), 0x00, 0x22, 0xC3.toByte())
        File(dir, StateStore.FILE_NAME).writeBytes(bytes)
        StateStore.loadIn(dir, now, zone, times)
        assertTrue(bytes.contentEquals(File(dir, "${StateStore.FILE_NAME}.corrupt-$now").readBytes()))
    }

    @Test
    fun v1MacStateReadsAsTakenLegacy() {
        // B21 / C17: macOS v1 `handled` maps keys to plain ISO dates.
        val mac = """{"handled":{"2026-12-14 21:00":"2026-12-15T02:05:00Z"},"initialized":true}"""
        val r = StateMigration.load(mac, now, zone, times)
        assertEquals(StateMigration.Action.MIGRATED_V1, r.action)
        assertTrue(r.state.initialized)
        val h = r.state.handled.getValue("2026-12-14 21:00")
        assertEquals(Outcome.TAKEN, h.outcome)
        assertEquals("legacy", h.source)
        assertEquals(Instant.parse("2026-12-15T02:05:00Z").toEpochMilli(), h.at)
    }

    @Test
    fun storeWithNoFileDoesNotCreateOne() {
        val dir = tmp.newFolder()
        assertFalse(StateStore.loadIn(dir, now, zone, times).initialized)
        assertFalse(File(dir, StateStore.FILE_NAME).exists())
    }

    @Test
    fun migratedTimesLogStartsAtStartOfDay() {
        val r = StateMigration.load(v1Initialized, now, zone, times)
        val from = Instant.ofEpochMilli(r.state.timesLog.single().from).atZone(zone)
        assertEquals(LocalDate.parse("2026-12-12"), from.toLocalDate())
        assertEquals(0, from.hour)
        assertNotNull(r.state.initializedAt)
    }
}
