package com.pillreminder.android.reminder

import com.pillreminder.android.config.Config
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/** Everything the Home screen shows, built off the main thread (AND-17). */
data class HomeUiState(
    val nowMs: Long,
    val zone: ZoneId,
    val active: ReminderState.ActiveCycle?,
    /** Next dose label and whole minutes until it, or null (AND-03). */
    val next: Pair<String, Int>?,
    val todayDate: LocalDate,
    val today: List<DoseRow>,
    val yesterdayDate: LocalDate,
    /** Before-install rows are already removed (plan §4.8.2). */
    val yesterday: List<DoseRow>,
    val lastAck: Long?,
    val lastAckSource: String?,
    val lastGiveUp: Long?,
    /** Backup file names from AND-01 / AND-06, or null. */
    val stateCorruptBackup: String?,
    val configCorruptBackup: String?,
)

/** Pure builders and text for the Home screen (plan §1.7, §4.7, §4.8). */
object HomeModel {
    private val hhmm: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm", Locale.US)

    fun build(
        s: ReminderState, cfg: Config, nowMs: Long, zone: ZoneId,
        stateCorruptBackup: String? = null, configCorruptBackup: String? = null,
    ): HomeUiState {
        val skip = s.handled.keys + listOfNotNull(s.active?.key)
        return HomeUiState(
            nowMs = nowMs,
            zone = zone,
            active = s.active,
            next = Schedule.nextDose(Instant.ofEpochMilli(nowMs), zone, cfg.parsedTimes, skip),
            todayDate = EngineCore.today(nowMs, zone),
            today = EngineCore.todayRows(s, cfg, nowMs, zone),
            yesterdayDate = EngineCore.yesterday(nowMs, zone),
            yesterday = EngineCore.yesterdayRows(s, cfg, nowMs, zone),
            lastAck = s.lastAck,
            lastAckSource = s.lastAckSource,
            lastGiveUp = s.lastGiveUp,
            stateCorruptBackup = stateCorruptBackup,
            configCorruptBackup = configCorruptBackup,
        )
    }

    /** "HH:mm" of [ms] in [zone]. */
    fun time(ms: Long, zone: ZoneId): String = Instant.ofEpochMilli(ms).atZone(zone).format(hhmm)

    /**
     * Status line of a row (plan §4.7): "Taken 13:02", "Taken early (12:10)",
     * "Taken (corrected 07:30)", otherwise the status label.
     */
    fun statusText(r: DoseRow, zone: ZoneId): String = when {
        r.status != DoseStatus.TAKEN || r.takenAt == null -> r.status.label
        r.source == ReminderState.SOURCE_CORRECTION -> "Taken (corrected ${time(r.takenAt, zone)})"
        r.earlyAckedAt != null -> "Taken early (${time(r.earlyAckedAt, zone)})"
        else -> "Taken ${time(r.takenAt, zone)}"
    }

    /** Second line of an Upcoming row outside the early-ack window: "from HH:MM" (D9). */
    fun fromText(r: DoseRow, zone: ZoneId): String? =
        if (r.status == DoseStatus.UPCOMING && !r.inEarlyWindow && r.windowOpensAt != null) "from ${time(r.windowOpensAt, zone)}" else null

    /** Section-header date, "Mon 14 Dec" (plan §1.7, §4.8.7). */
    fun dayText(day: LocalDate, locale: Locale = Locale.getDefault()): String =
        day.format(DateTimeFormatter.ofPattern("EEE d MMM", locale))

    fun yesterdayTitle(day: LocalDate, locale: Locale = Locale.getDefault()): String = "Yesterday — ${dayText(day, locale)}"

    /**
     * Collapsed-card summary, or null when the card should be expanded. Expanded when any
     * row needs action (a correction, or a Due / Reminding-now row that can still be acked).
     */
    fun yesterdaySummary(rows: List<DoseRow>): String? = when {
        rows.isEmpty() -> "Nothing scheduled"
        rows.all { it.status == DoseStatus.TAKEN } -> "All doses taken"
        else -> null
    }

    /** Confirm-dialog text (plan §4.8.7). */
    fun correctionQuestion(key: String, locale: Locale = Locale.getDefault()): String {
        val at = Schedule.parseKey(key)
        val day = at?.toLocalDate()?.let { dayText(it, locale) } ?: key.substringBefore(' ')
        return "Mark the ${Schedule.keyLabel(key)} dose on $day as taken? This can't be undone."
    }

    /** Message shown after a confirmed correction, or null for none (plan §4.8.5). */
    fun correctionMessage(result: EngineCore.CorrectionResult): String? = when (result) {
        EngineCore.CorrectionResult.OUT_OF_RANGE -> "That day can no longer be corrected"
        else -> null
    }

    /** Delay until the next local midnight + 1 s, for the Home refresh (plan §4.8.5, AND-26). */
    fun millisUntilRefresh(nowMs: Long, zone: ZoneId): Long {
        val nextMidnight = EngineCore.today(nowMs, zone).plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return nextMidnight + 1_000L - nowMs
    }
}
