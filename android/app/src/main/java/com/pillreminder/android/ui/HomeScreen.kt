package com.pillreminder.android.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.reminder.AlarmScheduler
import com.pillreminder.android.reminder.ReminderEngine
import com.pillreminder.android.reminder.ReminderEngine.DoseStatus
import com.pillreminder.android.reminder.Schedule
import com.pillreminder.android.speech.Speaker
import kotlinx.coroutines.delay
import java.text.DateFormat
import java.time.LocalDateTime
import java.util.Date

private val Green = Color(0xFF2E7D32)

@Composable
fun HomeScreen(resumeTick: Int, onRequestNotifications: () -> Unit) {
    val context = LocalContext.current
    val version by ReminderEngine.version.collectAsState()
    var clock by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000)
            clock++
        }
    }

    // Reading these makes the screen recompose when any of them changes.
    @Suppress("UNUSED_VARIABLE") val refresh = Triple(version, resumeTick, clock)

    val cfg = ConfigStore.current(context)
    val state = ReminderEngine.state(context)
    val doses = ReminderEngine.today(context)
    val next = Schedule.nextInfo(LocalDateTime.now(), cfg.parsedTimes)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Pill Reminder", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold)
        Text("Monty Python Edition", style = MaterialTheme.typography.bodyMedium)

        PermissionCard(context, onRequestNotifications)

        val active = state.active
        if (active != null) {
            Card(colors = CardDefaults.cardColors(containerColor = Color(0xFFFFF3E0))) {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        "Reminding now: ${active.key?.substringAfter(' ') ?: "test reminder"} (attempt ${active.attempt})",
                        fontWeight = FontWeight.Bold,
                    )
                    Button(
                        onClick = { ReminderEngine.acknowledge(context, "app") },
                        colors = ButtonDefaults.buttonColors(containerColor = Green),
                        modifier = Modifier.fillMaxWidth().height(72.dp),
                    ) { Text("I took them", fontSize = 24.sp) }
                    OutlinedButton(onClick = { ReminderEngine.snooze(context) }, modifier = Modifier.fillMaxWidth()) {
                        Text("Snooze ${ReminderEngine.SNOOZE_MINUTES} minutes")
                    }
                }
            }
        }

        Card {
            Column(Modifier.padding(16.dp)) {
                Text("Next dose", style = MaterialTheme.typography.titleMedium)
                Text(
                    if (next == null) "No valid pill times configured"
                    else "${next.first} — in ${formatMinutes(next.second)}"
                )
            }
        }

        Card {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Today", style = MaterialTheme.typography.titleMedium)
                if (doses.isEmpty()) Text("No pill times set. Add some in Settings.")
                for (d in doses) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(d.label, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                            Text(d.status.label, color = statusColor(d.status))
                        }
                        if (d.status != DoseStatus.TAKEN && d.status != DoseStatus.SKIPPED) {
                            Button(
                                onClick = { ReminderEngine.markTaken(context, d.key) },
                                colors = ButtonDefaults.buttonColors(containerColor = Green),
                            ) { Text("I took them") }
                        }
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
            Button(
                onClick = {
                    if (!ReminderEngine.triggerNow(context)) {
                        Toast.makeText(context, "A reminder is already active", Toast.LENGTH_SHORT).show()
                    }
                },
                modifier = Modifier.weight(1f),
            ) { Text("Test reminder") }
            OutlinedButton(
                onClick = { Speaker.speak(context, listOf(Phrases.TEST_VOICE)) },
                modifier = Modifier.weight(1f),
            ) { Text("Test voice") }
        }

        val fmt = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
        state.lastAck?.let { Text("Last acknowledged: ${fmt.format(Date(it))} (${state.lastAckSource ?: "?"})") }
        state.lastGiveUp?.let { Text("Last give-up: ${fmt.format(Date(it))}") }
        Spacer(Modifier.height(24.dp))
    }
}

@Composable
private fun PermissionCard(context: Context, onRequestNotifications: () -> Unit) {
    val notifOk = notificationsAllowed(context)
    val exactOk = AlarmScheduler.canScheduleExact(context)
    val pm = context.getSystemService(PowerManager::class.java)
    val batteryOk = pm.isIgnoringBatteryOptimizations(context.packageName)
    var askedForNotifications by remember { mutableStateOf(false) }

    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                        Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, Uri.parse("package:${context.packageName}")),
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
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
        Text(
            (if (ok) "OK  " else "NEEDED  ") + label,
            color = if (ok) Green else Color(0xFFC62828),
            modifier = Modifier.weight(1f),
        )
        if (!ok) {
            Spacer(Modifier.width(8.dp))
            OutlinedButton(onClick = onFix) { Text("Fix") }
        }
    }
}

private fun openSettings(context: Context, intent: Intent) {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (e: Exception) {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun statusColor(s: DoseStatus): Color = when (s) {
    DoseStatus.TAKEN -> Green
    DoseStatus.MISSED, DoseStatus.SUPERSEDED, DoseStatus.LAPSED -> Color(0xFFC62828)
    DoseStatus.ACTIVE, DoseStatus.DUE -> Color(0xFFE65100)
    DoseStatus.UPCOMING, DoseStatus.SKIPPED -> Color.Gray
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
