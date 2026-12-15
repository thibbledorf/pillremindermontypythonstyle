# Decisions

The full redesign plan (decisions D1–D16, phases P0–P7 and PHR) is kept outside the repository. This file records the decisions and the checks that the repository work depends on.

## Decisions (decided 2026-12-15)

| # | Topic | Decision |
|---|---|---|
| D1 | iOS display name | The uncommitted "Take Thy Pills" change was not merged. The display name is "Pill Reminder", set as a reviewed two-line change. |
| D2 | Repository layout | Monorepo. The Android app lives in `android/`, imported with `git filter-repo` and its history kept. |
| D3 | Personal data | Android commit authors rewritten to the GitHub noreply address. The default condition becomes neutral (empty, set by the user in Settings) in P2. |
| D4 | Old Android repository | README pointer to this repository, then archived. Its history is not rewritten. `reference/assessment.md` was left out of the import. |
| D5 | Legacy directories | Tag `legacy-python-final`, then remove `pill_reminder/` and `pill_reminder_ios/` after the Windows installer fix. |
| D6 | Windows UI | Single per-user WPF tray app with toasts ("I took them", Snooze). |
| D7 | Local HTTP API (macOS, Windows) | Opt-in, token required, requests with an `Origin` header rejected. |
| D8 | Early acknowledgement | 120-minute window, forward only. Missed doses are fixed with corrections. |
| D9 | Android early button | Shown only inside the window, with Undo until dose time. |
| D10 | Snooze | 10 minutes on all four platforms. |
| D11 | iOS nags | 300-second floor, no background audio. |
| D12 | Android SDK | minSdk 26, targetSdk 35, `USE_EXACT_ALARM`. |
| D13 | Theme | Android's colours, strings, card order and sizes; native controls; dark mode everywhere. |
| D14 | Name and icon | "Pill Reminder" everywhere; one simple pill icon in all formats (design approved). |
| D15 | Phrases | Medium bundled phrase pack, plus an opt-in Claude key with a README help link. Ollama host empty by default. |
| D16 | Large phrase pack | Optional, off by default, downloaded from GitHub Releases with a checksum and free-space check, and removable. |

## P0 checks (2026-12-15)

- The saved uncommitted `project.pbxproj` diff contained only the two `INFOPLIST_KEY_CFBundleDisplayName = "Take Thy Pills";` lines. It was reverted, and "Pill Reminder" was set in its place.
- This repository is **public**. The old Android repository is also public.
- D15 is decided (see above).
