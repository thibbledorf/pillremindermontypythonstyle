package com.pillreminder.android.reminder

import android.content.Context
import android.util.Log
import com.pillreminder.android.config.AtomicFile
import com.pillreminder.android.config.PrettyJson
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit

/**
 * Persistent reminder state (`state.json` in the files dir), schema v2 (plan §4.6).
 *
 * A slot is recorded as handled only when acknowledged, given up or superseded — never at
 * fire time — so a process death mid-cycle resumes the cycle instead of losing the dose.
 *
 * Schema rules that keep older builds safe:
 *  - `outcome` is one of taken | missed | superseded | preinstall. **No new outcome values,
 *    ever** (AND-24): a v1 build decodes any unknown outcome as "taken", so a new value would
 *    be shown as Taken there. A correction is stored as outcome "taken" with
 *    `source: "correction"` and `corrected_from`.
 *  - Instants are written as ISO-8601 UTC strings (seconds). Readers also accept epoch ms.
 *  - Unknown fields are ignored; an unknown `source` reads as "unknown".
 */
data class ReminderState(
    val handled: Map<String, Handled> = emptyMap(),
    val initialized: Boolean = false,
    /** Earliest instant for which slots exist (epoch ms). Never pruned. */
    val initializedAt: Long? = null,
    /** Effective `pill_times` from each instant, oldest first. */
    val timesLog: List<TimesEntry> = emptyList(),
    /** Slot key → instant of an early acknowledgment (epoch ms). */
    val earlyAcked: Map<String, Long> = emptyMap(),
    val lastFire: Long? = null,
    val lastAck: Long? = null,
    val lastAckSource: String? = null,
    val lastGiveUp: Long? = null,
    val active: ActiveCycle? = null,
) {
    /**
     * [source] is set for acknowledgments (see [SOURCES]); engine-decided outcomes
     * (missed, superseded, preinstall) leave it null. [correctedFrom] and [originalAt] are
     * only present when `source == "correction"`.
     */
    data class Handled(
        val at: Long,
        val outcome: Outcome,
        val source: String? = null,
        val correctedFrom: String? = null,
        val originalAt: Long? = null,
    )

    data class TimesEntry(val from: Long, val times: List<String>)

    /** key == null is a manual test reminder (macOS `fire(key: nil)`). */
    data class ActiveCycle(val key: String?, val since: Long, val attempt: Int, val nextNag: Long)

    enum class Outcome(val json: String) {
        TAKEN("taken"),
        MISSED("missed"),            // gave up after give_up_minutes
        SUPERSEDED("superseded"),    // a later missed slot fired instead
        PREINSTALL("preinstall");    // passed before first run

        companion object {
            /** Unknown values decode as TAKEN, as in v1 (see the class comment, AND-24). */
            fun from(s: String?): Outcome = entries.firstOrNull { it.json == s } ?: TAKEN
        }
    }

    fun toJson(): String {
        val o = sortedMapOf<String, Any?>()
        o["schema_version"] = SCHEMA_VERSION
        o["initialized"] = initialized
        initializedAt?.let { o["initialized_at"] = iso(it) }
        o["times_log"] = timesLog.map { mapOf("from" to iso(it.from), "times" to it.times) }
        o["handled"] = handled.mapValues { (_, v) ->
            val e = sortedMapOf<String, Any?>("at" to iso(v.at), "outcome" to v.outcome.json)
            v.source?.let { e["source"] = it }
            v.correctedFrom?.let { e["corrected_from"] = it }
            if (v.source == SOURCE_CORRECTION) e["original_at"] = v.originalAt?.let { iso(it) }
            e
        }
        o["early_acked"] = earlyAcked.mapValues { (_, v) -> iso(v) }
        lastFire?.let { o["last_fire"] = iso(it) }
        lastAck?.let { o["last_ack"] = iso(it) }
        lastAckSource?.let { o["last_ack_source"] = it }
        lastGiveUp?.let { o["last_give_up"] = iso(it) }
        active?.let { a ->
            val ao = sortedMapOf<String, Any?>()
            if (a.key != null) ao["key"] = a.key
            ao["since"] = iso(a.since)
            ao["attempt"] = a.attempt
            ao["next_nag"] = iso(a.nextNag)
            o["active"] = ao
        }
        return PrettyJson.writeObject(o) + "\n"
    }

    companion object {
        const val SCHEMA_VERSION = 2
        const val SOURCE_CORRECTION = "correction"
        const val SOURCE_UNKNOWN = "unknown"
        val SOURCES = setOf(
            "notification", "app", "panel", "menu", "tray", "voice", "api", "early",
            SOURCE_CORRECTION, "legacy", SOURCE_UNKNOWN,
        )
        val CORRECTED_FROM = setOf("missed", "superseded", "lapsed")

        fun iso(ms: Long): String = Instant.ofEpochMilli(ms).truncatedTo(ChronoUnit.SECONDS).toString()

        /** Epoch ms from a number (v1) or an ISO-8601 string (v2); null if absent or unreadable. */
        internal fun instantMs(v: Any?): Long? = when (v) {
            null, JSONObject.NULL -> null
            is Number -> v.toLong()
            is String -> try { Instant.parse(v).toEpochMilli() } catch (e: Exception) { v.toLongOrNull() }
            else -> null
        }

        private fun normalizeSource(s: String?): String? = when {
            s == null -> null
            s in SOURCES -> s
            else -> SOURCE_UNKNOWN
        }

        /** Throws if [text] is not a JSON object. Lenient about everything inside it. */
        fun fromJson(text: String): Decoded {
            val o = JSONObject(text)
            val version = o.optInt("schema_version", 1)
            val v1 = version < 2
            val handled = linkedMapOf<String, Handled>()
            o.optJSONObject("handled")?.let { h ->
                val it = h.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val e = h.optJSONObject(k)
                    if (e == null) {
                        // v1 macOS: `handled` maps a key to a plain date (when it was resolved),
                        // with no outcome. Read as taken / legacy (plan §4.6).
                        instantMs(h.opt(k))?.let { at -> handled[k] = Handled(at, Outcome.TAKEN, source = "legacy") }
                        continue
                    }
                    val rawSource = if (e.has("source") && !e.isNull("source")) e.optString("source") else null
                    val source = if (v1) SOURCE_UNKNOWN else normalizeSource(rawSource)
                    val correctedFrom = (if (e.isNull("corrected_from")) null else e.optString("corrected_from", ""))
                        ?.takeIf { source == SOURCE_CORRECTION && it in CORRECTED_FROM }
                    handled[k] = Handled(
                        at = instantMs(e.opt("at")) ?: 0L,
                        outcome = Outcome.from(e.optString("outcome")),
                        source = source,
                        correctedFrom = correctedFrom,
                        originalAt = if (source == SOURCE_CORRECTION) instantMs(e.opt("original_at")) else null,
                    )
                }
            }
            val timesLog = ArrayList<TimesEntry>()
            o.optJSONArray("times_log")?.let { a ->
                for (i in 0 until a.length()) {
                    val e = a.optJSONObject(i) ?: continue
                    val from = instantMs(e.opt("from")) ?: continue
                    val ta = e.optJSONArray("times") ?: continue
                    timesLog.add(TimesEntry(from, (0 until ta.length()).mapNotNull { ta.opt(it) as? String }))
                }
            }
            val early = linkedMapOf<String, Long>()
            o.optJSONObject("early_acked")?.let { e ->
                val it = e.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    instantMs(e.opt(k))?.let { ms -> early[k] = ms }
                }
            }
            val active = o.optJSONObject("active")?.let { a ->
                ActiveCycle(
                    key = if (a.has("key") && !a.isNull("key")) a.getString("key") else null,
                    since = instantMs(a.opt("since")) ?: 0L,
                    attempt = a.optInt("attempt"),
                    nextNag = instantMs(a.opt("next_nag")) ?: 0L,
                )
            }
            val state = ReminderState(
                handled = handled,
                initialized = o.optBoolean("initialized", false),
                initializedAt = instantMs(o.opt("initialized_at")),
                timesLog = timesLog.sortedBy { it.from },
                earlyAcked = early,
                lastFire = instantMs(o.opt("last_fire")),
                lastAck = instantMs(o.opt("last_ack")),
                lastAckSource = if (o.has("last_ack_source") && !o.isNull("last_ack_source")) o.optString("last_ack_source") else null,
                lastGiveUp = instantMs(o.opt("last_give_up")),
                active = active,
            )
            return Decoded(state, version)
        }
    }

    data class Decoded(val state: ReminderState, val schemaVersion: Int)
}

