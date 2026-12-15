# Pill Reminder — UI and behaviour spec (all platforms)

Android is the reference implementation (decision D13). macOS, iOS and Windows copy the flow,
strings, card order, sizes and colour roles below, with native controls, fonts and materials.

Machine-readable companions:
- `shared/design/tokens.json`: colour tokens and sizes. Each platform's theme is tested against it.
- `shared/test-vectors/behavior.json`: behaviour vectors B01–B22 and C01–C24. Each platform runs all of them.

Android sources: `android/app/src/main/java/com/pillreminder/android/` — `reminder/EngineCore.kt`
(rules), `reminder/HomeModel.kt` (rows and texts), `ui/HomeScreen.kt`, `ui/CorrectionDialog.kt`,
`ui/theme/Theme.kt`.

## 1. Structure

Two tabs: **Reminders** and **Settings**.

### 1.1 Home card order

1. Title "Pill Reminder", subtitle "Monty Python Edition".
2. Permissions.
3. Active cycle (only while a reminder is running).
4. Next dose.
5. Today.
6. Yesterday.
7. Test buttons: "Test reminder", "Test voice".
8. Footer: "Last acknowledged: … (<source>)", "Last give-up: …" (when set).

### 1.2 Active-cycle card

- "Reminding now: HH:MM (attempt N)", or "test reminder" for a manual test.
- **"I took them"**: full width, 72 dp/pt, 24 sp/pt text, `successFill` with white text.
- **"Snooze 10 minutes"**: outlined. Moves only the next nag; the give-up clock keeps running (D10).
- Background `activeCardBg`.

### 1.3 Next dose

"Next dose" / "HH:MM — in X h Y min", or "No valid pill times configured". It skips doses that
are already handled or active, and minutes are computed on absolute instants.

### 1.4 Today

Title "Today". Empty state: "No pill times set. Add some in Settings."
Rows are the union of records dated today and slots that existed today (`times_log`,
`initialized_at`), earliest first. Each row: the time (20 sp/pt bold), the status line, and at
most one button (§2).

### 1.5 Yesterday

- Card directly under Today, titled "Yesterday — Mon 14 Dec" (locale short date).
- Rows: records dated yesterday plus slots that existed yesterday, earliest first.
  **Before-install rows are hidden.**
- Expanded when any row needs action (a correctable row, or a Due / Reminding-now row that can
  still be acknowledged). Otherwise collapsed with the summary "All doses taken" or
  "Nothing scheduled". The header toggles it.
- A slot still inside catch-up is Due or Reminding now and gets the normal green "I took them",
  because the engine may still fire it. With catch-up 180, yesterday's 21:00 is Due up to 00:00;
  at 00:30 it is Lapsed and correctable ("I took them anyway"), as in vector B14.

## 2. Dose-row visual states

| State | Status line | Colour token | Button |
|---|---|---|---|
| Upcoming, outside the early-ack window | "Upcoming" + second line "from HH:MM" (window start) | muted | none |
| Upcoming, inside the window | "Upcoming" | muted | green "I took them" (early ack) |
| Due / Reminding now | "Due" / "Reminding now" | warningText (body text) | green "I took them" |
| Taken | "Taken 13:02" | success | none |
| Taken early | "Taken early (12:10)" | success | outlined "Undo" until the dose time |
| Taken by correction | "Taken (corrected 07:30)" | success | none (no Undo) |
| Missed | "Missed (not acknowledged)" | danger | outlined "I took them anyway" → confirm dialog |
| Superseded | "Missed (superseded by a later dose)" | danger | outlined "I took them anyway" → confirm dialog |
| Lapsed | "Missed (no reminder fired)" | danger | outlined "I took them anyway" → confirm dialog |
| Before install | "Before install" | muted | none; shown in Today, hidden in Yesterday |

Times in status lines are local "HH:MM": the time of the acknowledgment (Taken), of the early
ack (Taken early), or of when the correction was recorded (Taken by correction).

## 3. Correction confirm dialog

- Text: "Mark the 21:00 dose on Mon 14 Dec as taken? This can't be undone."
- Buttons: "Cancel" and "Yes, I took them".
- **Cancel is the default and the keyboard default.** The confirm button is never default-focused.
- Both buttons at least 56 dp (Android, Windows) / 44 pt (Apple).
- The dialog holds the key. On confirm the engine re-validates; if the day has left the
  lookback it returns `out_of_range`, nothing is written, and the UI shows
  "That day can no longer be corrected".
- Platforms: Android Material 3 `AlertDialog`; iOS `.alert` with `.cancel` role; macOS `.alert`
  sheet with Return bound to Cancel; Windows modal `ConfirmWindow` with Cancel `IsDefault` and `IsCancel`.

## 4. Sizes and colours

- Touch targets: at least 56 dp (Android, Windows) / 44 pt (Apple) for every row button, Fix,
  Undo and dialog button. The primary ack button is 72 dp/pt.
- Spacing: 16 padding, 12 between cards, 8 inside cards. Dose labels 20 sp/pt bold; primary ack 24 sp/pt.
- Colours: `shared/design/tokens.json` (success, successFill, danger, warning, warningText,
  muted, activeCardBg, primary, surface, onSurface, outline), light and dark.
