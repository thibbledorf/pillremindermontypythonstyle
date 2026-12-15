package com.pillreminder.android.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.reminder.AlarmScheduler
import com.pillreminder.android.reminder.DoseRow
import com.pillreminder.android.reminder.DoseStatus
import com.pillreminder.android.reminder.HomeModel
import com.pillreminder.android.reminder.HomeUiState
import com.pillreminder.android.reminder.ReminderEngine
import com.pillreminder.android.speech.Speaker
import com.pillreminder.android.ui.theme.Dimens
import com.pillreminder.android.ui.theme.PillColors
import com.pillreminder.android.ui.theme.PillTheme
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.time.ZoneId
import java.util.Date

/** Row actions, so the Today and Yesterday cards share one row composable. */
private class RowActions(
    val ackDue: (String) -> Unit,
    val ackEarly: (String) -> Unit,
    val undo: (String) -> Unit,
    val correct: (String) -> Unit,
)

@Composable
fun HomeScreen(vm: HomeViewModel, resumeTick: Int, onRequestNotifications: () -> Unit) {
    val context = LocalContext.current
    val ui by vm.ui.collectAsState()
    val message by vm.message.collectAsState()
    var correcting by rememberSaveable { mutableStateOf<String?>(null) }
    var clockChange by remember { mutableIntStateOf(0) }

    // Refresh on resume and every 30 s (Due → Lapsed and the next-dose minutes move with time).
    LaunchedEffect(resumeTick) { vm.refresh() }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            vm.refresh()
        }
    }
    // AND-26 / §4.8.5: refresh at the next local midnight + 1 s, re-armed after a clock or zone change.
    LaunchedEffect(clockChange) {
        while (true) {
            delay(HomeModel.millisUntilRefresh(System.currentTimeMillis(), ZoneId.systemDefault()))
            vm.refresh()
        }
    }
    DisposableEffect(Unit) {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                clockChange++
                vm.refresh()
            }
        }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_TIME_CHANGED)
        }
        ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        onDispose { context.unregisterReceiver(receiver) }
    }
    LaunchedEffect(message) {
        message?.let {
            Toast.makeText(context, it, Toast.LENGTH_LONG).show()
            vm.messageShown()
        }
    }

    val actions = RowActions(
        ackDue = vm::ackDue,
        ackEarly = vm::ackEarly,
        undo = vm::undoEarly,
        correct = { correcting = it },
    )

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(Dimens.screenPadding),
        verticalArrangement = Arrangement.spacedBy(Dimens.cardGap),
    ) {
        Text("Pill Reminder", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Monty Python Edition", style = MaterialTheme.typography.bodyMedium)

        val s = ui
        if (s != null) CorruptFileBanners(s)

        PermissionCard(context, resumeTick, onRequestNotifications)

        if (s != null) {
            ActiveCard(s, vm)
            NextDoseCard(s)
            TodayCard(s, actions)
            YesterdayCard(
                title = HomeModel.yesterdayTitle(s.yesterdayDate),
                rows = s.yesterday,
                zone = s.zone,
                expandKey = s.yesterdayDate.toString(),
                actions = actions,
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(Dimens.innerGap), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = { vm.triggerNow() },
                modifier = Modifier.weight(1f).heightIn(min = Dimens.minTouch),
            ) { Text("Test reminder") }
            OutlinedButton(
                onClick = { Speaker.speak(context, listOf(Phrases.TEST_VOICE)) },
                modifier = Modifier.weight(1f).heightIn(min = Dimens.minTouch),
            ) { Text("Test voice") }
        }

        if (s != null) {
            val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
            s.lastAck?.let { Text("Last acknowledged: ${fmt.format(Date(it))} (${s.lastAckSource ?: "?"})") }
            s.lastGiveUp?.let { Text("Last give-up: ${fmt.format(Date(it))}") }
        }
        Spacer(Modifier.height(24.dp))
    }

    correcting?.let { key ->
        CorrectionDialog(
            key = key,
            onConfirm = {
                correcting = null
                vm.correct(key)
            },
            onDismiss = { correcting = null },
        )
    }
}

