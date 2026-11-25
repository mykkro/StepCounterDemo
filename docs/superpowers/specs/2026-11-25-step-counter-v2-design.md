# Step Counter v2 — Design Spec

**Date:** 2026-11-25
**Status:** Approved in brainstorming, pending written-spec review

## 1. Goals

1. Know every step counted by the hardware `TYPE_STEP_COUNTER` sensor, including while the UI is closed and across reboots, with accurate hourly attribution.
2. Be energy-friendly while tracking (hardware sensor batching, no busy timers).
3. Show statistics: today, per day (hourly), per week/month (daily), arbitrary date range.
4. Export statistics to CSV directly from the app.
5. Sync to the existing server API v1.0 without server changes, fixing the data-loss bugs of the current sync.

## 2. Context and constraints

- Distribution: outside Google Play, enterprise/managed devices, Google Play services **may be absent**. No Recording API, no reliance on Health Connect.
- Server API v1.0 (`server/1.0/API.md`) is append-only: records are identified by a client GUID; resending a GUID returns `DUPLICATE`, no update. The server stores raw windows; aggregation is out of the server's current scope.
- `minSdk` raised 24 → **29**; `targetSdk` 36.
- UI languages: Czech and English (kept).

### Problems in the current app (v1) this design fixes

| # | Problem | Location |
|---|---|---|
| P1 | Steps outside a manual Start/Stop session are lost (first sensor reading discarded as baseline, no persisted anchor) | `service/StepCounterService.kt` |
| P2 | Energy: `SENSOR_DELAY_FASTEST`, 1 s coroutine ticker, notification rebuilt on every step, no batching | `service/StepCounterService.kt` |
| P3 | Sync watermark `last_synced_hour` can advance over the current, partial hour → later steps in that hour never sent | `StepCounterViewModel.sync()` |
| P4 | Deterministic per-hour GUID → a re-sent hour with a higher count is `DUPLICATE`, server keeps stale value | `SyncRepository.submitBatch()` |
| P5 | Password and JWT stored in plaintext SharedPreferences; `allowBackup=true` | `SettingsViewModel`, manifest |
| P6 | `onUpgrade` drops the table → all history lost on schema change | `data/StepDatabase.kt` |
| P7 | Only a 24 h chart; no CSV export; manual sync only | UI |
| P8 | Outdated dependencies (core-ktx 1.10, Compose BOM 2024.09, lifecycle 2.6, navigation 2.7) | `gradle/libs.versions.toml` |

## 3. Architecture

| Unit | Responsibility | Depends on |
|---|---|---|
| `StepTrackingService` | Always-on foreground service (`foregroundServiceType="health"`). Registers `TYPE_STEP_COUNTER` with `maxReportLatencyUs = 5 min`. Forwards each reading to `StepRecorder`, persists result. Silent, low-importance notification updated at most once per minute. | `StepRecorder`, `StepStore` |
| `BootReceiver` | On `BOOT_COMPLETED` and `MY_PACKAGE_REPLACED`, starts the service (unless tracking paused). | — |
| `StepRecorder` | **Pure Kotlin.** `(reading, lastAnchor) → RecordResult(window?, newAnchor)`. Handles baseline, reboot, invalid deltas. | — |
| `StepStore` | Room database: windows + anchor. SQL for unsynced/merge candidates and raw ranges. | Room |
| `StatsRepository` | Builds Today/Day/Week/Month/Range models as `Flow`s by loading windows and bucketing them with `WindowBucketer`. | `StepStore`, `WindowBucketer` |
| `WindowBucketer` | **Pure Kotlin.** Splits windows into hourly/daily buckets in a given `ZoneId`, proportionally by time overlap; integer rounding preserves totals. | — |
| `SyncWorker` | WorkManager periodic (30 min, `NetworkType.CONNECTED`) + one-off "Sync now". | `WindowCoalescer`, `ApiClient`, `StepStore`, `CredentialStore` |
| `WindowCoalescer` | **Pure Kotlin.** Merges adjacent closed windows into ≥ 5 min windows; never across a gap or reboot. | — |
| `ApiClient` | HTTP calls to API v1.0 (version, auth, submit batch). OkHttp + org.json. Evolves from current `SyncRepository`. | OkHttp |
| `CredentialStore` | Host, username (plain prefs); password and JWT encrypted with an AES-GCM key in Android Keystore. | Android Keystore |
| `CsvExporter` | **Pure Kotlin** formatting of hourly/daily/raw rows; thin Android wrapper writes via SAF `CreateDocument` or share intent. | `StatsRepository` |
| UI (Compose) | `TodayScreen`, `HistoryScreen` (Day/Week/Month/Range tabs), `SettingsScreen`; reusable `BarChart` (Canvas). | ViewModels |

