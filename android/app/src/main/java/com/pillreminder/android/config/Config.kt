package com.pillreminder.android.config

import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/**
 * User settings. Same snake_case keys, defaults and lenient decoding as the macOS
 * `Config.swift` (the most complete reference): a missing key or a value of the wrong
 * type falls back to the default for that key only. Unknown keys are kept in [extras]
 * and written back unchanged, so a file can travel between macOS, Windows and Android.
 */
data class Config(
    val pillTimes: List<String> = listOf("07:00", "13:00", "17:00", "21:00"),
    val malady: String = "",                    // set by the user; empty is spoken as "your condition" (D3)
    val voiceGender: String = "male",           // male | female
    val voiceAccent: String = "british",        // british | american | australian | irish
    val voiceName: String = "",                 // exact voice name; overrides gender/accent
    val speechRate: Int = 175,                  // words per minute (macOS `say` scale)
    val location: String = "",                  // news/weather location (not used on Android yet)
    val voiceAck: Boolean = true,               // listen for "yes" (not implemented on Android yet)
    val newsAndWeather: Boolean = true,         // briefing after ack (not implemented on Android yet)
    val minVolume: Int = 50,                    // raise alarm volume to at least this % (0 = leave alone)
    val repeatSeconds: Int = 60,                // nag interval while unacknowledged
    val giveUpMinutes: Int = 90,                // stop nagging after this long unacknowledged
    val catchUpMinutes: Int = 180,              // fire a missed reminder if found within this window
    val earlyAckWindowMinutes: Int = 120,       // "I took them" allowed this long before a dose (D8; 0 = off, max 720)
    val aiPhraseShare: Double = 0.6,            // chance a reminder uses an AI-generated phrase
    val cacheMax: Int = 200,
    val apiPort: Int = 5055,                    // macOS local API port (unused on Android, preserved)
    val phraseSource: String = "claude",        // claude | ollama | off
    val ollamaUrl: String = "http://127.0.0.1:11434",
    val ollamaModel: String = "gemma3:12b",
    val extras: Map<String, Any?> = emptyMap(),
) {
    data class DoseTime(val label: String, val hour: Int, val minute: Int)

    /** [earlyAckWindowMinutes] clamped to 0..720 (plan §4.3). 0 means early ack is off. */
    val earlyAckWindow: Int
        get() = earlyAckWindowMinutes.coerceIn(0, MAX_EARLY_ACK_WINDOW)

    /** Valid (hour, minute) pairs, sorted. Same rules as `Config.parsedTimes` in Swift. */
    val parsedTimes: List<DoseTime>
        get() = pillTimes.mapNotNull { parseTime(it) }
            .distinctBy { it.label }
            .sortedWith(compareBy({ it.hour }, { it.minute }))

    fun toJson(): String {
        val values = sortedMapOf<String, Any?>()
        values.putAll(extras)
        values[K_PILL_TIMES] = JSONArray(pillTimes)
        values[K_MALADY] = malady
        values[K_VOICE_GENDER] = voiceGender
        values[K_VOICE_ACCENT] = voiceAccent
        values[K_VOICE_NAME] = voiceName
        values[K_SPEECH_RATE] = speechRate
        values[K_LOCATION] = location
        values[K_VOICE_ACK] = voiceAck
        values[K_NEWS_AND_WEATHER] = newsAndWeather
        values[K_MIN_VOLUME] = minVolume
        values[K_REPEAT_SECONDS] = repeatSeconds
        values[K_GIVE_UP_MINUTES] = giveUpMinutes
        values[K_CATCH_UP_MINUTES] = catchUpMinutes
        values[K_EARLY_ACK_WINDOW_MINUTES] = earlyAckWindowMinutes
        values[K_AI_PHRASE_SHARE] = aiPhraseShare
        values[K_CACHE_MAX] = cacheMax
        values[K_API_PORT] = apiPort
        values[K_PHRASE_SOURCE] = phraseSource
        values[K_OLLAMA_URL] = ollamaUrl
        values[K_OLLAMA_MODEL] = ollamaModel
        return PrettyJson.writeObject(values) + "\n"
    }

    companion object {
        const val K_PILL_TIMES = "pill_times"
        const val K_MALADY = "malady"
        const val K_VOICE_GENDER = "voice_gender"
        const val K_VOICE_ACCENT = "voice_accent"
        const val K_VOICE_NAME = "voice_name"
        const val K_SPEECH_RATE = "speech_rate"
        const val K_LOCATION = "location"
        const val K_VOICE_ACK = "voice_ack"
        const val K_NEWS_AND_WEATHER = "news_and_weather"
        const val K_MIN_VOLUME = "min_volume"
        const val K_REPEAT_SECONDS = "repeat_seconds"
        const val K_GIVE_UP_MINUTES = "give_up_minutes"
        const val K_CATCH_UP_MINUTES = "catch_up_minutes"
        const val K_EARLY_ACK_WINDOW_MINUTES = "early_ack_window_minutes"
        const val MAX_EARLY_ACK_WINDOW = 720
        const val K_AI_PHRASE_SHARE = "ai_phrase_share"
        const val K_CACHE_MAX = "cache_max"
        const val K_API_PORT = "api_port"
        const val K_PHRASE_SOURCE = "phrase_source"
        const val K_OLLAMA_URL = "ollama_url"
        const val K_OLLAMA_MODEL = "ollama_model"

        val KNOWN_KEYS = setOf(
            K_PILL_TIMES, K_MALADY, K_VOICE_GENDER, K_VOICE_ACCENT, K_VOICE_NAME, K_SPEECH_RATE,
            K_LOCATION, K_VOICE_ACK, K_NEWS_AND_WEATHER, K_MIN_VOLUME, K_REPEAT_SECONDS,
            K_GIVE_UP_MINUTES, K_CATCH_UP_MINUTES, K_EARLY_ACK_WINDOW_MINUTES, K_AI_PHRASE_SHARE, K_CACHE_MAX, K_API_PORT,
            K_PHRASE_SOURCE, K_OLLAMA_URL, K_OLLAMA_MODEL,
        )

        val PHRASE_SOURCES = listOf("off", "claude", "ollama")
        val VOICE_ACCENTS = listOf("british", "american", "australian", "irish")
        val VOICE_GENDERS = listOf("male", "female")

        /**
         * The file Android writes on first run. Identical to the reference defaults except
         * `phrase_source`, which is "off" so the app makes no network calls until the user
         * opts in. A file that simply lacks the key still means "claude", as on macOS.
         */
        fun androidFirstRun(): Config = Config(phraseSource = "off")

        fun parseTime(s: String): DoseTime? {
            val p = s.split(":")
            if (p.size != 2) return null
            val h = p[0].trim().toIntOrNull() ?: return null
            val m = p[1].trim().toIntOrNull() ?: return null
            if (h !in 0..23 || m !in 0..59) return null
            return DoseTime(String.format(Locale.US, "%02d:%02d", h, m), h, m)
        }

        /** Throws [org.json.JSONException] if the text is not a JSON object. */
        fun fromJson(text: String): Config {
            val o = JSONObject(text)
            val d = Config()
            val extras = linkedMapOf<String, Any?>()
            val it = o.keys()
            while (it.hasNext()) {
                val k = it.next()
                if (k !in KNOWN_KEYS) extras[k] = o.opt(k)
            }
            return Config(
                pillTimes = stringList(o, K_PILL_TIMES) ?: d.pillTimes,
                malady = str(o, K_MALADY) ?: d.malady,
                voiceGender = str(o, K_VOICE_GENDER) ?: d.voiceGender,
                voiceAccent = str(o, K_VOICE_ACCENT) ?: d.voiceAccent,
                voiceName = str(o, K_VOICE_NAME) ?: d.voiceName,
                speechRate = int(o, K_SPEECH_RATE) ?: d.speechRate,
                location = str(o, K_LOCATION) ?: d.location,
                voiceAck = bool(o, K_VOICE_ACK) ?: d.voiceAck,
                newsAndWeather = bool(o, K_NEWS_AND_WEATHER) ?: d.newsAndWeather,
                minVolume = int(o, K_MIN_VOLUME) ?: d.minVolume,
                repeatSeconds = int(o, K_REPEAT_SECONDS) ?: d.repeatSeconds,
                giveUpMinutes = int(o, K_GIVE_UP_MINUTES) ?: d.giveUpMinutes,
                catchUpMinutes = int(o, K_CATCH_UP_MINUTES) ?: d.catchUpMinutes,
                earlyAckWindowMinutes = int(o, K_EARLY_ACK_WINDOW_MINUTES) ?: d.earlyAckWindowMinutes,
                aiPhraseShare = dbl(o, K_AI_PHRASE_SHARE) ?: d.aiPhraseShare,
                cacheMax = int(o, K_CACHE_MAX) ?: d.cacheMax,
                apiPort = int(o, K_API_PORT) ?: d.apiPort,
                phraseSource = str(o, K_PHRASE_SOURCE) ?: d.phraseSource,
                ollamaUrl = str(o, K_OLLAMA_URL) ?: d.ollamaUrl,
                ollamaModel = str(o, K_OLLAMA_MODEL) ?: d.ollamaModel,
                extras = extras,
            )
        }

        // Swift's `try? decodeIfPresent` rejects a wrong type; mirror that per key.
        private fun str(o: JSONObject, k: String): String? = o.opt(k) as? String

        private fun bool(o: JSONObject, k: String): Boolean? = o.opt(k) as? Boolean

        private fun int(o: JSONObject, k: String): Int? {
            val n = o.opt(k) as? Number ?: return null
            val d = n.toDouble()
            return if (d == Math.floor(d) && !d.isInfinite()) n.toInt() else null
        }

        private fun dbl(o: JSONObject, k: String): Double? = (o.opt(k) as? Number)?.toDouble()

        private fun stringList(o: JSONObject, k: String): List<String>? {
            val a = o.opt(k) as? JSONArray ?: return null
            val out = ArrayList<String>(a.length())
            for (i in 0 until a.length()) {
                out.add(a.opt(i) as? String ?: return null)
            }
            return out
        }
    }
}

