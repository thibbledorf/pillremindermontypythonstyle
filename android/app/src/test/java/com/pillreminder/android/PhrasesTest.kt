package com.pillreminder.android

import com.pillreminder.android.phrases.PhraseGenerator
import com.pillreminder.android.phrases.Phrases
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhrasesTest {
    private val p = "The Black Knight NEVER surrenders! And neither shall YOU surrender to Parkinson's!"

    @Test
    fun personalizeSubstitutesMalady() {
        assertEquals(p, Phrases.personalize(p, "Parkinson's"))
        assertEquals(p, Phrases.personalize(p, "parkinson's"))
        assertTrue(Phrases.personalize(p, "MS").endsWith("surrender to MS!"))
        assertTrue(Phrases.personalize(p, "  ").endsWith("surrender to your condition!"))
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
        val prompt = PhraseGenerator.buildPrompt("Parkinson's", listOf("one"))
        assertTrue(prompt.startsWith("Write ONE short, funny Monty Python-style pill reminder (2-4 sentences)"))
        assertTrue(prompt.contains("The recipient has Parkinson's and must take medication on time. "))
        assertTrue(prompt.endsWith("Do not repeat the jokes or openings used in these recent ones:\n- one"))
    }
}
