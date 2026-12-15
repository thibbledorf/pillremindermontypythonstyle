package com.pillreminder.android.ui

import android.Manifest
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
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
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.pillreminder.android.phrases.PhraseCache
import com.pillreminder.android.reminder.Notifications
import com.pillreminder.android.ui.theme.PillReminderTheme

class MainActivity : ComponentActivity() {
    private val resumeTick = mutableIntStateOf(0)
    private val homeVm: HomeViewModel by viewModels()
    private val settingsVm: SettingsViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            PillReminderTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    AppRoot(homeVm, settingsVm, resumeTick.intValue, onPermissionsChanged = { resumeTick.intValue++ })
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        // Same as iOS refreshSchedule(): top off the alarm window and grow the phrase pool.
        // The reconcile runs off the main thread (AND-17); it bumps the engine version,
        // which refreshes the Home state.
        homeVm.reconcile("app opened")
        PhraseCache.refill(this, 2, "app opened")
        resumeTick.intValue++
    }
}

@Composable
private fun AppRoot(homeVm: HomeViewModel, settingsVm: SettingsViewModel, resumeTick: Int, onPermissionsChanged: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(0) }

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
                vm = homeVm,
                resumeTick = resumeTick,
                onRequestNotifications = {
                    if (Build.VERSION.SDK_INT >= 33) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                },
            )
            else -> SettingsScreen(settingsVm)
        }
    }
}

/** Kept here so both screens share one definition. */
internal fun notificationsAllowed(context: android.content.Context) = Notifications.canPost(context)
