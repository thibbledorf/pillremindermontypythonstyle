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

    // --- "Invalid number" popup on Save (Duck 2026-12-15) ---

    @Test
    fun popupTextIsExact() {
        assertEquals("Invalid number", SettingsForm.INVALID_NUMBER_MESSAGE)
        assertEquals("OK", SettingsForm.INVALID_NUMBER_OK)
        assertEquals("Saved", SettingsForm.SAVED_TOAST)
    }

    @Test
    fun eachInvalidNumberShowsPopupAndResetsOnlyThatField() {
        val cases = listOf(
            clean.copy(speechRate = "fast") to { f: SettingsForm -> f.speechRate },
            clean.copy(speechRate = "79") to { f: SettingsForm -> f.speechRate },
            clean.copy(minVolume = "101") to { f: SettingsForm -> f.minVolume },
            clean.copy(repeatSeconds = "abc") to { f: SettingsForm -> f.repeatSeconds },
            clean.copy(repeatSeconds = "14") to { f: SettingsForm -> f.repeatSeconds },
            clean.copy(giveUp = "") to { f: SettingsForm -> f.giveUp },
            clean.copy(giveUp = "0") to { f: SettingsForm -> f.giveUp },
            clean.copy(catchUp = "99999") to { f: SettingsForm -> f.catchUp },
            clean.copy(catchUp = "-1") to { f: SettingsForm -> f.catchUp },
            clean.copy(aiShare = "2") to { f: SettingsForm -> f.aiShare },
            clean.copy(aiShare = "x") to { f: SettingsForm -> f.aiShare },
        )
        for ((form, field) in cases) {
            // A valid edit elsewhere is still saved.
            val edited = form.copy(malady = "Migraine")
            val out = edited.save(saved, saved)
            assertTrue("expected popup: $form", out.showInvalidNumberPopup)
            assertEquals("one invalid field: $form", 1, out.invalidFields.size)
            assertEquals("field reset to old value: $form", field(clean), field(out.form))
            assertEquals("Migraine", out.form.malady)
            assertEquals("Migraine", out.config.malady)
            assertEquals(saved.copy(malady = "Migraine"), out.config)
        }
    }

    @Test
    fun invalidFieldsKeepOldValueWhileValidNumberEditsAreSaved() {
        val edited = clean.copy(
            repeatSeconds = "abc",
            giveUp = "",
            catchUp = "99999",
            aiShare = "2",
            speechRate = "200",
            minVolume = "55",
            times = clean.times + "17:00",
        )
        val out = edited.save(saved, saved)
        assertTrue(out.showInvalidNumberPopup)
        assertEquals(
            listOf(SettingsForm.F_REPEAT_SECONDS, SettingsForm.F_GIVE_UP, SettingsForm.F_CATCH_UP, SettingsForm.F_AI_SHARE),
            out.invalidFields,
        )
        // config.json keeps the old values for the invalid fields.
        assertEquals(saved.repeatSeconds, out.config.repeatSeconds)
        assertEquals(saved.giveUpMinutes, out.config.giveUpMinutes)
        assertEquals(saved.catchUpMinutes, out.config.catchUpMinutes)
        assertEquals(saved.aiPhraseShare, out.config.aiPhraseShare, 0.0)
        // Valid edits are written.
        assertEquals(200, out.config.speechRate)
        assertEquals(55, out.config.minVolume)
        assertEquals((clean.times + "17:00").sorted(), out.config.pillTimes)
        // The form shows the kept old values and keeps the valid edits as typed.
        assertEquals(clean.repeatSeconds, out.form.repeatSeconds)
        assertEquals(clean.giveUp, out.form.giveUp)
        assertEquals(clean.catchUp, out.form.catchUp)
        assertEquals(clean.aiShare, out.form.aiShare)
        assertEquals("200", out.form.speechRate)
        assertEquals("55", out.form.minVolume)
        // Everything is saved, so the bar goes away.
        assertFalse(SettingsForm.isDirty(out.form, out.config))
    }

    @Test
    fun afterResetWithNoOtherEditsTheBarGoesAway() {
        val edited = clean.copy(repeatSeconds = "abc")
        assertTrue(SettingsForm.isDirty(edited, saved))
        val out = edited.save(saved, saved)
        assertTrue(out.showInvalidNumberPopup)
        assertEquals(clean, out.form)
        assertEquals(saved, out.config)
        assertFalse(SettingsForm.isDirty(out.form, out.config))
    }

    @Test
    fun fallbackComesFromLastSavedConfigNotFileOnDisk() {
        // base (file on disk) supplies keys the form does not show; fallbacks come from saved.
        val base = saved.copy(location = "New York, NY", repeatSeconds = 30)
        val out = clean.copy(repeatSeconds = "abc").save(base, saved)
        assertEquals(saved.repeatSeconds, out.config.repeatSeconds)
        assertEquals("New York, NY", out.config.location)
        assertEquals(saved.repeatSeconds.toString(), out.form.repeatSeconds)
    }

    @Test
    fun allNumbersValidNoPopupAndFormUnchanged() {
        val edited = clean.copy(
            speechRate = " 200 ",
            minVolume = "0",
            repeatSeconds = "15",
            giveUp = "1440",
            catchUp = "0",
            aiShare = "1.0",
            malady = "Migraine",
        )
        val out = edited.save(saved, saved)
        assertFalse(out.showInvalidNumberPopup)
        assertTrue(out.invalidFields.isEmpty())
        assertEquals(edited, out.form)
        assertEquals(200, out.config.speechRate)
        assertEquals(0, out.config.minVolume)
        assertEquals(15, out.config.repeatSeconds)
        assertEquals(1440, out.config.giveUpMinutes)
        assertEquals(0, out.config.catchUpMinutes)
        assertEquals(1.0, out.config.aiPhraseShare, 0.0)
        assertFalse(SettingsForm.isDirty(out.form, out.config))
    }

    @Test
    fun unchangedFormSavesWithoutPopup() {
        val out = clean.save(saved, saved)
        assertFalse(out.showInvalidNumberPopup)
        assertEquals(clean, out.form)
        assertEquals(saved, out.config)
    }
}
