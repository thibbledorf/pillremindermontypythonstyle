package com.pillreminder.android.reminder

import android.content.Context
import com.pillreminder.android.config.AtomicFile
import org.json.JSONObject
import java.io.File

/**
 * Persistent reminder state (`state.json` in the files dir). Like macOS `ReminderEngine.State`,
 * a slot is recorded as handled only when acknowledged, given up or superseded — never at
 * fire time — so a process death mid-cycle resumes the cycle instead of losing the dose.
 * Android adds the outcome per slot (for the Home screen) and the active cycle, because the
 * cycle here is a chain of alarms rather than a running thread.
 */
data class ReminderState(
    val handled: Map<String, Handled> = emptyMap(),
    val initialized: Boolean = false,
    val lastFire: Long? = null,
    val lastAck: Long? = null,
    val lastAckSource: String? = null,
    val lastGiveUp: Long? = null,
    val active: ActiveCycle? = null,
) {
    data class Handled(val at: Long, val outcome: Outcome)

    /** key == null is a manual test reminder (macOS `fire(key: nil)`). */
    data class ActiveCycle(val key: String?, val since: Long, val attempt: Int, val nextNag: Long)

    enum class Outcome(val json: String) {
        TAKEN("taken"),
        MISSED("missed"),            // gave up after give_up_minutes
        SUPERSEDED("superseded"),    // a later missed slot fired instead
        PREINSTALL("preinstall");    // passed before first run

        companion object {
            fun from(s: String?): Outcome = entries.firstOrNull { it.json == s } ?: TAKEN
        }
    }

    fun toJson(): String {
        val o = JSONObject()
        val h = JSONObject()
        for ((k, v) in handled) {
            h.put(k, JSONObject().put("at", v.at).put("outcome", v.outcome.json))
        }
        o.put("handled", h)
        o.put("initialized", initialized)
        lastFire?.let { o.put("last_fire", it) }
        lastAck?.let { o.put("last_ack", it) }
        lastAckSource?.let { o.put("last_ack_source", it) }
        lastGiveUp?.let { o.put("last_give_up", it) }
        active?.let { a ->
            val ao = JSONObject()
            if (a.key != null) ao.put("key", a.key)
            ao.put("since", a.since).put("attempt", a.attempt).put("next_nag", a.nextNag)
            o.put("active", ao)
        }
        return o.toString(2)
    }

    companion object {
        fun fromJson(text: String): ReminderState {
            val o = JSONObject(text)
            val handled = linkedMapOf<String, Handled>()
            o.optJSONObject("handled")?.let { h ->
                val it = h.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    val e = h.optJSONObject(k) ?: continue
                    handled[k] = Handled(e.optLong("at"), Outcome.from(e.optString("outcome")))
                }
            }
            val active = o.optJSONObject("active")?.let { a ->
                ActiveCycle(
                    key = if (a.has("key") && !a.isNull("key")) a.getString("key") else null,
                    since = a.optLong("since"),
                    attempt = a.optInt("attempt"),
                    nextNag = a.optLong("next_nag"),
                )
            }
            return ReminderState(
                handled = handled,
                initialized = o.optBoolean("initialized", false),
                lastFire = if (o.has("last_fire")) o.optLong("last_fire") else null,
                lastAck = if (o.has("last_ack")) o.optLong("last_ack") else null,
                lastAckSource = if (o.has("last_ack_source")) o.optString("last_ack_source") else null,
                lastGiveUp = if (o.has("last_give_up")) o.optLong("last_give_up") else null,
                active = active,
            )
        }
    }
}

object StateStore {
    private const val FILE_NAME = "state.json"
    private val lock = Any()

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    fun load(context: Context): ReminderState = synchronized(lock) {
        val f = file(context)
        if (!f.exists()) return ReminderState()
        try { ReminderState.fromJson(f.readText()) } catch (e: Exception) { ReminderState() }
    }

    /** Read-modify-write under one lock so receivers and the UI can't interleave. */
    fun update(context: Context, change: (ReminderState) -> ReminderState): ReminderState = synchronized(lock) {
        val f = file(context)
        val current = if (f.exists()) {
            try { ReminderState.fromJson(f.readText()) } catch (e: Exception) { ReminderState() }
        } else ReminderState()
        val next = change(current)
        AtomicFile.write(f, next.toJson())
        next
    }
}
