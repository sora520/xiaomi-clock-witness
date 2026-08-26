# ClockWitness · Alarm Witness for Xiaomi Clock

English | [简体中文](/sora520/xiaomi-clock-witness/blob/main/README.zh-CN.md)

ClockWitness is an LSPosed module for the Xiaomi Clock app (`com.android.deskclock` 18.17.0, versionCode 1306001700, HyperOS 4 Beta) that answers one question with hard evidence: **did the alarm actually ring?**

The scenario it solves: you slept through it, and now you can't tell whether **you didn't hear it** — or **it never went off at all**. ClockWitness records the full chain of events for every alarm, from registration to the final second of ringing, so the answer is waiting for you when you wake up.

> **Important**
>
> The module has only been tested on **HyperOS 4 Beta** with Xiaomi Clock `com.android.deskclock` 18.17.0 (versionCode 1306001700). Other system versions are untested.

## Screenshots

<p align="center">
  <img src="screenshots/settings-entry.jpg" width="260" alt="Injected entry in Clock settings" />
  <img src="screenshots/history-page.jpg" width="260" alt="Alarm ringing history page" />
  <img src="screenshots/notification.jpg" width="260" alt="Ringing result notification" />
</p>

<p align="center">
<sup>Left: the injected「闹钟响铃记录 / Alarm ringing records」entry inside Clock settings · Middle: the native-style history page opened in the Clock app · Right: the silent result notification after each alarm</sup>
</p>

## What it records

The complete evidence chain of one alarm, from registration to the end:

| Stage | Hook point | What is recorded |
| --- | --- | --- |
| Registration | `AlarmUtils.setServiceAlarm` | When the alarm was written into the system AlarmManager, and the scheduled trigger time |
| Fired | `AlarmService.onStartCommand` | Whether the ring command was delivered at all (not delivered = "never rang" at system level) |
| Ringing started | `AlarmKlaxon.start` | The real moment ringing started, delay versus the scheduled time, and the alarm volume at that moment |
| Playback | return values of `DefaultPlaybackDelegate.play` and 3 other playback delegates | Whether the sound **actually played** (playback failure = effectively silent) |
| Ended | `snoozeAlarm` / `dismissAlarm` / `dismissTimer` / `handleAlertTimeout` | Manual dismiss / snooze / timeout auto-dismiss (10 minutes by default) |
| Stopped | `AlarmKlaxon.stop` / `AlarmService.onDestroy` | Total ringing duration |

One extra critical case is captured separately: **fired but never entered the ringing flow** (`TRIGGER_NO_RING`) — recorded and flagged on its own. This usually means battery optimization / background restrictions killed the alarm.

## Where to view the records

1. **Inside the Clock app** (primary entry): Clock → Settings → Alarm settings — a new item **「闹钟响铃记录」(Alarm ringing records)** appears at the bottom of the list. It opens a native-style history page hosted by the Clock's own `SettingsActivity`, so the theme, status bar and swipe-back transition are indistinguishable from HyperOS. The page is a rounded-card list with refresh / clear / export, and adapts to dark mode automatically. (The module injects the entry into `AlarmSettingsFragment` and takes over the `SettingsActivity` content area.)
2. **Notification**: after each alarm ends, the Clock posts a silent notification such as「✅ 闹钟已响铃 · 07:00 / delayed 2s · rang 3m12s · dismissed manually · volume 10」; anomalies become「⚠️ ringtone playback failed」or「⚠️ volume is 0」.
3. **Module launcher icon**: a backup entry showing a synced copy (on some systems the copy may stay empty — this does not affect viewing inside the Clock app).

Records are written directly into the **Clock app's own internal storage** (`files/clock_witness_records.jsonl`, auto-halved when it exceeds 512 KB) and read/written by the Clock process itself — no cross-app access is involved, so package visibility or autostart restrictions cannot break it. The module app's ContentProvider only serves as a best-effort synced copy.

## Requirements

- A rooted device with **LSPosed** (Xposed API 93+) — Zygisk + LSPosed on HyperOS/MIUI
- Xiaomi Clock `com.android.deskclock` **18.17.0 (versionCode 1306001700)**
- Android 8.0+ (minSdk 26)
- Tested on **HyperOS 4 Beta** only; other system versions are untested

## Installation

1. Download `ClockWitness-<version>.apk` from [Releases](../../releases).
2. Install it, then open LSPosed → Modules → enable **闹钟见证 ClockWitness**, and tick **Clock** in its scope (the recommended scope is declared in the manifest and pre-selected automatically).
3. Force-stop the Clock app, or reboot the phone, so the hooks take effect.
4. Set your alarm and sleep. The next morning the answer is in the notification and the history page.

## Record field reference

- `Delayed`: actual ring start − scheduled time (a few seconds is normal; a large value means battery optimization deferred it)
- `Rang Xm Ys`: real ringing duration (from start to stop)
- End reason: dismissed manually / snoozed / auto-snoozed after timeout / auto-dismissed after timeout / stopped
- `Volume N`: alarm stream volume at ring start — **0 = as good as silent**
- Icons: ✅ rang normally · ❌ playback failed or volume was 0 · 🔇 silent alarm (vibrate only) · ⚠️ fired but never rang

## Implementation

| Component | Role |
| --- | --- |
| `hook/HookEntry.java` | All Xposed hooks: registration, trigger, ring start, playback delegates, end/stop, plus the settings entry injection and `SettingsActivity` takeover |
| `hook/Recorder.java` | Append-only JSONL recorder inside the Clock process, 512 KB cap, plus the silent result notification |
| `hook/HistoryUi.java` | The native-style history page (rounded cards, dark mode, refresh/clear/export) |
| `hook/AlarmInfo.java` / `hook/Json.java` | Alarm snapshot model and a dependency-free JSON writer |
| `MainActivity.java` / `RecordsProvider.java` | Backup launcher entry and best-effort synced copy via ContentProvider |

Storage lives in the Clock app's own `files/clock_witness_records.jsonl`; the module app never needs cross-app permissions. Every hook is wrapped in its own try/catch — a failed hook logs an error and never breaks the Clock.

## Troubleshooting

- Filter logcat by `[ClockWitness]` — every event and error is there (also visible in LSPosed logs).
- A single failed hook only logs; it never affects the Clock app.

## Known limitations

- The history page inherits the Clock app's language — it is currently Chinese only.
- The launcher-icon copy may stay empty on systems that restrict the ContentProvider; the in-Clock page is always authoritative.

## License

[MIT](LICENSE)
