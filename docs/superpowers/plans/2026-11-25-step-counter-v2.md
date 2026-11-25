# Step Counter v2 Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Rebuild the step counter as an always-on, low-power tracker that stores raw step windows, shows day/week/month/range statistics, exports CSV, and syncs windows to the unchanged server API v1.0.

**Architecture:** A foreground service reads `TYPE_STEP_COUNTER` with hardware batching, and pure `StepRecorder` logic turns readings into windows stored in Room. Hourly and daily totals are derived by the pure `WindowBucketer`. A WorkManager `SyncWorker` merges closed windows (`WindowCoalescer`) and uploads them through `ApiClient`. Compose UI: bottom navigation with Today, History and Settings.

**Tech Stack:** Kotlin 2.2, AGP 9.1 (built-in Kotlin), Jetpack Compose + Material3, Room 2.8 (KSP), WorkManager 2.10, OkHttp 4.12, org.json, JUnit4, Robolectric 4.16, MockWebServer, kotlinx-coroutines-test.

**Spec:** [docs/superpowers/specs/2026-11-25-step-counter-v2-design.md](../specs/2026-11-25-step-counter-v2-design.md)

## Global Constraints

- `minSdk = 29`, `targetSdk = 36`, `compileSdk = 36`.
- Package root: `com.example.stepcounterdemo`; application id unchanged.
- No chart library; charts are Compose Canvas.
- No Google Play services dependencies.
- CSV: UTF-8, comma separator, `\n` line endings, header row, English column names, no BOM.
- API v1.0 only: base paths `/api/devices/stepcounter/version`, `/api/devices/auth`, `/api/devices/measurements/stepcounter`; max 100 records per batch.
- Every UI string goes in both `app/src/main/res/values/strings.xml` (Czech, default) and `app/src/main/res/values-en/strings.xml` (English).
- SharedPreferences file name stays `app_prefs` (`StepCounterApplication.PREFS`).
- Robolectric tests use `@RunWith(RobolectricTestRunner::class)` and `@Config(sdk = [35], application = android.app.Application::class)`, so the real `StepCounterApplication.onCreate` (WorkManager, migration) never runs in tests.
- Gradle runs from Git Bash with: `export JAVA_HOME="/c/Program Files/Android/Android Studio/jbr"` then `./gradlew ...` from the repo root.
- Every commit message ends with a blank line and `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Work happens on branch `feature/v2-redesign`.

## Review Focus

1. **Two sync runs at once** (periodic + "Sync now"): each window must be sent under exactly one GUID → Task 16 test `concurrent runs send each window once`.
2. **Server returns accepted GUIDs in compact (no-dash) form**: they must still match local dashed GUIDs → Task 15 `normalizeGuid` test, Task 16 fake server always answers compact.
3. **Weeks offline → more than 100 upload units**: must be sent in several batches of ≤ 100 → Task 16 test `more than 100 units are sent in batches of 100`.
4. **App open across midnight**: Today must switch to the new day without reopening → Task 6 test `observeToday emits the new date after midnight`.
5. **Fresh install with no data**: charts, summaries and exports must show zeros or a header only, not crash → Task 6 tests `empty database yields 24 zero buckets`, `days summary of all-zero days`; Task 12 test `raw export of empty range is header only`.

## File Structure

```
app/src/main/java/com/example/stepcounterdemo/
  StepCounterApplication.kt     app container (DB, repos, stores), startup wiring
  MainActivity.kt               hosts AppRoot, applies locale
  LocaleManager.kt              (unchanged)
  SettingsViewModel.kt          settings screen state
  data/
    StepWindowEntity.kt, SensorAnchorEntity.kt, StepDao.kt, AppDatabase.kt
    LegacyMigrator.kt           one-time import of v1 hourly_steps
  tracking/
    StepRecorder.kt             pure reading → window logic
    Mappers.kt                  entity <-> tracking model
    Tracking.kt                 status / start / pause helpers
    TrackingController.kt       process-wide UI-visible flag
    TrackingNotifications.kt    notification channel + builder
    StepTrackingService.kt      foreground service
    BootReceiver.kt             restart after boot/update
    PowerUtils.kt               battery-optimisation helpers
  stats/
    WindowBucketer.kt           pure window → hour/day buckets
    StatsSummary.kt             pure totals/averages/peaks
    StatsRepository.kt          Flow/suspend stats over StepDao
  settings/AppSettings.kt       daily goal preference
  export/
    CsvExporter.kt              pure CSV formatting
    CsvExportService.kt         stats → Writer
  sync/
    ApiClient.kt                HTTP API v1.0
    WindowCoalescer.kt          pure merge of windows into upload units
    SecretCipher.kt, KeystoreCipher.kt, CredentialStore.kt
    SyncEngine.kt               one sync pass
    SyncStatusStore.kt          last success / error
    SyncWorker.kt, SyncScheduler.kt
  ui/
    AppRoot.kt                  Scaffold + bottom nav + permission request
    SettingsScreen.kt
    components/BarChart.kt, Banner.kt, DatePickers.kt, Format.kt, SyncStatusText.kt
    today/TodayViewModel.kt, TodayScreen.kt
    history/Periods.kt, HistoryViewModel.kt, HistoryScreen.kt
    export/CsvExportDialog.kt
    theme/ (unchanged)
```

Deleted along the way: `StepRepository.kt`, `StepCounterViewModel.kt`, `SyncRepository.kt`, `service/StepCounterService.kt`, `ui/HourlyStepChart.kt`, `data/StepDatabase.kt`, `data/HourlyStepDao.kt`, `data/HourlyStepEntity.kt`, and their tests.

**Interim gaps (accepted on the feature branch):** from Task 9 until Task 17, manual sync and language switching are not reachable from the UI.

---

### Task 1: Upgrade build, dependencies and minSdk

**Files:**
- Modify: `gradle/libs.versions.toml` (full replacement)
- Modify: `app/build.gradle.kts` (full replacement)
- Modify: `app/src/main/AndroidManifest.xml` (one attribute)

**Interfaces:**
- Produces: version-catalog aliases used by later tasks: `libs.androidx.room.*`, `libs.androidx.work.runtime.ktx`, `libs.androidx.lifecycle.process`, `libs.androidx.lifecycle.runtime.compose`, `libs.robolectric`, `libs.androidx.test.core`, `libs.kotlinx.coroutines.test`, `libs.androidx.compose.material.icons.core`; plugins `ksp`, `room`; manifest placeholder `usesCleartextTraffic`.

- [ ] **Step 1: Replace `gradle/libs.versions.toml`**

```toml
[versions]
agp = "9.1.0"
kotlin = "2.2.10"
ksp = "2.3.0"
coreKtx = "1.17.0"
lifecycle = "2.9.4"
activityCompose = "1.11.0"
composeBom = "2025.10.01"
navigationCompose = "2.9.5"
room = "2.8.3"
work = "2.10.5"
okhttp = "4.12.0"
orgJson = "20231013"
coroutines = "1.10.2"
junit = "4.13.2"
androidxJunit = "1.3.0"
espressoCore = "3.7.0"
robolectric = "4.16"
androidxTestCore = "1.7.0"

[libraries]
androidx-core-ktx = { group = "androidx.core", name = "core-ktx", version.ref = "coreKtx" }
androidx-lifecycle-runtime-ktx = { group = "androidx.lifecycle", name = "lifecycle-runtime-ktx", version.ref = "lifecycle" }
androidx-lifecycle-runtime-compose = { group = "androidx.lifecycle", name = "lifecycle-runtime-compose", version.ref = "lifecycle" }
androidx-lifecycle-viewmodel-compose = { group = "androidx.lifecycle", name = "lifecycle-viewmodel-compose", version.ref = "lifecycle" }
androidx-lifecycle-process = { group = "androidx.lifecycle", name = "lifecycle-process", version.ref = "lifecycle" }
androidx-activity-compose = { group = "androidx.activity", name = "activity-compose", version.ref = "activityCompose" }
androidx-compose-bom = { group = "androidx.compose", name = "compose-bom", version.ref = "composeBom" }
androidx-compose-ui = { group = "androidx.compose.ui", name = "ui" }
androidx-compose-ui-graphics = { group = "androidx.compose.ui", name = "ui-graphics" }
androidx-compose-ui-tooling = { group = "androidx.compose.ui", name = "ui-tooling" }
androidx-compose-ui-tooling-preview = { group = "androidx.compose.ui", name = "ui-tooling-preview" }
androidx-compose-ui-test-manifest = { group = "androidx.compose.ui", name = "ui-test-manifest" }
androidx-compose-ui-test-junit4 = { group = "androidx.compose.ui", name = "ui-test-junit4" }
androidx-compose-material3 = { group = "androidx.compose.material3", name = "material3" }
androidx-compose-material-icons-core = { group = "androidx.compose.material", name = "material-icons-core" }
androidx-navigation-compose = { group = "androidx.navigation", name = "navigation-compose", version.ref = "navigationCompose" }
androidx-room-runtime = { group = "androidx.room", name = "room-runtime", version.ref = "room" }
androidx-room-ktx = { group = "androidx.room", name = "room-ktx", version.ref = "room" }
androidx-room-compiler = { group = "androidx.room", name = "room-compiler", version.ref = "room" }
androidx-work-runtime-ktx = { group = "androidx.work", name = "work-runtime-ktx", version.ref = "work" }
okhttp = { group = "com.squareup.okhttp3", name = "okhttp", version.ref = "okhttp" }
okhttp-mockwebserver = { group = "com.squareup.okhttp3", name = "mockwebserver", version.ref = "okhttp" }
org-json = { group = "org.json", name = "json", version.ref = "orgJson" }
kotlinx-coroutines-test = { group = "org.jetbrains.kotlinx", name = "kotlinx-coroutines-test", version.ref = "coroutines" }
junit = { group = "junit", name = "junit", version.ref = "junit" }
robolectric = { group = "org.robolectric", name = "robolectric", version.ref = "robolectric" }
androidx-test-core = { group = "androidx.test", name = "core-ktx", version.ref = "androidxTestCore" }
androidx-junit = { group = "androidx.test.ext", name = "junit", version.ref = "androidxJunit" }
androidx-espresso-core = { group = "androidx.test.espresso", name = "espresso-core", version.ref = "espressoCore" }

[plugins]
android-application = { id = "com.android.application", version.ref = "agp" }
kotlin-compose = { id = "org.jetbrains.kotlin.plugin.compose", version.ref = "kotlin" }
ksp = { id = "com.google.devtools.ksp", version.ref = "ksp" }
room = { id = "androidx.room", version.ref = "room" }
```

- [ ] **Step 2: Register the new plugins in the root `build.gradle.kts`**

```kotlin
// Top-level build file where you can add configuration options common to all sub-projects/modules.
plugins {
    alias(libs.plugins.android.application) apply false
    alias(libs.plugins.kotlin.compose) apply false
    alias(libs.plugins.ksp) apply false
    alias(libs.plugins.room) apply false
}
```

- [ ] **Step 3: Replace `app/build.gradle.kts`**

```kotlin
plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
    alias(libs.plugins.room)
}

android {
    namespace = "com.example.stepcounterdemo"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.example.stepcounterdemo"
        minSdk = 29
        targetSdk = 36
        versionCode = 2
        versionName = "2.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    buildTypes {
        debug {
            manifestPlaceholders["usesCleartextTraffic"] = "true"
        }
        release {
            isMinifyEnabled = false
            manifestPlaceholders["usesCleartextTraffic"] = "false"
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    buildFeatures {
        compose = true
    }
    testOptions {
        unitTests.isIncludeAndroidResources = true
    }
}

room {
    schemaDirectory("$projectDir/schemas")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.activity.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.core)
    implementation(libs.androidx.navigation.compose)
    implementation(libs.androidx.room.runtime)
    implementation(libs.androidx.room.ktx)
    ksp(libs.androidx.room.compiler)
    implementation(libs.androidx.work.runtime.ktx)
    implementation(libs.okhttp)

    testImplementation(libs.junit)
    testImplementation(libs.org.json)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)

    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
    androidTestImplementation(platform(libs.androidx.compose.bom))
    androidTestImplementation(libs.androidx.compose.ui.test.junit4)
    debugImplementation(libs.androidx.compose.ui.tooling)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}
```

- [ ] **Step 4: Add the cleartext placeholder to the manifest**

In `app/src/main/AndroidManifest.xml`, add this attribute to `<application>` (after `android:theme=...`):

```xml
        android:usesCleartextTraffic="${usesCleartextTraffic}"
```

- [ ] **Step 5: Build and run the existing tests**

Run: `./gradlew :app:assembleDebug :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL, existing `StepRepositoryTest` and `SyncRepositoryTest` pass.

If Gradle sync fails with a KSP error mentioning AGP 9 / built-in Kotlin, raise `ksp` in the catalog to the newest `2.3.x` release listed at https://github.com/google/ksp/releases and re-run. If old UI files (`MainActivity.kt`, `HourlyStepChart.kt`) fail to compile because of Compose API changes, make the smallest fix that compiles; both files are deleted in Task 9.

- [ ] **Step 6: Commit**

```bash
git add gradle/libs.versions.toml build.gradle.kts app/build.gradle.kts app/src/main/AndroidManifest.xml
git commit -m "build: update dependencies, minSdk 29, add Room/KSP/WorkManager/Robolectric"
```

---

### Task 2: Room database for step windows

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/data/StepWindowEntity.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/data/SensorAnchorEntity.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/data/StepDao.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/data/AppDatabase.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/data/StepDaoTest.kt`

**Interfaces:**
- Produces:
  - `data class StepWindowEntity(id: Long = 0, startMs: Long, endMs: Long, steps: Int, bootCount: Int, syncGuid: String? = null, syncedAt: Long? = null, syncError: String? = null)`
  - `data class SensorAnchorEntity(id: Int = 1, lastTotal: Long, lastElapsedMs: Long, lastWallMs: Long, bootCount: Int)`
  - `abstract class StepDao` with: `insertWindow(StepWindowEntity): Long`, `insertWindows(List<StepWindowEntity>)`, `getAnchor(): SensorAnchorEntity?`, `putAnchor(SensorAnchorEntity)`, `record(window: StepWindowEntity?, anchor: SensorAnchorEntity)`, `observeOverlapping(fromMs, toMs): Flow<List<StepWindowEntity>>`, `getOverlapping(fromMs, toMs): List<StepWindowEntity>`, `sumStepsStartingFrom(fromMs): Long`, `firstStartMs(): Long?`, `countWithBootCount(bootCount: Int): Int`, `getUnsyncedClosed(closedBeforeMs): List<StepWindowEntity>`, `assignGuid(ids: List<Long>, guid: String)`, `markSynced(guids: List<String>, syncedAt: Long)`, `markRejected(guid: String, error: String)`, `observePendingCount(): Flow<Int>`, `observeRejectedCount(): Flow<Int>` (all non-Flow methods `suspend`).
  - `AppDatabase.get(context): AppDatabase`, `AppDatabase.stepDao()`, `AppDatabase.NAME = "steps_v2.db"`.
  - "Overlapping" means `end_ms > fromMs AND start_ms < toMs`.

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/data/StepDaoTest.kt`:

```kotlin
package com.example.stepcounterdemo.data

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StepDaoTest {

    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(
            ApplicationProvider.getApplicationContext(), AppDatabase::class.java
        ).allowMainThreadQueries().build()
        dao = db.stepDao()
    }

    @After
    fun tearDown() = db.close()

    private fun w(start: Long, end: Long, steps: Int = 10, boot: Int = 1) =
        StepWindowEntity(startMs = start, endMs = end, steps = steps, bootCount = boot)

    private fun anchor(total: Long) =
        SensorAnchorEntity(lastTotal = total, lastElapsedMs = 1, lastWallMs = 100, bootCount = 1)

    @Test
    fun `record inserts window and upserts the single anchor`() = runTest {
        assertNull(dao.getAnchor())
        dao.record(w(0, 100), anchor(10))
        dao.record(null, anchor(20))

        assertEquals(1, dao.getOverlapping(0, 1_000).size)
        assertEquals(20L, dao.getAnchor()!!.lastTotal)
    }

    @Test
    fun `getOverlapping excludes windows that only touch the range`() = runTest {
        dao.insertWindows(listOf(w(0, 100), w(100, 200), w(200, 300)))

        val result = dao.getOverlapping(100, 200)

        assertEquals(listOf(100L), result.map { it.startMs })
    }

    @Test
    fun `getUnsyncedClosed excludes open, synced and rejected windows`() = runTest {
        dao.insertWindows(
            listOf(
                w(0, 100),
                w(100, 200).copy(syncedAt = 5),
                w(200, 300).copy(syncError = "MALFORMED"),
                w(300, 1_000),
            )
        )

        val result = dao.getUnsyncedClosed(closedBeforeMs = 500)

        assertEquals(listOf(0L), result.map { it.startMs })
    }

    @Test
    fun `markSynced and markRejected act on every window sharing a guid`() = runTest {
        dao.insertWindows(listOf(w(0, 100), w(100, 200), w(200, 300)))
        val ids = dao.getOverlapping(0, 1_000).map { it.id }
        dao.assignGuid(ids.take(2), "g1")
        dao.assignGuid(listOf(ids[2]), "g2")

        dao.markSynced(listOf("g1"), syncedAt = 99)
        dao.markRejected("g2", "MALFORMED: bad")

        val all = dao.getOverlapping(0, 1_000)
        assertEquals(listOf(99L, 99L, null), all.map { it.syncedAt })
        assertEquals("MALFORMED: bad", all[2].syncError)
        assertEquals(0, dao.observePendingCount().first())
        assertEquals(1, dao.observeRejectedCount().first())
    }

    @Test
    fun `sum, first start and boot count queries`() = runTest {
        dao.insertWindows(listOf(w(50, 100, steps = 5, boot = -1), w(200, 300, steps = 7), w(400, 500, steps = 11)))

        assertEquals(18L, dao.sumStepsStartingFrom(200))
        assertEquals(50L, dao.firstStartMs())
        assertEquals(1, dao.countWithBootCount(-1))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.data.StepDaoTest"`
Expected: FAIL, compilation errors (`AppDatabase`, `StepDao` unresolved).

- [ ] **Step 3: Create the entities**

`data/StepWindowEntity.kt`:

```kotlin
package com.example.stepcounterdemo.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/** Steps counted between [startMs] and [endMs] (wall-clock epoch ms). Unit of storage and sync. */
@Entity(
    tableName = "step_window",
    indices = [Index("start_ms"), Index("synced_at"), Index("sync_guid")]
)
data class StepWindowEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    @ColumnInfo(name = "start_ms") val startMs: Long,
    @ColumnInfo(name = "end_ms") val endMs: Long,
    val steps: Int,
    @ColumnInfo(name = "boot_count") val bootCount: Int,
    @ColumnInfo(name = "sync_guid") val syncGuid: String? = null,
    @ColumnInfo(name = "synced_at") val syncedAt: Long? = null,
    @ColumnInfo(name = "sync_error") val syncError: String? = null,
)
```

`data/SensorAnchorEntity.kt`:

```kotlin
package com.example.stepcounterdemo.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/** The last sensor reading that was turned into a window. Exactly one row (id = 1). */
@Entity(tableName = "sensor_anchor")
data class SensorAnchorEntity(
    @PrimaryKey val id: Int = 1,
    @ColumnInfo(name = "last_total") val lastTotal: Long,
    @ColumnInfo(name = "last_elapsed_ms") val lastElapsedMs: Long,
    @ColumnInfo(name = "last_wall_ms") val lastWallMs: Long,
    @ColumnInfo(name = "boot_count") val bootCount: Int,
)
```

- [ ] **Step 4: Create the DAO**

`data/StepDao.kt`:

```kotlin
package com.example.stepcounterdemo.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
abstract class StepDao {

    @Insert
    abstract suspend fun insertWindow(window: StepWindowEntity): Long

    @Insert
    abstract suspend fun insertWindows(windows: List<StepWindowEntity>)

    @Query("SELECT * FROM sensor_anchor WHERE id = 1")
    abstract suspend fun getAnchor(): SensorAnchorEntity?

    @Upsert
    abstract suspend fun putAnchor(anchor: SensorAnchorEntity)

    /** Atomically stores an optional new window together with the new anchor. */
    @Transaction
    open suspend fun record(window: StepWindowEntity?, anchor: SensorAnchorEntity) {
        if (window != null) insertWindow(window)
        putAnchor(anchor)
    }

    @Query("SELECT * FROM step_window WHERE end_ms > :fromMs AND start_ms < :toMs ORDER BY start_ms")
    abstract fun observeOverlapping(fromMs: Long, toMs: Long): Flow<List<StepWindowEntity>>

    @Query("SELECT * FROM step_window WHERE end_ms > :fromMs AND start_ms < :toMs ORDER BY start_ms")
    abstract suspend fun getOverlapping(fromMs: Long, toMs: Long): List<StepWindowEntity>

    @Query("SELECT COALESCE(SUM(steps), 0) FROM step_window WHERE start_ms >= :fromMs")
    abstract suspend fun sumStepsStartingFrom(fromMs: Long): Long

    @Query("SELECT MIN(start_ms) FROM step_window")
    abstract suspend fun firstStartMs(): Long?

    @Query("SELECT COUNT(*) FROM step_window WHERE boot_count = :bootCount")
    abstract suspend fun countWithBootCount(bootCount: Int): Int

    @Query(
        "SELECT * FROM step_window WHERE synced_at IS NULL AND sync_error IS NULL " +
            "AND end_ms < :closedBeforeMs ORDER BY start_ms"
    )
    abstract suspend fun getUnsyncedClosed(closedBeforeMs: Long): List<StepWindowEntity>

    @Query("UPDATE step_window SET sync_guid = :guid WHERE id IN (:ids)")
    abstract suspend fun assignGuid(ids: List<Long>, guid: String)

    @Query("UPDATE step_window SET synced_at = :syncedAt WHERE sync_guid IN (:guids)")
    abstract suspend fun markSynced(guids: List<String>, syncedAt: Long)

    @Query("UPDATE step_window SET sync_error = :error WHERE sync_guid = :guid")
    abstract suspend fun markRejected(guid: String, error: String)

    @Query("SELECT COUNT(*) FROM step_window WHERE synced_at IS NULL AND sync_error IS NULL")
    abstract fun observePendingCount(): Flow<Int>

    @Query("SELECT COUNT(DISTINCT sync_guid) FROM step_window WHERE sync_error IS NOT NULL")
    abstract fun observeRejectedCount(): Flow<Int>
}
```

- [ ] **Step 5: Create the database**

`data/AppDatabase.kt`:

```kotlin
package com.example.stepcounterdemo.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [StepWindowEntity::class, SensorAnchorEntity::class],
    version = 1,
    exportSchema = true
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun stepDao(): StepDao

    companion object {
        const val NAME = "steps_v2.db"

        @Volatile
        private var instance: AppDatabase? = null

        /** Schema changes must add a Migration; destructive fallback is deliberately not enabled. */
        fun get(context: Context): AppDatabase =
            instance ?: synchronized(this) {
                instance ?: Room.databaseBuilder(
                    context.applicationContext, AppDatabase::class.java, NAME
                ).build().also { instance = it }
            }
    }
}
```

- [ ] **Step 6: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.data.StepDaoTest"`
Expected: PASS (5 tests). `app/schemas/com.example.stepcounterdemo.data.AppDatabase/1.json` is generated.

- [ ] **Step 7: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/data/StepWindowEntity.kt app/src/main/java/com/example/stepcounterdemo/data/SensorAnchorEntity.kt app/src/main/java/com/example/stepcounterdemo/data/StepDao.kt app/src/main/java/com/example/stepcounterdemo/data/AppDatabase.kt app/src/test/java/com/example/stepcounterdemo/data/StepDaoTest.kt app/schemas
git commit -m "feat: add Room database for step windows and sensor anchor"
```

---

### Task 3: Legacy v1 data migrator

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/data/LegacyMigrator.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/data/LegacyMigratorTest.kt`