/** AND-01 / AND-06: shown when state.json or config.json could not be read this session. */
@Composable
private fun CorruptFileBanners(s: HomeUiState) {
    val c = PillTheme.colors
    val lines = listOfNotNull(
        s.stateCorruptBackup?.let { "state.json could not be read. A copy was saved as $it." },
        s.configCorruptBackup?.let { "config.json could not be read. A copy was saved as $it." },
    )
    if (lines.isEmpty()) return
    Card {
        Column(Modifier.padding(Dimens.screenPadding), verticalArrangement = Arrangement.spacedBy(Dimens.innerGap)) {
            for (l in lines) Text(l, color = c.danger)
        }
    }
}

@Composable
private fun ActiveCard(s: HomeUiState, vm: HomeViewModel) {
    val active = s.active ?: return
    val c = PillTheme.colors
    Card(colors = CardDefaults.cardColors(containerColor = c.activeCardBg, contentColor = c.onActiveCard)) {
        Column(Modifier.padding(Dimens.screenPadding), verticalArrangement = Arrangement.spacedBy(Dimens.innerGap)) {
            Text(
                "Reminding now: ${active.key?.substringAfter(' ') ?: "test reminder"} (attempt ${active.attempt})",
                fontWeight = FontWeight.Bold,
            )
            Button(
                onClick = { vm.acknowledge() },
                colors = ackColors(c),
                modifier = Modifier.fillMaxWidth().height(Dimens.primaryAck),
            ) { Text("I took them", fontSize = Dimens.primaryAckText) }
            OutlinedButton(
                onClick = { vm.snooze() },
                modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.minTouch),
            ) { Text("Snooze ${ReminderEngine.SNOOZE_MINUTES} minutes") }
        }
    }
}

@Composable
private fun NextDoseCard(s: HomeUiState) {
    Card {
        Column(Modifier.padding(Dimens.screenPadding)) {
            Text("Next dose", style = MaterialTheme.typography.titleMedium)
            val next = s.next
            Text(if (next == null) "No valid pill times configured" else "${next.first} — in ${formatMinutes(next.second)}")
        }
    }
}

@Composable
private fun TodayCard(s: HomeUiState, actions: RowActions) {
    Card {
        Column(Modifier.padding(Dimens.screenPadding), verticalArrangement = Arrangement.spacedBy(Dimens.innerGap)) {
            Text("Today", style = MaterialTheme.typography.titleMedium)
            if (s.today.isEmpty()) Text("No pill times set. Add some in Settings.")
            for (d in s.today) DoseRowView(d, s.zone, actions)
        }
    }
}

/**
 * Yesterday section (plan §1.7, §4.8.2), directly under Today. Expanded when a row needs
 * action; otherwise collapsed with "All doses taken" or "Nothing scheduled". The header
 * toggles it.
 */
@Composable
private fun YesterdayCard(title: String, rows: List<DoseRow>, zone: ZoneId, expandKey: String, actions: RowActions) {
    val summary = HomeModel.yesterdaySummary(rows)
    var userExpanded by rememberSaveable(expandKey) { mutableStateOf<Boolean?>(null) }
    val expanded = userExpanded ?: (summary == null)
    Card {
        Column(Modifier.padding(Dimens.screenPadding), verticalArrangement = Arrangement.spacedBy(Dimens.innerGap)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = Dimens.minTouch)
                    .clickable(role = Role.Button) { userExpanded = !expanded },
            ) {
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            if (!expanded || rows.isEmpty()) {
                summary?.let { Text(it, color = PillTheme.colors.muted) }
            } else {
                for (d in rows) DoseRowView(d, zone, actions)
            }
        }
    }
}

