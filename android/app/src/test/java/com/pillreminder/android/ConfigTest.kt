package com.pillreminder.android

import com.pillreminder.android.config.Config
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigTest {
    private val macConfig = """
        {
          "ai_phrase_share" : 0.25,
          "api_port" : 5055,
          "cache_max" : 150,
          "catch_up_minutes" : 120,
          "give_up_minutes" : 45,
          "location" : "New York, NY",
          "malady" : "Essential tremor",
          "min_volume" : 70,
          "news_and_weather" : false,
          "ollama_model" : "gemma3:12b",
          "ollama_url" : "http://10.0.0.5:11434",
          "phrase_source" : "ollama",
          "pill_times" : ["08:30", "20:00"],
          "repeat_seconds" : 90,
          "speech_rate" : 160,
          "voice_accent" : "irish",
          "voice_ack" : false,
          "voice_gender" : "female",
          "voice_name" : ""
        }
    """.trimIndent()

    @Test
    fun defaultsMatchReference() {
        val d = Config()
        assertEquals(listOf("07:00", "13:00", "17:00", "21:00"), d.pillTimes)
        assertEquals("", d.malady)
        assertEquals("male", d.voiceGender)
        assertEquals("british", d.voiceAccent)
        assertEquals(175, d.speechRate)
        assertEquals(60, d.repeatSeconds)
        assertEquals(90, d.giveUpMinutes)
        assertEquals(180, d.catchUpMinutes)
        assertEquals(0.6, d.aiPhraseShare, 0.0)
        assertEquals("claude", d.phraseSource)
    }

    @Test
    fun androidFirstRunHasNetworkSourcesOff() {
        assertEquals("off", Config.androidFirstRun().phraseSource)
    }

    @Test
    fun loadsMacConfig() {
        val c = Config.fromJson(macConfig)
        assertEquals(listOf("08:30", "20:00"), c.pillTimes)
        assertEquals("Essential tremor", c.malady)
        assertEquals("irish", c.voiceAccent)
        assertEquals("female", c.voiceGender)
        assertEquals(160, c.speechRate)
        assertEquals(45, c.giveUpMinutes)
        assertEquals(120, c.catchUpMinutes)
        assertEquals(0.25, c.aiPhraseShare, 1e-9)
        assertEquals("ollama", c.phraseSource)
        assertFalse(c.voiceAck)
        assertTrue(c.extras.isEmpty())
    }

    @Test
    fun loadsWindowsAndPrototypeConfigWithDefaults() {
        val c = Config.fromJson(
            """{"pill_times":["07:00","13:00","17:00","21:00"],"malady":"Parkinson's","voice_gender":"male","voice_accent":"british","location":""}"""
        )
        // D3: an existing file keeps its malady; only the default for new installs changed.
        assertEquals(Config(malady = "Parkinson's"), c)
        assertEquals("", Config.fromJson("""{"pill_times":["07:00"]}""").malady)
    }

    @Test
    fun roundTripKeepsAllKeysAndUnknownKeys() {
        val input = JSONObject(macConfig).put("future_key", "keep me").put("another", 42).toString()
        val c = Config.fromJson(input)
        assertEquals("keep me", c.extras["future_key"])

        val out = JSONObject(c.toJson())
        for (k in Config.KNOWN_KEYS) assertTrue("missing $k", out.has(k))
        assertEquals("keep me", out.getString("future_key"))
        assertEquals(42, out.getInt("another"))

        val again = Config.fromJson(c.toJson())
        assertEquals(c.copy(extras = emptyMap()), again.copy(extras = emptyMap()))
        assertEquals(c.extras.keys, again.extras.keys)
    }

    @Test
    fun outputKeysAreSorted() {
        val text = Config().toJson()
        val keys = Regex("^  \"([a-z_]+)\" :", RegexOption.MULTILINE).findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(keys.sorted(), keys)
        assertEquals(Config.KNOWN_KEYS.size, keys.size)
    }

    @Test
    fun wrongTypesFallBackPerKey() {
        val c = Config.fromJson("""{"speech_rate":"fast","pill_times":"07:00","voice_ack":"yes","give_up_minutes":30.5,"malady":"Lupus"}""")
        assertEquals(175, c.speechRate)
        assertEquals(Config().pillTimes, c.pillTimes)
        assertTrue(c.voiceAck)
        assertEquals(90, c.giveUpMinutes)
        assertEquals("Lupus", c.malady)
    }

    @Test
    fun parsedTimesValidatesAndSorts() {
        val c = Config(pillTimes = listOf("21:00", "7:5", "25:00", "abc", "13:00", "07:05"))
        assertEquals(listOf("07:05", "13:00", "21:00"), c.parsedTimes.map { it.label })
    }
}
