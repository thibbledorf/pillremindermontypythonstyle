# Pill Reminder — Android (Monty Python Edition)

Android port of [pillremindermontypythonstyle](https://github.com/thibbledorf/pillremindermontypythonstyle)
(reference commit `1aa8992`). At each dose time the phone posts a high-priority notification
and reads a Monty Python-style reminder aloud. It repeats until you press **I took them** or the
give-up limit passes. Kotlin + Jetpack Compose (Material 3), single activity, no Google Play
services, no analytics.

**Status: first version, not compiled.** The code was written without an Android SDK or Gradle
on the machine, so nobody has built or run it yet. Expect a few compile fixes on the first build.
See `PORTING_NOTES.md` for what is implemented, stubbed and unverified.

## Requirements

- Android 8.0 (API 26) or newer. Targets API 35.
- To build: Android Studio Ladybug (2024.2) or newer, or JDK 17 + Android SDK 35 + Gradle 8.11.1.
- Build tool versions are in `gradle/libs.versions.toml`: AGP 8.7.3, Kotlin 2.0.21, Compose BOM 2024.12.01.
  Android Studio may offer newer versions; accepting them should be safe.

## Build and install

### Gradle wrapper (first time only)

The repository does not include `gradlew`, `gradlew.bat`, `gradle/wrapper/gradle-wrapper.jar` or
`gradle/wrapper/gradle-wrapper.properties`. Generate them in one of two ways:

- Open the folder in Android Studio. It offers to create the wrapper.
- Or, if Gradle is installed (`brew install gradle`), run this from the project root:

```
gradle wrapper --gradle-version 8.11.1
```

### Android Studio

1. File → Open → select this folder.
2. Let Gradle sync finish.
3. Plug in the phone (USB debugging on) and press Run.

### Command line

```
./gradlew assembleDebug
```

```
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

Unit tests (pure JVM, no device needed):

```
./gradlew testDebugUnitTest
```

## First run: permissions

The Home screen has a **Permissions** card. Each row that says NEEDED has a **Fix** button.

| Permission | Why | How it is granted |
|---|---|---|
| Notifications (Android 13+) | Reminder and missed-dose notifications | System dialog on first launch; after that, Fix opens app notification settings |
| Exact alarms (Android 12+) | Reminders on the minute, even in Doze | Fix opens "Alarms & reminders". Android 14+ denies this by default for new installs, so this step is required there |
| Battery optimisation off | Stops aggressive OEM task killers from dropping alarms | Fix opens the battery optimisation list. Choose "Not optimised" / "Unrestricted" for Pill Reminder |

Without exact alarms the app falls back to inexact alarms. Android may deliver those many
minutes late.

### Battery optimisation notes

- Stock Android (Pixel) honours `setAlarmClock` alarms reliably, even in Doze.
- Samsung, Xiaomi, OnePlus, Huawei and others add their own task killers. On those phones also:
  - set the app's battery mode to **Unrestricted**;
  - Samsung: remove it from "Sleeping apps" / "Deep sleeping apps" and add it to "Never sleeping apps";
  - Xiaomi: enable **Autostart**.
- See <https://dontkillmyapp.com> for per-vendor steps.
- Force-stopping the app from system settings cancels all its alarms until you open it again.
  That is Android behaviour and cannot be worked around.

## How it behaves

- **Schedule.** Every dose time for the next 14 days is armed as an exact alarm, capped at 64
  (the same rolling window as iOS). The set is rebuilt after every alarm, on app open, settings
  change, boot, time or time-zone change, and app update.
- **At dose time.** A notification titled "Pill O'Clock!" appears with **I took them** and
  **Snooze 10 min**. The phrase is spoken on the alarm audio stream, followed by
  "Press the I took them button…".
- **Nagging.** The reminder repeats every `repeat_seconds` (minimum 15, default 60) until it is
  acknowledged. After `give_up_minutes` (default 90) it stops, marks the dose **missed** and
  posts "Pill reminder NOT acknowledged".
- **Catch-up.** If the phone was off or asleep at dose time, the reminder fires late if it is
  within `catch_up_minutes` (default 180). If several were missed, only the most recent fires;
  the rest are marked superseded. This is the same rule as the macOS app. On the very first run,
  doses that already passed today are not nagged.
- **Home screen.** Shows today's doses as Taken / Upcoming / Reminding now / Missed, the next
  dose, and an **I took them** button per dose. You can mark a dose taken early, or correct a
  missed one after the fact.
- **Test reminder** runs a full cycle with no dose attached. **Test voice** speaks one line.

## Settings and `config.json`

Settings are stored in `config.json` in the app's private files directory
(`/data/data/com.pillreminder.android/files/config.json`). The format is the same snake_case
JSON the macOS and Windows apps use, so a file can be copied between them:

- **Settings → Import…** loads a `config.json` chosen with the system file picker. A file from
  the Mac (`~/Library/Application Support/PillReminder/config.json`) or Windows works. Missing
  keys take the reference defaults.
- **Settings → Export…** saves the current file anywhere the file picker can reach (Downloads,
  Drive, etc.).
- Keys this version does not use are kept unchanged on save: `location`, `voice_ack`,
  `news_and_weather`, `api_port`, and any key the app does not recognise.
- The iOS app keeps its settings in UserDefaults, not `config.json`, so there is no iOS file
  to import.

On first run the app writes `"phrase_source": "off"`, so it makes no network calls until you
pick a source. A `config.json` that lacks the key still means `claude`, as on macOS, but nothing
is sent until a Claude API key is entered.

## Optional AI phrases

- **off** (first-run default): bundled phrases only.
- **claude**: paste your Anthropic API key in Settings. It is stored with
  EncryptedSharedPreferences (Android Keystore). Model `claude-haiku-4-5`, same prompt as macOS.
- **ollama**: an Ollama server on your LAN, e.g. `http://192.168.1.20:11434`. `127.0.0.1` means
  the phone itself, which is almost never what you want. Plain-HTTP traffic is allowed for this.

Generated phrases go to `generated_phrases.json` in the same format as macOS. A share of
reminders (`ai_phrase_share`, default 0.6) uses them, least-used first. Any failure falls back
to the bundled phrases.

## Privacy

Everything stays on the device. The only network traffic is to the phrase source you select.
`allowBackup` is off, so settings and the API key are not copied to Google backups.
