# Task: Port the Pill Reminder app to Android (working first version, not perfect)

You are working in the NEW folder `~/Documents/GitHub/pillreminder-android` (your cwd). Create all output here.
The reference source is READ-ONLY at `~/Documents/GitHub/pillremindermontypythonstyle` (commit 1aa8992). Never modify it or write into it.
Also read `reference/assessment.md` (a prior assessment by a weaker local model; it contains known errors about iOS/Windows details, so trust the actual source over it).

Read first: `macos/Sources/PillReminder/Config.swift`, `Phrases.swift`, `ReminderEngine.swift`, `Notifier.swift`; `ios/PillReminder/ReminderManager.swift`, `Phrases.swift`, `SpeechSynthesizerService.swift`, `ClaudeService.swift`, `PhraseCache.swift`, `SettingsView.swift`, `ContentView.swift`; `windows-service/PillReminder.Service/Config.cs`, `ReminderService.cs`, `Phrases.cs`; `pill_reminder/config.json`; README.md and CLAUDE.md.

## Deliverable
A Kotlin + Jetpack Compose Android app (Gradle Kotlin DSL project) at the root of this folder:
- `settings.gradle.kts`, root `build.gradle.kts`, `gradle.properties`, `gradle/libs.versions.toml` (optional), `app/build.gradle.kts`
- minSdk 26, compileSdk/targetSdk recent (35 or whatever is current and stable), Kotlin, Compose (Material3), kotlinx.serialization or org.json for config.
- Package e.g. `com.pillreminder.android`.
- Do not try to install SDKs. You cannot run a build unless `./gradlew` exists and works; if no wrapper is present, write the gradle wrapper properties (`gradle/wrapper/gradle-wrapper.properties`) pointing at a recent Gradle, and document in the README that the wrapper jar must be generated (`gradle wrapper`) or the project opened in Android Studio. Be careful that the code is syntactically and API-correct since it may not be compiled by you.

## Behaviour to implement
1. **Same JSON settings format**: use exactly the same snake_case keys, defaults and semantics as the reference Config (pill_times default ["07:00","13:00","17:00","21:00"], malady, voice, phrase_source = claude|ollama|off, catch-up / give-up settings, etc. — take the full key list from the source, don't invent). The file must be compatible: a config.json from the Mac/iOS/Windows app should load, and ours should save back with the same keys (preserve unknown keys). Store as `config.json` in app files dir; add import/export of the JSON via the Storage Access Framework.
2. **Scheduling the way iOS does**: pre-schedule a rolling window (14 days, mirroring iOS) of reminders using `AlarmManager.setExactAndAllowWhileIdle` (or setAlarmClock), one alarm per dose time per day, with a `BroadcastReceiver`. Reschedule on `BOOT_COMPLETED`, `TIME_SET`, `TIMEZONE_CHANGED`, `MY_PACKAGE_REPLACED`, and whenever settings change or the app opens. Because Android has a limit on alarms, a rolling window should be done sensibly (e.g. schedule the next N alarms and re-arm on each firing — document your choice).
3. **Notification** at dose time with title/body from the phrase engine, high-importance channel, and actions: **"I took them"** (marks dose handled, cancels pending catch-up nags) and optionally "Snooze". Tapping opens the app.
4. **Handled-dose state**: persist per-dose-per-day handled state (DataStore or SharedPreferences/JSON), shown in the main screen (today's doses with taken/pending/missed).
5. **Catch-up / give-up behaviour**: mirror the reference engine: if a dose isn't acknowledged, re-nag at the configured catch-up interval until the give-up limit, then mark missed. Use the exact semantics from ReminderEngine/ReminderManager.
6. **Speech**: Android `TextToSpeech` speaks the Monty Python style phrases when the reminder fires (and from a "Test" button). Respect the `voice` setting as best as possible (map to available Android voices, fall back to default; document gaps). Use a foreground-service-free approach where possible (e.g. speak from the receiver via a short-lived service or a full-screen/notification path); document the limitation.
7. **Phrases**: port the bundled phrase list from Phrases.swift into a Kotlin/resource file (include the malady substitution mechanism). Optional phrase sources `ollama` and `claude` (HTTP via HttpURLConnection or OkHttp, same prompts as the reference ClaudeService/Ollama code) must be OFF by default (`phrase_source` default per reference, but the app must ship with network sources disabled unless the user selects them). API key for Claude is entered by the user in Settings and stored in EncryptedSharedPreferences (or plain private prefs if the crypto dep is troublesome) — never hard-code any key. Fall back to bundled phrases on any failure. Port PhraseCache semantics if simple.
8. **Permissions**: request `POST_NOTIFICATIONS` (Android 13+) at runtime; handle `SCHEDULE_EXACT_ALARM`/`USE_EXACT_ALARM` appropriately (check `canScheduleExactAlarms()`, deep-link to `ACTION_REQUEST_SCHEDULE_EXACT_ALARM` when needed); `RECEIVE_BOOT_COMPLETED`; `INTERNET` only if needed for optional sources. Show a permissions status card on the main screen with fix-it buttons. Also mention battery optimization guidance in the README.
9. **UI**: Compose single-activity: Home (today's schedule, next dose, "I took them" buttons, permission status), Settings (pill times with time pickers, malady, voice, phrase source, catch-up/give-up, Claude key/Ollama URL), plus a Test reminder button. Keep it simple.
10. Voice acknowledgement (SpeechRecognizer "yes") and News/Weather are optional: implement as stubs/TODOs unless it's easy; list them as gaps.

## Required docs
- `README.md`: what it is, requirements, build & install steps (Android Studio and command line, `adb install`), granting permissions, config file location/import-export, battery-optimization notes.
- `PORTING_NOTES.md`: a table mapping each Swift (macOS + iOS) and C# (Windows) component to its Android counterpart (file/class), plus a clear "Gaps / stubbed / not verified" section (be honest: note that it was not compiled if you could not build).
- `.gitignore` for Android/Gradle.
- Some unit tests for the config round-trip and scheduling-time computation (pure Kotlin, in `app/src/test`) if time permits.

## Rules
- Only write inside this folder. Do not touch the reference repo. No network installs, no pushing, no GitHub.
- Use only tools provided. When done, `git add -A` and `git commit -m "Initial Android port (first version)"` in this folder.
- Finish with a concise summary: files created, what is implemented vs stubbed, and what is unverified.
