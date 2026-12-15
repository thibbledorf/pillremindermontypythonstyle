package com.pillreminder.android

import com.pillreminder.android.phrases.PhraseGenerator
import com.pillreminder.android.phrases.Phrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PhrasesTest {
    private val p = "The Black Knight NEVER surrenders! And neither shall YOU surrender to {condition}!"

    @Test
    fun personalizeSubstitutesConditionToken() {
        // D3 / X-02: the token is separate from the value, so an empty value works.
        assertTrue(Phrases.personalize(p, "MS").endsWith("surrender to MS!"))
        assertTrue(Phrases.personalize(p, "  MS ").endsWith("surrender to MS!"))
        assertTrue(Phrases.personalize(p, "").endsWith("surrender to your condition!"))
        assertTrue(Phrases.personalize(p, "  ").endsWith("surrender to your condition!"))
        // Existing configs that already hold a value keep it.
        assertTrue(Phrases.personalize(p, "Parkinson's").endsWith("surrender to Parkinson's!"))
        // A phrase without the token is left alone.
        assertEquals("No token here!", Phrases.personalize("No token here!", ""))
    }

    @Test
    fun bundledPhrasesUseTheTokenNotALiteralCondition() {
        assertEquals("", Phrases.DEFAULT_MALADY)
        val all = Phrases.reminders + Phrases.acknowledgments
        assertTrue(all.none { it.contains("Parkinson", ignoreCase = true) })
        assertEquals(2, Phrases.reminders.count { it.contains(Phrases.CONDITION_TOKEN) })
    }

    @Test
    fun bundledListsArePorted() {
        assertEquals(37, Phrases.reminders.size)
        assertEquals(6, Phrases.acknowledgments.size)
    }

    @Test
    fun cleanStripsModelNoise() {
        val r = PhraseGenerator.clean("<think>hmm</think>Here's your reminder: \"*Ni!* Take your pills, brave knight, or face the shrubbery!\"")
        assertEquals(
            PhraseGenerator.Result.Ok("Ni! Take your pills, brave knight, or face the shrubbery!"),
            r,
        )
        assertTrue(PhraseGenerator.clean("too short") is PhraseGenerator.Result.Err)
    }

    @Test
    fun promptMatchesReference() {
        val prompt = PhraseGenerator.buildPrompt("MS", listOf("one"))
        assertTrue(prompt.startsWith("Write ONE short, funny Monty Python-style pill reminder (2-4 sentences)"))
        assertTrue(prompt.contains("The recipient has MS and must take medication on time. "))
        assertTrue(prompt.endsWith("Do not repeat the jokes or openings used in these recent ones:\n- one"))
    }

    @Test
    fun emptyMaladySendsNoConditionSentence() {
        assertFalse(PhraseGenerator.buildPrompt("", listOf("one")).contains("The recipient has"))
    }
}
