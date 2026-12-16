package com.pillreminder.android.speech

import android.content.Context
import android.speech.tts.TextToSpeech
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.coroutines.resume

/**
 * One voice as reported by the TextToSpeech engine, reduced to plain values so the list
 * rules in [VoiceList] run in JVM unit tests.
 */
data class VoiceInfo(
    val name: String,
    val localeName: String,
    val networkOnly: Boolean,
    val installed: Boolean,
)

/** One entry in the Settings voice pulldown. [value] is what is saved as voice_name. */
data class VoiceOption(val value: String, val label: String)

/**
 * Rules for the Settings voice pulldown (Duck 2026-12-15). Pure, so they are unit-tested.
 * The first option is always "use accent and gender" (voice_name = ""). A saved voice_name
 * that is not installed on this phone is still listed, so choosing it keeps it.
 */
object VoiceList {
    const val USE_ACCENT_AND_GENDER = "Use accent and gender"
    const val NETWORK_SUFFIX = " (network)"
    const val NOT_INSTALLED_SUFFIX = " (not installed on this phone)"

    /** Button label (Duck 2026-12-15 21:39). */
    const val CLEAR_SAVED_VOICE = "Clear saved voice"

    /**
     * Show the "Clear saved voice" button (Duck 2026-12-15 21:39): only when the saved config
     * has a voice_name, the voice list has finished loading but could not be read (so the
     * pulldown is hidden), and the form's voice_name is not already cleared.
     * [voicesRead] is false while the list is still loading.
     */
    fun showClearSavedVoice(
        voicesRead: Boolean,
        voices: List<VoiceInfo>?,
        savedName: String,
        formName: String,
    ): Boolean =
        voicesRead &&
            savedName.isNotBlank() &&
            formName.isNotBlank() &&
            build(voices, savedName) == null

    /**
     * Pulldown options, or null when no installed voice could be read: the Settings screen
     * then shows only the accent and gender radio buttons, as before.
     */
    fun build(voices: List<VoiceInfo>?, savedName: String): List<VoiceOption>? {
        val installed = voices.orEmpty()
            .filter { it.installed && it.name.isNotBlank() }
            .distinctBy { it.name.lowercase(Locale.ROOT) }
            .sortedWith(
                compareBy<VoiceInfo> { it.localeName.lowercase(Locale.ROOT) }
                    .thenBy { it.networkOnly }
                    .thenBy { it.name.lowercase(Locale.ROOT) },
            )
        if (installed.isEmpty()) return null
        val out = ArrayList<VoiceOption>(installed.size + 2)
        out.add(VoiceOption("", USE_ACCENT_AND_GENDER))
        val saved = savedName.trim()
        if (saved.isNotEmpty() && installed.none { it.name.equals(saved, ignoreCase = true) }) {
            out.add(VoiceOption(saved, saved + NOT_INSTALLED_SUFFIX))
        }
        for (v in installed) out.add(VoiceOption(v.name, label(v)))
        return out
    }

    /**
     * The option shown as selected for the form's voice_name. Matching ignores case, as
     * [VoicePicker.pick] does when it speaks.
     */
    fun selected(options: List<VoiceOption>, voiceName: String): VoiceOption {
        val v = voiceName.trim()
        if (v.isEmpty()) return options.first()
        return options.firstOrNull { it.value.equals(v, ignoreCase = true) }
            ?: VoiceOption(v, v + NOT_INSTALLED_SUFFIX)
    }

    /** "English (United Kingdom) · rjs-local", with " (network)" for network-only voices. */
    fun label(v: VoiceInfo): String {
        val id = shortId(v.name)
        val base = if (v.localeName.isBlank()) v.name else "${v.localeName} · $id"
        return if (v.networkOnly) base + NETWORK_SUFFIX else base
    }

    /**
     * The voice name without its leading locale tag, e.g. "en-gb-x-rjs-local" → "rjs-local",
     * "en-GB-SMTf00" → "SMTf00". The full name if nothing is left.
     */
    fun shortId(name: String): String {
        val m = LOCALE_PREFIX.find(name) ?: return name
        val rest = name.substring(m.range.last + 1)
        return rest.ifBlank { name }
    }

    private val LOCALE_PREFIX = Regex("^[a-zA-Z]{2,3}[-_][a-zA-Z]{2,4}[-_](x[-_])?")
}

/**
 * Reads the installed voices with a short-lived [TextToSpeech] instance of its own (not the
 * one in [SpeechService]) and shuts it down afterwards. Returns null if the engine does not
 * start in time or the list cannot be read.
 */
object VoiceCatalog {
    private const val TAG = "VoiceCatalog"
    private const val INIT_TIMEOUT_MS = 8_000L

    suspend fun load(context: Context): List<VoiceInfo>? {
        val app = context.applicationContext
        var tts: TextToSpeech? = null
        return try {
            withTimeoutOrNull(INIT_TIMEOUT_MS) {
                suspendCancellableCoroutine { cont ->
                    tts = TextToSpeech(app) { status ->
                        val engine = tts
                        val result = if (status == TextToSpeech.SUCCESS && engine != null) read(engine) else null
                        if (cont.isActive) cont.resume(result)
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Voice list unavailable: ${e.message}")
            null
        } finally {
            try { tts?.shutdown() } catch (_: Exception) {}
        }
    }

    private fun read(engine: TextToSpeech): List<VoiceInfo>? =
        try {
            engine.voices?.map { v ->
                VoiceInfo(
                    name = v.name,
                    localeName = v.locale?.displayName.orEmpty(),
                    networkOnly = v.isNetworkConnectionRequired,
                    installed = !v.features.orEmpty().contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED),
                )
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not read voices: ${e.message}")
            null
        }
}
