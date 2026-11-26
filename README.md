# StepCounterDemo

An Android app (minSdk 29) that counts steps all the time using the hardware `TYPE_STEP_COUNTER` sensor, stores them as time windows, shows daily, weekly, monthly and date-range statistics, exports CSV, and syncs to a REST server (API v1.0). It does not need Google Play services.

## Features

- **Always-on, low-power tracking.** A foreground service uses hardware sensor batching (CPU wakes about every 5 minutes) and restarts after a reboot. Steps taken while the app is closed are counted.
- **Statistics.**
  - Today: total, optional daily-goal ring, hourly chart.
  - History: Day (hourly), Week, Month and Range (daily) views, with totals, averages, best day and peak hour.
- **CSV export.** Hourly (`date,hour,steps`), daily (`date,steps`) or raw windows (`start,end,steps,synced`). Save through the system file picker or share.
- **Server sync.** Closed windows are merged into records of 5 minutes or more and uploaded every 30 minutes over a network connection, or on demand. Retries are idempotent: each record has a GUID that never changes.
- **Security.** The password and token are encrypted with an Android Keystore key, and backups are disabled.
- **Languages.** Czech and English.

## Architecture

```
StepTrackingService ──► StepRecorder (pure) ──► Room: step_window, sensor_anchor
                                                   │
          StatsRepository ◄── WindowBucketer (pure)┤
          CsvExportService ◄── CsvExporter (pure) ─┤
          SyncWorker ► SyncEngine ► WindowCoalescer (pure) ► ApiClient ► server
UI (Compose): Today · History · Settings
```

| Package | Role |
|---|---|
| `tracking` | Foreground service, boot receiver, reading → window logic |
| `data` | Room database, v1 migration |
| `stats` | Hourly/daily bucketing and summaries |
| `export` | CSV formatting and writing |
| `sync` | API client, credentials, coalescing, sync engine, WorkManager |
| `ui` | Compose screens and components |

Design: [docs/superpowers/specs/2026-11-25-step-counter-v2-design.md](docs/superpowers/specs/2026-11-25-step-counter-v2-design.md)

## Build and test

```bash
./gradlew :app:assembleDebug
./gradlew :app:testDebugUnitTest
```

Plain-HTTP servers are allowed only in debug builds.

## Testing on an emulator (debug builds)

Emulators have no step sensor. Debug builds include a receiver that feeds fake readings into the real tracking pipeline (it does not exist in release builds). Grant the activity-recognition permission first, then:

```
adb shell am broadcast -n com.example.stepcounterdemo/.debug.FakeStepReceiver -a com.example.stepcounterdemo.debug.FAKE_SENSOR --ez enabled true
adb shell am broadcast -n com.example.stepcounterdemo/.debug.FakeStepReceiver -a com.example.stepcounterdemo.debug.FAKE_WALK --ei steps 600 --el duration_ms 600000 --el ended_ago_ms 3600000
```

The first command switches tracking to the fake source and resets the sensor baseline (use `--ez enabled false` to go back to the hardware sensor). The second emits 600 steps spread over 10 minutes that ended one hour ago; `duration_ms` defaults to `steps * 500` and `ended_ago_ms` to 0. The first reading after enabling only establishes the baseline. Walks must be emitted in time order: readings not newer than the stored anchor are ignored, so a walk that overlaps or precedes the previous one is partly or wholly dropped (the receiver logs a warning).

## Deployment notes (managed devices)

- Grant **Physical activity** and **Notifications** permissions.
- Exempt the app from battery optimisation, either in Settings → Fix or through your device-management (MDM) policy.
