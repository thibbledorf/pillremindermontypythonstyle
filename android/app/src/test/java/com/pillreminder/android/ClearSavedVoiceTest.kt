package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.speech.VoiceInfo
import com.pillreminder.android.speech.VoiceList
import com.pillreminder.android.ui.SettingsForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

/** "Clear saved voice" button (Duck 2026-12-15 21:39): when it is shown, and what pressing it does. */
class ClearSavedVoiceTest {
    @get:Rule val tmp = TemporaryFolder()

    private val saved = Config(location = "New York, NY", voiceName = "en-gb-x-rjs-local")
    private val usLocal = VoiceInfo("en-us-x-iol-local", "English (United States)", networkOnly = false, installed = true)
    private val auMissing = VoiceInfo("en-au-x-aua-local", "English (Australia)", networkOnly = false, installed = false)

    @Test
    fun labelIsExact() {
        assertEquals("Clear saved voice", VoiceList.CLEAR_SAVED_VOICE)
    }

    @Test
    fun shownWhenVoiceSavedAndListUnreadable() {
        val name = saved.voiceName
        assertTrue(VoiceList.showClearSavedVoice(true, null, name, name))
        assertTrue(VoiceList.showClearSavedVoice(true, emptyList(), name, name))
        // A list with no installed voice also hides the pulldown.
        assertTrue(VoiceList.showClearSavedVoice(true, listOf(auMissing), name, name))
    }

    @Test
    fun hiddenWhenListReadable() {
        val name = saved.voiceName
        assertFalse(VoiceList.showClearSavedVoice(true, listOf(usLocal), name, name))
    }

    @Test
    fun hiddenWhenNoVoiceSaved() {
        assertFalse(VoiceList.showClearSavedVoice(true, null, "", ""))
        assertFalse(VoiceList.showClearSavedVoice(true, null, "   ", ""))
        // An unsaved form value alone does not count as saved.
        assertFalse(VoiceList.showClearSavedVoice(true, null, "", "en-gb-x-rjs-local"))
    }

    @Test
    fun hiddenWhileListStillLoading() {
        val name = saved.voiceName
        assertFalse(VoiceList.showClearSavedVoice(false, null, name, name))
    }

    @Test
    fun hiddenAfterClearing() {
        val cleared = SettingsForm.of(saved).withVoiceCleared()
        assertFalse(VoiceList.showClearSavedVoice(true, null, saved.voiceName, cleared.voiceName))
    }

    @Test
    fun clearingEmptiesFieldAndMarksDirty() {
        val clean = SettingsForm.of(saved)
        assertFalse(SettingsForm.isDirty(clean, saved))
        val cleared = clean.withVoiceCleared()
        assertEquals("", cleared.voiceName)
        assertEquals(clean.copy(voiceName = ""), cleared)
        assertTrue(SettingsForm.isDirty(cleared, saved))
    }

    @Test
    fun discardRestoresSavedVoice() {
        val cleared = SettingsForm.of(saved).withVoiceCleared()
        assertTrue(SettingsForm.isDirty(cleared, saved))
        // Discard refills the form from the saved config (SettingsViewModel.discard -> reload).
        val discarded = SettingsForm.of(saved)
        assertEquals("en-gb-x-rjs-local", discarded.voiceName)
        assertFalse(SettingsForm.isDirty(discarded, saved))
    }

    @Test
    fun savePersistsEmptyVoiceName() {
        val dir = tmp.newFolder()
        ConfigStore.saveIn(dir, saved)
        val baseline = ConfigStore.currentIn(dir)
        val cleared = SettingsForm.of(baseline).withVoiceCleared()
        val out = cleared.save(ConfigStore.currentIn(dir), baseline)
        ConfigStore.saveIn(dir, out.config)
        assertFalse(SettingsForm.isDirty(out.form, out.config))
        val reopened = ConfigStore.currentIn(dir)
        assertEquals("", reopened.voiceName)
        assertEquals("New York, NY", reopened.location)
        // Accent and gender are kept; they apply again now voice_name is empty.
        assertEquals(saved.voiceAccent, reopened.voiceAccent)
        assertEquals(saved.voiceGender, reopened.voiceGender)
        // Nothing left to clear after the save.
        assertFalse(VoiceList.showClearSavedVoice(true, null, reopened.voiceName, out.form.voiceName))
    }
}
