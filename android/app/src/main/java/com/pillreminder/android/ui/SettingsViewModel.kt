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
 * The fields of the Settings form that "Save settings" writes to config.json, as text.
 * Pure, so the unsaved-changes rule (AND-09) runs in JVM unit tests. The API key field is
 * not part of it: it has its own Save key button and is not in config.json.
 */
data class SettingsForm(
    val times: List<String>,
    val malady: String,
    val accent: String,
    val gender: String,
    val voiceName: String,
    val speechRate: String,
    val minVolume: String,
    val repeatSeconds: String,
    val giveUp: String,
    val catchUp: String,
    val source: String,
    val aiShare: String,
    val ollamaUrl: String,
    val ollamaModel: String,
) {
    /**
     * The form as Save would see it: times sorted, text trimmed, numbers compared by value
     * ("0.50" equals "0.5"). Text that is not a number stays as typed, so it still counts
     * as an edit.
     */
    fun normalized(): SettingsForm = copy(
        times = times.sorted(),
        malady = malady.trim(),
        voiceName = voiceName.trim(),
        speechRate = int(speechRate),
        minVolume = int(minVolume),
        repeatSeconds = int(repeatSeconds),
        giveUp = int(giveUp),
        catchUp = int(catchUp),
        aiShare = aiShare.trim().let { t -> t.toDoubleOrNull()?.toString() ?: t },
        ollamaUrl = ollamaUrl.trim(),
        ollamaModel = ollamaModel.trim(),
    )

    private fun int(t: String): String = t.trim().let { s -> s.toIntOrNull()?.toString() ?: s }

    companion object {
        /** The form filled from a saved config. */
        fun of(c: Config) = SettingsForm(
            times = c.parsedTimes.map { it.label },
            malady = c.malady,
            accent = c.voiceAccent,
            gender = c.voiceGender,
            voiceName = c.voiceName,
            speechRate = c.speechRate.toString(),
            minVolume = c.minVolume.toString(),
            repeatSeconds = c.repeatSeconds.toString(),
            giveUp = c.giveUpMinutes.toString(),
            catchUp = c.catchUpMinutes.toString(),
            source = c.phraseSource.lowercase(),
            aiShare = c.aiPhraseShare.toString(),
            ollamaUrl = c.ollamaUrl,
            ollamaModel = c.ollamaModel,
        )

        /** True when [form] differs from the saved config [saved] (AND-09 unsaved-changes bar). */
        fun isDirty(form: SettingsForm, saved: Config): Boolean = form.normalized() != of(saved).normalized()

        /** Unsaved-changes bar text (AND-09, approved by Duck 2026-12-15). */
        const val UNSAVED_MESSAGE = "You have unsaved changes."
        const val SAVE_LABEL = "Save settings"
        const val DISCARD_LABEL = "Discard"
    }
}

/**
 * The Settings form (AND-09). It lives in the activity's ViewModel, not in the composable,
 * so edits that are not saved yet survive a switch to the Reminders tab and a rotation.
 * [reload] replaces the form with the file on disk (after an import, and for Discard).
 */
class SettingsViewModel(app: Application) : AndroidViewModel(app) {
    /** The config the form was loaded from or last saved; fallbacks for invalid fields come from here. */
    var original: Config by mutableStateOf(ConfigStore.current(app))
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

    /** Discard on the unsaved-changes bar: drop the edits and reload the saved config. */
    fun discard() = reload()

    /** After a successful save the saved values become the new fallbacks. */
    fun saved(cfg: Config) {
        original = cfg
    }

    /** The current form contents. Reads Compose state, so callers recompose on edits. */
    fun form() = SettingsForm(
        times = times.toList(),
        malady = malady,
        accent = accent,
        gender = gender,
        voiceName = voiceName,
        speechRate = speechRate,
        minVolume = minVolume,
        repeatSeconds = repeatSeconds,
        giveUp = giveUp,
        catchUp = catchUp,
        source = source,
        aiShare = aiShare,
        ollamaUrl = ollamaUrl,
        ollamaModel = ollamaModel,
    )

    /** True when the form differs from the saved config: show the unsaved-changes bar. */
    val isDirty: Boolean get() = SettingsForm.isDirty(form(), original)

    private fun fill(c: Config) {
        val f = SettingsForm.of(c)
        times.clear()
        times.addAll(f.times)
        malady = f.malady
        accent = f.accent
        gender = f.gender
        voiceName = f.voiceName
        speechRate = f.speechRate
        minVolume = f.minVolume
        repeatSeconds = f.repeatSeconds
        giveUp = f.giveUp
        catchUp = f.catchUp
        source = f.source
        aiShare = f.aiShare
        ollamaUrl = f.ollamaUrl
        ollamaModel = f.ollamaModel
        apiKeyInput = ""
        hasKey = SecretStore.anthropicKey(getApplication()) != null
    }
}