/** One dose row with the §4.7 label, colour and button. */
@Composable
private fun DoseRowView(d: DoseRow, zone: ZoneId, actions: RowActions) {
    val c = PillTheme.colors
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().heightIn(min = Dimens.minTouch),
    ) {
        Column(Modifier.weight(1f)) {
            Text(d.label, fontSize = Dimens.doseLabel, fontWeight = FontWeight.Bold)
            Text(HomeModel.statusText(d, zone), color = statusColor(d.status, c))
            HomeModel.fromText(d, zone)?.let { Text(it, color = c.muted) }
        }
        Spacer(Modifier.width(Dimens.innerGap))
        val button = Modifier.heightIn(min = Dimens.minTouch)
        when {
            d.status == DoseStatus.ACTIVE || d.status == DoseStatus.DUE ->
                Button(onClick = { actions.ackDue(d.key) }, colors = ackColors(c), modifier = button) { Text("I took them") }
            d.status == DoseStatus.UPCOMING && d.inEarlyWindow ->
                Button(onClick = { actions.ackEarly(d.key) }, colors = ackColors(c), modifier = button) { Text("I took them") }
            d.canUndo ->
                OutlinedButton(onClick = { actions.undo(d.key) }, modifier = button) { Text("Undo") }
            d.correctable ->
                OutlinedButton(onClick = { actions.correct(d.key) }, modifier = button) { Text("I took them anyway") }
        }
    }
}

@Composable
private fun ackColors(c: PillColors) = ButtonDefaults.buttonColors(containerColor = c.successFill, contentColor = Color.White)

private fun statusColor(s: DoseStatus, c: PillColors): Color = when (s) {
    DoseStatus.TAKEN -> c.success
    DoseStatus.MISSED, DoseStatus.SUPERSEDED, DoseStatus.LAPSED -> c.danger
    DoseStatus.ACTIVE, DoseStatus.DUE -> c.warningText
    DoseStatus.UPCOMING, DoseStatus.SKIPPED -> c.muted
}

@Composable
private fun PermissionCard(context: Context, resumeTick: Int, onRequestNotifications: () -> Unit) {
    // A new resumeTick recomposes this card, so the checks below run again after the user
    // returns from system settings.
    check(resumeTick >= 0)
    val notifOk = notificationsAllowed(context)
    val exactOk = AlarmScheduler.canScheduleExact(context)
    val pm = context.getSystemService(PowerManager::class.java)
    val batteryOk = pm.isIgnoringBatteryOptimizations(context.packageName)
    var askedForNotifications by remember { mutableStateOf(false) }

    Card {
        Column(Modifier.padding(Dimens.screenPadding), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text("Permissions", style = MaterialTheme.typography.titleMedium)
            PermissionRow("Notifications", notifOk) {
                // First ask with the system dialog; once denied, Android only allows Settings.
                if (Build.VERSION.SDK_INT >= 33 && !askedForNotifications) {
                    askedForNotifications = true
                    onRequestNotifications()
                    return@PermissionRow
                }
                openSettings(
                    context,
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            }
            PermissionRow("Exact alarms (on-time reminders)", exactOk) {
                if (Build.VERSION.SDK_INT >= 31) {
                    openSettings(
                        context,
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                    )
                }
            }
            PermissionRow("Battery optimisation off (recommended)", batteryOk) {
                openSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
            }
        }
    }
}

@Composable
private fun PermissionRow(label: String, ok: Boolean, onFix: () -> Unit) {
    val c = PillTheme.colors
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            (if (ok) "OK  " else "NEEDED  ") + label,
            color = if (ok) c.success else c.danger,
            modifier = Modifier.weight(1f),
        )
        if (!ok) {
            Spacer(Modifier.width(Dimens.innerGap))
            OutlinedButton(onClick = onFix, modifier = Modifier.heightIn(min = Dimens.minTouch)) { Text("Fix") }
        }
    }
}

private fun openSettings(context: Context, intent: Intent) {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${context.packageName}".toUri())
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun formatMinutes(m: Int): String {
    val h = m / 60
    val mm = m % 60
    return when {
        h == 0 -> "$mm min"
        mm == 0 -> "$h h"
        else -> "$h h $mm min"
    }
}
