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

    /** Fake API v1.1 server. Accepts everything (answering in compact GUID form) unless told otherwise. */
    private class FakeServer : Dispatcher() {
        var versionBody = """{"api":"stepcounter","version":"1.1"}"""
        var authCode = 200
        val authCalls = AtomicInteger()
        val authBodies = mutableListOf<JSONObject>()
        var subForToken: (String) -> String = { "human-1" }
        /** Runs once, while the next auth request is in flight (simulates Settings saving meanwhile). */
        var duringAuth: (() -> Unit)? = null
        val submitResponses = ArrayDeque<MockResponse>()
        val submitted = mutableListOf<JSONObject>()

        @Synchronized
        override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
            "/api/devices/stepcounter/version" -> MockResponse().setBody(versionBody)
            "/api/devices/auth" -> {
                authCalls.incrementAndGet()
                val authBody = JSONObject(request.body.readUtf8())
                authBodies += authBody
                duringAuth?.also { duringAuth = null }?.invoke()
                if (authCode == 200) {
                    MockResponse().setBody("""{"token":"${fakeJwt(subForToken(authBody.getString("api_token")))}","session_guid":"s","expires_in":3600}""")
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
            apiToken = "sct_test"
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
        credentials.apiToken = ""
        assertEquals(SyncOutcome.NotConfigured, engine.run())
        assertEquals(0, server.requestCount)
    }

    @Test
    fun `needs re-entry fails with AUTH_FAILED and makes no request`() = runTest {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("sync_test", Context.MODE_PRIVATE)
        val wrongKeyStore = CredentialStore(prefs, TestCipher())
        assertEquals("", wrongKeyStore.apiToken) // AEAD failure: permanent, sets the flag
        assertTrue(wrongKeyStore.needsReentry)

        assertEquals(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), SyncEngine(dao, ApiClient(), wrongKeyStore, { "device-guid" }).run())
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
        credentials.jwt = "stale"
        credentials.humanId = "human-1"
        credentials.jwtExpiresAt = now + hour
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
    fun `unreachable server returns Retry with UNREACHABLE code`() = runTest {
        server.shutdown()
        assertEquals(SyncOutcome.Retry("UNREACHABLE"), engine.run())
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

        val newGuid = { "00000000-0000-0000-0000-%012d".format(guidCounter.incrementAndGet()) }
        val engineA = SyncEngine(dao, ApiClient(), credentials, { "dev-1" }, { now }, newGuid)
        val engineB = SyncEngine(dao, ApiClient(), credentials, { "dev-1" }, { now }, newGuid)
        listOf(async { engineA.run() }, async { engineB.run() }).awaitAll()

        val guids = fake.sentMeasurements().map { it.getString("guid") }
        assertEquals(30, guids.size)
        assertEquals(30, guids.toSet().size)
    }

    @Test
    fun `429 on submit returns Retry and keeps windows pending`() = runTest {
        insertContiguous(now - hour, 5)
        val before = dao.observePendingCount().first()
        fake.submitResponses += MockResponse().setResponseCode(429)

        assertTrue(engine.run() is SyncOutcome.Retry)
        assertEquals(before, dao.observePendingCount().first())
    }

    @Test
    fun `valid cached token is reused`() = runTest {
        credentials.jwt = fakeJwt("human-1")
        credentials.humanId = "human-1"
        credentials.jwtExpiresAt = now + 30 * minute
        insertContiguous(now - hour, 5)

        engine.run()

        assertEquals(0, fake.authCalls.get())
    }

    @Test
    fun `invalid api token fails with AUTH_FAILED and clears the jwt`() = runTest {
        fake.authCode = 401
        credentials.jwt = "expired"
        credentials.jwtExpiresAt = now - hour
        insertContiguous(now - hour, 5)

        assertEquals(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), engine.run())
        assertEquals("", credentials.jwt)
        assertEquals(0, fake.submitted.size)
    }

    @Test
    fun `old server fails with INCOMPATIBLE_SERVER`() = runTest {
        fake.versionBody = """{"version":"0.9"}"""
        assertEquals(SyncOutcome.Failed(SyncFailure.INCOMPATIBLE_SERVER), engine.run())
    }

    @Test
    fun `auth sends the stored api token`() = runTest {
        credentials.apiToken = " sct_pasted\n"
        insertContiguous(now - hour, 5)

        engine.run()

        assertEquals("sct_pasted", fake.authBodies.single().getString("api_token"))
        assertEquals("dev-1", fake.authBodies.single().getString("device_guid"))
    }

    @Test
    fun `deactivated device on auth fails with DEVICE_REJECTED`() = runTest {
        fake.authCode = 403
        insertContiguous(now - hour, 5)

        assertEquals(SyncOutcome.Failed(SyncFailure.DEVICE_REJECTED), engine.run())
        assertEquals(0, fake.submitted.size)
    }

    @Test
    fun `server on API 1_0 fails with INCOMPATIBLE_SERVER and makes no auth call`() = runTest {
        fake.versionBody = """{"api":"stepcounter","version":"1.0"}"""
        insertContiguous(now - hour, 5)

        assertEquals(SyncOutcome.Failed(SyncFailure.INCOMPATIBLE_SERVER), engine.run())
        assertEquals(0, fake.authCalls.get())
    }

    @Test
    fun `token revoked while jwt cached fails with AUTH_FAILED and keeps windows pending`() = runTest {
        credentials.jwt = fakeJwt("human-1")
        credentials.humanId = "human-1"
        credentials.jwtExpiresAt = now + 30 * minute
        insertContiguous(now - hour, 5)
        val before = dao.observePendingCount().first()
        fake.submitResponses += MockResponse().setResponseCode(401)
        fake.authCode = 401

        assertEquals(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), engine.run())
        assertEquals(1, fake.authCalls.get())
        assertEquals("", credentials.jwt)
        assertEquals(before, dao.observePendingCount().first())
    }

    @Test
    fun `upgraded password install uploads pending windows once a token is saved`() = runTest {
        val prefs = ApplicationProvider.getApplicationContext<Context>()
            .getSharedPreferences("sync_test", Context.MODE_PRIVATE)
        credentials.apiToken = ""
        prefs.edit().putString("server_username", "alice").putString("server_password_enc", "x").commit()
        credentials.migrate()
        insertContiguous(now - hour, 5)

        assertEquals(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), engine.run())
        assertEquals(0, server.requestCount)

        credentials.apiToken = "sct_new"
        assertEquals(SyncOutcome.Success(1, 0), engine.run())
        assertEquals(0, dao.observePendingCount().first())
    }

    @Test
    fun `switching to another user's token keeps older windows back and uploads only newer ones`() = runTest {
        credentials.humanId = "human-A" // previous user synced from this phone
        insertContiguous(now - 3 * hour, 5) // previous user's unsynced steps
        credentials.apiToken = "sct_user_b"
        credentials.tokenChangedAt = now - 2 * hour
        insertContiguous(now - hour, 5) // new user's steps

        assertEquals(SyncOutcome.Success(1, 0), engine.run())

        val sent = fake.sentMeasurements().single()
        assertEquals(now - hour, sent.getLong("startTime"))
        assertEquals("human-1", sent.getString("humanId"))
        assertEquals("human-1", credentials.humanId)
        assertEquals(5, dao.observeOtherUserCount().first())
        assertEquals(0, dao.observePendingCount().first())
    }

    @Test
    fun `new token for the same user uploads all pending windows`() = runTest {
        credentials.humanId = "human-1"
        insertContiguous(now - 3 * hour, 5)
        credentials.apiToken = "sct_regenerated"
        credentials.tokenChangedAt = now - 2 * hour
        insertContiguous(now - hour, 5)

        assertEquals(SyncOutcome.Success(2, 0), engine.run())
        assertEquals(0, dao.observeOtherUserCount().first())
    }

    @Test
    fun `first configuration uploads windows recorded before the token was set`() = runTest {
        insertContiguous(now - 3 * hour, 5)
        credentials.tokenChangedAt = now - 2 * hour

        assertEquals(SyncOutcome.Success(1, 0), engine.run())
        assertEquals(0, dao.observeOtherUserCount().first())
    }

    @Test
    fun `user change detected on re-auth mid-run stops, next run uploads only the new user's windows`() = runTest {
        credentials.humanId = "human-A"
        credentials.jwt = fakeJwt("human-A")
        credentials.jwtExpiresAt = now + 30 * minute
        credentials.tokenChangedAt = now - 2 * hour
        insertContiguous(now - 3 * hour, 5)
        insertContiguous(now - hour, 5)
        fake.submitResponses += MockResponse().setResponseCode(401)

        assertEquals(SyncOutcome.Success(0, 0), engine.run())
        assertEquals(5, dao.observeOtherUserCount().first())

        assertEquals(SyncOutcome.Success(1, 0), engine.run())
        val last = fake.submitted.last().getJSONArray("measurements")
        assertEquals(1, last.length())
        assertEquals("human-1", last.getJSONObject(0).getString("humanId"))
    }

    @Test
    fun `token saved for another user while auth is in flight never uploads the new user's steps as the old user`() = runTest {
        fake.subForToken = { if (it == "sct_user_a") "human-A" else "human-1" }
        credentials.apiToken = "sct_user_a"
        credentials.humanId = "human-A"
        insertContiguous(now - 3 * hour, 5) // user A's pending steps
        insertContiguous(now - hour, 5) // recorded after the switch below
        fake.duringAuth = { // what SettingsViewModel.save() does
            credentials.apiToken = "sct_user_b"
            credentials.tokenChangedAt = now - 2 * hour
            credentials.jwt = ""
        }

        assertEquals(SyncOutcome.Success(1, 0), engine.run())

        val sent = fake.sentMeasurements().single()
        assertEquals(now - hour, sent.getLong("startTime"))
        assertEquals("human-1", sent.getString("humanId"))
        assertEquals("human-1", credentials.humanId)
        assertEquals(fakeJwt("human-1"), credentials.jwt)
        assertEquals(5, dao.observeOtherUserCount().first())
    }
}
