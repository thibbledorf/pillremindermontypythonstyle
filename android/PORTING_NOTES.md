# Porting notes

Reference: `pillremindermontypythonstyle` at commit `1aa8992`. The repo was read only, never
modified. `reference/assessment.md` (a local-model assessment) was read too. Where it
disagreed with the source, the source won.

## Which reference was followed for what

The platforms differ, so each concern was ported from the most complete source:

| Concern | Followed | Why |
|---|---|---|
| `config.json` keys, defaults, lenient decoding | macOS `Config.swift` | The only full key list (19 keys). Windows `Config.cs` has 5 keys. iOS has no config file (UserDefaults, hardcoded times). |
| Scheduling | iOS `ReminderManager` | Pre-scheduled 14-day rolling window. An app that is not always running needs this. |
| Cycle semantics (handled slots, catch-up, supersede, first run, give-up, repeat) | macOS `ReminderEngine.swift` | The only implementation with persisted handled state and these rules. |
| Phrase list, acknowledgments | macOS `Phrases.swift` | Matches the config-driven app. The iOS acknowledgments mention news, which is not ported. |
| Malady substitution | iOS `Phrases.personalize` | Newer rule: an empty malady becomes "your condition". macOS leaves "Parkinson's" in. |
| Phrase generation, prompt, cache | macOS `ClaudeService.swift` (`PhraseGenerator`, `OllamaService`, `ClaudeService`) + `PhraseCache.swift` | Supports `phrase_source`, the avoid-list prompt, Ollama, dedupe, cap and status. iOS is Claude-only, with a simpler prompt. |
| Speech | iOS `SpeechSynthesizerService` (accent list, hard deadline) + macOS voice keys | |

## Settings semantics (from the source, not the task brief)

- There is no single `voice` key. Voice is `voice_gender`, `voice_accent`, `voice_name` and
  `speech_rate`.
- `catch_up_minutes` is **not** a nag interval. It is how late a missed dose may still be fired
  (macOS `dueSlots`). The nag interval is `repeat_seconds` (floor 15 s). `give_up_minutes`
  ends the cycle and marks the dose missed.
- `phrase_source` defaults to `claude` when the key is absent, as in the reference. The file
  Android writes on first run sets it to `off` explicitly, so the app ships with network
  sources disabled. Any other value means Ollama, as on macOS.

## Component map