- Dark mode follows the system setting on all four platforms. Android: `ui/theme/Theme.kt`
  (`isSystemInDarkTheme()`), window theme `android:Theme.DeviceDefault.DayNight` on API 29+.

## 5. Behaviour

### 5.1 Slot key and time

- Key `"yyyy-MM-dd HH:mm"`, local wall clock, `en_US_POSIX` / `InvariantCulture`.
- A key resolves to an instant in the current zone. Durations (catch-up, give-up, minutes
  until, lateness) are measured on instants.
- Fall-back repeated hour: the earlier instant. Spring-forward gap: shifted forward (02:30 → 03:30).

### 5.2 Which occurrence a tap applies to

| Entry point | Applies to | When nothing qualifies |
|---|---|---|
| Today / Yesterday row, Due or Reminding now | That key (normal ack) | — |
| Today row, Upcoming inside the window | That key (early ack) | Outside the window: no button, "from HH:MM" |
| Global ack (notification, active card) | The active cycle only | `no_active_reminder`; never falls through to an early ack |
| Global early ack | The active cycle if any; else the earliest slot with `at > now` (today or tomorrow) if `ceil(minutes_until) ≤ window` | `outside_window`, `disabled`, `no_upcoming_slot` |
| Correction (Missed, Superseded or Lapsed row) | That key only, after confirmation | `already`, `not_correctable`, `out_of_range`, `no_such_slot` |

### 5.3 Early ack and Undo (D8, D9)

- `early_ack_window_minutes`: default 120, clamped 0–720, 0 = off.
- Forward only; idempotent (a repeat returns `already`, no write).
- Writes `handled[key] = taken, source "early"` and `early_acked[key]`, which drops that dose's alarm.
- Undo only while the dose time is still ahead; afterwards `nothing_to_undo`. Undo re-arms the alarm.

### 5.4 Corrections (backward acknowledgment)

- Shown: today and yesterday (`CORRECTION_LOOKBACK_DAYS = 1`). Kept: 3 dates before today (`RETAIN_DAYS = 3`).
- Accepted only if: the key parses and its date is today or yesterday in the current zone; the
  slot existed; it is not the active key; its status is Missed, Superseded or Lapsed.
- Results: Taken → `already` (no write). Before install, Upcoming, Due, Reminding now →
  `not_correctable`. Date out of range → `out_of_range`. Slot never existed → `no_such_slot`.
- Stored as `outcome: "taken"`, `source: "correction"`, `corrected_from` (`missed | superseded | lapsed`),
  `original_at` (the replaced entry's `at`, or null for lapsed). `at` is when the correction was recorded.
- Side effects: none, except removing a lingering missed-dose notification for that key. No
  alarms, notifications, toasts or speech; `active`, `early_acked`, `last_ack`, `last_give_up`
  are untouched; no reconcile and no phrase refill. **No Undo.**

### 5.5 Slot existence

A slot existed if it has a record, or its instant is at or after `initialized_at` and its time
is in the `times_log` entry effective at that instant. A time added today does not create
earlier rows; a time removed today keeps yesterday's record and stays correctable. An
initialized state without `initialized_at` counts from now − `RETAIN_DAYS`.

### 5.6 Midnight and zone changes

The Home screen refreshes at the next local midnight + 1 s and on a clock or zone change
(Android: `ACTION_TIMEZONE_CHANGED`, `ACTION_TIME_CHANGED`). Today's rows then move to Yesterday.

### 5.7 State file

`state.json` schema v2 (plan §4.6): `schema_version`, `initialized`, `initialized_at`,
`times_log`, `handled` (`at`, `outcome`, `source`, `corrected_from`, `original_at`),
`early_acked`, `active`, `last_fire`, `last_ack`, `last_ack_source`, `last_give_up`.
Outcomes are `taken | missed | superseded | preinstall`; **no new outcome values, ever**.
A corrupt file is copied byte for byte to `state.json.corrupt-<epoch>` and replaced by a
recovered, initialized state.

## 6. Engine API (same names everywhere)

| Call | Result |
|---|---|
| `acknowledge(source)` | true / false (`no_active_reminder`) |
| `ackDue(key)` | acknowledged / not due |
| `acknowledgeEarly(key?)` | `acknowledged`, `acked`, `already`, `outside_window`, `disabled`, `no_upcoming_slot` |
| `undoEarlyAck(key?)` | `undone`, `nothing_to_undo` |
| `markCorrected(key, source = "correction")` | `corrected`, `already`, `not_correctable`, `out_of_range`, `no_such_slot` |
| `correctable(key)` | Boolean |
| `yesterdayRows()` | rows for yesterday, before-install hidden |
| `snooze()` | next nag + 10 min |

HTTP (macOS and Windows only, opt-in): `POST /correct {"key":"yyyy-MM-dd HH:mm"}` → 200
`{"result":"corrected|already"}`, 409 for the other results, 401 without the token, 403 with an
`Origin` header, no listener when the API is off.

## 7. Neutral condition (D3)

- Default `malady` is `""`; the user sets it in Settings. Existing files keep their value.
- Bundled phrases use the token `{condition}`. An empty value is spoken as "your condition".
- With an empty value the AI-phrase prompt contains no condition sentence.