/**
 * Turns the bytes on disk into a v2 state (plan §4.6). Pure, so it can be unit-tested.
 *  - No file: a fresh, uninitialized state (first run).
 *  - v1 file: migrated. `initialized_at = now − RETAIN_DAYS` if it was initialized; one
 *    `times_log` entry from the start of that day with the current `pill_times`; the
 *    date-based prune runs once. Entries keep their outcome; their source is "unknown".
 *  - Unreadable file (AND-01): treated as an installed app that lost its records, not as a
 *    first run, so due doses still fire instead of being marked "Before install".
 */
object StateMigration {
    enum class Action { NONE, FRESH, MIGRATED_V1, CORRUPT }

    data class Result(val state: ReminderState, val action: Action)

    fun load(text: String?, nowMs: Long, zone: ZoneId, times: List<String>): Result {
        if (text == null) return Result(ReminderState(), Action.FRESH)
        val decoded = try {
            ReminderState.fromJson(text)
        } catch (e: Exception) {
            return Result(recovered(nowMs, zone, times), Action.CORRUPT)
        }
        if (decoded.schemaVersion >= ReminderState.SCHEMA_VERSION) return Result(decoded.state, Action.NONE)
        val v1 = decoded.state
        val migrated = v1.copy(
            initializedAt = if (v1.initialized) retainStartMs(nowMs) else null,
            timesLog = listOf(ReminderState.TimesEntry(retainDayStartMs(nowMs, zone), times)),
        )
        val today = Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
        return Result(Schedule.pruneByDate(migrated, today, zone).state, Action.MIGRATED_V1)
    }

