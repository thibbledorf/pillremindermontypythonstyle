package com.pillreminder.android.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.pillreminder.android.phrases.PhraseCache
import com.pillreminder.android.reminder.Notifications
import com.pillreminder.android.reminder.ReminderEngine
import com.pillreminder.android.ui.theme.PillReminderTheme

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PillReminderTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppRoot(resumeTick.intValue, onPermissionsChanged = { resumeTick.intValue++ })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Same as iOS refreshSchedule(): top off the alarm window and grow the phrase pool.
        ReminderEngine.reconcile(this, "app opened")
        PhraseCache.refill(this, 2, "app opened")
        resumeTick.intValue++
    }
}

@Composable
private fun AppRoot(resumeTick: Int, onPermissionsChanged: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }
    var settingsGeneration by remember { mutableIntStateOf(0) }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        onPermissionsChanged()
    }
    val context = LocalContext.current
    LaunchedEffect(Unit) {
        val granted = notificationsAllowed(context)
        if (Build.VERSION.SDK_INT >= 33 &&
            PermissionPrompt.shouldAutoRequest(Build.VERSION.SDK_INT, PermissionPrompt.alreadyAsked(context), granted)
        ) {
            PermissionPrompt.markAsked(context)
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    Column(modifier = Modifier.fillMaxSize().safeDrawingPadding()) {
        TabRow(selectedTabIndex = tab) {
            Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Reminders") })
            Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Settings") })
        }
        when (tab) {
            0 -> HomeScreen(
                resumeTick = resumeTick,
                onRequestNotifications = {
                    if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
            )
            else -> key(settingsGeneration) {
                SettingsScreen(onConfigReplaced = { settingsGeneration++ })
            }
        }
    }
}

/** Kept here so both screens share one definition. */
internal fun notificationsAllowed(context: android.content.Context) = Notifications.canPost(context)
