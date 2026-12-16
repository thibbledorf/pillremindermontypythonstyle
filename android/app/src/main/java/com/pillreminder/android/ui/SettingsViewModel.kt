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
import com.pillreminder.android.speech.VoiceInfo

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

    /** The form after "Clear saved voice": voice_name empty, so accent and gender apply once saved. */
    fun withVoiceCleared(): SettingsForm = copy(voiceName = "")

    private fun int(t: String): String = t.trim().let { s -> s.toIntOrNull()?.toString() ?: s }

    /**
     * What "Save settings" does with this form (all three save paths use it).
     * [base] is the config on disk (keys the form does not show are kept from it);
     * [saved] is the config the form was loaded from or last saved, whose values are kept
     * for any number field that is invalid (not a number, or out of range).
     */
    fun save(base: Config, saved: Config): SaveOutcome {
        val invalid = ArrayList<String>()
        val old = of(saved)
        fun intField(name: String, text: String, fallback: Int, range: IntRange): Int {
            val v = text.trim().toIntOrNull()
            if (v == null || v !in range) {
                invalid.add(name)
                return fallback
            }
            return v
        }
        val rate = intField(F_SPEECH_RATE, speechRate, saved.speechRate, SPEECH_RATE_RANGE)
        val vol = intField(F_MIN_VOLUME, minVolume, saved.minVolume, MIN_VOLUME_RANGE)
        val repeat = intField(F_REPEAT_SECONDS, repeatSeconds, saved.repeatSeconds, REPEAT_SECONDS_RANGE)
        val give = intField(F_GIVE_UP, giveUp, saved.giveUpMinutes, GIVE_UP_RANGE)
        val catch = intField(F_CATCH_UP, catchUp, saved.catchUpMinutes, CATCH_UP_RANGE)
        val share = aiShare.trim().toDoubleOrNull()?.takeIf { it in AI_SHARE_RANGE }
            ?: saved.aiPhraseShare.also { invalid.add(F_AI_SHARE) }
        val cfg = base.copy(
            pillTimes = times.sorted(),
            malady = malady.trim(),
            voiceAccent = accent,
            voiceGender = gender,
            voiceName = voiceName.trim(),
            speechRate = rate,
            minVolume = vol,
            repeatSeconds = repeat,
            giveUpMinutes = give,
            catchUpMinutes = catch,
            phraseSource = source,
            aiPhraseShare = share,
            ollamaUrl = ollamaUrl.trim(),
            ollamaModel = ollamaModel.trim(),
        )
        // Each invalid field shows the kept old value again; valid edits stay as typed.
        val shown = copy(
            speechRate = if (F_SPEECH_RATE in invalid) old.speechRate else speechRate,
            minVolume = if (F_MIN_VOLUME in invalid) old.minVolume else minVolume,
            repeatSeconds = if (F_REPEAT_SECONDS in invalid) old.repeatSeconds else repeatSeconds,
            giveUp = if (F_GIVE_UP in invalid) old.giveUp else giveUp,
            catchUp = if (F_CATCH_UP in invalid) old.catchUp else catchUp,
            aiShare = if (F_AI_SHARE in invalid) old.aiShare else aiShare,
        )
        return SaveOutcome(config = cfg, form = shown, invalidFields = invalid)
    }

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

        /** Popup on Save when a number field is invalid (Duck 2026-12-15). */
        const val INVALID_NUMBER_MESSAGE = "Invalid number"
        const val INVALID_NUMBER_OK = "OK"

        /** Toast after a save with no invalid number. */
        const val SAVED_TOAST = "Saved"

        /** Allowed ranges; unchanged from the earlier save(). */
        val SPEECH_RATE_RANGE = 80..400
        val MIN_VOLUME_RANGE = 0..100
        val REPEAT_SECONDS_RANGE = 15..3600
        val GIVE_UP_RANGE = 1..1440
        val CATCH_UP_RANGE = 0..1440
        val AI_SHARE_RANGE = 0.0..1.0

        const val F_SPEECH_RATE = "Speech rate"
        const val F_MIN_VOLUME = "Minimum volume"
        const val F_REPEAT_SECONDS = "Repeat seconds"
        const val F_GIVE_UP = "Give-up minutes"
        const val F_CATCH_UP = "Catch-up minutes"
        const val F_AI_SHARE = "AI phrase share"
    }
}

/**
 * Result of [SettingsForm.save]: the config to write, the form to show afterwards (invalid
 * number fields reset to the kept old value), and the invalid number fields.
 */
data class SaveOutcome(
    val config: Config,
    val form: SettingsForm,
    val invalidFields: List<String>,
) {
    /** Show the "Invalid number" popup instead of the "Saved" toast. */
    val showInvalidNumberPopup: Boolean get() = invalidFields.isNotEmpty()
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

    /** Voices read from the TTS engine for the voice pulldown; null if not read (yet). */
    var installedVoices by mutableStateOf<List<VoiceInfo>?>(null)
    var voicesRead by mutableStateOf(false)

    /** True while the "Invalid number" popup is shown. Kept here so it survives a rotation. */
    var invalidNumberPopup by mutableStateOf(false)

    init {
        fill(original)
    }

    fun reload() {
        original = ConfigStore.current(getApplication())
        fill(original)
    }

    /** Discard on the unsaved-changes bar: drop the edits and reload the saved config. */
    fun discard() = reload()

    /** "Clear saved voice": an unsaved edit; Save writes voice_name = "", Discard restores it. */
    fun clearVoiceName() = setForm(form().withVoiceCleared())

    /**
     * Apply a save: the written config becomes the new baseline, the form shows [outcome]'s
     * form (invalid number fields back to the kept value), and the popup opens if needed.
     * The API key field is not touched.
     */
    fun saved(outcome: SaveOutcome) {
        original = outcome.config
        setForm(outcome.form)
        if (outcome.showInvalidNumberPopup) invalidNumberPopup = true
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

    private fun setForm(f: SettingsForm) {
        if (times.toList() != f.times) {
            times.clear()
            times.addAll(f.times)
        }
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
    }

    private fun fill(c: Config) {
        setForm(SettingsForm.of(c))
        apiKeyInput = ""
        hasKey = SecretStore.anthropicKey(getApplication()) != null
    }
}