    fun recovered(nowMs: Long, zone: ZoneId, times: List<String>): ReminderState = ReminderState(
        initialized = true,
        initializedAt = retainStartMs(nowMs),
        timesLog = listOf(ReminderState.TimesEntry(retainDayStartMs(nowMs, zone), times)),
    )

    private fun retainStartMs(nowMs: Long): Long = nowMs - Schedule.RETAIN_DAYS * 86_400_000L

    private fun retainDayStartMs(nowMs: Long, zone: ZoneId): Long =
        Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate()
            .minusDays(Schedule.RETAIN_DAYS.toLong())
            .atStartOfDay(zone).toInstant().toEpochMilli()
}

object StateStore {
    private const val TAG = "StateStore"
    const val FILE_NAME = "state.json"
    const val V1_BACKUP_NAME = "state.v1.json"
    private val lock = Any()

    /**
     * Name of the backup made the last time state.json could not be parsed (AND-01), or
     * null. Kept for the Home-screen banner.
     */
    @Volatile var lastCorruptBackup: String? = null
        private set

    fun load(context: Context, nowMs: Long, zone: ZoneId, times: List<String>): ReminderState =
        loadIn(context.filesDir, nowMs, zone, times)

    /** Read-modify-write under one lock so receivers and the UI can't interleave. */
    fun update(
        context: Context, nowMs: Long, zone: ZoneId, times: List<String>,
        change: (ReminderState) -> ReminderState,
    ): ReminderState = synchronized(lock) {
        val next = change(loadIn(context.filesDir, nowMs, zone, times))
        AtomicFile.write(File(context.filesDir, FILE_NAME), next.toJson())
        next
    }

    /** [load] on an explicit directory, so unit tests can use a temp dir. */
    internal fun loadIn(dir: File, nowMs: Long, zone: ZoneId, times: List<String>): ReminderState = synchronized(lock) {
        val f = File(dir, FILE_NAME)
        val text = AtomicFile.read(f)
        val r = StateMigration.load(text, nowMs, zone, times)
        when (r.action) {
            StateMigration.Action.NONE, StateMigration.Action.FRESH -> Unit
            StateMigration.Action.MIGRATED_V1 -> {
                AtomicFile.write(File(dir, V1_BACKUP_NAME), text!!)
                AtomicFile.write(f, r.state.toJson())
                Log.i(TAG, "state.json migrated to v2; v1 copy saved as $V1_BACKUP_NAME")
            }
            StateMigration.Action.CORRUPT -> {
                val backup = File(dir, "$FILE_NAME.corrupt-$nowMs")
                // Byte-exact copy (like ConfigStore): bytes that are not valid UTF-8 survive.
                f.copyTo(backup, overwrite = true)
                AtomicFile.write(f, r.state.toJson())
                lastCorruptBackup = backup.name
                Log.w(TAG, "state.json unreadable; copy saved as ${backup.name}, records reset")
            }
        }
        r.state
    }
}
