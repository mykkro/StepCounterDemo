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

## Deployment notes (managed devices)

- Grant **Physical activity** and **Notifications** permissions.
- Exempt the app from battery optimisation, either in Settings → Fix or through your device-management (MDM) policy.
