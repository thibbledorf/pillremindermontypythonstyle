package com.pillreminder.android.ui

import android.app.TimePickerDialog
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExposedDropdownMenuBox
import androidx.compose.material3.ExposedDropdownMenuDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.MenuAnchorType
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.phrases.PhraseCache
import com.pillreminder.android.phrases.Phrases
import com.pillreminder.android.phrases.SecretStore
import com.pillreminder.android.reminder.ReminderEngine
import com.pillreminder.android.speech.Speaker
import com.pillreminder.android.speech.VoiceCatalog
import com.pillreminder.android.speech.VoiceList
import com.pillreminder.android.speech.VoiceOption
import java.util.Locale

@Composable
fun SettingsScreen(vm: SettingsViewModel) {
    val context = LocalContext.current
    // AND-09: the form lives in the ViewModel, so unsaved edits survive a tab switch.
    val original = vm.original
    val times = vm.times
    var malady by vm::malady
    var accent by vm::accent
    var gender by vm::gender
    var voiceName by vm::voiceName
    var speechRate by vm::speechRate
    var minVolume by vm::minVolume
    var repeatSeconds by vm::repeatSeconds
    var giveUp by vm::giveUp
    var catchUp by vm::catchUp
    var source by vm::source
    var aiShare by vm::aiShare
    var ollamaUrl by vm::ollamaUrl
    var ollamaModel by vm::ollamaModel
    var apiKeyInput by vm::apiKeyInput
    var hasKey by vm::hasKey

    // Read the installed voices once per ViewModel, with a TTS instance of its own.
    LaunchedEffect(vm) {
        if (!vm.voicesRead) {
            vm.installedVoices = VoiceCatalog.load(context)
            vm.voicesRead = true
        }
    }

    val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            try {
                ConfigStore.importFrom(context, uri)
                ReminderEngine.reconcile(context, "config imported")
                toast(context, "Settings imported")
                vm.reload()
            } catch (e: Exception) {
                toast(context, "Import failed: not a valid config.json (${e.message})")
            }
        }
    }
    val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) {
            try {
                ConfigStore.exportTo(context, uri)
                toast(context, "Settings exported")
            } catch (e: Exception) {
                toast(context, "Export failed: ${e.message}")
            }
        }
    }

    // Every save path (bottom button, AND-09 bar, Save and test voice) runs this.
    fun save() {
        val outcome = vm.form().save(ConfigStore.current(context), original)
        ConfigStore.save(context, outcome.config)
        // Invalid number fields go back to the kept value; popup opens if any were invalid.
        vm.saved(outcome)
        // reconcile appends the new pill_times to times_log (plan §4.6, AND-18).
        ReminderEngine.reconcile(context, "settings changed")
        PhraseCache.refill(context, 1, "settings changed")
        if (!outcome.showInvalidNumberPopup) toast(context, SettingsForm.SAVED_TOAST)
    }

    if (vm.invalidNumberPopup) {
        AlertDialog(
            onDismissRequest = { vm.invalidNumberPopup = false },
            confirmButton = {
                TextButton(onClick = { vm.invalidNumberPopup = false }) { Text(SettingsForm.INVALID_NUMBER_OK) }
            },
            text = { Text(SettingsForm.INVALID_NUMBER_MESSAGE) },
        )
    }

    Column(Modifier.fillMaxSize()) {
        // AND-09: shown only while the form differs from the saved config.
        if (vm.isDirty) UnsavedChangesBar(onSave = { save() }, onDiscard = { vm.discard() })
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section("Pill times") {
                for ((index, t) in times.withIndex()) {
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
                        Text(t, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f))
                        TextButton(onClick = { pickTime(context, t) { times[index] = it } }) { Text("Change") }
                        TextButton(onClick = { times.removeAt(index) }) { Text("Remove") }
                    }
                }
                OutlinedButton(onClick = {
                    pickTime(context, "12:00") { if (it !in times) times.add(it) }
                }) { Text("Add time") }
            }

            Section("Condition") {
                OutlinedTextField(
                    value = malady,
                    onValueChange = { malady = it },
                    label = { Text("Malady (named in reminders; empty = \"your condition\")") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )
            }

            Section("Voice") {
                Text("Accent")
                RadioGroup(Config.VOICE_ACCENTS, accent) { accent = it }
                Text("Gender (only if the installed voices say so in their name)")
                RadioGroup(Config.VOICE_GENDERS, gender) { gender = it }
                // Installed voices from the TTS engine; null (not read) leaves only the radios.
                val voiceOptions = VoiceList.build(vm.installedVoices, original.voiceName)
                if (voiceOptions != null) VoicePulldown(voiceOptions, voiceName) { voiceName = it }
                // List unreadable but a voice_name is saved: let it be cleared (an unsaved edit).
                if (VoiceList.showClearSavedVoice(vm.voicesRead, vm.installedVoices, original.voiceName, voiceName)) {
                    OutlinedButton(onClick = { vm.clearVoiceName() }) { Text(VoiceList.CLEAR_SAVED_VOICE) }
                }
                NumberField("Speech rate (words/min, 175 = normal)", speechRate) { speechRate = it }
                NumberField("Minimum alarm volume % (0 = leave alone)", minVolume) { minVolume = it }
                OutlinedButton(onClick = {
                    save()
                    Speaker.speak(context, listOf(Phrases.TEST_VOICE))
                }) { Text("Save and test voice") }
            }

            Section("Nagging") {
                NumberField("Repeat every N seconds (min 15)", repeatSeconds) { repeatSeconds = it }
                NumberField("Give up after N minutes", giveUp) { giveUp = it }
                NumberField("Catch up missed doses within N minutes", catchUp) { catchUp = it }
            }

            Section("Phrase source") {
                Text("Built-in phrases are always available. Network sources are off unless you choose one.")
                RadioGroup(Config.PHRASE_SOURCES, source) { source = it }
                OutlinedTextField(
                    value = aiShare,
                    onValueChange = { aiShare = it },
                    label = { Text("Share of reminders using AI phrases (0.0–1.0)") },
                    singleLine = true,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    modifier = Modifier.fillMaxWidth(),
                )
                if (source == "claude") {
                    Text(if (hasKey) "Claude API key: stored on this device" else "Claude API key: not set")
                    OutlinedTextField(
                        value = apiKeyInput,
                        onValueChange = { apiKeyInput = it },
                        label = { Text("Anthropic API key") },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        // AND-15: tells the keyboard not to learn or suggest the key.
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, autoCorrectEnabled = false),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = {
                            SecretStore.setAnthropicKey(context, apiKeyInput)
                            apiKeyInput = ""
                            hasKey = SecretStore.anthropicKey(context) != null
                            toast(context, if (hasKey) "Key saved" else "Key cleared")
                        }) { Text("Save key") }
                        OutlinedButton(onClick = {
                            SecretStore.setAnthropicKey(context, null)
                            hasKey = false
                            toast(context, "Key cleared")
                        }) { Text("Clear key") }
                    }
                }
                if (source == "ollama") {
                    OutlinedTextField(
                        value = ollamaUrl,
                        onValueChange = { ollamaUrl = it },
                        label = { Text("Ollama URL (e.g. http://192.168.1.20:11434)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = ollamaModel,
                        onValueChange = { ollamaModel = it },
                        label = { Text("Ollama model") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                Text(PhraseCache.statusText(context), style = MaterialTheme.typography.bodySmall)
            }

            Button(onClick = { save() }, modifier = Modifier.fillMaxWidth().height(56.dp)) { Text(SettingsForm.SAVE_LABEL) }

            Section("config.json") {
                Text(
                    "Same format as the macOS and Windows apps. Settings this app does not use yet " +
                        "(location, voice_ack, news_and_weather, api_port, and any unknown keys) are kept as they are.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = {
                        importLauncher.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }) { Text("Import…") }
                    OutlinedButton(onClick = { exportLauncher.launch("config.json") }) { Text("Export…") }
                }
            }
            OutlinedButton(
                onClick = { toast(context, HomeShortcut.message(HomeShortcut.request(context))) },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(HomeShortcut.LABEL) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

/** AND-09 unsaved-changes bar (text approved by Duck 2026-12-15). */
@Composable
private fun UnsavedChangesBar(onSave: () -> Unit, onDiscard: () -> Unit) {
    Surface(color = MaterialTheme.colorScheme.secondaryContainer, modifier = Modifier.fillMaxWidth()) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
        ) {
            Text(
                SettingsForm.UNSAVED_MESSAGE,
                color = MaterialTheme.colorScheme.onSecondaryContainer,
                modifier = Modifier.weight(1f),
            )
            Button(onClick = onSave, modifier = Modifier.heightIn(min = 48.dp)) { Text(SettingsForm.SAVE_LABEL) }
            OutlinedButton(onClick = onDiscard, modifier = Modifier.heightIn(min = 48.dp)) { Text(SettingsForm.DISCARD_LABEL) }
        }
    }
}

@Composable
private fun Section(title: String, content: @Composable () -> Unit) {
    Card {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(title, style = MaterialTheme.typography.titleMedium)
            HorizontalDivider()
            content()
        }
    }
}

