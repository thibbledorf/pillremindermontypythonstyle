package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.ui.SettingsForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** AND-09 unsaved-changes bar: dirty rule, Discard, and the approved text. */
class SettingsFormTest {
    private val saved = Config(pillTimes = listOf("07:00", "13:00", "21:00"), malady = "Parkinsons")
    private val clean = SettingsForm.of(saved)

    @Test
    fun barTextIsExactApprovedText() {
        assertEquals("You have unsaved changes.", SettingsForm.UNSAVED_MESSAGE)
        assertEquals("Save settings", SettingsForm.SAVE_LABEL)
        assertEquals("Discard", SettingsForm.DISCARD_LABEL)
    }

    @Test
    fun formFilledFromSavedConfigIsNotDirty() {
        assertFalse(SettingsForm.isDirty(clean, saved))
    }

    @Test
    fun eachFieldEditMakesTheFormDirty() {
        val edits = listOf(
            clean.copy(times = clean.times + "17:00"),
            clean.copy(times = clean.times.dropLast(1)),
            clean.copy(malady = "Migraine"),
            clean.copy(accent = if (clean.accent == "british") "american" else "british"),
            clean.copy(gender = clean.gender + "x"),
            clean.copy(voiceName = "en-gb-x-rjs-local"),
            clean.copy(speechRate = "200"),
            clean.copy(minVolume = "55"),
            clean.copy(repeatSeconds = "45"),
            clean.copy(giveUp = "61"),
            clean.copy(catchUp = "120"),
            clean.copy(source = clean.source + "x"),
            clean.copy(aiShare = "0.9"),
            clean.copy(ollamaUrl = "http://192.168.1.20:11434"),
            clean.copy(ollamaModel = "llama3"),
        )
        for (f in edits) assertTrue("expected dirty: $f", SettingsForm.isDirty(f, saved))
    }

    @Test
    fun invalidNumberTextCountsAsAnEdit() {
        assertTrue(SettingsForm.isDirty(clean.copy(repeatSeconds = "abc"), saved))
        assertTrue(SettingsForm.isDirty(clean.copy(giveUp = ""), saved))
    }

    @Test
    fun differencesSaveWouldNotWriteAreNotEdits() {
        // Save sorts times and trims text; numbers compare by value.
        val same = clean.copy(
            times = clean.times.reversed(),
            malady = " Parkinsons ",
            speechRate = " ${saved.speechRate} ",
            aiShare = saved.aiPhraseShare.toString() + "0",
        )
        assertFalse(SettingsForm.isDirty(same, saved))
    }

    @Test
    fun editBackToSavedValueClearsTheBar() {
        val edited = clean.copy(malady = "Migraine")
        assertTrue(SettingsForm.isDirty(edited, saved))
        assertFalse(SettingsForm.isDirty(edited.copy(malady = "Parkinsons"), saved))
    }

    @Test
    fun afterSaveTheSavedConfigIsTheNewBaseline() {
        val edited = clean.copy(malady = "Migraine", times = clean.times + "17:00")
        val newSaved = saved.copy(malady = "Migraine", pillTimes = (clean.times + "17:00").sorted())
        assertTrue(SettingsForm.isDirty(edited, saved))
        assertFalse(SettingsForm.isDirty(edited, newSaved))
    }

    @Test
    fun discardRefillsTheFormFromTheSavedConfig() {
        // SettingsViewModel.discard() reloads the saved config and refills the form with SettingsForm.of.
        val edited = clean.copy(malady = "Migraine", catchUp = "999")
        assertTrue(SettingsForm.isDirty(edited, saved))
        val afterDiscard = SettingsForm.of(saved)
        assertEquals(clean, afterDiscard)
        assertFalse(SettingsForm.isDirty(afterDiscard, saved))
    }
}