Hourly/daily totals are **derived**, never stored. A window is the single source of truth and the unit of sync.

## 4. Data model (Room)

```sql
step_window(
  id          INTEGER PRIMARY KEY AUTOINCREMENT,
  start_ms    INTEGER NOT NULL,   -- wall-clock epoch ms
  end_ms      INTEGER NOT NULL,   -- > start_ms
  steps       INTEGER NOT NULL,   -- >= 0
  boot_count  INTEGER NOT NULL,   -- Settings.Global.BOOT_COUNT at recording
  sync_guid   TEXT    NULL,       -- assigned when coalesced into an upload unit
  synced_at   INTEGER NULL,       -- epoch ms when server accepted
  sync_error  TEXT    NULL        -- MALFORMED / CLIENT_MISMATCH detail
)
INDEX (start_ms), INDEX (synced_at)

sensor_anchor(               -- exactly one row
  id            INTEGER PRIMARY KEY CHECK (id = 1),
  last_total    INTEGER NOT NULL,  -- sensor cumulative value
  last_elapsed  INTEGER NOT NULL,  -- SystemClock.elapsedRealtime ms
  last_wall_ms  INTEGER NOT NULL,
  boot_count    INTEGER NOT NULL
)
```

Coalesced upload units: multiple `step_window` rows sharing one `sync_guid` form one server record (`startTime = min(start_ms)`, `endTime = max(end_ms)`, `stepCount = sum(steps)`).

**Migration from v1** (`hourly_steps`): Room database uses a new file name; on first launch, if legacy `step_db` exists, each row `(hourKey, stepCount)` becomes a window `[hourKey·3600000, (hourKey+1)·3600000)` with `synced_at = now` if `hourKey <= last_synced_hour` from prefs, otherwise unsynced. Legacy rows that are unsynced receive the same deterministic GUID v1 would have used (`nameUUIDFromBytes("$deviceGuid:$hourKey")`) so no double counting occurs if v1 already sent them partially. (Known, accepted limitation: if v1 sent a partial hour, the server keeps the partial value — the remainder of that single hour is not recoverable under API v1.0.) Legacy file deleted after successful migration. From then on, schema changes use Room `Migration`s; destructive fallback is **not** enabled.

## 5. Tracking

### 5.1 Service lifecycle

