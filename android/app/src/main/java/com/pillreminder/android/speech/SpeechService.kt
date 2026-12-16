package com.pillreminder.android.speech

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.speech.tts.Voice
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.pillreminder.android.config.Config
import com.pillreminder.android.config.ConfigStore
import com.pillreminder.android.reminder.Notifications
import java.util.Locale

/** Entry point for speaking. Port of macOS `Speaker` / iOS `SpeechSynthesizerService`. */
object Speaker {
    private const val TAG = "Speaker"

    /**
     * Speaks [lines] in order. [replace] cuts off whatever is being said first.
     * Returns false if Android refused to start the speech service (background start limits);
     * the notification is still shown in that case.
     */
    fun speak(context: Context, lines: List<String>, replace: Boolean = true): Boolean {
        val i = Intent(context, SpeechService::class.java)
            .setAction(SpeechService.ACTION_SPEAK)
            .putExtra(SpeechService.EXTRA_LINES, lines.toTypedArray())
            .putExtra(SpeechService.EXTRA_REPLACE, replace)
        return try {
            ContextCompat.startForegroundService(context, i)
            true
        } catch (e: Exception) {
            Log.w(TAG, "Speech service not started: ${e.message}")
            false
        }
    }

    fun stop(context: Context) {
        if (!SpeechService.running) return
        val i = Intent(context, SpeechService::class.java).setAction(SpeechService.ACTION_STOP)
        try {
            ContextCompat.startForegroundService(context, i)
        } catch (e: Exception) {
            Log.w(TAG, "Speech stop not delivered: ${e.message}")
        }
    }
}

/**
 * Short-lived foreground service that owns a [TextToSpeech] instance, speaks a queue of
 * lines on the alarm audio stream, and stops itself when the queue is empty or a hard
 * deadline passes (same "never hang the flow" rule as iOS `armDeadline`).
 */
class SpeechService : Service(), TextToSpeech.OnInitListener {
    companion object {
        const val ACTION_SPEAK = "com.pillreminder.android.SPEAK"
        const val ACTION_STOP = "com.pillreminder.android.STOP_SPEAKING"
        const val EXTRA_LINES = "lines"
        const val EXTRA_REPLACE = "replace"
        private const val TAG = "SpeechService"

        @Volatile var running = false
            private set
    }

    private val handler = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    private var ready = false
    private val pending = ArrayList<String>()
    private var lastUtteranceId: String? = null
    private var utteranceCounter = 0
    private var wakeLock: PowerManager.WakeLock? = null
    private var restoreVolumeTo: Int? = null
    private var raisedVolumeTo: Int? = null
    private var focusRequest: AudioFocusRequest? = null
    private val deadline = Runnable {
        Log.w(TAG, "Speech deadline reached — stopping")
        finish()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        running = true
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PillReminder:speech").apply {
            setReferenceCounted(false)
            acquire(10 * 60 * 1000L)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must be called promptly after startForegroundService on every start.
        try {
            ServiceCompat.startForeground(
                this,
                Notifications.ID_SPEECH,
                Notifications.speechNotification(this),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } catch (e: Exception) {
            Log.w(TAG, "startForeground failed: ${e.message}")
            finish()
            return START_NOT_STICKY
        }

        when (intent?.action) {
            ACTION_STOP -> {
                finish()
                return START_NOT_STICKY
            }
            ACTION_SPEAK -> {
                val lines = intent.getStringArrayExtra(EXTRA_LINES)?.toList().orEmpty()
                val replace = intent.getBooleanExtra(EXTRA_REPLACE, true)
                enqueue(lines, replace)
            }
            else -> finish()
        }
        return START_NOT_STICKY
    }

    private fun enqueue(lines: List<String>, replace: Boolean) {
        if (replace) {
            pending.clear()
            tts?.stop()
            lastUtteranceId = null
        }
        pending.addAll(lines.filter { it.isNotBlank() })
        if (tts == null) {
            tts = TextToSpeech(applicationContext, this)
        } else if (ready) {
            // The service may still be running from the last request: use the voice settings
            // saved since then, not the ones read when the engine started.
            tts?.let { applySettings(it, ConfigStore.current(this)) }
            flush()
        }
    }

    override fun onInit(status: Int) {
        val engine = tts ?: return
        if (status != TextToSpeech.SUCCESS) {
            Log.e(TAG, "TextToSpeech init failed ($status)")
            finish()
            return
        }
        ready = true
        val cfg = ConfigStore.current(this)
        val attributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()
        engine.setAudioAttributes(attributes)
        applySettings(engine, cfg)
        ensureAudible(cfg.minVolume)
        requestFocus(attributes)
        engine.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}

            override fun onDone(utteranceId: String?) {
                handler.post { if (utteranceId != null && utteranceId == lastUtteranceId) finish() }
            }

            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) {
                handler.post { if (utteranceId != null && utteranceId == lastUtteranceId) finish() }
            }

