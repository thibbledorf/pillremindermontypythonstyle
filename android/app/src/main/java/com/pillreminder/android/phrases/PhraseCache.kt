package com.pillreminder.android.phrases

import android.content.Context
import android.util.Log
import com.pillreminder.android.config.AtomicFile
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.time.Instant

/**
 * Persistent pool of AI-generated phrases (`generated_phrases.json`). Port of macOS
 * `PhraseCache`: same file format ([{text, created (ISO-8601), timesUsed}]), also accepts
 * the iOS/Windows plain string array, de-duplicates, caps at cache_max (oldest dropped),
 * and gives AI phrases an `ai_phrase_share` of picks, least-used first.
 */
object PhraseCache {
    private const val TAG = "PhraseCache"
    private const val FILE_NAME = "generated_phrases.json"
    private const val STATUS_FILE = "cache_status.json"

    data class Entry(val text: String, val created: String, val timesUsed: Int)

    private val lock = Any()
    @Volatile private var refilling = false
    private val recent = ArrayDeque<String>()      // last spoken phrases, to avoid repeats

    private fun file(context: Context) = File(context.filesDir, FILE_NAME)

    fun entries(context: Context): List<Entry> = synchronized(lock) { loadUnlocked(context) }

    private fun loadUnlocked(context: Context): List<Entry> {
        val f = file(context)
        if (!f.exists()) return emptyList()
        return try {
            val a = JSONArray(f.readText())
            (0 until a.length()).mapNotNull { i ->
                when (val v = a.opt(i)) {
                    is JSONObject -> v.optString("text").takeIf { it.isNotEmpty() }?.let {
                        Entry(it, v.optString("created", Instant.now().toString()), v.optInt("timesUsed", 0))
                    }
                    is String -> Entry(v, Instant.now().toString(), 0)
                    else -> null
                }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun saveUnlocked(context: Context, all: List<Entry>) {
        val a = JSONArray()
        for (e in all) {
            a.put(JSONObject().put("text", e.text).put("created", e.created).put("timesUsed", e.timesUsed))
        }
        AtomicFile.write(file(context), a.toString(2))
    }

    private fun normalize(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** Returns false if it was a duplicate. */
    private fun add(context: Context, text: String, max: Int): Boolean = synchronized(lock) {
        val all = loadUnlocked(context).toMutableList()
        val key = normalize(text)
        val staticKeys = Phrases.reminders.map { normalize(it) }.toSet()
        if (key in staticKeys || all.any { normalize(it.text) == key }) return false
        all.add(Entry(text, Instant.now().toString(), 0))
        while (all.size > maxOf(1, max)) all.removeAt(0)
        saveUnlocked(context, all)
        true
    }

    private fun markUsed(context: Context, text: String) = synchronized(lock) {
        val all = loadUnlocked(context).toMutableList()
        val i = all.indexOfFirst { it.text == text }
        if (i >= 0) {
            all[i] = all[i].copy(timesUsed = all[i].timesUsed + 1)
            saveUnlocked(context, all)
        }
    }

    fun pick(context: Context, cfg: Config): String {
        val generated = entries(context)
        val recentSet = synchronized(recent) { recent.toSet() }
        val phrase: String
        var fromAI = false
        if (generated.isNotEmpty() && Math.random() < cfg.aiPhraseShare) {
            val fresh = generated.filter { it.text !in recentSet }
            val pool = fresh.ifEmpty { generated }
            val minUse = pool.minOf { it.timesUsed }
            phrase = pool.filter { it.timesUsed == minUse }.random().text
            fromAI = true
        } else {
            val pool = Phrases.reminders.filter { it !in recentSet }
            phrase = pool.ifEmpty { Phrases.reminders }.random()
        }
        synchronized(recent) {
            recent.addLast(phrase)
            while (recent.size > 15) recent.removeFirst()
        }
        if (fromAI) markUsed(context, phrase)
        Log.i(TAG, "Phrase picked (${if (fromAI) "AI cache" else "built-in"}; cache size ${generated.size})")
        return Phrases.personalize(phrase, cfg.malady)
    }

    fun statusText(context: Context): String {
        val f = File(context.filesDir, STATUS_FILE)
        val count = entries(context).size
        if (!f.exists()) return "$count AI phrase(s) cached"
        return try {
            val o = JSONObject(f.readText())
            val err = o.optString("lastError", "")
            "$count AI phrase(s) cached" + if (err.isNotEmpty()) " — last error: $err" else ""
        } catch (e: Exception) {
            "$count AI phrase(s) cached"
        }
    }

    private fun updateStatus(context: Context, success: Boolean, error: String?) = synchronized(lock) {
        val f = File(context.filesDir, STATUS_FILE)
        val o = try { if (f.exists()) JSONObject(f.readText()) else JSONObject() } catch (e: Exception) { JSONObject() }
        val now = Instant.now().toString()
        o.put("lastAttempt", now)
        if (success) {
            o.put("lastSuccess", now)
            o.remove("lastError")
            o.put("consecutiveFailures", 0)
            o.put("totalGenerated", o.optInt("totalGenerated", 0) + 1)
        } else {
            o.put("lastError", error ?: "unknown")
            o.put("consecutiveFailures", o.optInt("consecutiveFailures", 0) + 1)
        }
        o.put("keySource", PhraseGenerator.lastSource)
        o.put("count", loadUnlocked(context).size)
        AtomicFile.write(f, o.toString(2))
    }

    /** Generate [count] new phrases on a background thread. Safe to call often; no-op when off. */
    fun refill(context: Context, count: Int, reason: String) {
        val app = context.applicationContext
        val cfg = ConfigStore.current(app)
        if (cfg.phraseSource.equals("off", ignoreCase = true)) return
        synchronized(lock) {
            if (refilling) return
            refilling = true
        }
        Thread({
            try {
                Log.i(TAG, "Phrase cache refill: $count requested ($reason)")
                val key = SecretStore.anthropicKey(app)
                var added = 0
                var attempts = 0
                while (added < count && attempts < count + 3) {
                    attempts++
                    val examples = entries(app).takeLast(5).map { it.text }
                    when (val r = PhraseGenerator.generate(cfg, key, examples)) {
                        is PhraseGenerator.Result.Ok -> {
                            if (add(app, r.text, cfg.cacheMax)) {
                                added++
                                updateStatus(app, true, null)
                            } else {
                                Log.i(TAG, "Phrase cache: duplicate discarded")
                            }
                        }
                        is PhraseGenerator.Result.Err -> {
                            updateStatus(app, false, r.failure.message)
                            Log.e(TAG, "Phrase cache refill failed: ${r.failure.message}")
                            if (r.failure.fatal) return@Thread
                            Thread.sleep(5_000)
                        }
                    }
                }
            } catch (e: Exception) {
                Log.e(TAG, "Phrase cache refill crashed: ${e.message}")
            } finally {
                synchronized(lock) { refilling = false }
            }
        }, "phrase-refill").start()
    }
}