**Interfaces:**
- Consumes: `StepDao.insertWindows`, `StepDao.countWithBootCount`, `StepDao.getOverlapping` (test).
- Produces: `class LegacyMigrator(context: Context, dao: StepDao, prefs: SharedPreferences, clock: () -> Long = System::currentTimeMillis)` with `suspend fun migrateIfNeeded()`; constant `LegacyMigrator.LEGACY_BOOT_COUNT = -1`. Wired into the app in Task 9 (not before, because the old service still writes the legacy DB until then).

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/data/LegacyMigratorTest.kt`:

```kotlin
package com.example.stepcounterdemo.data

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class LegacyMigratorTest {

    private val context: Context = ApplicationProvider.getApplicationContext()
    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao
    private lateinit var prefs: SharedPreferences
    private val now = 1_000_000_000L
    private val hour = 3_600_000L

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).allowMainThreadQueries().build()
        dao = db.stepDao()
        prefs = context.getSharedPreferences("test_prefs", Context.MODE_PRIVATE)
        prefs.edit().clear().putString("device_guid", "dev-1").commit()
        context.deleteDatabase(LegacyMigrator.LEGACY_DB_NAME)
    }

    @After
    fun tearDown() = db.close()

    private fun createLegacyDb(rows: List<Pair<Long, Int>>) {
        val file = context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME)
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file, null).use { legacy ->
            legacy.execSQL("CREATE TABLE hourly_steps (hourKey INTEGER PRIMARY KEY, stepCount INTEGER NOT NULL DEFAULT 0)")
            rows.forEach { legacy.execSQL("INSERT INTO hourly_steps VALUES (?, ?)", arrayOf<Any>(it.first, it.second)) }
        }
    }

    private fun migrator() = LegacyMigrator(context, dao, prefs, clock = { now })

    private suspend fun allWindows() = dao.getOverlapping(Long.MIN_VALUE, Long.MAX_VALUE)

    @Test
    fun `no legacy database is a no-op`() = runTest {
        migrator().migrateIfNeeded()
        assertTrue(allWindows().isEmpty())
    }

    @Test
    fun `rows become hour windows split by sync watermark`() = runTest {
        prefs.edit().putLong("last_synced_hour", 101).commit()
        createLegacyDb(listOf(100L to 50, 101L to 60, 102L to 70, 103L to 0))

        migrator().migrateIfNeeded()

        val windows = allWindows()
        assertEquals(listOf(100L * hour, 101L * hour, 102L * hour), windows.map { it.startMs })
        assertEquals(listOf(101L * hour, 102L * hour, 103L * hour), windows.map { it.endMs })
        assertEquals(listOf(50, 60, 70), windows.map { it.steps })
        assertEquals(listOf(now, now, null), windows.map { it.syncedAt })
        assertEquals(
            UUID.nameUUIDFromBytes("dev-1:102".toByteArray()).toString(),
            windows[2].syncGuid
        )
        assertTrue(windows.all { it.bootCount == LegacyMigrator.LEGACY_BOOT_COUNT })
        assertFalse(context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME).exists())
        assertFalse(prefs.contains("last_synced_hour"))
    }

    @Test
    fun `without watermark every row is unsynced`() = runTest {
        createLegacyDb(listOf(100L to 50))

        migrator().migrateIfNeeded()

        assertNull(allWindows().single().syncedAt)
    }

    @Test
    fun `rerun after interrupted migration does not duplicate`() = runTest {
        createLegacyDb(listOf(100L to 50))
        dao.insertWindows(
            listOf(StepWindowEntity(startMs = 100 * hour, endMs = 101 * hour, steps = 50, bootCount = LegacyMigrator.LEGACY_BOOT_COUNT))
        )

        migrator().migrateIfNeeded()

        assertEquals(1, allWindows().size)
        assertFalse(context.getDatabasePath(LegacyMigrator.LEGACY_DB_NAME).exists())
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.data.LegacyMigratorTest"`
Expected: FAIL, `LegacyMigrator` unresolved.

- [ ] **Step 3: Implement**

`data/LegacyMigrator.kt`:

```kotlin
package com.example.stepcounterdemo.data

import android.content.Context
import android.content.SharedPreferences
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import android.util.Log
import java.util.UUID

/**
 * One-time import of v1 `step_db.hourly_steps` rows as one-hour windows.
 * Hours at or before v1's `last_synced_hour` watermark are marked synced. The others keep
 * v1's deterministic GUID so a partially sent hour is never double counted on the server.
 */
class LegacyMigrator(
    private val context: Context,
    private val dao: StepDao,
    private val prefs: SharedPreferences,
    private val clock: () -> Long = System::currentTimeMillis,
) {

    suspend fun migrateIfNeeded() {
        val file = context.getDatabasePath(LEGACY_DB_NAME)
        if (!file.exists()) return
        // A previous run may have inserted rows and died before deleting the file.
        if (dao.countWithBootCount(LEGACY_BOOT_COUNT) == 0) {
            val windows = readLegacyWindows(file.path)
            if (windows.isNotEmpty()) dao.insertWindows(windows)
        }
        context.deleteDatabase(LEGACY_DB_NAME)
        prefs.edit().remove(KEY_LAST_SYNCED_HOUR).apply()
    }

    private fun readLegacyWindows(path: String): List<StepWindowEntity> {
        val deviceGuid = prefs.getString("device_guid", "") ?: ""
        val hasWatermark = prefs.contains(KEY_LAST_SYNCED_HOUR)
        val lastSyncedHour = prefs.getLong(KEY_LAST_SYNCED_HOUR, Long.MIN_VALUE)
        val now = clock()
        val rows = mutableListOf<Pair<Long, Int>>()
        try {
            SQLiteDatabase.openDatabase(path, null, SQLiteDatabase.OPEN_READONLY).use { legacy ->
                legacy.rawQuery(
                    "SELECT hourKey, stepCount FROM hourly_steps WHERE stepCount > 0 ORDER BY hourKey",
                    null
                ).use { c ->
                    while (c.moveToNext()) rows += c.getLong(0) to c.getInt(1)
                }
            }
        } catch (e: SQLiteException) {
            Log.w(TAG, "Legacy database unreadable, skipping import", e)
            return emptyList()
        }
        return rows.map { (hourKey, steps) ->
            StepWindowEntity(
                startMs = hourKey * HOUR_MS,
                endMs = (hourKey + 1) * HOUR_MS,
                steps = steps,
                bootCount = LEGACY_BOOT_COUNT,
                syncGuid = UUID.nameUUIDFromBytes("$deviceGuid:$hourKey".toByteArray()).toString(),
                syncedAt = if (hasWatermark && hourKey <= lastSyncedHour) now else null,
            )
        }
    }

    companion object {
        const val LEGACY_DB_NAME = "step_db"
        const val LEGACY_BOOT_COUNT = -1
        const val KEY_LAST_SYNCED_HOUR = "last_synced_hour"
        private const val HOUR_MS = 3_600_000L
        private const val TAG = "LegacyMigrator"
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.data.LegacyMigratorTest"`
Expected: PASS (4 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/data/LegacyMigrator.kt app/src/test/java/com/example/stepcounterdemo/data/LegacyMigratorTest.kt
git commit -m "feat: add one-time migrator from v1 hourly_steps to windows"
```

---

### Task 4: StepRecorder (pure reading → window logic)

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/StepRecorder.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/tracking/StepRecorderTest.kt`

**Interfaces:**
- Produces:
  - `data class SensorReading(total: Long, elapsedMs: Long, wallMs: Long, bootCount: Int)`
  - `data class Anchor(lastTotal: Long, lastElapsedMs: Long, lastWallMs: Long, bootCount: Int)`
  - `data class RecordedWindow(startMs: Long, endMs: Long, steps: Int, bootCount: Int)`
  - `data class RecordResult(window: RecordedWindow?, anchor: Anchor)`
  - `object StepRecorder { const val MAX_STEPS_PER_SECOND = 5; fun record(reading: SensorReading, anchor: Anchor?): RecordResult }`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/tracking/StepRecorderTest.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepRecorderTest {

    private fun reading(total: Long, elapsed: Long, wall: Long, boot: Int = 1) =
        SensorReading(total, elapsed, wall, boot)

    private fun anchor(total: Long, elapsed: Long, wall: Long, boot: Int = 1) =
        Anchor(total, elapsed, wall, boot)

    @Test
    fun `first reading only stores an anchor`() {
        val r = StepRecorder.record(reading(500, 10_000, 1_000_000), null)
        assertNull(r.window)
        assertEquals(anchor(500, 10_000, 1_000_000), r.anchor)
    }

    @Test
    fun `positive delta yields window spanning elapsed time`() {
        val r = StepRecorder.record(reading(600, 310_000, 1_300_000), anchor(500, 10_000, 1_000_000))
        assertEquals(RecordedWindow(1_000_000, 1_300_000, 100, 1), r.window)
        assertEquals(anchor(600, 310_000, 1_300_000), r.anchor)
    }

    @Test
    fun `zero delta yields no window but advances the anchor`() {
        val r = StepRecorder.record(reading(500, 310_000, 1_300_000), anchor(500, 10_000, 1_000_000))
        assertNull(r.window)
        assertEquals(anchor(500, 310_000, 1_300_000), r.anchor)
    }

    @Test
    fun `wall clock jump does not distort window duration`() {
        val r = StepRecorder.record(reading(600, 310_000, 50_000_000), anchor(500, 10_000, 1_000_000))
        assertEquals(RecordedWindow(49_700_000, 50_000_000, 100, 1), r.window)
    }

    @Test
    fun `reboot attributes steps since boot to a window starting at boot time`() {
        val r = StepRecorder.record(reading(120, 60_000, 2_000_000, boot = 2), anchor(9_000, 5_000_000, 1_000_000, boot = 1))
        assertEquals(RecordedWindow(1_940_000, 2_000_000, 120, 2), r.window)
        assertEquals(anchor(120, 60_000, 2_000_000, boot = 2), r.anchor)
    }

    @Test
    fun `reboot window never starts before the previous anchor`() {
        val r = StepRecorder.record(reading(120, 60_000, 2_000_000, boot = 2), anchor(9_000, 5_000_000, 1_990_000, boot = 1))
        assertEquals(RecordedWindow(1_990_000, 2_000_000, 50, 2), r.window)
    }

    @Test
    fun `reboot with zero total yields no window`() {
        val r = StepRecorder.record(reading(0, 60_000, 2_000_000, boot = 2), anchor(9_000, 5_000_000, 1_000_000, boot = 1))
        assertNull(r.window)
        assertEquals(2, r.anchor.bootCount)
    }

    @Test
    fun `counter decrease without boot change resets the baseline`() {
        val r = StepRecorder.record(reading(10, 310_000, 1_300_000), anchor(500, 10_000, 1_000_000))
        assertNull(r.window)
        assertEquals(10L, r.anchor.lastTotal)
    }

    @Test
    fun `implausible delta is clamped to max rate`() {
        val r = StepRecorder.record(reading(10_000, 60_000, 60_000), anchor(0, 0, 0))
        assertEquals(300, r.window!!.steps)
    }

    @Test
    fun `non-positive elapsed duration is treated as one second`() {
        val r = StepRecorder.record(reading(103, 10_000, 1_000_000), anchor(100, 10_000, 1_000_000))
        assertEquals(RecordedWindow(999_000, 1_000_000, 3, 1), r.window)
    }
}
```

Note on `reboot window never starts before the previous anchor`: the start is clamped to 1_990_000, so the window is 10 s long and the clamp (5 steps/s) limits it to 50 steps.

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.tracking.StepRecorderTest"`
Expected: FAIL, unresolved references.

- [ ] **Step 3: Implement**

`tracking/StepRecorder.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

/** One TYPE_STEP_COUNTER event. [elapsedMs] is time since boot; [wallMs] its wall-clock equivalent. */
data class SensorReading(val total: Long, val elapsedMs: Long, val wallMs: Long, val bootCount: Int)

data class Anchor(val lastTotal: Long, val lastElapsedMs: Long, val lastWallMs: Long, val bootCount: Int)

data class RecordedWindow(val startMs: Long, val endMs: Long, val steps: Int, val bootCount: Int)

data class RecordResult(val window: RecordedWindow?, val anchor: Anchor)

/** Turns a sensor reading plus the previous anchor into an optional window and a new anchor. */
object StepRecorder {

    const val MAX_STEPS_PER_SECOND = 5
    private const val MIN_DURATION_MS = 1_000L

    fun record(reading: SensorReading, anchor: Anchor?): RecordResult {
        val newAnchor = Anchor(reading.total, reading.elapsedMs, reading.wallMs, reading.bootCount)
        if (anchor == null) return RecordResult(null, newAnchor)

        if (reading.bootCount != anchor.bootCount) {
            if (reading.total <= 0) return RecordResult(null, newAnchor)
            val bootWallMs = reading.wallMs - reading.elapsedMs
            val start = maxOf(bootWallMs, anchor.lastWallMs)
            return RecordResult(window(start, reading.wallMs, reading.total, reading.bootCount), newAnchor)
        }

        val delta = reading.total - anchor.lastTotal
        if (delta <= 0) return RecordResult(null, newAnchor)

        val durationMs = maxOf(reading.elapsedMs - anchor.lastElapsedMs, MIN_DURATION_MS)
        val start = reading.wallMs - durationMs
        return RecordResult(window(start, reading.wallMs, delta, reading.bootCount), newAnchor)
    }

    private fun window(startMs: Long, endMs: Long, steps: Long, bootCount: Int): RecordedWindow? {
        val durationMs = maxOf(endMs - startMs, MIN_DURATION_MS)
        val start = endMs - durationMs
        val maxSteps = maxOf(1L, durationMs * MAX_STEPS_PER_SECOND / 1_000)
        return RecordedWindow(start, endMs, minOf(steps, maxSteps).toInt(), bootCount)
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.tracking.StepRecorderTest"`
Expected: PASS (10 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/tracking/StepRecorder.kt app/src/test/java/com/example/stepcounterdemo/tracking/StepRecorderTest.kt
git commit -m "feat: add StepRecorder turning sensor readings into windows"
```

---

### Task 5: WindowBucketer (pure window → hour/day buckets)

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/stats/WindowBucketer.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/stats/WindowBucketerTest.kt`

**Interfaces:**
- Produces:
  - `data class TimeWindow(startMs: Long, endMs: Long, steps: Int)`
  - `data class HourBucket(startMs: Long, endMs: Long, date: LocalDate, hourOfDay: Int, steps: Int)`
  - `data class DayBucket(date: LocalDate, steps: Int)`
  - `object WindowBucketer { fun hourly(windows: List<TimeWindow>, from: LocalDate, toInclusive: LocalDate, zone: ZoneId): List<HourBucket>; fun daily(windows: List<TimeWindow>, from: LocalDate, toInclusive: LocalDate, zone: ZoneId): List<DayBucket> }`
  - Windows are split in proportion to time overlap; rounding uses largest remainder so a window fully inside the range contributes exactly its `steps`.

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/stats/WindowBucketerTest.kt`:

```kotlin
package com.example.stepcounterdemo.stats

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class WindowBucketerTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)

    private fun at(h: Int, m: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, h, m, 0, 0, prague)
            .toInstant().toEpochMilli()

    private fun hourly(vararg w: TimeWindow, date: LocalDate = day) =
        WindowBucketer.hourly(w.toList(), date, date, prague)

    @Test
    fun `window inside one hour lands in that hour`() {
        val buckets = hourly(TimeWindow(at(10, 5), at(10, 10), 42))
        assertEquals(24, buckets.size)
        assertEquals(42, buckets[10].steps)
        assertEquals(42, buckets.sumOf { it.steps })
        assertEquals(10, buckets[10].hourOfDay)
        assertEquals(day, buckets[10].date)
    }

    @Test
    fun `window spanning an hour boundary is split proportionally`() {
        val buckets = hourly(TimeWindow(at(10, 50), at(11, 10), 100))
        assertEquals(50, buckets[10].steps)
        assertEquals(50, buckets[11].steps)
    }

    @Test
    fun `rounding preserves the window total`() {
        val buckets = hourly(TimeWindow(at(10, 0), at(13, 0), 10))
        assertEquals(10, buckets.sumOf { it.steps })
        assertEquals(listOf(4, 3, 3), buckets.subList(10, 13).map { it.steps }.sortedDescending())
    }

    @Test
    fun `only the part of a window inside the day is counted`() {
        val buckets = hourly(TimeWindow(at(23, 30, day.minusDays(1)), at(0, 30), 60))
        assertEquals(30, buckets[0].steps)
        assertEquals(30, buckets.sumOf { it.steps })
    }

    @Test
    fun `zero-step and zero-length windows are ignored`() {
        val buckets = hourly(TimeWindow(at(10), at(11), 0), TimeWindow(at(12), at(12), 5))
        assertEquals(0, buckets.sumOf { it.steps })
    }

    @Test
    fun `spring forward day has 23 hourly buckets`() {
        val buckets = hourly(date = LocalDate.of(2026, 3, 29))
        assertEquals(23, buckets.size)
        assertEquals(listOf(0, 1, 3), buckets.take(3).map { it.hourOfDay })
    }

    @Test
    fun `fall back day has 25 hourly buckets with hour 2 twice`() {
        val buckets = hourly(date = LocalDate.of(2026, 10, 25))
        assertEquals(25, buckets.size)
        assertEquals(listOf(0, 1, 2, 2, 3), buckets.take(5).map { it.hourOfDay })
    }

    @Test
    fun `daily splits a window across midnight`() {
        val days = WindowBucketer.daily(
            listOf(TimeWindow(at(23, 0), at(1, 0, day.plusDays(1)), 80)),
            day, day.plusDays(2), prague
        )
        assertEquals(listOf(40, 40, 0), days.map { it.steps })
        assertEquals(listOf(day, day.plusDays(1), day.plusDays(2)), days.map { it.date })
    }

    @Test
    fun `hourly over several days returns consecutive buckets`() {
        val buckets = WindowBucketer.hourly(emptyList(), day, day.plusDays(1), prague)
        assertEquals(48, buckets.size)
        assertEquals(day.plusDays(1), buckets[24].date)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.stats.WindowBucketerTest"`
Expected: FAIL, unresolved references.

- [ ] **Step 3: Implement**

`stats/WindowBucketer.kt`:

```kotlin
package com.example.stepcounterdemo.stats

import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import kotlin.math.floor

data class TimeWindow(val startMs: Long, val endMs: Long, val steps: Int)

data class HourBucket(val startMs: Long, val endMs: Long, val date: LocalDate, val hourOfDay: Int, val steps: Int)

data class DayBucket(val date: LocalDate, val steps: Int)

object WindowBucketer {

    fun hourly(windows: List<TimeWindow>, from: LocalDate, toInclusive: LocalDate, zone: ZoneId): List<HourBucket> {
        require(!toInclusive.isBefore(from)) { "toInclusive before from" }
        val end = toInclusive.plusDays(1).atStartOfDay(zone).toInstant()
        val bounds = ArrayList<Long>()
        var t = from.atStartOfDay(zone).toInstant()
        while (t.isBefore(end)) {
            bounds += t.toEpochMilli()
            t = t.plus(1, ChronoUnit.HOURS)
        }
        bounds += end.toEpochMilli()
        val arr = bounds.toLongArray()
        val steps = distribute(windows, arr)
        return steps.indices.map { i ->
            val local = Instant.ofEpochMilli(arr[i]).atZone(zone)
            HourBucket(arr[i], arr[i + 1], local.toLocalDate(), local.hour, steps[i])
        }
    }

    fun daily(windows: List<TimeWindow>, from: LocalDate, toInclusive: LocalDate, zone: ZoneId): List<DayBucket> {
        require(!toInclusive.isBefore(from)) { "toInclusive before from" }
        val dates = generateSequence(from) { it.plusDays(1) }.takeWhile { !it.isAfter(toInclusive) }.toList()
        val bounds = (dates + toInclusive.plusDays(1))
            .map { it.atStartOfDay(zone).toInstant().toEpochMilli() }
            .toLongArray()
        val steps = distribute(windows, bounds)
        return dates.mapIndexed { i, d -> DayBucket(d, steps[i]) }
    }

    /** Buckets are [boundaries[i], boundaries[i+1]); boundaries must be ascending. */
    internal fun distribute(windows: List<TimeWindow>, boundaries: LongArray): IntArray {
        val out = IntArray(boundaries.size - 1)
        for (w in windows) {
            val duration = w.endMs - w.startMs
            if (w.steps <= 0 || duration <= 0) continue
            val indices = ArrayList<Int>()
            val exact = ArrayList<Double>()
            var i = firstBucketIndex(boundaries, w.startMs)
            while (i < out.size && boundaries[i] < w.endMs) {
                val overlap = minOf(w.endMs, boundaries[i + 1]) - maxOf(w.startMs, boundaries[i])
                if (overlap > 0) {
                    indices += i
                    exact += w.steps.toDouble() * overlap / duration
                }
                i++
            }
            if (indices.isEmpty()) continue
            val target = Math.round(exact.sum()).toInt()
            val shares = IntArray(indices.size) { floor(exact[it]).toInt() }
            var remaining = target - shares.sum()
            for (k in indices.indices.sortedByDescending { exact[it] - shares[it] }) {
                if (remaining <= 0) break
                shares[k]++
                remaining--
            }
            indices.forEachIndexed { k, bucket -> out[bucket] += shares[k] }
        }
        return out
    }

    private fun firstBucketIndex(boundaries: LongArray, t: Long): Int {
        val pos = boundaries.binarySearch(t)
        val index = if (pos >= 0) pos else -pos - 2
        return index.coerceAtLeast(0)
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.stats.WindowBucketerTest"`
Expected: PASS (9 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/stats/WindowBucketer.kt app/src/test/java/com/example/stepcounterdemo/stats/WindowBucketerTest.kt
git commit -m "feat: add WindowBucketer for hourly and daily step totals"
```

---

### Task 6: StatsRepository and StatsSummary

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/stats/StatsSummary.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/stats/StatsRepository.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/stats/StatsSummaryTest.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/stats/StatsRepositoryTest.kt`

**Interfaces:**
- Consumes: `StepDao.observeOverlapping/getOverlapping/firstStartMs`, `WindowBucketer`.
- Produces:
  - `data class DaysSummary(total: Int, averagePerDay: Int, best: DayBucket?)`
  - `object StatsSummary { fun days(days: List<DayBucket>, today: LocalDate): DaysSummary; fun peakHour(hours: List<HourBucket>): HourBucket? }`
  - `class StatsRepository(dao: StepDao, zone: () -> ZoneId = { ZoneId.systemDefault() }, clock: () -> Long = { System.currentTimeMillis() })` with `today(): LocalDate`, `observeToday(): Flow<LocalDate>`, `observeHourly(date: LocalDate): Flow<List<HourBucket>>`, `observeDaily(from, toInclusive): Flow<List<DayBucket>>`, `suspend hourlyRange(from, toInclusive): List<HourBucket>`, `suspend dailyRange(from, toInclusive): List<DayBucket>`, `suspend rawRange(from, toInclusive): List<StepWindowEntity>`, `suspend firstDate(): LocalDate?`; `StatsRepository.millisUntilNextDay(nowMs: Long, zone: ZoneId): Long`.

- [ ] **Step 1: Write the failing tests**

`app/src/test/java/com/example/stepcounterdemo/stats/StatsSummaryTest.kt`:

```kotlin
package com.example.stepcounterdemo.stats

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDate

class StatsSummaryTest {

    private val today = LocalDate.of(2026, 11, 25)

    @Test
    fun `days summary averages only days up to today`() {
        val days = listOf(
            DayBucket(today.minusDays(1), 4_000),
            DayBucket(today, 6_000),
            DayBucket(today.plusDays(1), 0),
        )
        val s = StatsSummary.days(days, today)
        assertEquals(10_000, s.total)
        assertEquals(5_000, s.averagePerDay)
        assertEquals(DayBucket(today, 6_000), s.best)
    }

    @Test
    fun `days summary of all-zero days`() {
        val s = StatsSummary.days(listOf(DayBucket(today, 0)), today)
        assertEquals(DaysSummary(0, 0, null), s)
    }

    @Test
    fun `days summary of a fully future period`() {
        val s = StatsSummary.days(listOf(DayBucket(today.plusDays(3), 0)), today)
        assertEquals(DaysSummary(0, 0, null), s)
    }

    @Test
    fun `peak hour is null when no steps`() {
        val hours = listOf(HourBucket(0, 1, today, 0, 0), HourBucket(1, 2, today, 1, 0))
        assertNull(StatsSummary.peakHour(hours))
    }

    @Test
    fun `peak hour is the busiest hour`() {
        val hours = listOf(HourBucket(0, 1, today, 7, 10), HourBucket(1, 2, today, 8, 90))
        assertEquals(8, StatsSummary.peakHour(hours)!!.hourOfDay)
    }
}
```

`app/src/test/java/com/example/stepcounterdemo/stats/StatsRepositoryTest.kt`:

```kotlin
package com.example.stepcounterdemo.stats

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepWindowEntity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class StatsRepositoryTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)
    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao

    private fun at(h: Int, m: Int = 0, s: Int = 0, date: LocalDate = day): Long =
        ZonedDateTime.of(date.year, date.monthValue, date.dayOfMonth, h, m, s, 0, prague).toInstant().toEpochMilli()

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        dao = db.stepDao()
    }

    @After
    fun tearDown() = db.close()

    private fun repo(now: Long = at(12)) = StatsRepository(dao, { prague }, { now })

    @Test
    fun `empty database yields 24 zero buckets`() = runTest {
        val hours = repo().observeHourly(day).first()
        assertEquals(24, hours.size)
        assertEquals(0, hours.sumOf { it.steps })
        assertNull(repo().firstDate())
    }

    @Test
    fun `hourly and daily totals come from stored windows`() = runTest {
        dao.insertWindows(
            listOf(
                StepWindowEntity(startMs = at(8), endMs = at(8, 30), steps = 300, bootCount = 1),
                StepWindowEntity(startMs = at(9, 0, 0, day.plusDays(1)), endMs = at(9, 10, 0, day.plusDays(1)), steps = 50, bootCount = 1),
            )
        )
        val r = repo()

        assertEquals(300, r.observeHourly(day).first()[8].steps)
        assertEquals(listOf(300, 50), r.dailyRange(day, day.plusDays(1)).map { it.steps })
        assertEquals(listOf(300, 50), r.observeDaily(day, day.plusDays(1)).first().map { it.steps })
        assertEquals(48, r.hourlyRange(day, day.plusDays(1)).size)
        assertEquals(2, r.rawRange(day, day.plusDays(1)).size)
        assertEquals(day, r.firstDate())
        assertEquals(day, r.today())
    }

    @Test
    fun `millisUntilNextDay counts to local midnight`() {
        assertEquals(60_000L, StatsRepository.millisUntilNextDay(at(23, 59), prague))
    }

    @Test
    fun `observeToday emits the new date after midnight`() = runTest {
        var now = at(23, 59, 30)
        val repo = StatsRepository(dao, { prague }, { now })
        val dates = mutableListOf<LocalDate>()
        val job = launch { repo.observeToday().collect { dates += it } }

        runCurrent()
        assertEquals(listOf(day), dates)

        now += 31_000
        advanceTimeBy(31_001)
        runCurrent()
        assertEquals(listOf(day, day.plusDays(1)), dates)
        job.cancel()
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.stats.*"`
Expected: FAIL, `StatsSummary`, `StatsRepository` unresolved.

- [ ] **Step 3: Implement StatsSummary**

`stats/StatsSummary.kt`:

```kotlin
package com.example.stepcounterdemo.stats

import java.time.LocalDate

data class DaysSummary(val total: Int, val averagePerDay: Int, val best: DayBucket?)

object StatsSummary {

    /** Average counts only days up to [today], so a month in progress is not diluted by future days. */
    fun days(days: List<DayBucket>, today: LocalDate): DaysSummary {
        val counted = days.filter { !it.date.isAfter(today) }
        val average = if (counted.isEmpty()) 0 else counted.sumOf { it.steps } / counted.size
        val best = days.filter { it.steps > 0 }.maxByOrNull { it.steps }
        return DaysSummary(days.sumOf { it.steps }, average, best)
    }

    fun peakHour(hours: List<HourBucket>): HourBucket? =
        hours.filter { it.steps > 0 }.maxByOrNull { it.steps }
}
```

- [ ] **Step 4: Implement StatsRepository**

`stats/StatsRepository.kt`:

```kotlin
package com.example.stepcounterdemo.stats

import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepWindowEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId

class StatsRepository(
    private val dao: StepDao,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val clock: () -> Long = { System.currentTimeMillis() },
) {

    fun today(): LocalDate = Instant.ofEpochMilli(clock()).atZone(zone()).toLocalDate()

    /** Emits today's date now and again just after each local midnight. */
    fun observeToday(): Flow<LocalDate> = flow {
        while (true) {
            val now = clock()
            emit(Instant.ofEpochMilli(now).atZone(zone()).toLocalDate())
            delay(millisUntilNextDay(now, zone()) + 1_000)
        }
    }.distinctUntilChanged()

    fun observeHourly(date: LocalDate): Flow<List<HourBucket>> {
        val z = zone()
        return dao.observeOverlapping(startOf(date, z), startOf(date.plusDays(1), z))
            .map { WindowBucketer.hourly(it.toTimeWindows(), date, date, z) }
    }

    fun observeDaily(from: LocalDate, toInclusive: LocalDate): Flow<List<DayBucket>> {
        val z = zone()
        return dao.observeOverlapping(startOf(from, z), startOf(toInclusive.plusDays(1), z))
            .map { WindowBucketer.daily(it.toTimeWindows(), from, toInclusive, z) }
    }

    suspend fun hourlyRange(from: LocalDate, toInclusive: LocalDate): List<HourBucket> =
        WindowBucketer.hourly(rawRange(from, toInclusive).toTimeWindows(), from, toInclusive, zone())

    suspend fun dailyRange(from: LocalDate, toInclusive: LocalDate): List<DayBucket> =
        WindowBucketer.daily(rawRange(from, toInclusive).toTimeWindows(), from, toInclusive, zone())

    suspend fun rawRange(from: LocalDate, toInclusive: LocalDate): List<StepWindowEntity> {
        val z = zone()
        return dao.getOverlapping(startOf(from, z), startOf(toInclusive.plusDays(1), z))
    }

    suspend fun firstDate(): LocalDate? =
        dao.firstStartMs()?.let { Instant.ofEpochMilli(it).atZone(zone()).toLocalDate() }

    companion object {
        fun millisUntilNextDay(nowMs: Long, zone: ZoneId): Long {
            val now = Instant.ofEpochMilli(nowMs).atZone(zone)
            val next = now.toLocalDate().plusDays(1).atStartOfDay(zone)
            return Duration.between(now, next).toMillis()
        }

        private fun startOf(date: LocalDate, zone: ZoneId): Long =
            date.atStartOfDay(zone).toInstant().toEpochMilli()

        private fun List<StepWindowEntity>.toTimeWindows(): List<TimeWindow> =
            map { TimeWindow(it.startMs, it.endMs, it.steps) }
    }
}
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.stats.*"`
Expected: PASS (all stats tests, including Task 5's).

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/stats app/src/test/java/com/example/stepcounterdemo/stats
git commit -m "feat: add StatsRepository and StatsSummary"
```

---

### Task 7: Reusable Canvas BarChart

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/components/BarChart.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/ui/components/BarChartMathTest.kt`

**Interfaces:**
- Produces:
  - `data class BarEntry(label: String, value: Int)`
  - `object BarChartMath { fun indexAt(x: Float, width: Float, count: Int): Int?; fun niceMax(maxValue: Int): Int }`
  - `@Composable fun BarChart(entries: List<BarEntry>, modifier: Modifier = Modifier, labelEvery: Int = 1, goalLine: Int? = null)`: tapping a bar shows `"<label>: <value>"` above the chart; tapping it again hides it. The caller sets the height through `modifier`.

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/ui/components/BarChartMathTest.kt`:

```kotlin
package com.example.stepcounterdemo.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BarChartMathTest {

    @Test
    fun `indexAt maps x to bar slot`() {
        assertEquals(0, BarChartMath.indexAt(0f, 240f, 24))
        assertEquals(10, BarChartMath.indexAt(105f, 240f, 24))
        assertEquals(23, BarChartMath.indexAt(239.9f, 240f, 24))
    }

    @Test
    fun `indexAt outside chart or empty returns null`() {
        assertNull(BarChartMath.indexAt(-1f, 240f, 24))
        assertNull(BarChartMath.indexAt(240f, 240f, 24))
        assertNull(BarChartMath.indexAt(10f, 240f, 0))
    }

    @Test
    fun `niceMax rounds up to 1-2-5 steps`() {
        assertEquals(10, BarChartMath.niceMax(0))
        assertEquals(5, BarChartMath.niceMax(5))
        assertEquals(50, BarChartMath.niceMax(37))
        assertEquals(100, BarChartMath.niceMax(100))
        assertEquals(1_000, BarChartMath.niceMax(812))
        assertEquals(20_000, BarChartMath.niceMax(12_345))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.ui.components.BarChartMathTest"`
Expected: FAIL, unresolved `BarChartMath`.

- [ ] **Step 3: Implement**

`ui/components/BarChart.kt`:

```kotlin
package com.example.stepcounterdemo.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow

data class BarEntry(val label: String, val value: Int)

object BarChartMath {

    fun indexAt(x: Float, width: Float, count: Int): Int? {
        if (count <= 0 || width <= 0f || x < 0f || x >= width) return null
        return (x / (width / count)).toInt().coerceIn(0, count - 1)
    }

    /** Smallest 1/2/5 x 10^n that is >= [maxValue]; 10 when there is no data. */
    fun niceMax(maxValue: Int): Int {
        if (maxValue <= 0) return 10
        val magnitude = 10.0.pow(floor(log10(maxValue.toDouble())))
        for (step in listOf(1.0, 2.0, 5.0, 10.0)) {
            val candidate = step * magnitude
            if (candidate >= maxValue) return candidate.toInt()
        }
        return (10 * magnitude).toInt()
    }
}

@Composable
fun BarChart(
    entries: List<BarEntry>,
    modifier: Modifier = Modifier,
    labelEvery: Int = 1,
    goalLine: Int? = null,
) {
    var selected by remember(entries.size) { mutableStateOf<Int?>(null) }
    val barColor = MaterialTheme.colorScheme.primary
    val accentColor = MaterialTheme.colorScheme.tertiary
    val axisColor = MaterialTheme.colorScheme.outlineVariant
    val labelStyle = MaterialTheme.typography.labelSmall.copy(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val measurer = rememberTextMeasurer()
    val maxValue = BarChartMath.niceMax(maxOf(entries.maxOfOrNull { it.value } ?: 0, goalLine ?: 0))
    val step = labelEvery.coerceAtLeast(1)

    Column(modifier) {
        val sel = selected?.let { entries.getOrNull(it) }
        Text(
            text = sel?.let { "${it.label}: ${it.value}" } ?: " ",
            style = MaterialTheme.typography.labelLarge,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth()
        )
        Canvas(
            Modifier
                .fillMaxWidth()
                .weight(1f)
                .pointerInput(entries.size) {
                    detectTapGestures { offset ->
                        val i = BarChartMath.indexAt(offset.x, size.width.toFloat(), entries.size)
                        selected = if (i == selected) null else i
                    }
                }
        ) {
            if (entries.isEmpty()) return@Canvas
            val labelHeight = 16.dp.toPx()
            val chartHeight = size.height - labelHeight
            val slot = size.width / entries.size
            val barWidth = (slot * 0.7f).coerceAtLeast(1f)
            drawLine(axisColor, Offset(0f, chartHeight), Offset(size.width, chartHeight), strokeWidth = 1.dp.toPx())
            entries.forEachIndexed { i, e ->
                val h = chartHeight * e.value / maxValue
                drawRect(
                    color = if (i == selected) accentColor else barColor,
                    topLeft = Offset(i * slot + (slot - barWidth) / 2f, chartHeight - h),
                    size = Size(barWidth, h)
                )
                if (i % step == 0) {
                    val layout = measurer.measure(e.label, labelStyle)
                    val maxX = (size.width - layout.size.width).coerceAtLeast(0f)
                    val x = (i * slot + slot / 2f - layout.size.width / 2f).coerceIn(0f, maxX)
                    drawText(layout, topLeft = Offset(x, chartHeight + 2.dp.toPx()))
                }
            }
            goalLine?.let { g ->
                val y = chartHeight - chartHeight * g / maxValue
                drawLine(
                    accentColor, Offset(0f, y), Offset(size.width, y),
                    strokeWidth = 1.dp.toPx(),
                    pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f))
                )
            }
        }
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.ui.components.BarChartMathTest"`
Expected: PASS (3 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/ui/components/BarChart.kt app/src/test/java/com/example/stepcounterdemo/ui/components/BarChartMathTest.kt
git commit -m "feat: add reusable Canvas BarChart"
```

---

### Task 8: Always-on tracking service and boot receiver

The new service is added next to the old one. Nothing in the UI starts it yet (Task 9 does), so it is verified here through `adb`.

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/Mappers.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/TrackingController.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/Tracking.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/TrackingNotifications.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/StepTrackingService.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/BootReceiver.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt` (full replacement)
- Modify: `app/src/main/AndroidManifest.xml`
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-en/strings.xml`
- Test: `app/src/test/java/com/example/stepcounterdemo/tracking/TrackingTest.kt`

**Interfaces:**
- Consumes: `StepRecorder.record`, `StepDao.getAnchor/record/sumStepsStartingFrom`, `AppDatabase.get`.
- Produces:
  - `enum class TrackingStatus { ACTIVE, PAUSED, NO_PERMISSION, NO_SENSOR }`
  - `object Tracking { fun status(context): TrackingStatus; fun isPaused(context): Boolean; fun setPaused(context, paused: Boolean); fun startIfAllowed(context): Boolean }`
  - `object TrackingController { val uiVisible: StateFlow<Boolean>; fun setUiVisible(visible: Boolean) }`
  - `StepCounterApplication.PREFS = "app_prefs"`, `StepCounterApplication.KEY_DEVICE_GUID = "device_guid"`, properties `prefs`, `database: AppDatabase`, `stepDao: StepDao`, `deviceGuid: String`.
  - Mapping extensions `SensorAnchorEntity.toAnchor()`, `Anchor.toEntity()`, `RecordedWindow.toEntity()`.

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/tracking/TrackingTest.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import android.Manifest
import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSensor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class TrackingTest {

    private val app: Application = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        app.getSharedPreferences("app_prefs", 0).edit().clear().commit()
    }

    private fun addStepSensor() {
        val sm = app.getSystemService(SensorManager::class.java)
        shadowOf(sm).addSensor(ShadowSensor.newInstance(Sensor.TYPE_STEP_COUNTER))
    }

    @Test
    fun `no step sensor reports NO_SENSOR and does not start`() {
        assertEquals(TrackingStatus.NO_SENSOR, Tracking.status(app))
        assertFalse(Tracking.startIfAllowed(app))
    }

    @Test
    fun `missing permission reports NO_PERMISSION`() {
        addStepSensor()
        shadowOf(app).denyPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        assertEquals(TrackingStatus.NO_PERMISSION, Tracking.status(app))
    }

    @Test
    fun `paused and active states`() {
        addStepSensor()
        shadowOf(app).grantPermissions(Manifest.permission.ACTIVITY_RECOGNITION)
        assertEquals(TrackingStatus.ACTIVE, Tracking.status(app))

        Tracking.setPaused(app, true)
        assertEquals(TrackingStatus.PAUSED, Tracking.status(app))

        Tracking.setPaused(app, false)
        assertEquals(TrackingStatus.ACTIVE, Tracking.status(app))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.tracking.TrackingTest"`
Expected: FAIL, `Tracking` unresolved.

- [ ] **Step 3: Replace `StepCounterApplication.kt`**

The old `StepDatabase` is renamed to `legacyDatabase` here so `database` can be the new Room DB. The old `repository` keeps working until Task 9.

```kotlin
package com.example.stepcounterdemo

import android.app.Application
import android.content.SharedPreferences
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepDatabase
import com.example.stepcounterdemo.tracking.TrackingController
import java.util.UUID

class StepCounterApplication : Application() {

    val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    val database: AppDatabase by lazy { AppDatabase.get(this) }
    val stepDao: StepDao get() = database.stepDao()
    val deviceGuid: String get() = prefs.getString(KEY_DEVICE_GUID, "") ?: ""

    // v1 stack, removed in Task 9
    val legacyDatabase: StepDatabase by lazy { StepDatabase.getInstance(this) }
    val repository: StepRepository by lazy { StepRepository(legacyDatabase.hourlyStepDao()) }
    val syncRepository: SyncRepository by lazy { SyncRepository() }

    override fun onCreate() {
        super.onCreate()
        ensureDeviceGuid()
        observeUiVisibility()
    }

    private fun ensureDeviceGuid() {
        if (deviceGuid.isEmpty()) {
            prefs.edit().putString(KEY_DEVICE_GUID, UUID.randomUUID().toString()).apply()
        }
    }

    private fun observeUiVisibility() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> TrackingController.setUiVisible(true)
                Lifecycle.Event.ON_STOP -> TrackingController.setUiVisible(false)
                else -> Unit
            }
        })
    }

    companion object {
        const val PREFS = "app_prefs"
        const val KEY_DEVICE_GUID = "device_guid"
    }
}
```

Then run `grep -rn "\.database" app/src/main/java` and confirm nothing other than `StepCounterApplication.kt` used the old `database` property. If something does, point it to `legacyDatabase`.

- [ ] **Step 4: Create the mappers and controller**

`tracking/Mappers.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import com.example.stepcounterdemo.data.SensorAnchorEntity
import com.example.stepcounterdemo.data.StepWindowEntity

fun SensorAnchorEntity.toAnchor() = Anchor(lastTotal, lastElapsedMs, lastWallMs, bootCount)

fun Anchor.toEntity() = SensorAnchorEntity(
    lastTotal = lastTotal, lastElapsedMs = lastElapsedMs, lastWallMs = lastWallMs, bootCount = bootCount
)

fun RecordedWindow.toEntity() = StepWindowEntity(
    startMs = startMs, endMs = endMs, steps = steps, bootCount = bootCount
)
```

`tracking/TrackingController.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Process-wide signal: is any app UI visible? The service switches to live sensor delivery while true. */
object TrackingController {
    private val _uiVisible = MutableStateFlow(false)
    val uiVisible: StateFlow<Boolean> = _uiVisible

    fun setUiVisible(visible: Boolean) {
        _uiVisible.value = visible
    }
}
```

- [ ] **Step 5: Create `Tracking`**

`tracking/Tracking.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.example.stepcounterdemo.StepCounterApplication

enum class TrackingStatus { ACTIVE, PAUSED, NO_PERMISSION, NO_SENSOR }

object Tracking {

    private const val KEY_PAUSED = "tracking_paused"
    private const val TAG = "Tracking"

    fun status(context: Context): TrackingStatus {
        val sensorManager = context.getSystemService(SensorManager::class.java)
        return when {
            sensorManager?.getDefaultSensor(Sensor.TYPE_STEP_COUNTER) == null -> TrackingStatus.NO_SENSOR
            ContextCompat.checkSelfPermission(context, Manifest.permission.ACTIVITY_RECOGNITION) !=
                PackageManager.PERMISSION_GRANTED -> TrackingStatus.NO_PERMISSION
            isPaused(context) -> TrackingStatus.PAUSED
            else -> TrackingStatus.ACTIVE
        }
    }

    fun isPaused(context: Context): Boolean = prefs(context).getBoolean(KEY_PAUSED, false)

    fun setPaused(context: Context, paused: Boolean) {
        prefs(context).edit().putBoolean(KEY_PAUSED, paused).apply()
        if (paused) {
            context.stopService(Intent(context, StepTrackingService::class.java))
        } else {
            startIfAllowed(context)
        }
    }

    /** Starts the foreground service when status is ACTIVE. Safe to call repeatedly. */
    fun startIfAllowed(context: Context): Boolean {
        if (status(context) != TrackingStatus.ACTIVE) return false
        return try {
            ContextCompat.startForegroundService(context, Intent(context, StepTrackingService::class.java))
            true
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException extends IllegalStateException
            Log.w(TAG, "Tracking service cannot be started right now", e)
            false
        }
    }

    private fun prefs(context: Context) =
        context.getSharedPreferences(StepCounterApplication.PREFS, Context.MODE_PRIVATE)
}
```

- [ ] **Step 6: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.tracking.TrackingTest"`
Expected: compile errors only for `StepTrackingService` (referenced in `Tracking.kt`). Continue to Step 7 and run the test again after it.

- [ ] **Step 7: Add strings**

`values/strings.xml` (inside `<resources>`):

```xml
    <string name="notification_channel_name">Počítání kroků</string>
    <string name="notification_today_steps">Dnes %1$d kroků</string>
```

`values-en/strings.xml`:

```xml
    <string name="notification_channel_name">Step tracking</string>
    <string name="notification_today_steps">%1$d steps today</string>
```

- [ ] **Step 8: Create notifications helper**

`tracking/TrackingNotifications.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.example.stepcounterdemo.MainActivity
import com.example.stepcounterdemo.R

object TrackingNotifications {

    const val CHANNEL_ID = "tracking"
    const val NOTIFICATION_ID = 1
    private const val LEGACY_CHANNEL_ID = "step_counter_channel"

    fun createChannel(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.deleteNotificationChannel(LEGACY_CHANNEL_ID)
        val channel = NotificationChannel(
            CHANNEL_ID,
            context.getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply { setShowBadge(false) }
        manager.createNotificationChannel(channel)
    }

    fun build(context: Context, todaySteps: Long?): Notification {
        val open = PendingIntent.getActivity(
            context, 0, Intent(context, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        return NotificationCompat.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher_foreground)
            .setContentTitle(context.getString(R.string.notification_title))
            .setContentText(todaySteps?.let { context.getString(R.string.notification_today_steps, it.toInt()) })
            .setContentIntent(open)
            .setOngoing(true)
            .setSilent(true)
            .setCategory(NotificationCompat.CATEGORY_STATUS)
            .build()
    }

    fun update(context: Context, todaySteps: Long) {
        context.getSystemService(NotificationManager::class.java)
            .notify(NOTIFICATION_ID, build(context, todaySteps))
    }
}
```

- [ ] **Step 9: Create the service**

`tracking/StepTrackingService.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.data.StepDao
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDate
import java.time.ZoneId

/**
 * Always-on foreground service. Registers TYPE_STEP_COUNTER with a 5-minute hardware batch latency
 * (0 while UI is visible), debounces readings and persists them through [StepRecorder].
 */
class StepTrackingService : Service(), SensorEventListener {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val flushMutex = Mutex()
    private lateinit var dao: StepDao
    private lateinit var sensorManager: SensorManager
    private var sensor: Sensor? = null

    @Volatile
    private var latest: SensorReading? = null
    private var flushJob: Job? = null
    private var lastNotificationAt = 0L

    override fun onCreate() {
        super.onCreate()
        dao = (application as StepCounterApplication).stepDao
        sensorManager = getSystemService(SensorManager::class.java)
        sensor = sensorManager.getDefaultSensor(Sensor.TYPE_STEP_COUNTER)

        TrackingNotifications.createChannel(this)
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_HEALTH else 0
        try {
            ServiceCompat.startForeground(this, TrackingNotifications.NOTIFICATION_ID, TrackingNotifications.build(this, null), type)
        } catch (e: RuntimeException) {
            Log.w(TAG, "startForeground failed (permission revoked?)", e)
            stopSelf()
            return
        }
        if (sensor == null) {
            stopSelf()
            return
        }
        TrackingController.uiVisible.onEach { visible -> registerSensor(visible) }.launchIn(scope)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_STICKY

    override fun onBind(intent: Intent?): IBinder? = null

    private fun registerSensor(live: Boolean) {
        val s = sensor ?: return
        sensorManager.unregisterListener(this)
        val latencyUs = if (live) 0 else MAX_REPORT_LATENCY_US
        sensorManager.registerListener(this, s, SensorManager.SENSOR_DELAY_NORMAL, latencyUs)
        if (live) sensorManager.flush(this)
    }

    override fun onSensorChanged(event: SensorEvent) {
        val elapsedMs = event.timestamp / 1_000_000L
        val wallMs = System.currentTimeMillis() - (SystemClock.elapsedRealtime() - elapsedMs)
        latest = SensorReading(event.values[0].toLong(), elapsedMs, wallMs, bootCount())
        if (flushJob?.isActive != true) {
            val debounce = if (TrackingController.uiVisible.value) LIVE_FLUSH_MS else BACKGROUND_FLUSH_MS
            flushJob = scope.launch {
                delay(debounce)
                flush()
            }
        }
    }

    override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) = Unit

    private suspend fun flush() = flushMutex.withLock {
        val reading = latest ?: return@withLock
        val result = StepRecorder.record(reading, dao.getAnchor()?.toAnchor())
        dao.record(result.window?.toEntity(), result.anchor.toEntity())
        maybeUpdateNotification()
    }

    private suspend fun maybeUpdateNotification() {
        val now = SystemClock.elapsedRealtime()
        if (lastNotificationAt != 0L && now - lastNotificationAt < NOTIFICATION_INTERVAL_MS) return
        lastNotificationAt = now
        val midnight = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        TrackingNotifications.update(this, dao.sumStepsStartingFrom(midnight))
    }

    private fun bootCount(): Int = Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, 0)

    override fun onDestroy() {
        if (::sensorManager.isInitialized) sensorManager.unregisterListener(this)
        if (::dao.isInitialized) runBlocking { flush() }
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "StepTrackingService"
        private const val MAX_REPORT_LATENCY_US = 300_000_000 // 5 min
        private const val LIVE_FLUSH_MS = 2_000L
        private const val BACKGROUND_FLUSH_MS = 60_000L
        private const val NOTIFICATION_INTERVAL_MS = 60_000L
    }
}
```

- [ ] **Step 10: Create the boot receiver**

`tracking/BootReceiver.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Intent.ACTION_BOOT_COMPLETED, Intent.ACTION_MY_PACKAGE_REPLACED -> Tracking.startIfAllowed(context)
        }
    }
}
```

- [ ] **Step 11: Update the manifest**

In `app/src/main/AndroidManifest.xml` add the permission after the existing `<uses-permission>` lines:

```xml
    <uses-permission android:name="android.permission.RECEIVE_BOOT_COMPLETED" />
```

and inside `<application>`, after the existing `<service .../>`, add:

```xml
        <service
            android:name=".tracking.StepTrackingService"
            android:foregroundServiceType="health"
            android:exported="false" />

        <receiver
            android:name=".tracking.BootReceiver"
            android:exported="false">
            <intent-filter>
                <action android:name="android.intent.action.BOOT_COMPLETED" />
                <action android:name="android.intent.action.MY_PACKAGE_REPLACED" />
            </intent-filter>
        </receiver>
```

- [ ] **Step 12: Run tests and build**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL; `TrackingTest` passes (3 tests).

- [ ] **Step 13: Manual check on a device (skip if none is connected, and note it in the task report)**

```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell pm grant com.example.stepcounterdemo android.permission.ACTIVITY_RECOGNITION
adb shell am start-foreground-service -n com.example.stepcounterdemo/.tracking.StepTrackingService
adb shell dumpsys activity services com.example.stepcounterdemo | grep -i StepTrackingService
```
Expected: the service is listed as running in the foreground; a "Krokoměr" notification appears. Walk ~20 steps, wait 70 s, then `adb shell run-as com.example.stepcounterdemo ls databases` shows `steps_v2.db`.

- [ ] **Step 14: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/tracking app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt app/src/main/AndroidManifest.xml app/src/main/res/values/strings.xml app/src/main/res/values-en/strings.xml app/src/test/java/com/example/stepcounterdemo/tracking/TrackingTest.kt
git commit -m "feat: add always-on low-power StepTrackingService and boot receiver"
```

---

### Task 9: App shell, Today screen, legacy migration wiring, remove v1 stack

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/settings/AppSettings.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/components/Banner.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/components/Format.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/today/TodayViewModel.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/today/TodayScreen.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/AppRoot.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/MainActivity.kt` (full replacement)
- Modify: `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt` (full replacement)
- Modify: `app/src/main/AndroidManifest.xml` (remove old service)
- Modify: strings (both files)
- Delete: `StepRepository.kt`, `StepCounterViewModel.kt`, `service/StepCounterService.kt`, `ui/HourlyStepChart.kt`, `data/StepDatabase.kt`, `data/HourlyStepDao.kt`, `app/src/test/java/com/example/stepcounterdemo/StepRepositoryTest.kt`
- Keep for now: `data/HourlyStepEntity.kt` (still used by `SyncRepository` until Task 15)
- Test: `app/src/test/java/com/example/stepcounterdemo/settings/AppSettingsTest.kt`

**Interfaces:**
- Consumes: `StatsRepository`, `Tracking`, `TrackingStatus`, `BarChart`, `LegacyMigrator`.
- Produces:
  - `class AppSettings(prefs: SharedPreferences)` with `goal: StateFlow<Int?>` (null = goal off), `goalValue: Int`, `setGoal(enabled: Boolean, value: Int)`; constants `DEFAULT_GOAL = 10_000`, `MIN_GOAL = 100`, `MAX_GOAL = 100_000`.
  - `StepCounterApplication.stats: StatsRepository`, `StepCounterApplication.settings: AppSettings`.
  - `@Composable fun Banner(@StringRes text: Int, @StringRes action: Int? = null, onAction: (() -> Unit)? = null)`.
  - `fun formatSteps(n: Int): String`, `fun formatDateMedium(d: LocalDate): String`, `fun formatDateTimeShort(epochMs: Long): String` in `ui/components/Format.kt`.
  - `enum class TopDestination(route, label, icon)` in `AppRoot.kt` with `TODAY`, `SETTINGS` (Task 10 adds `HISTORY`).

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/settings/AppSettingsTest.kt`:

```kotlin
package com.example.stepcounterdemo.settings

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class AppSettingsTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("settings_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun `goal is off by default with 10000 preset`() {
        val s = AppSettings(prefs)
        assertNull(s.goal.value)
        assertEquals(10_000, s.goalValue)
    }

    @Test
    fun `enabling goal publishes value and clamps it`() {
        val s = AppSettings(prefs)
        s.setGoal(true, 8_000)
        assertEquals(8_000, s.goal.value)

        s.setGoal(true, 5)
        assertEquals(AppSettings.MIN_GOAL, s.goal.value)

        s.setGoal(false, 9_000)
        assertNull(s.goal.value)
        assertEquals(9_000, AppSettings(prefs).goalValue)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.settings.AppSettingsTest"`
Expected: FAIL, `AppSettings` unresolved.

- [ ] **Step 3: Implement AppSettings**

`settings/AppSettings.kt`:

```kotlin
package com.example.stepcounterdemo.settings

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

class AppSettings(private val prefs: SharedPreferences) {

    private val _goal = MutableStateFlow(readGoal())

    /** Daily step goal, or null when the goal is switched off. */
    val goal: StateFlow<Int?> = _goal

    val goalValue: Int get() = prefs.getInt(KEY_GOAL_VALUE, DEFAULT_GOAL)

    fun setGoal(enabled: Boolean, value: Int) {
        prefs.edit()
            .putBoolean(KEY_GOAL_ENABLED, enabled)
            .putInt(KEY_GOAL_VALUE, value.coerceIn(MIN_GOAL, MAX_GOAL))
            .apply()
        _goal.value = readGoal()
    }

    private fun readGoal(): Int? = if (prefs.getBoolean(KEY_GOAL_ENABLED, false)) goalValue else null

    companion object {
        const val DEFAULT_GOAL = 10_000
        const val MIN_GOAL = 100
        const val MAX_GOAL = 100_000
        private const val KEY_GOAL_ENABLED = "goal_enabled"
        private const val KEY_GOAL_VALUE = "goal_value"
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.settings.AppSettingsTest"`
Expected: PASS (2 tests).

- [ ] **Step 5: Delete the v1 stack**

```bash
git rm app/src/main/java/com/example/stepcounterdemo/StepRepository.kt \
  app/src/main/java/com/example/stepcounterdemo/StepCounterViewModel.kt \
  app/src/main/java/com/example/stepcounterdemo/service/StepCounterService.kt \
  app/src/main/java/com/example/stepcounterdemo/ui/HourlyStepChart.kt \
  app/src/main/java/com/example/stepcounterdemo/data/StepDatabase.kt \
  app/src/main/java/com/example/stepcounterdemo/data/HourlyStepDao.kt \
  app/src/test/java/com/example/stepcounterdemo/StepRepositoryTest.kt
```

In `AndroidManifest.xml` remove the old block:

```xml
        <service
            android:name=".service.StepCounterService"
            android:foregroundServiceType="health"
            android:exported="false" />
```

- [ ] **Step 6: Replace `StepCounterApplication.kt`**

```kotlin
package com.example.stepcounterdemo

import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ProcessLifecycleOwner
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.LegacyMigrator
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.settings.AppSettings
import com.example.stepcounterdemo.stats.StatsRepository
import com.example.stepcounterdemo.tracking.TrackingController
import kotlinx.coroutines.runBlocking
import java.util.UUID

class StepCounterApplication : Application() {

    val prefs: SharedPreferences by lazy { getSharedPreferences(PREFS, MODE_PRIVATE) }
    val database: AppDatabase by lazy { AppDatabase.get(this) }
    val stepDao: StepDao get() = database.stepDao()
    val stats: StatsRepository by lazy { StatsRepository(stepDao) }
    val settings: AppSettings by lazy { AppSettings(prefs) }
    val syncRepository: SyncRepository by lazy { SyncRepository() }
    val deviceGuid: String get() = prefs.getString(KEY_DEVICE_GUID, "") ?: ""

    override fun onCreate() {
        super.onCreate()
        ensureDeviceGuid()
        migrateLegacyData()
        observeUiVisibility()
    }

    private fun ensureDeviceGuid() {
        if (deviceGuid.isEmpty()) {
            prefs.edit().putString(KEY_DEVICE_GUID, UUID.randomUUID().toString()).apply()
        }
    }

    /** Runs once after upgrading from v1; the legacy DB holds at most a few thousand rows. */
    private fun migrateLegacyData() {
        try {
            runBlocking { LegacyMigrator(this@StepCounterApplication, stepDao, prefs).migrateIfNeeded() }
        } catch (e: Exception) {
            Log.e(TAG, "Legacy migration failed; will retry on next start", e)
        }
    }

    private fun observeUiVisibility() {
        ProcessLifecycleOwner.get().lifecycle.addObserver(LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> TrackingController.setUiVisible(true)
                Lifecycle.Event.ON_STOP -> TrackingController.setUiVisible(false)
                else -> Unit
            }
        })
    }

    companion object {
        const val PREFS = "app_prefs"
        const val KEY_DEVICE_GUID = "device_guid"
        private const val TAG = "StepCounterApp"
    }
}
```

- [ ] **Step 7: Add strings**

`values/strings.xml`:

```xml
    <string name="nav_today">Dnes</string>
    <string name="nav_settings">Nastavení</string>
    <string name="today_hourly_title">Po hodinách</string>
    <string name="goal_progress">%1$d %% denního cíle</string>
    <string name="status_no_sensor">Toto zařízení nemá hardwarový krokoměr.</string>
    <string name="status_no_permission">Chybí oprávnění Fyzická aktivita – kroky se nepočítají.</string>
    <string name="status_paused">Počítání kroků je pozastaveno.</string>
    <string name="status_notifications_off">Oznámení jsou vypnutá – sledování běží, ale není vidět.</string>
    <string name="open_settings">Otevřít nastavení</string>
```

`values-en/strings.xml`:

```xml
    <string name="nav_today">Today</string>
    <string name="nav_settings">Settings</string>
    <string name="today_hourly_title">By hour</string>
    <string name="goal_progress">%1$d%% of daily goal</string>
    <string name="status_no_sensor">This device has no hardware step counter.</string>
    <string name="status_no_permission">Physical activity permission missing – steps are not being counted.</string>
    <string name="status_paused">Step tracking is paused.</string>
    <string name="status_notifications_off">Notifications are off – tracking runs but is not visible.</string>
    <string name="open_settings">Open settings</string>
```

- [ ] **Step 8: Create shared UI helpers**

`ui/components/Banner.kt`:

```kotlin
package com.example.stepcounterdemo.ui.components

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

@Composable
fun Banner(@StringRes text: Int, @StringRes action: Int? = null, onAction: (() -> Unit)? = null) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(stringResource(text), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
            if (action != null && onAction != null) {
                TextButton(onClick = onAction) { Text(stringResource(action)) }
            }
        }
    }
}
```

`ui/components/Format.kt`:

```kotlin
package com.example.stepcounterdemo.ui.components

import java.text.NumberFormat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

fun formatSteps(n: Int): String = NumberFormat.getIntegerInstance().format(n)

fun formatDateMedium(d: LocalDate): String =
    d.format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM))

fun formatDateTimeShort(epochMs: Long): String =
    Instant.ofEpochMilli(epochMs).atZone(ZoneId.systemDefault())
        .format(DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT))
```

- [ ] **Step 9: Create the Today view model and screen**

`ui/today/TodayViewModel.kt`:

```kotlin
package com.example.stepcounterdemo.ui.today

import android.app.Application
import androidx.core.app.NotificationManagerCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.stats.HourBucket
import com.example.stepcounterdemo.tracking.Tracking
import com.example.stepcounterdemo.tracking.TrackingStatus
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication

    val hours: StateFlow<List<HourBucket>> = app.stats.observeToday()
        .flatMapLatest { app.stats.observeHourly(it) }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val goal: StateFlow<Int?> = app.settings.goal

    private val _status = MutableStateFlow(Tracking.status(application))
    val status: StateFlow<TrackingStatus> = _status

    private val _notificationsEnabled = MutableStateFlow(true)
    val notificationsEnabled: StateFlow<Boolean> = _notificationsEnabled

    fun refresh() {
        _status.value = Tracking.status(app)
        _notificationsEnabled.value = NotificationManagerCompat.from(app).areNotificationsEnabled()
    }
}
```

`ui/today/TodayScreen.kt`:

```kotlin
package com.example.stepcounterdemo.ui.today

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.tracking.TrackingStatus
import com.example.stepcounterdemo.ui.components.BarChart
import com.example.stepcounterdemo.ui.components.BarEntry
import com.example.stepcounterdemo.ui.components.Banner
import com.example.stepcounterdemo.ui.components.formatSteps

@Composable
fun TodayScreen(viewModel: TodayViewModel = viewModel()) {
    val hours by viewModel.hours.collectAsStateWithLifecycle()
    val goal by viewModel.goal.collectAsStateWithLifecycle()
    val status by viewModel.status.collectAsStateWithLifecycle()
    val notificationsEnabled by viewModel.notificationsEnabled.collectAsStateWithLifecycle()
    val context = LocalContext.current

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    if (status == TrackingStatus.NO_SENSOR) {
        Box(Modifier.fillMaxSize().padding(24.dp), contentAlignment = Alignment.Center) {
            Text(
                stringResource(R.string.status_no_sensor),
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center
            )
        }
        return
    }

    val total = hours.sumOf { it.steps }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        when (status) {
            TrackingStatus.NO_PERMISSION -> Banner(R.string.status_no_permission, R.string.open_settings) {
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null))
                )
            }
            TrackingStatus.PAUSED -> Banner(R.string.status_paused)
            else -> Unit
        }
        if (status == TrackingStatus.ACTIVE && !notificationsEnabled) Banner(R.string.status_notifications_off)

        StepTotal(total, goal)

        Text(
            stringResource(R.string.today_hourly_title),
            style = MaterialTheme.typography.titleMedium,
            modifier = Modifier.fillMaxWidth()
        )
        BarChart(
            entries = hours.map { BarEntry("%02d".format(it.hourOfDay), it.steps) },
            labelEvery = 6,
            modifier = Modifier.fillMaxWidth().height(220.dp)
        )
    }
}

@Composable
private fun StepTotal(total: Int, goal: Int?) {
    Box(contentAlignment = Alignment.Center, modifier = Modifier.size(220.dp)) {
        if (goal != null) {
            CircularProgressIndicator(
                progress = { (total.toFloat() / goal).coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxSize(),
                strokeWidth = 12.dp,
                trackColor = MaterialTheme.colorScheme.surfaceVariant
            )
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(formatSteps(total), style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold)
            Text(stringResource(R.string.steps))
            if (goal != null) {
                Text(stringResource(R.string.goal_progress, total * 100 / goal), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
```

- [ ] **Step 10: Create AppRoot and replace MainActivity**

`ui/AppRoot.kt`:

```kotlin
package com.example.stepcounterdemo.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.tracking.Tracking
import com.example.stepcounterdemo.ui.today.TodayScreen

enum class TopDestination(val route: String, @StringRes val label: Int, val icon: ImageVector) {
    TODAY("today", R.string.nav_today, Icons.Filled.Home),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings),
}

@Composable
fun AppRoot() {
    val context = LocalContext.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { Tracking.startIfAllowed(context) }

    LaunchedEffect(Unit) {
        val missing = requiredPermissions().filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) permissionLauncher.launch(missing.toTypedArray())
    }
    LifecycleResumeEffect(Unit) {
        Tracking.startIfAllowed(context)
        onPauseOrDispose { }
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                TopDestination.entries.forEach { dest ->
                    NavigationBarItem(
                        selected = currentRoute == dest.route,
                        onClick = {
                            navController.navigate(dest.route) {
                                popUpTo(navController.graph.findStartDestination().id) { saveState = true }
                                launchSingleTop = true
                                restoreState = true
                            }
                        },
                        icon = { Icon(dest.icon, contentDescription = null) },
                        label = { Text(stringResource(dest.label)) }
                    )
                }
            }
        }
    ) { padding ->
        NavHost(navController, startDestination = TopDestination.TODAY.route, modifier = Modifier.padding(padding)) {
            composable(TopDestination.TODAY.route) { TodayScreen() }
            composable(TopDestination.SETTINGS.route) { SettingsScreen(onBack = {}, viewModel = viewModel()) }
        }
    }
}

private fun requiredPermissions(): List<String> = buildList {
    add(Manifest.permission.ACTIVITY_RECOGNITION)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) add(Manifest.permission.POST_NOTIFICATIONS)
}
```

Replace `MainActivity.kt`:

```kotlin
package com.example.stepcounterdemo

import android.content.Context
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import com.example.stepcounterdemo.ui.AppRoot
import com.example.stepcounterdemo.ui.theme.StepCounterDemoTheme

class MainActivity : ComponentActivity() {

    override fun attachBaseContext(newBase: Context) {
        super.attachBaseContext(LocaleManager.applyLocale(newBase))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            StepCounterDemoTheme {
                AppRoot()
            }
        }
    }
}
```

- [ ] **Step 11: Build and run all tests**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 12: Manual check on a device (skip if none is connected, and note it in the task report)**

Install a v1 build first if one is available, so the migration runs; otherwise install fresh:
```bash
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb shell am start -n com.example.stepcounterdemo/.MainActivity
```
Expected: permission prompts appear on first start; after granting, the Today screen shows a total and a 24-bar chart and the tracking notification is visible. Walk and the total rises within a few seconds while the screen is open. `adb shell run-as com.example.stepcounterdemo ls databases` no longer lists `step_db`.

- [ ] **Step 13: Commit**

```bash
git add -A app/src/main app/src/test
git commit -m "feat: new app shell with Today screen; wire legacy migration; remove v1 tracking stack"
```

---

### Task 10: History screen (Day / Week / Month / Range)

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/history/Periods.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/history/HistoryViewModel.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/history/HistoryScreen.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/components/DatePickers.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/AppRoot.kt`
- Modify: strings (both files)
- Test: `app/src/test/java/com/example/stepcounterdemo/ui/history/PeriodsTest.kt`

**Interfaces:**
- Consumes: `StatsRepository.observeHourly/observeDaily/today`, `StatsSummary`, `BarChart`, `formatSteps`, `formatDateMedium`, `AppSettings.goal`.
- Produces:
  - `enum class HistoryTab { DAY, WEEK, MONTH, RANGE }`
  - `object Periods { fun period(tab, date, rangeFrom, rangeTo): Pair<LocalDate, LocalDate>; fun shift(tab, date, delta: Int): LocalDate }` (weeks start Monday)
  - `data class Selection(tab: HistoryTab, date: LocalDate, rangeFrom: LocalDate, rangeTo: LocalDate)`
  - `data class HistoryUiState(selection: Selection, from: LocalDate, to: LocalDate, hours: List<HourBucket>, days: List<DayBucket>)`
  - `@Composable fun SingleDatePickerDialog(initial: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate) -> Unit)` and `@Composable fun RangePickerDialog(from: LocalDate, to: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate, LocalDate) -> Unit)`
  - In `HistoryScreen`, the RANGE tab has a placeholder `Column` that Task 12 fills with the export button (marked `// RANGE_ACTIONS`).

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/ui/history/PeriodsTest.kt`:

```kotlin
package com.example.stepcounterdemo.ui.history

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate

class PeriodsTest {

    private val wed = LocalDate.of(2026, 11, 25)
    private val r1 = LocalDate.of(2026, 1, 1)
    private val r2 = LocalDate.of(2026, 1, 10)

    @Test
    fun `day period is the date itself`() {
        assertEquals(wed to wed, Periods.period(HistoryTab.DAY, wed, r1, r2))
    }

    @Test
    fun `week period runs Monday to Sunday`() {
        assertEquals(LocalDate.of(2026, 11, 23) to LocalDate.of(2026, 11, 29), Periods.period(HistoryTab.WEEK, wed, r1, r2))
    }

    @Test
    fun `month period covers the calendar month`() {
        val feb = LocalDate.of(2026, 2, 10)
        assertEquals(LocalDate.of(2026, 2, 1) to LocalDate.of(2026, 2, 28), Periods.period(HistoryTab.MONTH, feb, r1, r2))
    }

    @Test
    fun `range period is the chosen range`() {
        assertEquals(r1 to r2, Periods.period(HistoryTab.RANGE, wed, r1, r2))
    }

    @Test
    fun `shift moves by the tab's unit`() {
        assertEquals(wed.minusDays(1), Periods.shift(HistoryTab.DAY, wed, -1))
        assertEquals(LocalDate.of(2026, 11, 18), Periods.shift(HistoryTab.WEEK, wed, -1))
        assertEquals(LocalDate.of(2026, 2, 28), Periods.shift(HistoryTab.MONTH, LocalDate.of(2026, 1, 31), 1))
        assertEquals(wed, Periods.shift(HistoryTab.RANGE, wed, 1))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.ui.history.PeriodsTest"`
Expected: FAIL, unresolved references.

- [ ] **Step 3: Implement Periods**

`ui/history/Periods.kt`:

```kotlin
package com.example.stepcounterdemo.ui.history

import java.time.DayOfWeek
import java.time.LocalDate
import java.time.temporal.TemporalAdjusters

enum class HistoryTab { DAY, WEEK, MONTH, RANGE }

object Periods {

    fun period(tab: HistoryTab, date: LocalDate, rangeFrom: LocalDate, rangeTo: LocalDate): Pair<LocalDate, LocalDate> =
        when (tab) {
            HistoryTab.DAY -> date to date
            HistoryTab.WEEK -> date.with(DayOfWeek.MONDAY) to date.with(DayOfWeek.SUNDAY)
            HistoryTab.MONTH -> date.withDayOfMonth(1) to date.with(TemporalAdjusters.lastDayOfMonth())
            HistoryTab.RANGE -> rangeFrom to rangeTo
        }

    fun shift(tab: HistoryTab, date: LocalDate, delta: Int): LocalDate = when (tab) {
        HistoryTab.DAY -> date.plusDays(delta.toLong())
        HistoryTab.WEEK -> date.plusWeeks(delta.toLong())
        HistoryTab.MONTH -> date.plusMonths(delta.toLong())
        HistoryTab.RANGE -> date
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.ui.history.PeriodsTest"`
Expected: PASS (5 tests).

- [ ] **Step 5: Add strings**

`values/strings.xml`:

```xml
    <string name="nav_history">Historie</string>
    <string name="tab_day">Den</string>
    <string name="tab_week">Týden</string>
    <string name="tab_month">Měsíc</string>
    <string name="tab_range">Rozsah</string>
    <string name="summary_total">Celkem</string>
    <string name="summary_average">Průměr/den</string>
    <string name="summary_best">Nejlepší den</string>
    <string name="summary_peak_hour">Nejaktivnější hodina</string>
    <string name="previous_period">Předchozí</string>
    <string name="next_period">Další</string>
```

`values-en/strings.xml`:

```xml
    <string name="nav_history">History</string>
    <string name="tab_day">Day</string>
    <string name="tab_week">Week</string>
    <string name="tab_month">Month</string>
    <string name="tab_range">Range</string>
    <string name="summary_total">Total</string>
    <string name="summary_average">Avg/day</string>
    <string name="summary_best">Best day</string>
    <string name="summary_peak_hour">Peak hour</string>
    <string name="previous_period">Previous</string>
    <string name="next_period">Next</string>
```

- [ ] **Step 6: Create date pickers**

`ui/components/DatePickers.kt`:

```kotlin
package com.example.stepcounterdemo.ui.components

import androidx.compose.material3.DatePicker
import androidx.compose.material3.DatePickerDialog
import androidx.compose.material3.DateRangePicker
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberDatePickerState
import androidx.compose.material3.rememberDateRangePickerState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

// Material3 date pickers work in UTC-midnight milliseconds.
private fun LocalDate.toUtcMillis(): Long = atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
private fun Long.toUtcLocalDate(): LocalDate = Instant.ofEpochMilli(this).atZone(ZoneOffset.UTC).toLocalDate()

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SingleDatePickerDialog(initial: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate) -> Unit) {
    val state = rememberDatePickerState(initialSelectedDateMillis = initial.toUtcMillis())
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = {
                state.selectedDateMillis?.let { onConfirm(it.toUtcLocalDate()) }
                onDismiss()
            }) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    ) {
        DatePicker(state)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RangePickerDialog(from: LocalDate, to: LocalDate, onDismiss: () -> Unit, onConfirm: (LocalDate, LocalDate) -> Unit) {
    val state = rememberDateRangePickerState(
        initialSelectedStartDateMillis = from.toUtcMillis(),
        initialSelectedEndDateMillis = to.toUtcMillis()
    )
    DatePickerDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(
                enabled = state.selectedStartDateMillis != null && state.selectedEndDateMillis != null,
                onClick = {
                    onConfirm(state.selectedStartDateMillis!!.toUtcLocalDate(), state.selectedEndDateMillis!!.toUtcLocalDate())
                    onDismiss()
                }
            ) { Text(stringResource(android.R.string.ok)) }
        },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) } }
    ) {
        DateRangePicker(state, modifier = Modifier.weight(1f))
    }
}
```

- [ ] **Step 7: Create the view model**

`ui/history/HistoryViewModel.kt`:

```kotlin
package com.example.stepcounterdemo.ui.history

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.stats.DayBucket
import com.example.stepcounterdemo.stats.HourBucket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import java.time.LocalDate

data class Selection(val tab: HistoryTab, val date: LocalDate, val rangeFrom: LocalDate, val rangeTo: LocalDate)

data class HistoryUiState(
    val selection: Selection,
    val from: LocalDate,
    val to: LocalDate,
    val hours: List<HourBucket>,
    val days: List<DayBucket>,
)

@OptIn(ExperimentalCoroutinesApi::class)
class HistoryViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication
    private val selection = MutableStateFlow(
        app.stats.today().let { Selection(HistoryTab.DAY, it, it.minusDays(6), it) }
    )

    val goal: StateFlow<Int?> = app.settings.goal

    val state: StateFlow<HistoryUiState> = selection.flatMapLatest { s ->
        val (from, to) = Periods.period(s.tab, s.date, s.rangeFrom, s.rangeTo)
        if (s.tab == HistoryTab.DAY) {
            app.stats.observeHourly(s.date).map { HistoryUiState(s, from, to, it, emptyList()) }
        } else {
            app.stats.observeDaily(from, to).map { HistoryUiState(s, from, to, emptyList(), it) }
        }
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5_000),
        selection.value.let { HistoryUiState(it, it.date, it.date, emptyList(), emptyList()) }
    )

    fun today(): LocalDate = app.stats.today()
    fun selectTab(tab: HistoryTab) = selection.update { it.copy(tab = tab) }
    fun shift(delta: Int) = selection.update { it.copy(date = Periods.shift(it.tab, it.date, delta)) }
    fun setDate(date: LocalDate) = selection.update { it.copy(date = date) }
    fun setRange(from: LocalDate, to: LocalDate) = selection.update { it.copy(rangeFrom = from, rangeTo = to) }
}
```

- [ ] **Step 8: Create the screen**

`ui/history/HistoryScreen.kt`:

```kotlin
package com.example.stepcounterdemo.ui.history

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowLeft
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.stats.StatsSummary
import com.example.stepcounterdemo.ui.components.BarChart
import com.example.stepcounterdemo.ui.components.BarEntry
import com.example.stepcounterdemo.ui.components.RangePickerDialog
import com.example.stepcounterdemo.ui.components.SingleDatePickerDialog
import com.example.stepcounterdemo.ui.components.formatDateMedium
import com.example.stepcounterdemo.ui.components.formatSteps
import java.time.LocalDate
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HistoryScreen(viewModel: HistoryViewModel = viewModel()) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val goal by viewModel.goal.collectAsStateWithLifecycle()
    var showPicker by remember { mutableStateOf(false) }
    val selection = state.selection
    val today = viewModel.today()

    Column(Modifier.fillMaxSize()) {
        PrimaryTabRow(selectedTabIndex = selection.tab.ordinal) {
            HistoryTab.entries.forEach { tab ->
                Tab(
                    selected = selection.tab == tab,
                    onClick = { viewModel.selectTab(tab) },
                    text = { Text(stringResource(tab.labelRes())) }
                )
            }
        }
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            PeriodHeader(
                text = if (selection.tab == HistoryTab.DAY) formatDateMedium(state.from)
                else "${formatDateMedium(state.from)} – ${formatDateMedium(state.to)}",
                showArrows = selection.tab != HistoryTab.RANGE,
                nextEnabled = state.to.isBefore(today),
                onPrevious = { viewModel.shift(-1) },
                onNext = { viewModel.shift(1) },
                onPick = { showPicker = true }
            )
            if (selection.tab == HistoryTab.DAY) {
                val peak = StatsSummary.peakHour(state.hours)
                SummaryRow(
                    listOf(
                        stringResource(R.string.summary_total) to formatSteps(state.hours.sumOf { it.steps }),
                        stringResource(R.string.summary_peak_hour) to (peak?.let { "%02d:00".format(it.hourOfDay) } ?: "–"),
                    )
                )
                BarChart(
                    entries = state.hours.map { BarEntry("%02d".format(it.hourOfDay), it.steps) },
                    labelEvery = 6,
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
            } else {
                val summary = StatsSummary.days(state.days, today)
                SummaryRow(
                    listOf(
                        stringResource(R.string.summary_total) to formatSteps(summary.total),
                        stringResource(R.string.summary_average) to formatSteps(summary.averagePerDay),
                        stringResource(R.string.summary_best) to (summary.best?.let { dayLabel(HistoryTab.RANGE, it.date) } ?: "–"),
                    )
                )
                BarChart(
                    entries = state.days.map { BarEntry(dayLabel(selection.tab, it.date), it.steps) },
                    labelEvery = maxOf(1, state.days.size / 7),
                    goalLine = goal,
                    modifier = Modifier.fillMaxWidth().height(240.dp)
                )
            }
            if (selection.tab == HistoryTab.RANGE) {
                Column(Modifier.fillMaxWidth()) {
                    // RANGE_ACTIONS: Task 12 adds the CSV export button here.
                }
            }
        }
    }

    if (showPicker) {
        if (selection.tab == HistoryTab.RANGE) {
            RangePickerDialog(selection.rangeFrom, selection.rangeTo, onDismiss = { showPicker = false }, onConfirm = viewModel::setRange)
        } else {
            SingleDatePickerDialog(selection.date, onDismiss = { showPicker = false }, onConfirm = viewModel::setDate)
        }
    }
}

@StringRes
private fun HistoryTab.labelRes(): Int = when (this) {
    HistoryTab.DAY -> R.string.tab_day
    HistoryTab.WEEK -> R.string.tab_week
    HistoryTab.MONTH -> R.string.tab_month
    HistoryTab.RANGE -> R.string.tab_range
}

private fun dayLabel(tab: HistoryTab, date: LocalDate): String = when (tab) {
    HistoryTab.WEEK -> date.format(DateTimeFormatter.ofPattern("EEE"))
    HistoryTab.MONTH -> date.dayOfMonth.toString()
    else -> date.format(DateTimeFormatter.ofPattern("d.M."))
}

@Composable
private fun PeriodHeader(
    text: String,
    showArrows: Boolean,
    nextEnabled: Boolean,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onPick: () -> Unit,
) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (showArrows) {
            IconButton(onClick = onPrevious) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowLeft, stringResource(R.string.previous_period))
            }
        }
        TextButton(onClick = onPick, modifier = Modifier.weight(1f)) { Text(text) }
        if (showArrows) {
            IconButton(onClick = onNext, enabled = nextEnabled) {
                Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, stringResource(R.string.next_period))
            }
        }
    }
}

@Composable
private fun SummaryRow(items: List<Pair<String, String>>) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
        items.forEach { (label, value) ->
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold)
                Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
```

- [ ] **Step 9: Add History to navigation**

In `ui/AppRoot.kt`:
- add import `androidx.compose.material.icons.filled.DateRange` and `com.example.stepcounterdemo.ui.history.HistoryScreen`
- change the enum to:

```kotlin
enum class TopDestination(val route: String, @StringRes val label: Int, val icon: ImageVector) {
    TODAY("today", R.string.nav_today, Icons.Filled.Home),
    HISTORY("history", R.string.nav_history, Icons.Filled.DateRange),
    SETTINGS("settings", R.string.nav_settings, Icons.Filled.Settings),
}
```

- add to the `NavHost` block, after the TODAY destination:

```kotlin
            composable(TopDestination.HISTORY.route) { HistoryScreen() }
```

- [ ] **Step 10: Build and run all tests**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 11: Manual check (skip if no device, and note it)**

Install and open History. Expected: tabs switch; arrows move the period; tapping the date opens a picker; Range opens a range picker; the next arrow is disabled for the current period; with the goal enabled (Task 17) a dashed line appears on daily charts.

- [ ] **Step 12: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/ui app/src/main/res app/src/test/java/com/example/stepcounterdemo/ui/history
git commit -m "feat: add History screen with day, week, month and range views"
```

---

### Task 11: CsvExporter (pure formatting)

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/export/CsvExporter.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/export/CsvExporterTest.kt`

**Interfaces:**
- Consumes: `HourBucket`, `DayBucket`, `StepWindowEntity`.
- Produces:
  - `enum class CsvGranularity { HOURLY, DAILY, RAW }`
  - `object CsvExporter { fun writeHourly(rows: List<HourBucket>, out: Appendable); fun writeDaily(rows: List<DayBucket>, out: Appendable); fun writeRaw(rows: List<StepWindowEntity>, zone: ZoneId, out: Appendable); fun fileName(granularity: CsvGranularity, from: LocalDate, to: LocalDate): String }`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/export/CsvExporterTest.kt`:

```kotlin
package com.example.stepcounterdemo.export

import com.example.stepcounterdemo.data.StepWindowEntity
import com.example.stepcounterdemo.stats.DayBucket
import com.example.stepcounterdemo.stats.HourBucket
import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

class CsvExporterTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)

    @Test
    fun `hourly csv includes zero rows`() {
        val out = StringBuilder()
        CsvExporter.writeHourly(
            listOf(HourBucket(0, 1, day, 13, 0), HourBucket(1, 2, day, 14, 812)),
            out
        )
        assertEquals("date,hour,steps\n2026-11-25,13,0\n2026-11-25,14,812\n", out.toString())
    }

    @Test
    fun `daily csv`() {
        val out = StringBuilder()
        CsvExporter.writeDaily(listOf(DayBucket(day, 9431), DayBucket(day.plusDays(1), 0)), out)
        assertEquals("date,steps\n2026-11-25,9431\n2026-11-26,0\n", out.toString())
    }

    @Test
    fun `raw csv uses ISO timestamps with offset and synced flag`() {
        val start = ZonedDateTime.of(2026, 11, 25, 14, 0, 3, 456_000_000, prague).toInstant().toEpochMilli()
        val end = ZonedDateTime.of(2026, 11, 25, 14, 5, 10, 0, prague).toInstant().toEpochMilli()
        val out = StringBuilder()
        CsvExporter.writeRaw(
            listOf(
                StepWindowEntity(startMs = start, endMs = end, steps = 412, bootCount = 1, syncedAt = 5),
                StepWindowEntity(startMs = start, endMs = end, steps = 1, bootCount = 1),
            ),
            prague, out
        )
        assertEquals(
            "start,end,steps,synced\n" +
                "2026-11-25T14:00:03+01:00,2026-11-25T14:05:10+01:00,412,true\n" +
                "2026-11-25T14:00:03+01:00,2026-11-25T14:05:10+01:00,1,false\n",
            out.toString()
        )
    }

    @Test
    fun `file name encodes granularity and range`() {
        assertEquals(
            "steps_hourly_2026-11-01_2026-11-25.csv",
            CsvExporter.fileName(CsvGranularity.HOURLY, LocalDate.of(2026, 11, 1), day)
        )
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.export.CsvExporterTest"`
Expected: FAIL, unresolved references.

- [ ] **Step 3: Implement**

`export/CsvExporter.kt`:

```kotlin
package com.example.stepcounterdemo.export

import com.example.stepcounterdemo.data.StepWindowEntity
import com.example.stepcounterdemo.stats.DayBucket
import com.example.stepcounterdemo.stats.HourBucket
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter

enum class CsvGranularity { HOURLY, DAILY, RAW }

/** UTF-8 text, comma separator, '\n' line endings, header row, English column names, no BOM. */
object CsvExporter {

    private val isoSeconds = DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ssXXX")

    fun writeHourly(rows: List<HourBucket>, out: Appendable) {
        out.append("date,hour,steps\n")
        for (r in rows) out.append("${r.date},${r.hourOfDay},${r.steps}\n")
    }

    fun writeDaily(rows: List<DayBucket>, out: Appendable) {
        out.append("date,steps\n")
        for (r in rows) out.append("${r.date},${r.steps}\n")
    }

    fun writeRaw(rows: List<StepWindowEntity>, zone: ZoneId, out: Appendable) {
        out.append("start,end,steps,synced\n")
        for (r in rows) {
            out.append("${iso(r.startMs, zone)},${iso(r.endMs, zone)},${r.steps},${r.syncedAt != null}\n")
        }
    }

    fun fileName(granularity: CsvGranularity, from: LocalDate, to: LocalDate): String =
        "steps_${granularity.name.lowercase()}_${from}_${to}.csv"

    private fun iso(epochMs: Long, zone: ZoneId): String =
        Instant.ofEpochMilli(epochMs).atZone(zone).format(isoSeconds)
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.export.CsvExporterTest"`
Expected: PASS (4 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/export/CsvExporter.kt app/src/test/java/com/example/stepcounterdemo/export/CsvExporterTest.kt
git commit -m "feat: add CSV formatting for hourly, daily and raw exports"
```

---

### Task 12: CSV export service and dialog (Save as / Share)

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/export/CsvExportService.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/export/CsvExportDialog.kt`
- Create: `app/src/main/res/xml/file_paths.xml`
- Modify: `app/src/main/AndroidManifest.xml` (FileProvider)
- Modify: `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt` (add `csvExport`)
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/history/HistoryScreen.kt` (RANGE_ACTIONS)
- Modify: strings (both files)
- Test: `app/src/test/java/com/example/stepcounterdemo/export/CsvExportServiceTest.kt`

**Interfaces:**
- Consumes: `StatsRepository.hourlyRange/dailyRange/rawRange`, `CsvExporter`.
- Produces:
  - `class CsvExportService(stats: StatsRepository, zone: () -> ZoneId = { ZoneId.systemDefault() })` with `suspend fun write(granularity: CsvGranularity, from: LocalDate, toInclusive: LocalDate, out: Writer)`
  - `StepCounterApplication.csvExport: CsvExportService`
  - `@Composable fun CsvExportDialog(from: LocalDate, to: LocalDate, onDismiss: () -> Unit)` (used again in Task 17)

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/export/CsvExportServiceTest.kt`:

```kotlin
package com.example.stepcounterdemo.export

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepWindowEntity
import com.example.stepcounterdemo.stats.StatsRepository
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.StringWriter
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CsvExportServiceTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val day = LocalDate.of(2026, 11, 25)
    private lateinit var db: AppDatabase
    private lateinit var service: CsvExportService

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), AppDatabase::class.java)
            .allowMainThreadQueries().build()
        service = CsvExportService(StatsRepository(db.stepDao(), { prague }, { 0L }), { prague })
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun `daily export of stored windows`() = runTest {
        val start = ZonedDateTime.of(2026, 11, 25, 10, 0, 0, 0, prague).toInstant().toEpochMilli()
        db.stepDao().insertWindows(listOf(StepWindowEntity(startMs = start, endMs = start + 60_000, steps = 120, bootCount = 1)))
        val out = StringWriter()

        service.write(CsvGranularity.DAILY, day, day.plusDays(1), out)

        assertEquals("date,steps\n2026-11-25,120\n2026-11-26,0\n", out.toString())
    }

    @Test
    fun `raw export of empty range is header only`() = runTest {
        val out = StringWriter()
        service.write(CsvGranularity.RAW, day, day, out)
        assertEquals("start,end,steps,synced\n", out.toString())
    }

    @Test
    fun `hourly export of one empty day has 24 zero rows`() = runTest {
        val out = StringWriter()
        service.write(CsvGranularity.HOURLY, day, day, out)
        assertEquals(25, out.toString().trimEnd().lines().size)
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.export.CsvExportServiceTest"`
Expected: FAIL, `CsvExportService` unresolved.

- [ ] **Step 3: Implement the service**

`export/CsvExportService.kt`:

```kotlin
package com.example.stepcounterdemo.export

import com.example.stepcounterdemo.stats.StatsRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.Writer
import java.time.LocalDate
import java.time.ZoneId

class CsvExportService(
    private val stats: StatsRepository,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) {
    suspend fun write(granularity: CsvGranularity, from: LocalDate, toInclusive: LocalDate, out: Writer) =
        withContext(Dispatchers.IO) {
            when (granularity) {
                CsvGranularity.HOURLY -> CsvExporter.writeHourly(stats.hourlyRange(from, toInclusive), out)
                CsvGranularity.DAILY -> CsvExporter.writeDaily(stats.dailyRange(from, toInclusive), out)
                CsvGranularity.RAW -> CsvExporter.writeRaw(stats.rawRange(from, toInclusive), zone(), out)
            }
            out.flush()
        }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.export.CsvExportServiceTest"`
Expected: PASS (3 tests).

- [ ] **Step 5: Register in the application**

In `StepCounterApplication.kt` add the import `com.example.stepcounterdemo.export.CsvExportService` and, below `val settings`, add:

```kotlin
    val csvExport: CsvExportService by lazy { CsvExportService(stats) }
```

- [ ] **Step 6: FileProvider**

Create `app/src/main/res/xml/file_paths.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<paths>
    <cache-path name="exports" path="exports/" />
</paths>
```

In `AndroidManifest.xml`, inside `<application>`, add:

```xml
        <provider
            android:name="androidx.core.content.FileProvider"
            android:authorities="${applicationId}.fileprovider"
            android:exported="false"
            android:grantUriPermissions="true">
            <meta-data
                android:name="android.support.FILE_PROVIDER_PATHS"
                android:resource="@xml/file_paths" />
        </provider>
```

- [ ] **Step 7: Add strings**

`values/strings.xml`:

```xml
    <string name="export_csv">Export CSV</string>
    <string name="export_hourly">Po hodinách</string>
    <string name="export_daily">Po dnech</string>
    <string name="export_raw">Surová okna</string>
    <string name="export_save">Uložit…</string>
    <string name="export_share">Sdílet</string>
    <string name="export_saved">Export uložen</string>
    <string name="export_failed">Export selhal</string>
```

`values-en/strings.xml`:

```xml
    <string name="export_csv">Export CSV</string>
    <string name="export_hourly">Hourly</string>
    <string name="export_daily">Daily</string>
    <string name="export_raw">Raw windows</string>
    <string name="export_save">Save…</string>
    <string name="export_share">Share</string>
    <string name="export_saved">Export saved</string>
    <string name="export_failed">Export failed</string>
```

- [ ] **Step 8: Create the dialog**

`ui/export/CsvExportDialog.kt`:

```kotlin
package com.example.stepcounterdemo.ui.export

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.StepCounterApplication
import com.example.stepcounterdemo.export.CsvExporter
import com.example.stepcounterdemo.export.CsvGranularity
import com.example.stepcounterdemo.ui.components.formatDateMedium
import kotlinx.coroutines.launch
import java.io.File
import java.time.LocalDate

@Composable
fun CsvExportDialog(from: LocalDate, to: LocalDate, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext as StepCounterApplication
    val scope = rememberCoroutineScope()
    var granularity by rememberSaveable { mutableStateOf(CsvGranularity.DAILY) }
    var busy by remember { mutableStateOf(false) }
    val fileName = CsvExporter.fileName(granularity, from, to)

    val saveLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            busy = true
            val ok = runCatching {
                context.contentResolver.openOutputStream(uri)!!.bufferedWriter(Charsets.UTF_8).use {
                    app.csvExport.write(granularity, from, to, it)
                }
            }.isSuccess
            busy = false
            toast(context, if (ok) R.string.export_saved else R.string.export_failed)
            if (ok) onDismiss()
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.export_csv)) },
        text = {
            Column {
                Text("${formatDateMedium(from)} – ${formatDateMedium(to)}")
                CsvGranularity.entries.forEach { g ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .selectable(selected = g == granularity, onClick = { granularity = g }, role = Role.RadioButton)
                            .padding(vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = g == granularity, onClick = null)
                        Text(stringResource(g.labelRes()), Modifier.padding(start = 8.dp))
                    }
                }
                if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = {
            TextButton(enabled = !busy, onClick = { saveLauncher.launch(fileName) }) {
                Text(stringResource(R.string.export_save))
            }
        },
        dismissButton = {
            Row {
                TextButton(enabled = !busy, onClick = {
                    scope.launch {
                        busy = true
                        val result = runCatching { shareCsv(context, app, granularity, from, to, fileName) }
                        busy = false
                        if (result.isSuccess) onDismiss() else toast(context, R.string.export_failed)
                    }
                }) { Text(stringResource(R.string.export_share)) }
                TextButton(onClick = onDismiss) { Text(stringResource(android.R.string.cancel)) }
            }
        }
    )
}

@StringRes
private fun CsvGranularity.labelRes(): Int = when (this) {
    CsvGranularity.HOURLY -> R.string.export_hourly
    CsvGranularity.DAILY -> R.string.export_daily
    CsvGranularity.RAW -> R.string.export_raw
}

private suspend fun shareCsv(
    context: Context,
    app: StepCounterApplication,
    granularity: CsvGranularity,
    from: LocalDate,
    to: LocalDate,
    fileName: String,
) {
    val dir = File(context.cacheDir, "exports").apply { mkdirs() }
    val file = File(dir, fileName)
    file.bufferedWriter(Charsets.UTF_8).use { app.csvExport.write(granularity, from, to, it) }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND)
        .setType("text/csv")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}

private fun toast(context: Context, @StringRes text: Int) =
    Toast.makeText(context, text, Toast.LENGTH_SHORT).show()
```

- [ ] **Step 9: Add the export button to the Range tab**

In `ui/history/HistoryScreen.kt`:
- add imports `androidx.compose.material3.OutlinedButton` and `com.example.stepcounterdemo.ui.export.CsvExportDialog`
- after `var showPicker by remember { mutableStateOf(false) }` add `var showExport by remember { mutableStateOf(false) }`
- replace the RANGE_ACTIONS block:

```kotlin
            if (selection.tab == HistoryTab.RANGE) {
                Column(Modifier.fillMaxWidth()) {
                    // RANGE_ACTIONS: Task 12 adds the CSV export button here.
                }
            }
```

with:

```kotlin
            if (selection.tab == HistoryTab.RANGE) {
                OutlinedButton(onClick = { showExport = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.export_csv))
                }
            }
```

- after the `if (showPicker) { ... }` block at the end of `HistoryScreen`, add:

```kotlin
    if (showExport) {
        CsvExportDialog(state.from, state.to, onDismiss = { showExport = false })
    }
```

- [ ] **Step 10: Build and run all tests**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 11: Manual check (skip if no device, and note it)**

History → Range → Export CSV → Daily → Save… → choose Downloads. Open the file: header `date,steps`, one row per day. Repeat with Share → pick any app; it receives a `.csv` attachment.

- [ ] **Step 12: Commit**

```bash
git add app/src/main app/src/test/java/com/example/stepcounterdemo/export/CsvExportServiceTest.kt
git commit -m "feat: add CSV export with Save as and Share from the Range tab"
```

---

### Task 13: WindowCoalescer (pure merge into upload units)

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/WindowCoalescer.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/WindowCoalescerTest.kt`

**Interfaces:**
- Consumes: `StepWindowEntity`.
- Produces:
  - `data class UploadUnit(guid: String?, windowIds: List<Long>, startMs: Long, endMs: Long, steps: Int)`
  - `object WindowCoalescer { const val MIN_SPAN_MS = 300_000L; const val MAX_GAP_MS = 1_000L; fun coalesce(windows: List<StepWindowEntity>): List<UploadUnit> }`. Windows that already have a `syncGuid` are grouped by that GUID (unit `guid` non-null). The others are merged in start order (unit `guid` null) until the span reaches 5 min; merging stops at a gap > 1 s or a boot count change. Result is sorted by `startMs`.

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/sync/WindowCoalescerTest.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import com.example.stepcounterdemo.data.StepWindowEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class WindowCoalescerTest {

    private val min = 60_000L

    private fun w(id: Long, start: Long, end: Long, steps: Int = 10, boot: Int = 1, guid: String? = null) =
        StepWindowEntity(id = id, startMs = start, endMs = end, steps = steps, bootCount = boot, syncGuid = guid)

    @Test
    fun `contiguous one-minute windows merge into five-minute units`() {
        val windows = (0 until 7).map { w(it.toLong() + 1, it * min, (it + 1) * min) }

        val units = WindowCoalescer.coalesce(windows)

        assertEquals(2, units.size)
        assertEquals(UploadUnit(null, listOf(1L, 2, 3, 4, 5), 0, 5 * min, 50), units[0])
        assertEquals(UploadUnit(null, listOf(6L, 7), 5 * min, 7 * min, 20), units[1])
    }

    @Test
    fun `a gap longer than one second splits units`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, min), w(2, min + 2_000, 2 * min)))
        assertEquals(2, units.size)
    }

    @Test
    fun `a small gap is merged`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, min), w(2, min + 500, 2 * min)))
        assertEquals(1, units.size)
    }

    @Test
    fun `boot count change splits units`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, min, boot = 1), w(2, min, 2 * min, boot = 2)))
        assertEquals(2, units.size)
    }

    @Test
    fun `windows with an existing guid stay grouped under that guid`() {
        val units = WindowCoalescer.coalesce(
            listOf(w(1, 0, min, guid = "g"), w(2, min, 2 * min, guid = "g"), w(3, 2 * min, 3 * min))
        )
        assertEquals(UploadUnit("g", listOf(1L, 2), 0, 2 * min, 20), units[0])
        assertEquals(UploadUnit(null, listOf(3L), 2 * min, 3 * min, 10), units[1])
    }

    @Test
    fun `a window longer than five minutes is its own unit`() {
        val units = WindowCoalescer.coalesce(listOf(w(1, 0, 10 * min), w(2, 10 * min, 11 * min)))
        assertEquals(listOf(listOf(1L), listOf(2L)), units.map { it.windowIds })
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.WindowCoalescerTest"`
Expected: FAIL, unresolved references.

- [ ] **Step 3: Implement**

`sync/WindowCoalescer.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import com.example.stepcounterdemo.data.StepWindowEntity

/** One server record. [guid] is null until the sync engine assigns and persists one. */
data class UploadUnit(
    val guid: String?,
    val windowIds: List<Long>,
    val startMs: Long,
    val endMs: Long,
    val steps: Int,
)

object WindowCoalescer {

    const val MIN_SPAN_MS = 5 * 60_000L
    const val MAX_GAP_MS = 1_000L

    fun coalesce(windows: List<StepWindowEntity>): List<UploadUnit> {
        val result = mutableListOf<UploadUnit>()

        windows.filter { it.syncGuid != null }
            .groupBy { it.syncGuid!! }
            .forEach { (guid, group) -> result += unitOf(guid, group) }

        var current = mutableListOf<StepWindowEntity>()
        fun close() {
            if (current.isNotEmpty()) {
                result += unitOf(null, current)
                current = mutableListOf()
            }
        }
        for (w in windows.filter { it.syncGuid == null }.sortedBy { it.startMs }) {
            val last = current.lastOrNull()
            if (last != null && (w.bootCount != last.bootCount || w.startMs - last.endMs > MAX_GAP_MS)) close()
            current += w
            if (current.last().endMs - current.first().startMs >= MIN_SPAN_MS) close()
        }
        close()

        return result.sortedBy { it.startMs }
    }

    private fun unitOf(guid: String?, group: List<StepWindowEntity>) = UploadUnit(
        guid = guid,
        windowIds = group.map { it.id },
        startMs = group.minOf { it.startMs },
        endMs = group.maxOf { it.endMs },
        steps = group.sumOf { it.steps },
    )
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.WindowCoalescerTest"`
Expected: PASS (6 tests).

- [ ] **Step 5: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/sync/WindowCoalescer.kt app/src/test/java/com/example/stepcounterdemo/sync/WindowCoalescerTest.kt
git commit -m "feat: add WindowCoalescer merging windows into upload units"
```

---

### Task 14: Encrypted credentials and backup hardening

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/SecretCipher.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/KeystoreCipher.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt` (add `credentials`)
- Modify: `app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt` (full replacement)
- Modify: `app/src/main/AndroidManifest.xml` (`allowBackup`)
- Modify: `app/src/main/res/xml/backup_rules.xml`, `app/src/main/res/xml/data_extraction_rules.xml` (full replacement)
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/TestCipher.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt`
- Test (device only): `app/src/androidTest/java/com/example/stepcounterdemo/KeystoreCipherTest.kt`

**Interfaces:**
- Produces:
  - `interface SecretCipher { fun encrypt(plain: ByteArray): ByteArray; fun decrypt(data: ByteArray): ByteArray }` (`data` = 12-byte IV + ciphertext)
  - `class KeystoreCipher(alias: String = "step_creds") : SecretCipher`
  - `class CredentialStore(prefs: SharedPreferences, cipher: SecretCipher)` with properties `host`, `username`, `password`, `token`, `humanId` (String) and `tokenExpiresAt` (Long), plus `hasCredentials(): Boolean`, `clearSecrets()`, `migratePlaintext()`.
  - `StepCounterApplication.credentials: CredentialStore`
  - Test helper `TestCipher` (software AES-GCM) for Task 16's tests.

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/sync/TestCipher.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** Software AES-GCM for JVM tests (no Android Keystore available). */
class TestCipher(private val key: SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()) : SecretCipher {
    override fun encrypt(plain: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.ENCRYPT_MODE, key)
        return c.iv + c.doFinal(plain)
    }

    override fun decrypt(data: ByteArray): ByteArray {
        val c = Cipher.getInstance("AES/GCM/NoPadding")
        c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, data, 0, 12))
        return c.doFinal(data, 12, data.size - 12)
    }
}
```

`app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class CredentialStoreTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("cred_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun `secrets round trip and are not stored in plaintext`() {
        val store = CredentialStore(prefs, TestCipher())
        store.password = "hunter2"
        store.token = "jwt-abc"

        assertEquals("hunter2", store.password)
        assertEquals("jwt-abc", store.token)
        assertFalse(prefs.all.values.any { it.toString().contains("hunter2") })
        assertFalse(prefs.all.values.any { it.toString().contains("jwt-abc") })
    }

    @Test
    fun `hasCredentials needs host, username and password`() {
        val store = CredentialStore(prefs, TestCipher())
        assertFalse(store.hasCredentials())
        store.host = "https://example.org"
        store.username = "u"
        assertFalse(store.hasCredentials())
        store.password = "p"
        assertTrue(store.hasCredentials())
    }

    @Test
    fun `migratePlaintext moves v1 values and deletes them`() {
        prefs.edit().putString("server_password", "old-pass").putString("jwt_token", "old-jwt").commit()
        val store = CredentialStore(prefs, TestCipher())

        store.migratePlaintext()

        assertEquals("old-pass", store.password)
        assertEquals("old-jwt", store.token)
        assertFalse(prefs.contains("server_password"))
        assertFalse(prefs.contains("jwt_token"))
    }

    @Test
    fun `undecryptable secret is cleared and reads as empty`() {
        CredentialStore(prefs, TestCipher()).password = "p"
        val withOtherKey = CredentialStore(prefs, TestCipher())

        assertEquals("", withOtherKey.password)
        assertFalse(prefs.contains("server_password_enc"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.CredentialStoreTest"`
Expected: FAIL, `SecretCipher`, `CredentialStore` unresolved.

- [ ] **Step 3: Implement cipher interface and Keystore cipher**

`sync/SecretCipher.kt`:

```kotlin
package com.example.stepcounterdemo.sync

/** Symmetric encryption. Output of [encrypt] is a 12-byte IV followed by the ciphertext. */
interface SecretCipher {
    fun encrypt(plain: ByteArray): ByteArray
    fun decrypt(data: ByteArray): ByteArray
}
```

`sync/KeystoreCipher.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/** AES-256-GCM with a non-exportable key in the Android Keystore. */
class KeystoreCipher(private val alias: String = "step_creds") : SecretCipher {

    private fun key(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(alias, null) as SecretKey?)?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(alias, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return generator.generateKey()
    }

    override fun encrypt(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key())
        return cipher.iv + cipher.doFinal(plain)
    }

    override fun decrypt(data: ByteArray): ByteArray {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, key(), GCMParameterSpec(128, data, 0, IV_SIZE))
        return cipher.doFinal(data, IV_SIZE, data.size - IV_SIZE)
    }

    private companion object {
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val TRANSFORMATION = "AES/GCM/NoPadding"
        const val IV_SIZE = 12
    }
}
```

- [ ] **Step 4: Implement CredentialStore**

`sync/CredentialStore.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import android.util.Log
import java.util.Base64

/** Server settings. Password and JWT are encrypted; host, username and humanId are plain. */
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher,
) {
    var host: String
        get() = prefs.getString(K_HOST, "") ?: ""
        set(value) = prefs.edit().putString(K_HOST, value).apply()

    var username: String
        get() = prefs.getString(K_USERNAME, "") ?: ""
        set(value) = prefs.edit().putString(K_USERNAME, value).apply()

    var humanId: String
        get() = prefs.getString(K_HUMAN_ID, "") ?: ""
        set(value) = prefs.edit().putString(K_HUMAN_ID, value).apply()

    var tokenExpiresAt: Long
        get() = prefs.getLong(K_TOKEN_EXPIRES, 0L)
        set(value) = prefs.edit().putLong(K_TOKEN_EXPIRES, value).apply()

    var password: String
        get() = readSecret(K_PASSWORD_ENC)
        set(value) = writeSecret(K_PASSWORD_ENC, value)

    var token: String
        get() = readSecret(K_TOKEN_ENC)
        set(value) = writeSecret(K_TOKEN_ENC, value)

    fun hasCredentials(): Boolean = host.isNotBlank() && username.isNotBlank() && password.isNotEmpty()

    fun clearSecrets() {
        prefs.edit().remove(K_PASSWORD_ENC).remove(K_TOKEN_ENC).remove(K_TOKEN_EXPIRES).apply()
    }

    /** Moves v1 plaintext password/JWT into encrypted storage and deletes the plaintext copies. */
    fun migratePlaintext() {
        prefs.getString(LEGACY_PASSWORD, null)?.let { password = it }
        prefs.getString(LEGACY_TOKEN, null)?.let { token = it }
        prefs.edit().remove(LEGACY_PASSWORD).remove(LEGACY_TOKEN).apply()
    }

    private fun readSecret(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        return try {
            String(cipher.decrypt(Base64.getDecoder().decode(stored)), Charsets.UTF_8)
        } catch (e: Exception) {
            Log.w(TAG, "Stored secret cannot be decrypted; clearing credentials", e)
            clearSecrets()
            ""
        }
    }

    private fun writeSecret(key: String, value: String) {
        if (value.isEmpty()) {
            prefs.edit().remove(key).apply()
        } else {
            val encrypted = Base64.getEncoder().encodeToString(cipher.encrypt(value.toByteArray(Charsets.UTF_8)))
            prefs.edit().putString(key, encrypted).apply()
        }
    }

    companion object {
        private const val TAG = "CredentialStore"
        private const val K_HOST = "server_host"
        private const val K_USERNAME = "server_username"
        private const val K_HUMAN_ID = "human_id"
        private const val K_TOKEN_EXPIRES = "jwt_expires_at"
        private const val K_PASSWORD_ENC = "server_password_enc"
        private const val K_TOKEN_ENC = "jwt_token_enc"
        private const val LEGACY_PASSWORD = "server_password"
        private const val LEGACY_TOKEN = "jwt_token"
    }
}
```

- [ ] **Step 5: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.CredentialStoreTest"`
Expected: PASS (4 tests).

- [ ] **Step 6: Register in the application**

In `StepCounterApplication.kt` add imports `com.example.stepcounterdemo.sync.CredentialStore` and `com.example.stepcounterdemo.sync.KeystoreCipher`, and below `val csvExport` add:

```kotlin
    val credentials: CredentialStore by lazy { CredentialStore(prefs, KeystoreCipher()).also { it.migratePlaintext() } }
```

- [ ] **Step 7: Replace `SettingsViewModel.kt` so it uses CredentialStore**

```kotlin
package com.example.stepcounterdemo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

sealed class TestState {
    object Idle : TestState()
    object Loading : TestState()
    object Success : TestState()
    data class Failure(val message: String) : TestState()
}

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication
    private val credentials = app.credentials

    var host by mutableStateOf(credentials.host)
    var username by mutableStateOf(credentials.username)
    var password by mutableStateOf(credentials.password)

    private val _testState = MutableStateFlow<TestState>(TestState.Idle)
    val testState: StateFlow<TestState> = _testState

    fun testConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            _testState.value = TestState.Loading
            try {
                val versionResult = app.syncRepository.checkApiVersion(host.trim())
                if (versionResult is SyncRepository.VersionCheckResult.Incompatible) {
                    _testState.value = TestState.Failure(
                        app.getString(R.string.settings_api_incompatible, versionResult.serverVersion)
                    )
                    return@launch
                }
                if (versionResult is SyncRepository.VersionCheckResult.Failure) {
                    _testState.value = TestState.Failure(versionResult.message)
                    return@launch
                }
                _testState.value = when (val result = app.syncRepository.authenticate(host.trim(), username.trim(), password, app.deviceGuid)) {
                    is SyncRepository.AuthResult.Success -> TestState.Success
                    is SyncRepository.AuthResult.Failure -> TestState.Failure(result.message)
                }
            } catch (e: Exception) {
                _testState.value = TestState.Failure(e.message ?: "Unexpected error")
            }
        }
    }

    fun save() {
        credentials.host = host.trim()
        credentials.username = username.trim()
        credentials.password = password
        credentials.token = ""
    }
}
```

- [ ] **Step 8: Harden backups**

In `AndroidManifest.xml` change `android:allowBackup="true"` to `android:allowBackup="false"`.

Replace `app/src/main/res/xml/backup_rules.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<!-- Nothing is backed up: history and credentials stay on the device (export CSV to keep history). -->
<full-backup-content>
    <exclude domain="root" path="." />
    <exclude domain="file" path="." />
    <exclude domain="database" path="." />
    <exclude domain="sharedpref" path="." />
    <exclude domain="external" path="." />
</full-backup-content>
```

Replace `app/src/main/res/xml/data_extraction_rules.xml`:

```xml
<?xml version="1.0" encoding="utf-8"?>
<data-extraction-rules>
    <cloud-backup>
        <exclude domain="root" path="." />
        <exclude domain="file" path="." />
        <exclude domain="database" path="." />
        <exclude domain="sharedpref" path="." />
        <exclude domain="external" path="." />
    </cloud-backup>
    <device-transfer>
        <exclude domain="root" path="." />
        <exclude domain="file" path="." />
        <exclude domain="database" path="." />
        <exclude domain="sharedpref" path="." />
        <exclude domain="external" path="." />
    </device-transfer>
</data-extraction-rules>
```

- [ ] **Step 9: Add the device-only Keystore test**

`app/src/androidTest/java/com/example/stepcounterdemo/KeystoreCipherTest.kt`:

```kotlin
package com.example.stepcounterdemo

import androidx.test.ext.junit.runners.AndroidJUnit4
import com.example.stepcounterdemo.sync.KeystoreCipher
import org.junit.Assert.assertArrayEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class KeystoreCipherTest {
    @Test
    fun roundTrip() {
        val cipher = KeystoreCipher(alias = "test_alias")
        val plain = "secret".toByteArray()
        assertArrayEquals(plain, cipher.decrypt(cipher.encrypt(plain)))
    }
}
```

- [ ] **Step 10: Build, run unit tests, run device test if a device is connected**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL.
If `adb devices` lists a device: `./gradlew :app:connectedDebugAndroidTest --tests "com.example.stepcounterdemo.KeystoreCipherTest"` → PASS. Otherwise note "device test not run" in the task report.

- [ ] **Step 11: Commit**

```bash
git add app/src/main app/src/test/java/com/example/stepcounterdemo/sync app/src/androidTest
git commit -m "feat: encrypt server credentials with Android Keystore; disable backups"
```

---

### Task 15: ApiClient (API v1.0) replacing SyncRepository

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/ApiClient.kt`
- Delete: `app/src/main/java/com/example/stepcounterdemo/SyncRepository.kt`, `app/src/main/java/com/example/stepcounterdemo/data/HourlyStepEntity.kt`, `app/src/test/java/com/example/stepcounterdemo/SyncRepositoryTest.kt`
- Modify: `StepCounterApplication.kt` (`syncRepository` → `apiClient`)
- Modify: `SettingsViewModel.kt` (`testConnection`)
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/TestJwt.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/ApiClientTest.kt`

**Interfaces:**
- Produces (all nested in `class ApiClient(client: OkHttpClient = defaultClient())`; methods are blocking, call them off the main thread):
  - `data class Measurement(guid: String, humanId: String, startTime: Long, endTime: Long, stepCount: Int)`
  - `data class Rejection(guid: String, code: String, detail: String?)`
  - `sealed interface AuthResult { Success(token, humanId, expiresInSec: Long); InvalidCredentials; Failure(message) }`
  - `sealed interface BatchResult { Success(accepted: Set<String>, rejected: List<Rejection>); Unauthorized; DeviceRejected; BadRequest(code: Int); ServerError(code: Int); NetworkError(message) }`
  - `sealed interface VersionResult { Compatible; Incompatible(serverVersion); Failure(message) }`
  - `fun checkApiVersion(host): VersionResult`, `fun authenticate(host, username, password, deviceGuid): AuthResult`, `fun submitBatch(host, token, measurements: List<Measurement>): BatchResult`
  - `companion: MAX_BATCH = 100; fun normalizeGuid(guid: String): String; fun jwtSub(token: String): String`
  - Test helper `fun fakeJwt(sub: String): String` in `TestJwt.kt`.
  - `StepCounterApplication.apiClient: ApiClient`

- [ ] **Step 1: Write the failing test**

`app/src/test/java/com/example/stepcounterdemo/sync/TestJwt.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import java.util.Base64

/** Unsigned JWT-shaped token carrying only a `sub` claim. */
fun fakeJwt(sub: String): String {
    val payload = Base64.getUrlEncoder().withoutPadding().encodeToString("""{"sub":"$sub"}""".toByteArray())
    return "header.$payload.sig"
}
```

`app/src/test/java/com/example/stepcounterdemo/sync/ApiClientTest.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class ApiClientTest {

    private lateinit var server: MockWebServer
    private lateinit var host: String
    private val api = ApiClient()

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        host = server.url("/").toString().trimEnd('/')
    }

    @After
    fun tearDown() = server.shutdown()

    private val m = ApiClient.Measurement("2a3f8c1d-45e6-7890-12ab-34cd56ef7890", "human-1", 1_000, 2_000, 42)

    @Test
    fun `version 1_0 and newer are compatible, older is not`() {
        server.enqueue(MockResponse().setBody("""{"api":"stepcounter","version":"1.0"}"""))
        server.enqueue(MockResponse().setBody("""{"version":"2.3"}"""))
        server.enqueue(MockResponse().setBody("""{"version":"0.9"}"""))

        assertEquals(ApiClient.VersionResult.Compatible, api.checkApiVersion(host))
        assertEquals(ApiClient.VersionResult.Compatible, api.checkApiVersion(host))
        assertEquals(ApiClient.VersionResult.Incompatible("0.9"), api.checkApiVersion(host))
        assertEquals("/api/devices/stepcounter/version", server.takeRequest().path)
    }

    @Test
    fun `version check on unreachable host fails`() {
        server.shutdown()
        assertTrue(api.checkApiVersion(host) is ApiClient.VersionResult.Failure)
    }

    @Test
    fun `authenticate parses token, sub and lifetime`() {
        val jwt = fakeJwt("human-1")
        server.enqueue(MockResponse().setBody("""{"token":"$jwt","session_guid":"s","expires_in":3600}"""))

        val result = api.authenticate(host, "user", "pass", "dev-1")

        assertEquals(ApiClient.AuthResult.Success(jwt, "human-1", 3600), result)
        val body = JSONObject(server.takeRequest().body.readUtf8())
        assertEquals("stepcounter", body.getString("device_type"))
        assertEquals("dev-1", body.getString("device_guid"))
    }

    @Test
    fun `authenticate 401 is InvalidCredentials, 500 is Failure`() {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(MockResponse().setResponseCode(500))

        assertEquals(ApiClient.AuthResult.InvalidCredentials, api.authenticate(host, "u", "p", "d"))
        assertTrue(api.authenticate(host, "u", "p", "d") is ApiClient.AuthResult.Failure)
    }

    @Test
    fun `submitBatch sends measurements with bearer token`() {
        server.enqueue(MockResponse().setBody("""{"accepted":[],"rejected":[]}"""))

        api.submitBatch(host, "tok", listOf(m))

        val request = server.takeRequest()
        assertEquals("/api/devices/measurements/stepcounter", request.path)
        assertEquals("Bearer tok", request.getHeader("Authorization"))
        val sent = JSONObject(request.body.readUtf8()).getJSONArray("measurements").getJSONObject(0)
        assertEquals(m.guid, sent.getString("guid"))
        assertEquals("human-1", sent.getString("humanId"))
        assertEquals(1_000L, sent.getLong("startTime"))
        assertEquals(2_000L, sent.getLong("endTime"))
        assertEquals(42, sent.getInt("stepCount"))
    }

    @Test
    fun `submitBatch parses accepted and rejected lists`() {
        server.enqueue(
            MockResponse().setBody(
                """{"accepted":["2a3f8c1d45e6789012ab34cd56ef7890"],
                   "rejected":[{"guid":"g-3","error":"DUPLICATE"},{"guid":"g-4","error":"MALFORMED","detail":"bad"}]}"""
            )
        )

        val result = api.submitBatch(host, "tok", listOf(m)) as ApiClient.BatchResult.Success

        assertEquals(setOf("2a3f8c1d45e6789012ab34cd56ef7890"), result.accepted)
        assertEquals(
            listOf(ApiClient.Rejection("g-3", "DUPLICATE", null), ApiClient.Rejection("g-4", "MALFORMED", "bad")),
            result.rejected
        )
    }

    @Test
    fun `submitBatch maps HTTP errors`() {
        listOf(401, 403, 400, 503).forEach { server.enqueue(MockResponse().setResponseCode(it)) }

        assertEquals(ApiClient.BatchResult.Unauthorized, api.submitBatch(host, "t", listOf(m)))
        assertEquals(ApiClient.BatchResult.DeviceRejected, api.submitBatch(host, "t", listOf(m)))
        assertEquals(ApiClient.BatchResult.BadRequest(400), api.submitBatch(host, "t", listOf(m)))
        assertEquals(ApiClient.BatchResult.ServerError(503), api.submitBatch(host, "t", listOf(m)))
    }

    @Test
    fun `normalizeGuid strips dashes and lowercases`() {
        assertEquals("2a3f8c1d45e6789012ab34cd56ef7890", ApiClient.normalizeGuid("2A3F8C1D-45E6-7890-12AB-34CD56EF7890"))
    }
}
```

- [ ] **Step 2: Run test to verify it fails**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.ApiClientTest"`
Expected: FAIL, `ApiClient` unresolved.

- [ ] **Step 3: Implement**

`sync/ApiClient.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Base64
import java.util.concurrent.TimeUnit

/** Blocking client for Step Counter API v1.0 (server/1.0/API.md). Call from a background thread. */
class ApiClient(private val client: OkHttpClient = defaultClient()) {

    data class Measurement(val guid: String, val humanId: String, val startTime: Long, val endTime: Long, val stepCount: Int)

    data class Rejection(val guid: String, val code: String, val detail: String?)

    sealed interface AuthResult {
        data class Success(val token: String, val humanId: String, val expiresInSec: Long) : AuthResult
        data object InvalidCredentials : AuthResult
        data class Failure(val message: String) : AuthResult
    }

    sealed interface BatchResult {
        data class Success(val accepted: Set<String>, val rejected: List<Rejection>) : BatchResult
        data object Unauthorized : BatchResult
        data object DeviceRejected : BatchResult
        data class BadRequest(val code: Int) : BatchResult
        data class ServerError(val code: Int) : BatchResult
        data class NetworkError(val message: String) : BatchResult
    }

    sealed interface VersionResult {
        data object Compatible : VersionResult
        data class Incompatible(val serverVersion: String) : VersionResult
        data class Failure(val message: String) : VersionResult
    }

    fun checkApiVersion(host: String): VersionResult = try {
        val request = Request.Builder().url(url(host, "/api/devices/stepcounter/version")).get().build()
        client.newCall(request).execute().use { response ->
            if (response.code != 200) return VersionResult.Failure("HTTP ${response.code}")
            val version = JSONObject(response.body?.string() ?: "{}").getString("version")
            if (isAtLeast(version, 1, 0)) VersionResult.Compatible else VersionResult.Incompatible(version)
        }
    } catch (e: Exception) {
        VersionResult.Failure(e.message ?: e.javaClass.simpleName)
    }

    fun authenticate(host: String, username: String, password: String, deviceGuid: String): AuthResult = try {
        val body = JSONObject()
            .put("username", username)
            .put("password", password)
            .put("device_guid", deviceGuid)
            .put("device_type", "stepcounter")
            .toString().toRequestBody(JSON)
        val request = Request.Builder().url(url(host, "/api/devices/auth")).post(body).build()
        client.newCall(request).execute().use { response ->
            when (response.code) {
                200 -> {
                    val json = JSONObject(response.body?.string() ?: "{}")
                    val token = json.getString("token")
                    AuthResult.Success(token, jwtSub(token), json.optLong("expires_in", 3600))
                }
                400, 401 -> AuthResult.InvalidCredentials
                else -> AuthResult.Failure("HTTP ${response.code}")
            }
        }
    } catch (e: Exception) {
        AuthResult.Failure(e.message ?: e.javaClass.simpleName)
    }

    fun submitBatch(host: String, token: String, measurements: List<Measurement>): BatchResult {
        require(measurements.size in 1..MAX_BATCH) { "Batch size must be 1..$MAX_BATCH" }
        return try {
            val array = JSONArray()
            measurements.forEach {
                array.put(
                    JSONObject()
                        .put("guid", it.guid)
                        .put("humanId", it.humanId)
                        .put("startTime", it.startTime)
                        .put("endTime", it.endTime)
                        .put("stepCount", it.stepCount)
                )
            }
            val body = JSONObject().put("measurements", array).toString().toRequestBody(JSON)
            val request = Request.Builder()
                .url(url(host, "/api/devices/measurements/stepcounter"))
                .addHeader("Authorization", "Bearer $token")
                .post(body)
                .build()
            client.newCall(request).execute().use { response ->
                when {
                    response.code == 200 -> parseBatch(JSONObject(response.body?.string() ?: "{}"))
                    response.code == 401 -> BatchResult.Unauthorized
                    response.code == 403 -> BatchResult.DeviceRejected
                    response.code >= 500 -> BatchResult.ServerError(response.code)
                    else -> BatchResult.BadRequest(response.code)
                }
            }
        } catch (e: Exception) {
            BatchResult.NetworkError(e.message ?: e.javaClass.simpleName)
        }
    }

    private fun parseBatch(json: JSONObject): BatchResult.Success {
        val acceptedJson = json.optJSONArray("accepted") ?: JSONArray()
        val rejectedJson = json.optJSONArray("rejected") ?: JSONArray()
        val accepted = (0 until acceptedJson.length()).map { acceptedJson.getString(it) }.toSet()
        val rejected = (0 until rejectedJson.length()).map {
            val r = rejectedJson.getJSONObject(it)
            Rejection(r.getString("guid"), r.getString("error"), if (r.has("detail")) r.getString("detail") else null)
        }
        return BatchResult.Success(accepted, rejected)
    }

    companion object {
        const val MAX_BATCH = 100
        private val JSON = "application/json".toMediaType()

        fun normalizeGuid(guid: String): String = guid.replace("-", "").lowercase()

        fun jwtSub(token: String): String {
            val payload = token.split(".").getOrNull(1) ?: throw IllegalArgumentException("Invalid JWT")
            return JSONObject(String(Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)).getString("sub")
        }

        private fun url(host: String, path: String) = host.trim().trimEnd('/') + path

        private fun isAtLeast(version: String, major: Int, minor: Int): Boolean {
            val parts = version.split(".")
            val maj = parts.getOrNull(0)?.toIntOrNull() ?: return false
            val min = parts.getOrNull(1)?.toIntOrNull() ?: 0
            return maj > major || (maj == major && min >= minor)
        }

        private fun defaultClient() = OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }
}
```

- [ ] **Step 4: Run test to verify it passes**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.ApiClientTest"`
Expected: PASS (8 tests).

- [ ] **Step 5: Swap the app over to ApiClient**

```bash
git rm app/src/main/java/com/example/stepcounterdemo/SyncRepository.kt \
  app/src/main/java/com/example/stepcounterdemo/data/HourlyStepEntity.kt \
  app/src/test/java/com/example/stepcounterdemo/SyncRepositoryTest.kt
```

In `StepCounterApplication.kt` replace

```kotlin
    val syncRepository: SyncRepository by lazy { SyncRepository() }
```

with

```kotlin
    val apiClient: ApiClient by lazy { ApiClient() }
```

and add the import `com.example.stepcounterdemo.sync.ApiClient`.

In `SettingsViewModel.kt` add the import `com.example.stepcounterdemo.sync.ApiClient` and replace the whole `testConnection()` function with:

```kotlin
    fun testConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            _testState.value = TestState.Loading
            val h = host.trim()
            _testState.value = when (val v = app.apiClient.checkApiVersion(h)) {
                is ApiClient.VersionResult.Incompatible ->
                    TestState.Failure(app.getString(R.string.settings_api_incompatible, v.serverVersion))
                is ApiClient.VersionResult.Failure -> TestState.Failure(v.message)
                ApiClient.VersionResult.Compatible ->
                    when (val a = app.apiClient.authenticate(h, username.trim(), password, app.deviceGuid)) {
                        is ApiClient.AuthResult.Success -> TestState.Success
                        ApiClient.AuthResult.InvalidCredentials -> TestState.Failure(app.getString(R.string.sync_auth_failed))
                        is ApiClient.AuthResult.Failure -> TestState.Failure(a.message)
                    }
            }
        }
    }
```

- [ ] **Step 6: Build and run all tests**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 7: Commit**

```bash
git add -A app/src/main app/src/test
git commit -m "feat: add ApiClient for API v1.0 and remove hourly SyncRepository"
```

---

### Task 16: SyncEngine, status store and WorkManager scheduling

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/SyncStatusStore.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/SyncWorker.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/sync/SyncScheduler.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/SyncStatusStoreTest.kt`

**Interfaces:**
- Consumes: `StepDao.getUnsyncedClosed/assignGuid/markSynced/markRejected`, `WindowCoalescer`, `ApiClient`, `CredentialStore`, test helpers `TestCipher`, `fakeJwt`.
- Produces:
  - `sealed interface SyncOutcome { Success(accepted: Int, rejected: Int); NotConfigured; Retry(reason: String); Failed(failure: SyncFailure) }`
  - `enum class SyncFailure { INCOMPATIBLE_SERVER, AUTH_FAILED, DEVICE_REJECTED, BAD_REQUEST }`
  - `class SyncEngine(dao, api, credentials, deviceGuid: () -> String, clock: () -> Long = System::currentTimeMillis, newGuid: () -> String = { UUID.randomUUID().toString() })` with `suspend fun run(): SyncOutcome` (one process-wide lock; network on `Dispatchers.IO`)
  - `data class SyncStatus(lastSuccessAt: Long?, lastError: String?)`; `class SyncStatusStore(prefs)` with `status: StateFlow<SyncStatus>`, `record(outcome: SyncOutcome, now: Long = System.currentTimeMillis())`. `lastError` holds a `SyncFailure.name` or a free-text retry reason.
  - `object SyncScheduler { fun schedulePeriodic(context); fun cancelPeriodic(context); fun syncNow(context); fun observeSyncNowRunning(context): Flow<Boolean> }`
  - `StepCounterApplication.syncStatus`, `StepCounterApplication.syncEngine`

- [ ] **Step 1: Write the failing tests**

`app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.app.Application
import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.stepcounterdemo.data.AppDatabase
import com.example.stepcounterdemo.data.StepDao
import com.example.stepcounterdemo.data.StepWindowEntity
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncEngineTest {

    /** Fake API v1.0 server. Accepts everything (answering in compact GUID form) unless told otherwise. */
    private class FakeServer : Dispatcher() {
        var versionBody = """{"api":"stepcounter","version":"1.0"}"""
        var authCode = 200
        val authCalls = AtomicInteger()
        val submitResponses = ArrayDeque<MockResponse>()
        val submitted = mutableListOf<JSONObject>()

        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            "/api/devices/stepcounter/version" -> MockResponse().setBody(versionBody)
            "/api/devices/auth" -> {
                authCalls.incrementAndGet()
                if (authCode == 200) {
                    MockResponse().setBody("""{"token":"${fakeJwt("human-1")}","session_guid":"s","expires_in":3600}""")
                } else MockResponse().setResponseCode(authCode)
            }
            "/api/devices/measurements/stepcounter" -> {
                val body = JSONObject(request.body.readUtf8())
                submitted += body
                submitResponses.removeFirstOrNull() ?: acceptAll(body)
            }
            else -> MockResponse().setResponseCode(404)
        }

        private fun acceptAll(body: JSONObject): MockResponse {
            val m = body.getJSONArray("measurements")
            val guids = (0 until m.length()).map { m.getJSONObject(it).getString("guid").replace("-", "") }
            return MockResponse().setBody(JSONObject().put("accepted", JSONArray(guids)).put("rejected", JSONArray()).toString())
        }

        fun sentMeasurements(): List<JSONObject> = submitted.flatMap { b ->
            val m = b.getJSONArray("measurements")
            (0 until m.length()).map { m.getJSONObject(it) }
        }
    }

    private val minute = 60_000L
    private val hour = 60 * minute
    private val now = 100 * hour
    private lateinit var server: MockWebServer
    private lateinit var fake: FakeServer
    private lateinit var db: AppDatabase
    private lateinit var dao: StepDao
    private lateinit var credentials: CredentialStore
    private lateinit var engine: SyncEngine
    private val guidCounter = AtomicInteger()

    @Before
    fun setUp() {
        fake = FakeServer()
        server = MockWebServer().apply { dispatcher = fake; start() }
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        dao = db.stepDao()
        val prefs = context.getSharedPreferences("sync_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }
        credentials = CredentialStore(prefs, TestCipher()).apply {
            host = server.url("/").toString().trimEnd('/')
            username = "u"
            password = "p"
        }
        engine = SyncEngine(
            dao, ApiClient(), credentials,
            deviceGuid = { "dev-1" },
            clock = { now },
            newGuid = { "00000000-0000-0000-0000-%012d".format(guidCounter.incrementAndGet()) }
        )
    }

    @After
    fun tearDown() {
        db.close()
        server.shutdown()
    }

    /** n contiguous one-minute windows of 10 steps starting at [start]. */
    private suspend fun insertContiguous(start: Long, n: Int) {
        dao.insertWindows((0 until n).map {
            StepWindowEntity(startMs = start + it * minute, endMs = start + (it + 1) * minute, steps = 10, bootCount = 1)
        })
    }

    /** n separated one-second windows (gap 2 s) so each becomes its own unit. */
    private suspend fun insertSeparated(start: Long, n: Int) {
        dao.insertWindows((0 until n).map {
            StepWindowEntity(startMs = start + it * 3_000, endMs = start + it * 3_000 + 1_000, steps = 1, bootCount = 1)
        })
    }

    @Test
    fun `not configured makes no request`() = runTest {
        credentials.password = ""
        assertEquals(SyncOutcome.NotConfigured, engine.run())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `contiguous small windows are sent as one measurement and marked synced`() = runTest {
        val t0 = now - hour
        insertContiguous(t0, 5)

        val outcome = engine.run()

        assertEquals(SyncOutcome.Success(1, 0), outcome)
        val sent = fake.sentMeasurements().single()
        assertEquals("00000000-0000-0000-0000-000000000001", sent.getString("guid"))
        assertEquals("human-1", sent.getString("humanId"))
        assertEquals(t0, sent.getLong("startTime"))
        assertEquals(t0 + 5 * minute, sent.getLong("endTime"))
        assertEquals(50, sent.getInt("stepCount"))
        assertEquals(0, dao.observePendingCount().first())
    }

    @Test
    fun `open windows are not sent`() = runTest {
        insertContiguous(now - 2 * minute, 1)
        assertEquals(SyncOutcome.Success(0, 0), engine.run())
        assertTrue(fake.submitted.isEmpty())
    }

    @Test
    fun `DUPLICATE marks synced, MALFORMED marks rejected and is not resent`() = runTest {
        insertContiguous(now - 2 * hour, 5)
        insertContiguous(now - hour, 5)
        fake.submitResponses += MockResponse().setBody(
            """{"accepted":[],"rejected":[
              {"guid":"00000000000000000000000000000001","error":"DUPLICATE"},
              {"guid":"00000000000000000000000000000002","error":"MALFORMED","detail":"bad"}]}"""
        )

        assertEquals(SyncOutcome.Success(1, 1), engine.run())
        assertEquals(0, dao.observePendingCount().first())
        assertEquals(1, dao.observeRejectedCount().first())

        engine.run()
        assertEquals(1, fake.submitted.size)
    }

    @Test
    fun `401 on submit re-authenticates once and retries`() = runTest {
        credentials.token = "stale"
        credentials.humanId = "human-1"
        credentials.tokenExpiresAt = now + hour
        insertContiguous(now - hour, 5)
        fake.submitResponses += MockResponse().setResponseCode(401)

        assertEquals(SyncOutcome.Success(1, 0), engine.run())
        assertEquals(1, fake.authCalls.get())
        assertEquals(2, fake.submitted.size)
    }

    @Test
    fun `server error returns Retry and the retry reuses the same guid`() = runTest {
        insertContiguous(now - hour, 5)
        fake.submitResponses += MockResponse().setResponseCode(503)

        assertTrue(engine.run() is SyncOutcome.Retry)
        assertEquals(SyncOutcome.Success(1, 0), engine.run())

        val guids = fake.sentMeasurements().map { it.getString("guid") }
        assertEquals(2, guids.size)
        assertEquals(1, guids.toSet().size)
    }

    @Test
    fun `more than 100 units are sent in batches of 100`() = runTest {
        insertSeparated(now - 2 * hour, 250)

        assertEquals(SyncOutcome.Success(250, 0), engine.run())
        assertEquals(listOf(100, 100, 50), fake.submitted.map { it.getJSONArray("measurements").length() })
    }

    @Test
    fun `concurrent runs send each window once`() = runTest {
        insertSeparated(now - 2 * hour, 30)

        listOf(async { engine.run() }, async { engine.run() }).awaitAll()

        val guids = fake.sentMeasurements().map { it.getString("guid") }
        assertEquals(30, guids.size)
        assertEquals(30, guids.toSet().size)
    }

    @Test
    fun `valid cached token is reused`() = runTest {
        credentials.token = fakeJwt("human-1")
        credentials.humanId = "human-1"
        credentials.tokenExpiresAt = now + 30 * minute
        insertContiguous(now - hour, 5)

        engine.run()

        assertEquals(0, fake.authCalls.get())
    }

    @Test
    fun `wrong credentials fail with AUTH_FAILED`() = runTest {
        fake.authCode = 401
        insertContiguous(now - hour, 5)
        assertEquals(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), engine.run())
    }

    @Test
    fun `old server fails with INCOMPATIBLE_SERVER`() = runTest {
        fake.versionBody = """{"version":"0.9"}"""
        assertEquals(SyncOutcome.Failed(SyncFailure.INCOMPATIBLE_SERVER), engine.run())
    }
}
```

`app/src/test/java/com/example/stepcounterdemo/sync/SyncStatusStoreTest.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class SyncStatusStoreTest {

    private val prefs = ApplicationProvider.getApplicationContext<Context>()
        .getSharedPreferences("status_test", Context.MODE_PRIVATE).also { it.edit().clear().commit() }

    @Test
    fun `success clears error, failures keep last success`() {
        val store = SyncStatusStore(prefs)
        assertEquals(SyncStatus(null, null), store.status.value)

        store.record(SyncOutcome.Success(3, 0), now = 1_000)
        assertEquals(SyncStatus(1_000, null), store.status.value)

        store.record(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), now = 2_000)
        assertEquals(SyncStatus(1_000, "AUTH_FAILED"), store.status.value)

        store.record(SyncOutcome.Retry("timeout"), now = 3_000)
        assertEquals(SyncStatus(1_000, "timeout"), SyncStatusStore(prefs).status.value)

        store.record(SyncOutcome.NotConfigured, now = 4_000)
        assertEquals(SyncStatus(1_000, "timeout"), store.status.value)
    }
}
```

- [ ] **Step 2: Run tests to verify they fail**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.SyncEngineTest" --tests "com.example.stepcounterdemo.sync.SyncStatusStoreTest"`
Expected: FAIL, unresolved references.

- [ ] **Step 3: Implement SyncEngine**

`sync/SyncEngine.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import com.example.stepcounterdemo.data.StepDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.util.UUID

sealed interface SyncOutcome {
    data class Success(val accepted: Int, val rejected: Int) : SyncOutcome
    data object NotConfigured : SyncOutcome
    data class Retry(val reason: String) : SyncOutcome
    data class Failed(val failure: SyncFailure) : SyncOutcome
}

enum class SyncFailure { INCOMPATIBLE_SERVER, AUTH_FAILED, DEVICE_REJECTED, BAD_REQUEST }

/** One upload pass: coalesce closed unsynced windows, assign + persist GUIDs, send in batches. */
class SyncEngine(
    private val dao: StepDao,
    private val api: ApiClient,
    private val credentials: CredentialStore,
    private val deviceGuid: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val newGuid: () -> String = { UUID.randomUUID().toString() },
) {

    private data class Session(val token: String, val humanId: String)

    private class Stop(val outcome: SyncOutcome) : Exception()

    suspend fun run(): SyncOutcome = lock.withLock {
        withContext(Dispatchers.IO) {
            try {
                runLocked()
            } catch (stop: Stop) {
                stop.outcome
            }
        }
    }

    private suspend fun runLocked(): SyncOutcome {
        if (!credentials.hasCredentials()) return SyncOutcome.NotConfigured
        val host = credentials.host

        when (val v = api.checkApiVersion(host)) {
            is ApiClient.VersionResult.Incompatible -> return SyncOutcome.Failed(SyncFailure.INCOMPATIBLE_SERVER)
            is ApiClient.VersionResult.Failure -> return SyncOutcome.Retry(v.message)
            ApiClient.VersionResult.Compatible -> Unit
        }

        val windows = dao.getUnsyncedClosed(clock() - CLOSE_DELAY_MS)
        if (windows.isEmpty()) return SyncOutcome.Success(0, 0)

        val units = WindowCoalescer.coalesce(windows).map { unit ->
            if (unit.guid != null) unit else {
                val guid = newGuid()
                dao.assignGuid(unit.windowIds, guid) // persisted before sending, so retries reuse it
                unit.copy(guid = guid)
            }
        }

        var session = session(host, forceRefresh = false)
        var accepted = 0
        var rejected = 0
        for (batch in units.chunked(ApiClient.MAX_BATCH)) {
            var result = api.submitBatch(host, session.token, batch.map { it.toMeasurement(session.humanId) })
            if (result is ApiClient.BatchResult.Unauthorized) {
                session = session(host, forceRefresh = true)
                result = api.submitBatch(host, session.token, batch.map { it.toMeasurement(session.humanId) })
            }
            when (result) {
                is ApiClient.BatchResult.Success -> {
                    val (a, r) = applyResult(batch, result)
                    accepted += a
                    rejected += r
                }
                ApiClient.BatchResult.Unauthorized -> return SyncOutcome.Failed(SyncFailure.AUTH_FAILED)
                ApiClient.BatchResult.DeviceRejected -> return SyncOutcome.Failed(SyncFailure.DEVICE_REJECTED)
                is ApiClient.BatchResult.BadRequest -> return SyncOutcome.Failed(SyncFailure.BAD_REQUEST)
                is ApiClient.BatchResult.ServerError -> return SyncOutcome.Retry("HTTP ${result.code}")
                is ApiClient.BatchResult.NetworkError -> return SyncOutcome.Retry(result.message)
            }
        }
        return SyncOutcome.Success(accepted, rejected)
    }

    private fun session(host: String, forceRefresh: Boolean): Session {
        val now = clock()
        if (!forceRefresh && credentials.token.isNotEmpty() && credentials.humanId.isNotEmpty() &&
            credentials.tokenExpiresAt - TOKEN_MARGIN_MS > now
        ) {
            return Session(credentials.token, credentials.humanId)
        }
        return when (val auth = api.authenticate(host, credentials.username, credentials.password, deviceGuid())) {
            is ApiClient.AuthResult.Success -> {
                credentials.token = auth.token
                credentials.humanId = auth.humanId
                credentials.tokenExpiresAt = now + auth.expiresInSec * 1_000
                Session(auth.token, auth.humanId)
            }
            ApiClient.AuthResult.InvalidCredentials -> {
                credentials.token = ""
                throw Stop(SyncOutcome.Failed(SyncFailure.AUTH_FAILED))
            }
            is ApiClient.AuthResult.Failure -> throw Stop(SyncOutcome.Retry(auth.message))
        }
    }

    /** Returns (synced count, rejected count). DUPLICATE counts as synced. */
    private suspend fun applyResult(batch: List<UploadUnit>, result: ApiClient.BatchResult.Success): Pair<Int, Int> {
        val byNormalized = batch.associateBy { ApiClient.normalizeGuid(it.guid!!) }
        val synced = result.accepted.mapNotNull { byNormalized[ApiClient.normalizeGuid(it)]?.guid }.toMutableList()
        var rejected = 0
        for (r in result.rejected) {
            val unit = byNormalized[ApiClient.normalizeGuid(r.guid)] ?: continue
            if (r.code == "DUPLICATE") {
                synced += unit.guid!!
            } else {
                dao.markRejected(unit.guid!!, listOfNotNull(r.code, r.detail).joinToString(": "))
                rejected++
            }
        }
        if (synced.isNotEmpty()) dao.markSynced(synced, clock())
        return synced.size to rejected
    }

    private fun UploadUnit.toMeasurement(humanId: String) =
        ApiClient.Measurement(guid!!, humanId, startMs, endMs, steps)

    companion object {
        const val CLOSE_DELAY_MS = 5 * 60_000L
        const val TOKEN_MARGIN_MS = 60_000L
        private val lock = Mutex()
    }
}
```

- [ ] **Step 4: Implement SyncStatusStore**

`sync/SyncStatusStore.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

data class SyncStatus(val lastSuccessAt: Long?, val lastError: String?)

class SyncStatusStore(private val prefs: SharedPreferences) {

    private val _status = MutableStateFlow(read())
    val status: StateFlow<SyncStatus> = _status

    fun record(outcome: SyncOutcome, now: Long = System.currentTimeMillis()) {
        val edit = prefs.edit()
        when (outcome) {
            is SyncOutcome.Success -> edit.putLong(K_LAST_SUCCESS, now).remove(K_LAST_ERROR)
            is SyncOutcome.Retry -> edit.putString(K_LAST_ERROR, outcome.reason)
            is SyncOutcome.Failed -> edit.putString(K_LAST_ERROR, outcome.failure.name)
            SyncOutcome.NotConfigured -> Unit
        }
        edit.apply()
        _status.value = read()
    }

    private fun read() = SyncStatus(
        lastSuccessAt = prefs.getLong(K_LAST_SUCCESS, 0L).takeIf { it > 0 },
        lastError = prefs.getString(K_LAST_ERROR, null),
    )

    private companion object {
        const val K_LAST_SUCCESS = "sync_last_success"
        const val K_LAST_ERROR = "sync_last_error"
    }
}
```

- [ ] **Step 5: Run tests to verify they pass**

Run: `./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.*"`
Expected: PASS (all sync tests).

- [ ] **Step 6: Implement worker and scheduler**

`sync/SyncWorker.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.example.stepcounterdemo.StepCounterApplication

class SyncWorker(context: Context, params: WorkerParameters) : CoroutineWorker(context, params) {
    override suspend fun doWork(): Result {
        val app = applicationContext as StepCounterApplication
        val outcome = app.syncEngine.run()
        app.syncStatus.record(outcome)
        return when (outcome) {
            is SyncOutcome.Success, SyncOutcome.NotConfigured -> Result.success()
            is SyncOutcome.Retry -> Result.retry()
            is SyncOutcome.Failed -> Result.failure()
        }
    }
}
```

`sync/SyncScheduler.kt`:

```kotlin
package com.example.stepcounterdemo.sync

import android.content.Context
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import java.util.concurrent.TimeUnit

object SyncScheduler {

    private const val PERIODIC = "sync_periodic"
    private const val NOW = "sync_now"

    private val constraints = Constraints(requiredNetworkType = NetworkType.CONNECTED)

    fun schedulePeriodic(context: Context) {
        val request = PeriodicWorkRequestBuilder<SyncWorker>(30, TimeUnit.MINUTES)
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 1, TimeUnit.MINUTES)
            .build()
        WorkManager.getInstance(context).enqueueUniquePeriodicWork(PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
    }

    fun cancelPeriodic(context: Context) {
        WorkManager.getInstance(context).cancelUniqueWork(PERIODIC)
    }

    fun syncNow(context: Context) {
        val request = OneTimeWorkRequestBuilder<SyncWorker>()
            .setConstraints(constraints)
            .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 30, TimeUnit.SECONDS)
            .build()
        WorkManager.getInstance(context).enqueueUniqueWork(NOW, ExistingWorkPolicy.KEEP, request)
    }

    fun observeSyncNowRunning(context: Context): Flow<Boolean> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWorkFlow(NOW)
            .map { infos -> infos.any { it.state == WorkInfo.State.RUNNING } }
}
```

- [ ] **Step 7: Wire into the application**

In `StepCounterApplication.kt`:
- add imports `com.example.stepcounterdemo.sync.SyncEngine`, `com.example.stepcounterdemo.sync.SyncScheduler`, `com.example.stepcounterdemo.sync.SyncStatusStore`
- below `val apiClient` add:

```kotlin
    val syncStatus: SyncStatusStore by lazy { SyncStatusStore(prefs) }
    val syncEngine: SyncEngine by lazy { SyncEngine(stepDao, apiClient, credentials, deviceGuid = { deviceGuid }) }
```

- in `onCreate()`, after `observeUiVisibility()`, add:

```kotlin
        if (credentials.hasCredentials()) SyncScheduler.schedulePeriodic(this)
```

- In `SettingsViewModel.save()`, after `credentials.token = ""`, add (with import `com.example.stepcounterdemo.sync.SyncScheduler`):

```kotlin
        if (credentials.hasCredentials()) SyncScheduler.schedulePeriodic(app) else SyncScheduler.cancelPeriodic(app)
```

- [ ] **Step 8: Build and run all tests**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 9: Commit**

```bash
git add app/src/main app/src/test/java/com/example/stepcounterdemo/sync
git commit -m "feat: add SyncEngine with WorkManager periodic and on-demand sync"
```

---

### Task 17: Settings screen rework and Today status lines

**Files:**
- Create: `app/src/main/java/com/example/stepcounterdemo/tracking/PowerUtils.kt`
- Create: `app/src/main/java/com/example/stepcounterdemo/ui/components/SyncStatusText.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt` (full replacement)
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt` (full replacement)
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/AppRoot.kt` (SettingsScreen call)
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/today/TodayViewModel.kt`, `TodayScreen.kt`
- Modify: `app/src/main/AndroidManifest.xml` (battery permission)
- Modify: strings (both files)

**Interfaces:**
- Consumes: `CredentialStore`, `AppSettings`, `SyncStatusStore`, `SyncScheduler`, `StepDao.observePendingCount/observeRejectedCount`, `Tracking`, `CsvExportDialog`, `LocaleManager`, `Banner`, `formatDateTimeShort`.
- Produces:
  - `object PowerUtils { fun isIgnoringBatteryOptimizations(context): Boolean; fun requestIgnoreIntent(context): Intent }`
  - `@Composable fun syncStatusText(status: SyncStatus): String`
  - `@Composable fun SettingsScreen(viewModel: SettingsViewModel = viewModel())` (no `onBack` any more)

This task has no unit test of its own: its logic is in classes already tested (`AppSettings`, `CredentialStore`, `SyncStatusStore`, `Tracking`). It is verified by the build and the manual check in Step 9.

- [ ] **Step 1: Add strings**

`values/strings.xml`:

```xml
    <string name="section_tracking">Sledování</string>
    <string name="section_goal">Denní cíl</string>
    <string name="section_server">Server</string>
    <string name="section_sync">Synchronizace</string>
    <string name="section_export">Export</string>
    <string name="section_language">Jazyk</string>
    <string name="pause_tracking">Pozastavit počítání</string>
    <string name="battery_ok">Optimalizace baterie je vypnutá ✓</string>
    <string name="battery_optimized_warning">Optimalizace baterie může zastavit počítání kroků.</string>
    <string name="fix">Opravit</string>
    <string name="goal_enabled">Zobrazovat denní cíl</string>
    <string name="goal_value">Cíl (kroků)</string>
    <string name="settings_saved">Uloženo</string>
    <string name="sync_now">Synchronizovat nyní</string>
    <string name="sync_last_success">Poslední úspěšná: %1$s</string>
    <string name="sync_never">Zatím nesynchronizováno</string>
    <string name="sync_pending">Čeká na odeslání: %1$d</string>
    <string name="sync_rejected">Odmítnuto serverem: %1$d</string>
    <string name="sync_error_network">Chyba sítě: %1$s</string>
    <string name="sync_error_incompatible">Nekompatibilní verze serveru</string>
    <string name="sync_bad_request">Server odmítl požadavek</string>
    <string name="export_all">Exportovat vše (CSV)</string>
```

`values-en/strings.xml`:

```xml
    <string name="section_tracking">Tracking</string>
    <string name="section_goal">Daily goal</string>
    <string name="section_server">Server</string>
    <string name="section_sync">Sync</string>
    <string name="section_export">Export</string>
    <string name="section_language">Language</string>
    <string name="pause_tracking">Pause tracking</string>
    <string name="battery_ok">Battery optimisation is off ✓</string>
    <string name="battery_optimized_warning">Battery optimisation may stop step tracking.</string>
    <string name="fix">Fix</string>
    <string name="goal_enabled">Show daily goal</string>
    <string name="goal_value">Goal (steps)</string>
    <string name="settings_saved">Saved</string>
    <string name="sync_now">Sync now</string>
    <string name="sync_last_success">Last success: %1$s</string>
    <string name="sync_never">Not synced yet</string>
    <string name="sync_pending">Pending: %1$d</string>
    <string name="sync_rejected">Rejected by server: %1$d</string>
    <string name="sync_error_network">Network error: %1$s</string>
    <string name="sync_error_incompatible">Incompatible server version</string>
    <string name="sync_bad_request">Server rejected the request</string>
    <string name="export_all">Export all (CSV)</string>
```

- [ ] **Step 2: Battery permission and helper**

In `AndroidManifest.xml` add:

```xml
    <uses-permission android:name="android.permission.REQUEST_IGNORE_BATTERY_OPTIMIZATIONS" />
```

`tracking/PowerUtils.kt`:

```kotlin
package com.example.stepcounterdemo.tracking

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings

object PowerUtils {
    fun isIgnoringBatteryOptimizations(context: Context): Boolean =
        context.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(context.packageName)

    fun requestIgnoreIntent(context: Context): Intent =
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
}
```

- [ ] **Step 3: Sync status text helper**

`ui/components/SyncStatusText.kt`:

```kotlin
package com.example.stepcounterdemo.ui.components

import androidx.compose.runtime.Composable
import androidx.compose.ui.res.stringResource
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.sync.SyncFailure
import com.example.stepcounterdemo.sync.SyncStatus

@Composable
fun syncStatusText(status: SyncStatus): String {
    val error = status.lastError
    if (error != null) {
        return when (error) {
            SyncFailure.AUTH_FAILED.name -> stringResource(R.string.sync_auth_failed)
            SyncFailure.DEVICE_REJECTED.name -> stringResource(R.string.sync_device_rejected)
            SyncFailure.INCOMPATIBLE_SERVER.name -> stringResource(R.string.sync_error_incompatible)
            SyncFailure.BAD_REQUEST.name -> stringResource(R.string.sync_bad_request)
            else -> stringResource(R.string.sync_error_network, error)
        }
    }
    return status.lastSuccessAt?.let { stringResource(R.string.sync_last_success, formatDateTimeShort(it)) }
        ?: stringResource(R.string.sync_never)
}
```

- [ ] **Step 4: Replace `SettingsViewModel.kt`**

```kotlin
package com.example.stepcounterdemo

import android.app.Application
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.stepcounterdemo.sync.ApiClient
import com.example.stepcounterdemo.sync.SyncScheduler
import com.example.stepcounterdemo.sync.SyncStatus
import com.example.stepcounterdemo.tracking.PowerUtils
import com.example.stepcounterdemo.tracking.Tracking
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

sealed class TestState {
    object Idle : TestState()
    object Loading : TestState()
    object Success : TestState()
    data class Failure(val message: String) : TestState()
}

class SettingsViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as StepCounterApplication
    private val credentials = app.credentials

    var host by mutableStateOf(credentials.host)
    var username by mutableStateOf(credentials.username)
    var password by mutableStateOf(credentials.password)
    var goalInput by mutableStateOf(app.settings.goalValue.toString())
    var hasCredentials by mutableStateOf(credentials.hasCredentials())
        private set

    private val _testState = MutableStateFlow<TestState>(TestState.Idle)
    val testState: StateFlow<TestState> = _testState

    private val _saved = MutableStateFlow(false)
    val saved: StateFlow<Boolean> = _saved

    private val _batteryOptimized = MutableStateFlow(false)
    val batteryOptimized: StateFlow<Boolean> = _batteryOptimized

    private val _paused = MutableStateFlow(Tracking.isPaused(application))
    val paused: StateFlow<Boolean> = _paused

    private val _exportRange = MutableStateFlow<Pair<LocalDate, LocalDate>?>(null)
    val exportRange: StateFlow<Pair<LocalDate, LocalDate>?> = _exportRange

    val goal: StateFlow<Int?> = app.settings.goal
    val syncStatus: StateFlow<SyncStatus> = app.syncStatus.status
    val pendingCount: StateFlow<Int> = app.stepDao.observePendingCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val rejectedCount: StateFlow<Int> = app.stepDao.observeRejectedCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
    val syncRunning: StateFlow<Boolean> = SyncScheduler.observeSyncNowRunning(application)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    fun refresh() {
        _batteryOptimized.value = !PowerUtils.isIgnoringBatteryOptimizations(app)
        _paused.value = Tracking.isPaused(app)
        viewModelScope.launch {
            val today = app.stats.today()
            _exportRange.value = (app.stats.firstDate() ?: today) to today
        }
    }

    fun testConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            _testState.value = TestState.Loading
            val h = host.trim()
            _testState.value = when (val v = app.apiClient.checkApiVersion(h)) {
                is ApiClient.VersionResult.Incompatible ->
                    TestState.Failure(app.getString(R.string.settings_api_incompatible, v.serverVersion))
                is ApiClient.VersionResult.Failure -> TestState.Failure(v.message)
                ApiClient.VersionResult.Compatible ->
                    when (val a = app.apiClient.authenticate(h, username.trim(), password, app.deviceGuid)) {
                        is ApiClient.AuthResult.Success -> TestState.Success
                        ApiClient.AuthResult.InvalidCredentials -> TestState.Failure(app.getString(R.string.sync_auth_failed))
                        is ApiClient.AuthResult.Failure -> TestState.Failure(a.message)
                    }
            }
        }
    }

    fun save() {
        credentials.host = host.trim()
        credentials.username = username.trim()
        credentials.password = password
        credentials.token = ""
        hasCredentials = credentials.hasCredentials()
        if (hasCredentials) SyncScheduler.schedulePeriodic(app) else SyncScheduler.cancelPeriodic(app)
        _saved.value = true
    }

    fun setGoalEnabled(enabled: Boolean) {
        app.settings.setGoal(enabled, goalInput.toIntOrNull() ?: app.settings.goalValue)
        goalInput = app.settings.goalValue.toString()
    }

    fun commitGoalValue() {
        goalInput.toIntOrNull()?.let { app.settings.setGoal(goal.value != null, it) }
        goalInput = app.settings.goalValue.toString()
    }

    fun syncNow() = SyncScheduler.syncNow(app)

    fun setPaused(paused: Boolean) {
        Tracking.setPaused(app, paused)
        _paused.value = paused
    }
}
```

- [ ] **Step 5: Replace `ui/SettingsScreen.kt`**

```kotlin
package com.example.stepcounterdemo.ui

import androidx.activity.compose.LocalActivity
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.stepcounterdemo.LocaleManager
import com.example.stepcounterdemo.R
import com.example.stepcounterdemo.SettingsViewModel
import com.example.stepcounterdemo.TestState
import com.example.stepcounterdemo.tracking.PowerUtils
import com.example.stepcounterdemo.ui.components.Banner
import com.example.stepcounterdemo.ui.components.syncStatusText
import com.example.stepcounterdemo.ui.export.CsvExportDialog

@Composable
fun SettingsScreen(viewModel: SettingsViewModel = viewModel()) {
    val context = LocalContext.current
    val activity = LocalActivity.current
    val testState by viewModel.testState.collectAsStateWithLifecycle()
    val goal by viewModel.goal.collectAsStateWithLifecycle()
    val syncStatus by viewModel.syncStatus.collectAsStateWithLifecycle()
    val pending by viewModel.pendingCount.collectAsStateWithLifecycle()
    val rejected by viewModel.rejectedCount.collectAsStateWithLifecycle()
    val syncRunning by viewModel.syncRunning.collectAsStateWithLifecycle()
    val batteryOptimized by viewModel.batteryOptimized.collectAsStateWithLifecycle()
    val paused by viewModel.paused.collectAsStateWithLifecycle()
    val exportRange by viewModel.exportRange.collectAsStateWithLifecycle()
    val saved by viewModel.saved.collectAsStateWithLifecycle()
    var showExport by remember { mutableStateOf(false) }

    LifecycleResumeEffect(Unit) {
        viewModel.refresh()
        onPauseOrDispose { }
    }

    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        SectionHeader(R.string.section_tracking)
        SwitchRow(R.string.pause_tracking, paused, viewModel::setPaused)
        if (batteryOptimized) {
            Banner(R.string.battery_optimized_warning, R.string.fix) {
                context.startActivity(PowerUtils.requestIgnoreIntent(context))
            }
        } else {
            Text(stringResource(R.string.battery_ok), style = MaterialTheme.typography.bodySmall)
        }

        SectionHeader(R.string.section_goal)
        SwitchRow(R.string.goal_enabled, goal != null, viewModel::setGoalEnabled)
        if (goal != null) {
            OutlinedTextField(
                value = viewModel.goalInput,
                onValueChange = { viewModel.goalInput = it.filter(Char::isDigit).take(6) },
                label = { Text(stringResource(R.string.goal_value)) },
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { viewModel.commitGoalValue() }),
                singleLine = true,
                modifier = Modifier.fillMaxWidth().onFocusChanged { if (!it.isFocused) viewModel.commitGoalValue() }
            )
        }

        SectionHeader(R.string.section_server)
        OutlinedTextField(
            value = viewModel.host,
            onValueChange = { viewModel.host = it },
            label = { Text(stringResource(R.string.settings_host)) },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = viewModel.username,
            onValueChange = { viewModel.username = it },
            label = { Text(stringResource(R.string.settings_username)) },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        OutlinedTextField(
            value = viewModel.password,
            onValueChange = { viewModel.password = it },
            label = { Text(stringResource(R.string.settings_password)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(onClick = viewModel::testConnection, enabled = testState !is TestState.Loading) {
                Text(stringResource(R.string.settings_test_connection))
            }
            Button(onClick = viewModel::save) { Text(stringResource(R.string.save)) }
            if (saved) Text(stringResource(R.string.settings_saved), color = MaterialTheme.colorScheme.primary)
        }
        when (val s = testState) {
            is TestState.Loading -> CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp)
            is TestState.Success -> Text(stringResource(R.string.settings_connection_ok), color = MaterialTheme.colorScheme.primary)
            is TestState.Failure -> Text(s.message, color = MaterialTheme.colorScheme.error)
            else -> Unit
        }

        SectionHeader(R.string.section_sync)
        Text(syncStatusText(syncStatus), style = MaterialTheme.typography.bodyMedium)
        Text(stringResource(R.string.sync_pending, pending), style = MaterialTheme.typography.bodySmall)
        if (rejected > 0) {
            Text(stringResource(R.string.sync_rejected, rejected), color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
        }
        Button(onClick = viewModel::syncNow, enabled = viewModel.hasCredentials && !syncRunning) {
            if (syncRunning) CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp)
            else Text(stringResource(R.string.sync_now))
        }

        SectionHeader(R.string.section_export)
        OutlinedButton(onClick = { showExport = true }, enabled = exportRange != null) {
            Text(stringResource(R.string.export_all))
        }

        SectionHeader(R.string.section_language)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(onClick = { LocaleManager.setLocale(context, "cs"); activity?.recreate() }) { Text("Čeština") }
            OutlinedButton(onClick = { LocaleManager.setLocale(context, "en"); activity?.recreate() }) { Text("English") }
        }
    }

    if (showExport) {
        exportRange?.let { (from, to) -> CsvExportDialog(from, to, onDismiss = { showExport = false }) }
    }
}

@Composable
private fun SectionHeader(@StringRes text: Int) {
    Text(
        stringResource(text),
        style = MaterialTheme.typography.titleMedium,
        color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(top = 16.dp)
    )
}

@Composable
private fun SwitchRow(@StringRes text: Int, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(stringResource(text), Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}
```

In `ui/AppRoot.kt` replace

```kotlin
            composable(TopDestination.SETTINGS.route) { SettingsScreen(onBack = {}, viewModel = viewModel()) }
```

with

```kotlin
            composable(TopDestination.SETTINGS.route) { SettingsScreen() }
```

and remove the now-unused import `androidx.lifecycle.viewmodel.compose.viewModel` from `AppRoot.kt`.

- [ ] **Step 6: Show sync and battery status on Today**

In `ui/today/TodayViewModel.kt`:
- add imports `com.example.stepcounterdemo.sync.SyncStatus` and `com.example.stepcounterdemo.tracking.PowerUtils`
- add below `notificationsEnabled`:

```kotlin
    val syncStatus: StateFlow<SyncStatus> = app.syncStatus.status

    private val _batteryOptimized = MutableStateFlow(false)
    val batteryOptimized: StateFlow<Boolean> = _batteryOptimized

    private val _syncConfigured = MutableStateFlow(false)
    val syncConfigured: StateFlow<Boolean> = _syncConfigured
```

- replace `refresh()` with:

```kotlin
    fun refresh() {
        _status.value = Tracking.status(app)
        _notificationsEnabled.value = NotificationManagerCompat.from(app).areNotificationsEnabled()
        _batteryOptimized.value = !PowerUtils.isIgnoringBatteryOptimizations(app)
        _syncConfigured.value = app.credentials.hasCredentials()
    }
```

In `ui/today/TodayScreen.kt`:
- add imports `com.example.stepcounterdemo.tracking.PowerUtils` and `com.example.stepcounterdemo.ui.components.syncStatusText`
- after the `notificationsEnabled` state line add:

```kotlin
    val syncStatus by viewModel.syncStatus.collectAsStateWithLifecycle()
    val batteryOptimized by viewModel.batteryOptimized.collectAsStateWithLifecycle()
    val syncConfigured by viewModel.syncConfigured.collectAsStateWithLifecycle()
```

- after the line `if (status == TrackingStatus.ACTIVE && !notificationsEnabled) Banner(R.string.status_notifications_off)` add:

```kotlin
        if (status == TrackingStatus.ACTIVE && batteryOptimized) {
            Banner(R.string.battery_optimized_warning, R.string.fix) {
                context.startActivity(PowerUtils.requestIgnoreIntent(context))
            }
        }
```

- after the `BarChart(...)` call at the end of the `Column` add:

```kotlin
        if (syncConfigured) {
            Text(
                syncStatusText(syncStatus),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
```

- [ ] **Step 7: Build and run all tests**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 8: Commit**

```bash
git add app/src/main
git commit -m "feat: rework Settings (goal, sync status, export all, battery, pause, language)"
```

- [ ] **Step 9: Manual check (skip if no device, and note it)**

Expected on a device:
- toggling "Pause tracking" removes the notification, and Today shows "paused"; toggling back restores it
- enabling the goal shows the ring on Today and a dashed line in History Week view
- Save with a reachable server shows "Saved"; Sync now shows a spinner, then "Last success: …"
- wrong password then Sync now shows the auth-failed text
- the battery "Fix" button opens the system dialog
- the language buttons switch the UI language

---

### Task 18: Cleanup, README and end-to-end verification

**Files:**
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-en/strings.xml` (remove unused)
- Modify: `README.md` (full replacement)

- [ ] **Step 1: Remove unused strings**

For each name below, run `grep -rn "R.string.<name>" app/src/main/java` and delete the `<string>` entry from **both** strings files when there are no matches:
`run_in_background`, `start`, `stop`, `last_24h`, `last_24_hours_title`, `notification_stop_action`, `sync`, `last_sync_failed`, `last_sync_time`, `sync_success`, `sync_failure`, `navigate_back`, `settings_title`.

Then run lint:

Run: `./gradlew :app:lintDebug`
Expected: no `UnusedResources` warnings for strings and no `MissingTranslation` errors. Fix any that remain.

- [ ] **Step 2: Replace `README.md`**

````markdown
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
````

- [ ] **Step 3: Full test run**

Run: `./gradlew :app:testDebugUnitTest :app:assembleDebug :app:lintDebug`
Expected: BUILD SUCCESSFUL, all tests pass.

- [ ] **Step 4: Device checklist (needs a physical device with a step sensor; record results in the task report, and mark each item "not run" if no device)**

1. **Reboot.** Walk 50 steps, `adb reboot`, walk 50 steps without opening the app, wait 2 min, open the app. Expected: the notification is back after boot and Today includes both walks.
2. **Doze.** `adb shell dumpsys deviceidle force-idle`, walk 30 steps, `adb shell dumpsys deviceidle unforce`, open the app. Expected: the steps are present with plausible times.
3. **Battery.** `adb shell dumpsys batterystats --reset`, leave the phone idle with tracking on for 1 hour, then `adb shell dumpsys batterystats com.example.stepcounterdemo | grep -i -E "wake|sensor"`. Expected: no wakelocks held for long periods; sensor wakeups at most about every 5 min.
4. **Real server.** Configure the v1.0 server in Settings, Test Connection, Save, Sync now. Expected: "Last success" updates, pending drops to 0, and the records appear in the server's `sensor_measurements_stepcounter` table with 5-minute-or-longer windows.
5. **Upgrade from v1.** Install the v1 APK with some data, then install this build. Expected: the history shows the v1 hours, and `step_db` is gone.

- [ ] **Step 5: Commit**

```bash
git add README.md app/src/main/res
git commit -m "docs: update README for v2; remove unused strings"
```