@Composable
private fun RadioGroup(options: List<String>, selected: String, onSelect: (String) -> Unit) {
    Column {
        for (o in options) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .fillMaxWidth()
                    .selectable(selected = o == selected, onClick = { onSelect(o) }),
            ) {
                RadioButton(selected = o == selected, onClick = { onSelect(o) })
                Text(o)
            }
        }
    }
}

/** Voice pulldown (Duck 2026-12-15): replaces the free-text voice name field. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun VoicePulldown(options: List<VoiceOption>, voiceName: String, onSelect: (String) -> Unit) {
    var expanded by remember { mutableStateOf(false) }
    val selected = VoiceList.selected(options, voiceName)
    ExposedDropdownMenuBox(expanded = expanded, onExpandedChange = { expanded = it }) {
        OutlinedTextField(
            value = selected.label,
            onValueChange = {},
            readOnly = true,
            label = { Text("Android voice") },
            trailingIcon = { ExposedDropdownMenuDefaults.TrailingIcon(expanded = expanded) },
            modifier = Modifier
                .menuAnchor(MenuAnchorType.PrimaryNotEditable)
                .fillMaxWidth(),
        )
        ExposedDropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            for (o in options) {
                DropdownMenuItem(
                    text = { Text(o.label) },
                    onClick = {
                        onSelect(o.value)
                        expanded = false
                    },
                )
            }
        }
    }
}

@Composable
private fun NumberField(label: String, value: String, onChange: (String) -> Unit) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        modifier = Modifier.fillMaxWidth(),
    )
}

private fun pickTime(context: Context, current: String, onPicked: (String) -> Unit) {
    val t = Config.parseTime(current)
    TimePickerDialog(
        context,
        { _, h, m -> onPicked(String.format(Locale.US, "%02d:%02d", h, m)) },
        t?.hour ?: 12,
        t?.minute ?: 0,
        true,
    ).show()
}

private fun toast(context: Context, msg: String) {
    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
}