            override fun onStop(utteranceId: String?, interrupted: Boolean) {}
        })
        flush()
    }

    private fun flush() {
        val engine = tts ?: return
        if (pending.isEmpty()) {
            if (lastUtteranceId == null) finish()
            return
        }
        var budgetSeconds = 0.0
        for (line in pending) {
            val id = "line-${utteranceCounter++}"
            engine.speak(line, TextToSpeech.QUEUE_ADD, null, id)
            lastUtteranceId = id
            budgetSeconds += 10 + line.length * 0.15
        }
        pending.clear()
        handler.removeCallbacks(deadline)
        handler.postDelayed(deadline, (budgetSeconds * 1000).toLong())
    }

    /** Voice and rate from [cfg]; run at engine start and again on each later speak request. */
    private fun applySettings(engine: TextToSpeech, cfg: Config) {
        applyVoice(engine, cfg)
        engine.setSpeechRate(VoicePicker.rateFor(cfg.speechRate))
    }

    private fun applyVoice(engine: TextToSpeech, cfg: Config) {
        val voices: Set<Voice> = try { engine.voices ?: emptySet() } catch (e: Exception) { emptySet() }
        val chosen = VoicePicker.pick(voices, cfg)
        if (chosen != null) {
            engine.setVoice(chosen)
            Log.i(TAG, "Voice: ${chosen.name}")
            return
        }
        val locale = VoicePicker.localeFor(cfg.voiceAccent)
        val r = engine.setLanguage(locale)
        if (r == TextToSpeech.LANG_MISSING_DATA || r == TextToSpeech.LANG_NOT_SUPPORTED) {
            Log.w(TAG, "Locale $locale unavailable, falling back to default")
            engine.setLanguage(Locale.getDefault())
        }
    }

    /**
     * Port of macOS `Audio.ensureAudible`: raise the alarm stream to at least min_volume %.
     * The previous level is remembered and put back when the service ends (AND-14).
     */
    private fun ensureAudible(minVolume: Int) {
        try {
            val am = getSystemService(AudioManager::class.java)
            val current = am.getStreamVolume(AudioManager.STREAM_ALARM)
            val target = VolumePolicy.raiseTarget(current, am.getStreamMaxVolume(AudioManager.STREAM_ALARM), minVolume)
            if (target != null) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
                restoreVolumeTo = current
                raisedVolumeTo = target
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not raise alarm volume: ${e.message}")
        }
    }

    private fun restoreVolume() {
        val original = restoreVolumeTo ?: return
        restoreVolumeTo = null
        try {
            val am = getSystemService(AudioManager::class.java)
            // Leave it alone if the user changed the volume while we were speaking.
            if (am.getStreamVolume(AudioManager.STREAM_ALARM) == raisedVolumeTo) {
                am.setStreamVolume(AudioManager.STREAM_ALARM, original, 0)
            }
        } catch (e: Exception) {
            Log.w(TAG, "Could not restore alarm volume: ${e.message}")
        }
    }

    /** Transient focus so music or a podcast ducks or pauses while the reminder is spoken (AND-14). */
    private fun requestFocus(attributes: AudioAttributes) {
        try {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .build()
            getSystemService(AudioManager::class.java).requestAudioFocus(req)
            focusRequest = req
        } catch (e: Exception) {
            Log.w(TAG, "Audio focus not granted: ${e.message}")
        }
    }

    private fun abandonFocus() {
        val req = focusRequest ?: return
        focusRequest = null
        try {
            getSystemService(AudioManager::class.java).abandonAudioFocusRequest(req)
        } catch (e: Exception) {
            Log.w(TAG, "Could not abandon audio focus: ${e.message}")
        }
    }

    private fun finish() {
        handler.removeCallbacks(deadline)
        pending.clear()
        try { tts?.stop() } catch (_: Exception) {}
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        handler.removeCallbacks(deadline)
        try { tts?.shutdown() } catch (_: Exception) {}
        tts = null
        restoreVolume()
        abandonFocus()
        wakeLock?.let { if (it.isHeld) it.release() }
        running = false
        super.onDestroy()
    }
}