/** Pretty printer with sorted keys and 2-space indent, matching the macOS encoder output. */
object PrettyJson {
    fun writeObject(values: Map<String, Any?>): String {
        val sb = StringBuilder()
        writeMap(sb, values.toSortedMap(), 0)
        return sb.toString()
    }

    private fun writeValue(sb: StringBuilder, v: Any?, indent: Int) {
        when (v) {
            null, JSONObject.NULL -> sb.append("null")
            is String -> sb.append(JSONObject.quote(v))
            is Boolean -> sb.append(v.toString())
            is Int, is Long -> sb.append(v.toString())
            is Number -> sb.append(JSONObject.numberToString(v))
            is JSONObject -> {
                val m = sortedMapOf<String, Any?>()
                val it = v.keys()
                while (it.hasNext()) {
                    val k = it.next()
                    m[k] = v.opt(k)
                }
                writeMap(sb, m, indent)
            }
            is JSONArray -> {
                val items = (0 until v.length()).map { v.opt(it) }
                writeList(sb, items, indent)
            }
            is Map<*, *> -> writeMap(sb, v.entries.associate { it.key.toString() to it.value }.toSortedMap(), indent)
            is Collection<*> -> writeList(sb, v.toList(), indent)
            else -> sb.append(JSONObject.quote(v.toString()))
        }
    }

    private fun writeMap(sb: StringBuilder, m: Map<String, Any?>, indent: Int) {
        if (m.isEmpty()) { sb.append("{}"); return }
        sb.append("{\n")
        val pad = "  ".repeat(indent + 1)
        m.entries.forEachIndexed { i, (k, v) ->
            sb.append(pad).append(JSONObject.quote(k)).append(" : ")
            writeValue(sb, v, indent + 1)
            if (i < m.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ".repeat(indent)).append("}")
    }

    private fun writeList(sb: StringBuilder, items: List<Any?>, indent: Int) {
        if (items.isEmpty()) { sb.append("[]"); return }
        sb.append("[\n")
        val pad = "  ".repeat(indent + 1)
        items.forEachIndexed { i, v ->
            sb.append(pad)
            writeValue(sb, v, indent + 1)
            if (i < items.size - 1) sb.append(",")
            sb.append("\n")
        }
        sb.append("  ".repeat(indent)).append("]")
    }
}
