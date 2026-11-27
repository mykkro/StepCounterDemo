# StepCounterDemo

An Android app (minSdk 29, Android 10+) that counts steps all the time using the hardware `TYPE_STEP_COUNTER` sensor, stores them as time windows, shows daily, weekly, monthly and date-range statistics, exports CSV, and syncs to a REST server (API v1.1). It does not need Google Play services.

## Features

- **Always-on, low-power tracking.** A foreground service uses hardware sensor batching (CPU wakes about every 5 minutes) and restarts after a reboot. Steps taken while the app is closed are counted and attributed to the time they happened.
- **Statistics.**
  - Today: total, optional daily-goal ring, hourly chart.
  - History: Day (hourly), Week, Month and Range (daily) views, with totals, averages, best day and peak hour.
- **CSV export.** Hourly (`date,hour,steps`), daily (`date,steps`) or raw windows (`start,end,steps,synced`). Save through the system file picker or share.
- **Server sync.** Closed windows are merged into records of 5 minutes or more and uploaded every 30 minutes over a network connection, or on demand. Retries are idempotent: each record has a GUID that never changes. Connection problems are shown as readable messages.
- **Security.** The API token and the session JWT are encrypted with an Android Keystore key, and backups are disabled.
- **Languages.** Czech and English (switch in Settings).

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
| `tracking` | Foreground service, boot receiver, reading → window logic, sensor mode switching |
| `data` | Room database, v1 migration |
| `stats` | Hourly/daily bucketing and summaries |
| `export` | CSV formatting and writing |
| `sync` | API client, credentials, coalescing, sync engine, WorkManager |
| `ui` | Compose screens and components |
| `debug` (debug builds only) | Fake step sensor for emulators |

Design: [docs/superpowers/specs/2026-11-25-step-counter-v2-design.md](docs/superpowers/specs/2026-11-25-step-counter-v2-design.md) · Server API: [server/1.1/API.md](server/1.1/API.md)

## Requirements

- **Android Studio**, a recent stable version that supports Android Gradle Plugin 9.1.
- **JDK 21** for Gradle. Android Studio's bundled JDK (JBR) works. The toolchain is pinned in `gradle/gradle-daemon-jvm.properties` and downloaded automatically if missing.
- **Android SDK 36**, installed through the SDK Manager.
- A phone with a **hardware step counter** to test real tracking. Emulators don't have one (see [Testing on an emulator](#testing-on-an-emulator-debug-builds)).

## Run from Android Studio

### Open the project

1. **File → Open…** and select the repository root (the folder containing `settings.gradle.kts`).
2. Let the Gradle sync finish. If Android Studio asks, accept its JDK (**Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK**, using the bundled JBR or another JDK 21).
3. If the sync fails with `PKIX path building failed`, an antivirus or corporate proxy is intercepting HTTPS. Add its root certificate to the JDK's trust store, or disable HTTPS scanning for Gradle/Java.

### Run on an emulator

1. **Tools → Device Manager → Create Virtual Device**, pick a phone with an API 29+ system image (API 36 recommended), and start it.
2. Select the `app` run configuration and the emulator in the toolbar, then click **Run ▶** (Shift+F10).
3. Accept the *Physical activity* and *Notifications* prompts.
4. Today shows "This device has no hardware step counter", because emulators have no step sensor. To exercise tracking, use the fake sensor described below.

### Run on a real phone

1. On the phone, enable **Developer options** (tap *Settings → About phone → Build number* seven times), then turn on **USB debugging**, or **Wireless debugging** for Wi-Fi.
2. Connect it by USB and allow the debugging prompt on the phone. For wireless, use **Device Manager → Pair Devices Using Wi-Fi**.
3. Select the phone in the toolbar and click **Run ▶**.
4. Grant *Physical activity* and *Notifications*. In **Settings → Tracking**, tap **Fix** to exempt the app from battery optimisation.
5. The tracking notification appears and steps start counting. Open History after a walk to check the hourly attribution.

Debug builds allow plain-HTTP servers (useful for a local test server). Release builds require HTTPS.

## Build, test and deploy

### From the command line

```bash
./gradlew :app:assembleDebug          # debug APK  → app/build/outputs/apk/debug/app-debug.apk
./gradlew :app:testDebugUnitTest      # unit tests (JVM + Robolectric)
./gradlew :app:lintDebug              # lint
./gradlew :app:assembleRelease        # unsigned release APK (sign it before installing)
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

In Android Studio, unit tests run from the Project view: right-click `app/src/test` → **Run 'Tests in…'**.

### Release build (signed APK / App Bundle)

The project has no signing configuration in Gradle, so keys stay out of the repository. To produce an installable release:

1. **Build → Generate Signed App Bundle or APK…**
2. Choose **APK** for direct install or MDM distribution, or **Android App Bundle** for a store.
3. Create a new keystore or select an existing one. Keep the keystore and its passwords safe: every future update must be signed with the same key.
4. Select the **release** build variant and finish. Android Studio shows a link to the output (`app/release/`).
5. Before each release, raise `versionCode` (and `versionName`) in `app/build.gradle.kts`, so devices accept the update.

### Deploying to managed devices

- Distribute the signed release APK through your MDM (no Google Play services needed), or install it with `adb install -r app-release.apk`.
- Grant **Physical activity** and **Notifications**, either on the device or through an MDM runtime-permission policy.
- Exempt the app from battery optimisation (Settings → **Fix** in the app, or an MDM policy). Otherwise some vendors stop the tracking service.
- Configure the server in the app's **Settings → Server**: type the server URL, paste the API token generated for the user on the server, then use **Test Connection** and **Save**. The server must implement API 1.1 or newer. Sync then runs every 30 minutes on any network.
- History and credentials are not backed up. Use **Settings → Export all (CSV)** to keep the data before resetting or replacing a device.

## Testing on an emulator (debug builds)

Emulators have no step sensor. Debug builds include a receiver that feeds fake readings into the real tracking pipeline. It does not exist in release builds. Grant the activity-recognition permission first, then run (from Android Studio's **Terminal** tab, or any shell with `adb` on the PATH):

```
adb shell am broadcast -n com.example.stepcounterdemo/.debug.FakeStepReceiver -a com.example.stepcounterdemo.debug.FAKE_SENSOR --ez enabled true
adb shell am broadcast -n com.example.stepcounterdemo/.debug.FakeStepReceiver -a com.example.stepcounterdemo.debug.FAKE_WALK --ei steps 600 --el duration_ms 600000 --el ended_ago_ms 3600000
```

- The first command switches tracking to the fake source and resets the sensor baseline. Use `--ez enabled false` to go back to the hardware sensor.
- The second command emits 600 steps spread over 10 minutes that ended one hour ago. `duration_ms` defaults to `steps * 500`, and `ended_ago_ms` defaults to 0.
- The first reading after enabling only sets the baseline, so start with a small walk further in the past (e.g. `--ei steps 1 --el ended_ago_ms 10800000`).
- Send walks in time order. Readings that are not newer than the stored position are ignored, so a walk that overlaps or comes before the previous one is partly or wholly dropped. The receiver logs a warning when that happens (`adb logcat -s FakeStepReceiver`).

## Server test client

`server/1.0/test-client/` contains a Python client for checking a server against API v1.0 (username/password auth) independently of the app; it has not been updated for 1.1. See its README.
