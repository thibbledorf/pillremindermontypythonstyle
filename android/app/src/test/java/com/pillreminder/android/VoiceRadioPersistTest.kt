package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.ui.SettingsForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * Bug (Duck 2026-12-15 19:59/20:01): the first accent/gender change stuck, later ones did not.
 * Each step saves the way SettingsScreen.save() does, then "reopens" Settings by building a
 * new form from config.json, both through ConfigStore (same process) and by parsing the file
 * (new process, no cache).
 */
class VoiceRadioPersistTest {
    @get:Rule val tmp = TemporaryFolder()

    /** SettingsScreen.save(): base = file on disk, saved = the form's baseline. */
    private fun save(dir: File, form: SettingsForm, baseline: Config): Config {
        val out = form.save(ConfigStore.currentIn(dir), baseline)
        ConfigStore.saveIn(dir, out.config)
        assertFalse("bar gone after save", SettingsForm.isDirty(out.form, out.config))
        return out.config
    }

    /** Reopening Settings: a new SettingsViewModel fills the form from config.json. */
    private fun reopen(dir: File): SettingsForm {
        val viaStore = SettingsForm.of(ConfigStore.currentIn(dir))
        val viaFile = SettingsForm.of(Config.fromJson(File(dir, ConfigStore.FILE_NAME).readText()))
        assertEquals(viaFile, viaStore)
        return viaStore
    }

    @Test
    fun radioChangesStickAcrossSavesAndReopens() {
        val dir = tmp.newFolder()
        ConfigStore.saveIn(dir, Config(location = "New York, NY", voiceGender = "male", voiceAccent = "british"))

        // First change: male -> female.
        var baseline = ConfigStore.currentIn(dir)
        var form = reopen(dir)
        baseline = save(dir, form.copy(gender = "female"), baseline)
        form = reopen(dir)
        assertEquals("female", form.gender)
        assertEquals("british", form.accent)

        // Second change after reopening: accent british -> american, gender female -> male.
        baseline = save(dir, form.copy(accent = "american", gender = "male"), baseline)
        form = reopen(dir)
        assertEquals("male", form.gender)
        assertEquals("american", form.accent)

        // Third change in the same session (no reopen): the saved config is the baseline.
        baseline = save(dir, form.copy(accent = "irish"), baseline)
        form = reopen(dir)
        assertEquals("irish", form.accent)
        assertEquals("male", form.gender)
        assertEquals("New York, NY", ConfigStore.currentIn(dir).location)
        assertEquals(baseline, ConfigStore.currentIn(dir))
    }
}