| macOS (Swift) | iOS (Swift) | Windows (C#) | Android (Kotlin) |
|---|---|---|---|
| `Config.swift` | UserDefaults (`malady`, `selectedLanguage`), `ReminderManager.pillTimes` | `Config.cs` | `config/Config.kt` (model, lenient parse, sorted pretty JSON, unknown keys kept) |
| `Paths.swift`, `JSONFile` | — | `AppDataDir.cs` | `config/ConfigStore.kt` (`filesDir/config.json`, atomic write, SAF import/export), `AtomicFile` |
| `ReminderEngine.swift` (timer tick, `dueSlots`, cycle thread) | `ReminderManager.topOffNotifications`, `runReminderFlow`, `acknowledge` | `ReminderService.cs` (5 s poll, `firedToday`) | `reminder/ReminderEngine.kt` (`reconcile` = tick, cycle as alarm chain), `reminder/Schedule.kt` (pure time maths) |
| `ReminderEngine.State` → `state.json` | — | in-memory `firedToday` | `reminder/StateStore.kt` (`state.json`, adds outcome + active cycle) |
| `DispatchSourceTimer` + wake notifications | `UNCalendarNotificationTrigger` ×(4×14) | `Task.Delay` loop | `reminder/AlarmScheduler.kt` (`setAlarmClock` for doses, `setExactAndAllowWhileIdle` for nags), `reminder/Receivers.kt` (`AlarmReceiver`, `SystemEventReceiver`) |
| `Notifier.swift` | `registerNotificationCategory` | (toasts are crash alerts only) | `reminder/Notifications.kt` (channels, reminder with "I took them" / "Snooze", missed alert) |
| `AckPanel.swift` (big green button) | `HomeView` buttons | — | `ui/HomeScreen.kt` active-cycle card and per-dose buttons |
| Notification "TAKEN" action | `ACK_ACTION` | HTTP `/acknowledge` | `reminder/Receivers.kt` `ActionReceiver` → `ReminderEngine.acknowledge` |
| `Speaker.swift` (`say`), `Audio.ensureAudible` | `SpeechSynthesizerService` | `VoiceManager.cs` (SAPI) | `speech/SpeechService.kt` (`Speaker`, short-lived FGS with `TextToSpeech`, `VoicePicker`, min-volume) |
| `Phrases.swift` | `Phrases.swift` | `Phrases.cs` | `phrases/Phrases.kt` |
| `ClaudeService.swift` (`PhraseGenerator`, `OllamaService`, `ClaudeService`, `HTTP`) | `ClaudeService.swift` | — | `phrases/PhraseGenerator.kt` (`HttpURLConnection`) |
| `PhraseCache.swift` | `PhraseCache.swift` | `generated_phrases.json` (prototype) | `phrases/PhraseCache.kt` |
| `Keychain.swift` | `KeychainHelper.swift` | env var (prototype) | `phrases/SecretStore.kt` (EncryptedSharedPreferences) |
| `SettingsWindow.swift` | `SettingsView.swift` | — | `ui/SettingsScreen.kt` |
| `main.swift` (menu bar) | `ContentView.swift`, `PillReminderApp.swift` | `Program.cs` | `ui/MainActivity.kt`, `PillReminderApp.kt` |
| `VoiceAck.swift` | `VoiceAckListener.swift` | `VoiceManager.ListenForYesAsync` | **not ported** (see gaps) |
| `NewsWeather.swift` | `NewsWeatherService.swift` | `NewsWeather.cs` | **not ported** (see gaps) |
| `APIServer.swift` (port 5055) | — | `HttpApi.cs` | **not ported**. `api_port` is preserved in the file. |
| `Watchdog.swift`, `healthcheck.sh` | — | `CrashDetector.cs` | Not needed in this form. Alarms are owned by the OS, and state is re-derived on every alarm, boot and app open. |
| `Log.swift` | — | `Log.cs` | `android.util.Log` (logcat only) |

## Design decisions

- **Alarm window.** All dose times in the next 14 days are armed (cap 64), using fixed request
  codes 1000–1063. Every reconcile cancels and rebuilds the whole set, so the window rolls
  forward on each alarm. 64 alarms sit well under Android's 500-per-app limit. Re-arming the
  whole set is simpler and more robust than "next N + re-arm on fire", because a missed
  re-arm cannot leave a gap.
- **Alarm types.** Doses use `setAlarmClock`: exact, Doze-exempt, and it shows the alarm icon
  and next-alarm time. Nags use `setExactAndAllowWhileIdle`, which Doze may space out to about
  9 minutes. Without the exact-alarm permission, both fall back to `setAndAllowWhileIdle`.
- **Permission choice.** The app declares `SCHEDULE_EXACT_ALARM` (user-grantable, shown in the
  Permissions card), not `USE_EXACT_ALARM`. Google Play restricts `USE_EXACT_ALARM` to alarm and
  calendar apps. For a sideload-only build you could add
  `<uses-permission android:name="android.permission.USE_EXACT_ALARM"/>` to have it granted
  automatically on Android 13+.
- **The cycle is an alarm chain, not a thread.** The active cycle (slot, start time, attempt,
  next nag) is saved in `state.json`. If the process dies, the next alarm, boot or app open
  resumes it. A slot is only marked handled on acknowledge, give-up or supersede, as on macOS.
- **Early-delivery grace.** `dueSlots` treats a slot up to 30 s in the future as due, in case an
  alarm is delivered slightly early or the clock is skewed. macOS uses `at <= now`.
- **Speech.** The app uses a short-lived foreground service (type `mediaPlayback`), started
  from the alarm or notification-action broadcast. Android allows foreground-service starts
  from exact alarms and notification actions. A plain background service or the receiver's
  10-second window is not enough for a 15-second phrase. The service stops itself when its
  queue is done, or at a hard deadline of 10 s + 0.15 s per character (the iOS rule). Audio
  uses `USAGE_ALARM`, and `min_volume` raises the alarm stream.
- **Spoken prompt.** macOS says "Say YES, or press the big green button". Android says "Press
  the I took them button…" because voice acknowledgement is not implemented.
- **Acknowledgement speech.** macOS speaks an acknowledgment line, then the news briefing or
  the farewell line. Android always speaks the acknowledgment plus the farewell, because news
  and weather are not ported.
- **Snooze** is Android-only. It pushes the next nag out 10 minutes, and the give-up clock
  keeps running. The reference has no snooze.
- **Manual dose correction** is Android-only. The Home screen can mark any of today's doses
  taken: early, during a cycle, or after a give-up.

## Gaps / stubbed / not verified

**Not compiled. Not run. Not tested on a device.** The machine that wrote this had no Android
SDK, no Gradle and no Kotlin compiler. The code was written carefully against the documented
APIs, but expect compile fixes on first build, most likely import or overload issues.
The unit tests in `app/src/test` were not run either.

Missing from the repo:
- The Gradle wrapper (`gradlew`, `gradle-wrapper.jar`, `gradle-wrapper.properties`). The tool
  refused to write the properties file in this session. Generate the wrapper with
  `gradle wrapper --gradle-version 8.11.1` or by opening the project in Android Studio.
- No launcher icon. The manifest uses the framework drawable `@android:drawable/ic_lock_idle_alarm`.

Not implemented:
- **Voice acknowledgement** (`voice_ack`, SpeechRecognizer "yes"). The key is preserved but ignored.
- **News and weather briefing** (`news_and_weather`, `location`). Preserved but ignored.
- **Local HTTP API** (`api_port`) and the macOS watchdog / healthcheck.
- **Full-screen intent / lock-screen activity.** It needs `USE_FULL_SCREEN_INTENT`, which is
  restricted on Android 14. The reminder is a heads-up notification plus speech.
- **Log file.** Logcat only. There is no `pill_reminder.log` equivalent.
- Pill times that do not parse (for example `"25:00"`) are dropped when Settings saves.
  macOS keeps them in the file and ignores them.

Known limitations, unverified on hardware:
- **Speech at boot.** Android 15 forbids starting a media-playback foreground service from
  `BOOT_COMPLETED`. A catch-up reminder found at boot is notification-only until its first nag
  alarm (`repeat_seconds` later), which speaks normally.
- **Speech if the foreground-service start is refused** (OEM restrictions, or an Android
  exemption that does not apply): the notification still appears, but nothing is spoken.
  Not verified on real devices.
- **Voice mapping.** Android has no voice gender API. `voice_gender` is honoured only when the
  engine's voice names contain "male"/"female", and Google TTS names usually do not.
  `voice_name` must be an Android voice name (for example `en-gb-x-rjs-local`). macOS `say`
  names such as "Daniel" will not match and fall back to the accent. `speech_rate` maps
  175 wpm → rate 1.0, clamped to 0.5–2.0.
- **Nags in Doze.** `setExactAndAllowWhileIdle` nags can be spaced about 9 minutes apart while
  the device is idle. The default 60-second nag is only exact while the device is awake.
- **Phrase refill** runs on a plain background thread. If Android kills the process mid-request,
  that refill is lost. The next app open or acknowledge starts another.
- **EncryptedSharedPreferences** (`security-crypto` 1.0.0) is deprecated upstream but still
  works. If the Keystore fails on a device, the key falls back to plain private prefs.
- **Dependency versions** were chosen from known-good late-2024 releases and not resolved
  online. Newer versions exist.
- **DST.** Dose times in a spring-forward gap resolve to the shifted local time (java.time rules).
  Not tested.