- Started from the app on first launch after permissions (`ACTIVITY_RECOGNITION`, `POST_NOTIFICATIONS`) are granted, and by `BootReceiver`.
- `START_STICKY`. Settings switch "Pause tracking" stops the service and suppresses `BootReceiver`.
- Notification: channel importance `LOW`, ongoing, shows today's total; updated at most once per 60 s.
- Settings shows battery-optimisation state (`PowerManager.isIgnoringBatteryOptimizations`) with a button to `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` (permission `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; acceptable for non-Play distribution; MDM can whitelist).

### 5.2 Sensor registration

- Background: `registerListener(listener, sensor, SENSOR_DELAY_NORMAL, maxReportLatencyUs = 300_000_000)`. If `sensor.fifoMaxEventCount == 0` (no batching), still use the same call; the OS delivers per event — acceptable.
- While the UI is in the foreground, the service re-registers with `maxReportLatencyUs = 0` for live counts, and reverts when the UI goes to background (signalled via a `StateFlow` in a process-wide `TrackingController`).
- On UI open, the service calls `SensorManager.flush(listener)` so the latest batched steps appear immediately.

### 5.3 `StepRecorder` rules

Input: `Reading(total: Long, elapsedMs: Long, wallMs: Long, bootCount: Int)`; anchor may be null.

| Case | Result |
|---|---|
| No anchor | Store anchor, no window |
| `bootCount != anchor.bootCount` or `total < anchor.lastTotal` | Reboot/reset: new anchor; if `total > 0` and boot changed, emit window `[bootWallMs, wallMs)` with `total` steps, where `bootWallMs = wallMs - elapsedMs` (steps since boot, before service started) |
| `delta = total - lastTotal == 0` | Update anchor timestamps only, no window |
| `delta > 0` and plausible | Window `[wallMs - (elapsedMs - anchor.lastElapsed), wallMs)` with `delta` — start derived from monotonic elapsed time, not `anchor.lastWallMs`, so wall-clock changes don't distort duration |
| `delta / durationSec > 5` (implausible) | Clamp to `durationSec × 5`, log warning |

Sensor event timestamps (`event.timestamp`, ns since boot) are used for `elapsedMs` so batched events get correct times.

Steps taken between a reboot and the service restart are attributed to the window from boot time to the first reading — accurate total, approximate placement.

## 6. Statistics

- **Today:** total, optional goal ring, 24 hourly bars (00–23 local).
- **History / Day:** date picker, 24 hourly bars, total, peak hour.
- **History / Week, Month:** daily bars, total, average per day, best day.
- **History / Range:** from–to date pickers, daily bars, totals, **Export CSV** button.
- Bucketing via `WindowBucketer` in the device's current `ZoneId`. DST days have 23/25 hourly buckets.
- Proportional split: `steps × overlap / duration`, using largest-remainder rounding so bucket sums equal window steps.
- Daily goal: optional, default **off**; when on, default 10 000, configurable.
- Charts: one reusable Compose Canvas `BarChart` (axis labels, tap-to-show value, light/dark theme). Replaces `HourlyStepChart`.

## 7. CSV export

- Entry points: Range screen (selected range) and Settings "Export all".
- User picks granularity, then SAF `ActivityResultContracts.CreateDocument("text/csv")`; a Share action is also offered (via `FileProvider` cache file).
- UTF-8, comma separator, `\n` line endings, header row, English column names, no BOM.
- File name: `steps_<granularity>_<from>_<to>.csv`, e.g. `steps_hourly_2026-11-01_2026-11-25.csv`.

| Granularity | Columns | Example row |
|---|---|---|
| Hourly | `date,hour,steps` | `2026-11-25,14,812` |
| Daily | `date,steps` | `2026-11-25,9431` |
| Raw | `start,end,steps,synced` | `2026-11-25T14:00:03+01:00,2026-11-25T14:05:10+01:00,412,true` |

Hourly and daily exports include zero rows (continuous series). Large exports are written in a streaming fashion on `Dispatchers.IO`.

## 8. Sync

### 8.1 Scheduling

- `PeriodicWorkRequest` every 30 min, constraint `NetworkType.CONNECTED`, `ExistingPeriodicWorkPolicy.KEEP`; enqueued when credentials are saved, cancelled when cleared.
- "Sync now" = `OneTimeWorkRequest` with unique name (prevents concurrent runs; replaces current `Mutex`).

### 8.2 Algorithm

1. `GET /version`; require `>= 1.0` else fail with "incompatible server".
2. Select windows with `synced_at IS NULL AND sync_error IS NULL AND end_ms < now - 5 min`.
3. Windows without `sync_guid`: run `WindowCoalescer` — merge consecutive windows of same `boot_count` with gap ≤ 1 s until span ≥ 5 min; assign a random UUID per unit and **persist** it before sending.
4. Group by `sync_guid` into server records; send in batches of ≤ 100.
5. Response handling:

| Response | Action |
|---|---|
| guid in `accepted` (compact form → compare normalized) | `synced_at = now` |
| `DUPLICATE` | `synced_at = now` |
| `MALFORMED`, `CLIENT_MISMATCH` | `sync_error = code + detail`; shown in Settings; not retried |
| HTTP 401 | Re-authenticate once, retry batch; if auth fails → `Result.failure()`, status "auth failed" |
| HTTP 403 | `Result.failure()`, status "device rejected" |
| IOException / 5xx | `Result.retry()` (WorkManager exponential backoff) |

- JWT cached in memory and `CredentialStore`; refreshed when within 60 s of `exp`.
- `humanId` taken from JWT `sub` (as today). `device_guid` generated once, persisted.
- Sync status persisted (last success time, last error, pending count, rejected count) and shown in Settings and the Today status line.

## 9. Security

- `CredentialStore`: AES/GCM key in `AndroidKeyStore` (alias `step_creds`); password and JWT stored as Base64 ciphertext + IV in SharedPreferences. If key is invalidated, credentials are cleared and user is asked to re-enter.
- `android:allowBackup="false"`; backup/data-extraction rules exclude everything. Accepted consequence: history is not restored on a new device (CSV export is the manual path).
- Network: HTTPS expected; plain HTTP permitted only for debug builds via `networkSecurityConfig`.

## 10. Error states (UI)

| Condition | Behaviour |
|---|---|
| No `TYPE_STEP_COUNTER` sensor | Full-screen message; service never started |
| `ACTIVITY_RECOGNITION` denied | Banner on Today with link to app settings |
| Notifications denied | Service still runs; Today banner explains notification is hidden |
| Battery optimisation active | Warning in Settings + Today status line |
| Tracking paused | Today status line "Paused" |

## 11. Navigation and screens

Bottom navigation: **Today · History · Settings**.
Removed: Start/Stop button, elapsed-session timer, language flags on main screen (language moves to Settings).
Settings: server host/username/password + Test Connection + Save; daily goal; sync status + Sync now; Export all CSV; battery optimisation; pause tracking; language.

## 12. Dependencies

Update all versions in `gradle/libs.versions.toml` to current stable at implementation time. Add: Room (with KSP), WorkManager, Compose Material3 date pickers (already in M3). Keep OkHttp (upgrade within 4.x unless 5.x is stable and drop-in). No chart library.

## 13. Testing

**Unit (JVM):**
- `StepRecorder`: baseline, normal delta, zero delta, reboot via boot count, counter reset without boot change, implausible rate clamp, wall-clock jump.
- `WindowBucketer`: single-hour, hour-spanning, day-spanning windows; DST spring-forward and fall-back (`Europe/Prague`); rounding preserves totals.
- `WindowCoalescer`: merge to ≥ 5 min, no merge across gap/boot, already-guided windows untouched.
- `CsvExporter`: all three formats, zero-filled rows, ISO offsets.
- `ApiClient` + sync algorithm with `MockWebServer`: accepted, compact GUIDs, DUPLICATE, MALFORMED, 401→reauth, 403, network failure.

**Instrumented:**
- Room migration from legacy `step_db` (`hourly_steps` + `last_synced_hour`).
- `CredentialStore` encrypt/decrypt round trip.

**Manual device checklist:**
- Reboot → service restarts, steps since boot recorded.
- Doze: `adb shell dumpsys deviceidle force-idle`, walk, unforce → steps present with correct times.
- Battery: 1 h idle with tracking, `dumpsys batterystats` shows no excessive wakeups.
- Sync against real server using `server/1.0/test-client` for verification.

## 14. Implementation phases

1. Dependency / `minSdk` update; Room `StepStore` with legacy migration.
2. Always-on low-power tracking: `StepRecorder`, `StepTrackingService`, `BootReceiver`, `TrackingController`.
3. `WindowBucketer`, `StatsRepository`, Today + History screens, `BarChart`.
4. CSV export.
5. Sync rework: `WindowCoalescer`, `ApiClient`, `SyncWorker`, `CredentialStore`, Settings sync status.

Each phase leaves the app buildable and usable.

## 15. Out of scope

Calories/distance, multiple users, server-side aggregation, Health Connect integration, widgets, Excel-specific CSV variants.
