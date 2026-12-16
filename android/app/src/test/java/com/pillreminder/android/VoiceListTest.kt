package com.pillreminder.android

import com.pillreminder.android.config.Config
import com.pillreminder.android.speech.VoiceInfo
import com.pillreminder.android.speech.VoiceList
import com.pillreminder.android.speech.VoiceOption
import com.pillreminder.android.ui.SettingsForm
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Settings voice pulldown (Duck 2026-12-15): list building, saved voice, fallback, dirty rule. */
class VoiceListTest {
    private val gbLocal = VoiceInfo("en-gb-x-rjs-local", "English (United Kingdom)", networkOnly = false, installed = true)
    private val gbNet = VoiceInfo("en-gb-x-gba-network", "English (United Kingdom)", networkOnly = true, installed = true)
    private val usLocal = VoiceInfo("en-us-x-iol-local", "English (United States)", networkOnly = false, installed = true)
    private val auMissing = VoiceInfo("en-au-x-aua-local", "English (Australia)", networkOnly = false, installed = false)
    private val deLocal = VoiceInfo("de-DE-SMTf00", "Deutsch (Deutschland)", networkOnly = false, installed = true)

    @Test
    fun firstOptionMeansUseAccentAndGender() {
        val opts = VoiceList.build(listOf(usLocal), "")!!
        assertEquals(VoiceOption("", "Use accent and gender"), opts.first())
        assertEquals(opts.first(), VoiceList.selected(opts, ""))
        assertEquals(opts.first(), VoiceList.selected(opts, "   "))
    }

    @Test
    fun onlyInstalledVoicesAreListed() {
        val opts = VoiceList.build(listOf(usLocal, auMissing), "")!!
        assertEquals(listOf("", "en-us-x-iol-local"), opts.map { it.value })
    }

    @Test
    fun sortedByLanguageThenOfflineFirstThenName() {
        val opts = VoiceList.build(listOf(usLocal, gbNet, deLocal, gbLocal), "")!!
        assertEquals(
            listOf("", "de-DE-SMTf00", "en-gb-x-rjs-local", "en-gb-x-gba-network", "en-us-x-iol-local"),
            opts.map { it.value },
        )
    }

    @Test
    fun duplicateNamesAreListedOnce() {
        val opts = VoiceList.build(listOf(usLocal, usLocal.copy(name = "EN-US-X-IOL-LOCAL")), "")!!
        assertEquals(2, opts.size)
    }

    @Test
    fun labelsShowLanguageShortIdAndNetwork() {
        assertEquals("English (United Kingdom) · rjs-local", VoiceList.label(gbLocal))
        assertEquals("English (United Kingdom) · gba-network (network)", VoiceList.label(gbNet))
        assertEquals("Deutsch (Deutschland) · SMTf00", VoiceList.label(deLocal))
        assertEquals("odd", VoiceList.label(VoiceInfo("odd", "", networkOnly = false, installed = true)))
        assertEquals("odd-voice", VoiceList.shortId("odd-voice"))
    }

    @Test
    fun savedInstalledVoiceIsSelected() {
        val opts = VoiceList.build(listOf(gbLocal, usLocal), "en-us-x-iol-local")!!
        assertEquals(3, opts.size)
        assertEquals("en-us-x-iol-local", VoiceList.selected(opts, "en-us-x-iol-local").value)
        // Same case-insensitive match as VoicePicker.pick.
        assertEquals("en-us-x-iol-local", VoiceList.selected(opts, "EN-US-X-IOL-LOCAL").value)
    }

    @Test
    fun savedVoiceNotInstalledIsListedAndSelected() {
        val opts = VoiceList.build(listOf(gbLocal, auMissing), "en-au-x-aua-local")!!
        assertEquals(listOf("", "en-au-x-aua-local", "en-gb-x-rjs-local"), opts.map { it.value })
        val sel = VoiceList.selected(opts, "en-au-x-aua-local")
        assertEquals("en-au-x-aua-local", sel.value)
        assertEquals("en-au-x-aua-local (not installed on this phone)", sel.label)
        // Choosing it keeps the saved value.
        val saved = Config(voiceName = "en-au-x-aua-local")
        val form = SettingsForm.of(saved).copy(voiceName = sel.value)
        assertEquals("en-au-x-aua-local", form.save(saved, saved).config.voiceName)
    }

    @Test
    fun emptyOrUnreadableListFallsBackToRadios() {
        assertNull(VoiceList.build(null, ""))
        assertNull(VoiceList.build(emptyList(), ""))
        assertNull(VoiceList.build(listOf(auMissing), "en-au-x-aua-local"))
    }

    @Test
    fun pulldownChangeIsAnEditAndSaves() {
        val saved = Config(location = "New York, NY")
        val clean = SettingsForm.of(saved)
        val opts = VoiceList.build(listOf(gbLocal, usLocal), saved.voiceName)!!
        val picked = clean.copy(voiceName = opts[1].value)
        assertTrue(SettingsForm.isDirty(picked, saved))
        val out = picked.save(saved, saved)
        assertEquals(opts[1].value, out.config.voiceName)
        // Back to "use accent and gender" writes voice_name = "".
        val back = SettingsForm.of(out.config).copy(voiceName = opts[0].value)
        assertTrue(SettingsForm.isDirty(back, out.config))
        assertEquals("", back.save(out.config, out.config).config.voiceName)
    }

    @Test
    fun configRoundTripKeepsVoiceName() {
        val c = Config(voiceName = "en-gb-x-rjs-local", location = "New York, NY")
        val back = Config.fromJson(c.toJson())
        assertEquals("en-gb-x-rjs-local", back.voiceName)
        assertTrue(c.toJson().contains("\"voice_name\" : \"en-gb-x-rjs-local\""))
        assertEquals(c, back)
    }
}
