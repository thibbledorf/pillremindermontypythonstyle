package com.pillreminder.android.phrases

import com.pillreminder.android.config.Config
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Generates fresh reminder phrases from the configured source. Port of macOS
 * `PhraseGenerator` / `OllamaService` / `ClaudeService` (same prompt, model and request bodies):
 *   "ollama" — a local or LAN Ollama server
 *   "claude" — the Anthropic Messages API (key from [SecretStore])
 *   "off"    — built-in phrases only
 * Blocking; call from a background thread.
 */
object PhraseGenerator {
    class Failure(val message: String, val fatal: Boolean)

    sealed class Result {
        data class Ok(val text: String) : Result()
        data class Err(val failure: Failure) : Result()
    }

    private const val CLAUDE_ENDPOINT = "https://api.anthropic.com/v1/messages"
    private const val CLAUDE_MODEL = "claude-haiku-4-5"
    private const val ANTHROPIC_VERSION = "2023-06-01"

    @Volatile var lastSource: String = ""
        private set

    fun generate(cfg: Config, apiKey: String?, avoid: List<String>): Result {
        val prompt = buildPrompt(cfg.malady, avoid)
        val raw = when (cfg.phraseSource.lowercase()) {
            "claude" -> claude(prompt, apiKey)
            "off" -> {
                lastSource = "off"
                return Result.Err(Failure("phrase generation is turned off (phrase_source = off)", true))
            }
            // Same as macOS: any other value means Ollama.
            else -> ollama(prompt, cfg.ollamaUrl, cfg.ollamaModel)
        }
        return when (raw) {
            is Result.Ok -> clean(raw.text)
            is Result.Err -> raw
        }
    }

    fun buildPrompt(malady: String, avoid: List<String>): String {
        val condition = if (malady.trim().isEmpty()) "" else "The recipient has $malady and must take medication on time. "
        var prompt = "Write ONE short, funny Monty Python-style pill reminder (2-4 sentences) to be read aloud by a text-to-speech voice. " +
            "Reference a specific Monty Python character, quote, or scene in a fresh, creative way. " +
            "${condition}Be encouraging, silly, and affectionate — never mean. " +
            "No emoji, no stage directions in asterisks. " +
            "Reply with only the reminder text. No quotes, no labels, no explanation."
        if (avoid.isNotEmpty()) {
            prompt += "\n\nDo not repeat the jokes or openings used in these recent ones:\n" +
                avoid.joinToString("\n") { "- $it" }
        }
        return prompt
    }

    /** Strips reasoning blocks, labels, quotes and asterisk actions that local models add. */
    fun clean(raw: String): Result {
        var t = raw
        while (true) {
            val open = t.indexOf("<think>")
            if (open < 0) break
            val close = t.indexOf("</think>", open + 7)
            if (close < 0) break
            t = t.removeRange(open, close + "</think>".length)
        }
        t = t.replace("*", "")
        t = t.replaceFirst(Regex("^(Here('s| is)[^:\\n]*:|Reminder:)\\s*", RegexOption.IGNORE_CASE), "")
        t = t.trim().trim('"', '“', '”').trim()
        if (t.length < 20) return Result.Err(Failure("response too short", false))
        if (t.length > 700) return Result.Err(Failure("response too long (${t.length} chars)", false))
        return Result.Ok(t)
    }

    private fun ollama(prompt: String, baseUrl: String, model: String): Result {
        lastSource = "ollama $model @ $baseUrl"
        val base = baseUrl.trim().trimEnd('/')
        val url = try { URL("$base/api/chat") } catch (e: Exception) {
            return Result.Err(Failure("bad ollama_url '$baseUrl'", true))
        }
        val body = JSONObject()
            .put("model", model)
            .put("stream", false)
            .put("think", false)
            .put("keep_alive", "5m")
            .put("options", JSONObject().put("temperature", 1.0).put("num_predict", 300))
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        // A cold model load can take a while on first call.
        val resp = post(url, body.toString(), emptyMap(), timeoutMs = 180_000)
            ?: return Result.Err(Failure("Ollama not reachable at $base (is it running?)", true))
        if (resp.first != 200) {
            val snippet = resp.second.take(300)
            val fatal = resp.first == 404 || snippet.contains("not found")
            val hint = if (fatal) " — run: ollama pull $model" else ""
            return Result.Err(Failure("Ollama HTTP ${resp.first}: $snippet$hint", fatal))
        }
        return try {
            Result.Ok(JSONObject(resp.second).getJSONObject("message").getString("content"))
        } catch (e: Exception) {
            Result.Err(Failure("unexpected Ollama response shape", false))
        }
    }

    private fun claude(prompt: String, apiKey: String?): Result {
        lastSource = "claude (Android encrypted prefs)"
        if (apiKey.isNullOrBlank()) {
            return Result.Err(Failure("no Anthropic API key set (Settings → Claude API key)", true))
        }
        val body = JSONObject()
            .put("model", CLAUDE_MODEL)
            .put("max_tokens", 300)
            .put("temperature", 1.0)
            .put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
        val headers = mapOf("x-api-key" to apiKey, "anthropic-version" to ANTHROPIC_VERSION)
        val resp = post(URL(CLAUDE_ENDPOINT), body.toString(), headers, timeoutMs = 30_000)
            ?: return Result.Err(Failure("network timeout or no connection", false))
        if (resp.first != 200) {
            return Result.Err(
                Failure("HTTP ${resp.first}: ${resp.second.take(300)}", resp.first == 401 || resp.first == 403)
            )
        }
        return try {
            val content = JSONObject(resp.second).getJSONArray("content")
            var text: String? = null
            for (i in 0 until content.length()) {
                val block = content.getJSONObject(i)
                if (block.optString("type") == "text") { text = block.getString("text"); break }
            }
            text?.let { Result.Ok(it) } ?: Result.Err(Failure("unexpected response shape", false))
        } catch (e: Exception) {
            Result.Err(Failure("unexpected response shape", false))
        }
    }

    /** Returns (status, body) or null on a network failure. */
    private fun post(url: URL, json: String, headers: Map<String, String>, timeoutMs: Int): Pair<Int, String>? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (url.openConnection() as HttpURLConnection).apply {
                requestMethod = "POST"
                connectTimeout = minOf(timeoutMs, 15_000)
                readTimeout = timeoutMs
                doOutput = true
                setRequestProperty("content-type", "application/json")
                for ((k, v) in headers) setRequestProperty(k, v)
            }
            conn.outputStream.use { it.write(json.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            code to text
        } catch (e: IOException) {
            null
        } finally {
            conn?.disconnect()
        }
    }
}
