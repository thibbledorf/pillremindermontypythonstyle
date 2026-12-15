package com.pillreminder.android.ui

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.phrases.SecretStore

/**
 * The Settings form (AND-09). It lives in the activity's ViewModel, not in the composable,
 * so edits that are not saved yet survive a switch to the Reminders tab and a rotation.
 * [reload] replaces the form with the file on disk (after an import).
 */
class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    /** The config the form was loaded from; fallbacks for invalid fields come from here. */
    var original: Config = ConfigStore.current(app)
        private set

    val times = mutableStateListOf<String>()
    var malady by mutableStateOf("")
    var accent by mutableStateOf("")
    var gender by mutableStateOf("")
    var voiceName by mutableStateOf("")
    var speechRate by mutableStateOf("")
    var minVolume by mutableStateOf("")
    var repeatSeconds by mutableStateOf("")
    var giveUp by mutableStateOf("")
    var catchUp by mutableStateOf("")
    var source by mutableStateOf("")
    var aiShare by mutableStateOf("")
    var ollamaUrl by mutableStateOf("")
    var ollamaModel by mutableStateOf("")
    var apiKeyInput by mutableStateOf("")
    var hasKey by mutableStateOf(false)

    init {
        fill(original)
    }

    fun reload() {
        original = ConfigStore.current(getApplication())
        fill(original)
    }

    /** After a successful save the saved values become the new fallbacks. */
    fun saved(cfg: Config) {
        original = cfg
    }

    private fun fill(c: Config) {
        times.clear()
        times.addAll(c.parsedTimes.map { it.label })
        malady = c.malady
        accent = c.voiceAccent
        gender = c.voiceGender
        voiceName = c.voiceName
        speechRate = c.speechRate.toString()
        minVolume = c.minVolume.toString()
        repeatSeconds = c.repeatSeconds.toString()
        giveUp = c.giveUpMinutes.toString()
        catchUp = c.catchUpMinutes.toString()
        source = c.phraseSource.lowercase()
        aiShare = c.aiPhraseShare.toString()
        ollamaUrl = c.ollamaUrl
        ollamaModel = c.ollamaModel
        apiKeyInput = ""
        hasKey = SecretStore.anthropicKey(getApplication()) != null
    }
}