/** Pure volume rule for [SpeechService.ensureAudible], so it can be unit-tested. */
object VolumePolicy {
    /** Level to raise the alarm stream to, or null if it is already loud enough or min is 0. */
    fun raiseTarget(current: Int, max: Int, minVolume: Int): Int? {
        if (minVolume <= 0 || max <= 0) return null
        val target = Math.ceil(max * minVolume.coerceAtMost(100) / 100.0).toInt()
        return if (current < target) target else null
    }
}

/**
 * Maps the reference voice settings onto Android voices:
 *  - voice_name: exact (case-insensitive) Android voice name, if installed
 *  - voice_accent: british → en-GB, american → en-US, australian → en-AU, irish → en-IE
 *  - voice_gender: Android exposes no gender; only honoured when the engine puts
 *    "male"/"female" in the voice name
 *  - speech_rate: words per minute on the macOS `say` scale, 175 = Android rate 1.0
 */
object VoicePicker {
    fun localeFor(accent: String): Locale = when (accent.lowercase()) {
        "american" -> Locale("en", "US")
        "australian" -> Locale("en", "AU")
        "irish" -> Locale("en", "IE")
        else -> Locale("en", "GB")
    }

    fun rateFor(wpm: Int): Float = (wpm / 175f).coerceIn(0.5f, 2.0f)

    fun pick(voices: Set<Voice>, cfg: Config): Voice? {
        if (voices.isEmpty()) return null
        val installed = voices.filter { !it.features.contains(TextToSpeech.Engine.KEY_FEATURE_NOT_INSTALLED) }
        if (cfg.voiceName.isNotBlank()) {
            installed.firstOrNull { it.name.equals(cfg.voiceName.trim(), ignoreCase = true) }?.let { return it }
        }
        val want = localeFor(cfg.voiceAccent)
        var candidates = installed.filter {
            it.locale.language == want.language && it.locale.country == want.country
        }
        if (candidates.isEmpty()) return null
        val offline = candidates.filter { !it.isNetworkConnectionRequired }
        if (offline.isNotEmpty()) candidates = offline
        val gendered = candidates.filter { matchesGender(it.name, cfg.voiceGender) }
        if (gendered.isNotEmpty()) candidates = gendered
        return candidates.sortedWith(compareByDescending<Voice> { it.quality }.thenBy { it.latency }).firstOrNull()
    }

    fun matchesGender(name: String, gender: String): Boolean {
        val n = name.lowercase()
        return when (gender.lowercase()) {
            "female" -> n.contains("female")
            "male" -> n.contains("male") && !n.contains("female")
            else -> false
        }
    }
}
