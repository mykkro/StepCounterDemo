package com.example.stepcounterdemo.sync

import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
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
    fun `version 1_1 and newer are compatible, older is not`() {
        server.enqueue(MockResponse().setBody("""{"api":"stepcounter","version":"1.1"}"""))
        server.enqueue(MockResponse().setBody("""{"version":"2.0"}"""))
        server.enqueue(MockResponse().setBody("""{"version":"1.0"}"""))
        server.enqueue(MockResponse().setBody("""{"version":"0.9"}"""))

        assertEquals(ApiClient.VersionResult.Compatible, api.checkApiVersion(host))
        assertEquals(ApiClient.VersionResult.Compatible, api.checkApiVersion(host))
        assertEquals(ApiClient.VersionResult.Incompatible("1.0"), api.checkApiVersion(host))
        assertEquals(ApiClient.VersionResult.Incompatible("0.9"), api.checkApiVersion(host))
        assertEquals("/api/devices/stepcounter/version", server.takeRequest().path)
    }

    @Test
    fun `unreachable host is UNREACHABLE for version, auth and submit`() {
        server.shutdown()
        assertEquals(ApiErrorKind.UNREACHABLE, (api.checkApiVersion(host) as ApiClient.VersionResult.Failure).kind)
        assertEquals(ApiErrorKind.UNREACHABLE, (api.authenticate(host, "tok", "d") as ApiClient.AuthResult.Failure).kind)
        assertEquals(ApiErrorKind.UNREACHABLE, (api.submitBatch(host, "t", listOf(m)) as ApiClient.BatchResult.NetworkError).kind)
    }

    @Test
    fun `invalid URL is INVALID_URL`() {
        assertEquals(ApiErrorKind.INVALID_URL, (api.checkApiVersion("http") as ApiClient.VersionResult.Failure).kind)
        assertEquals(ApiErrorKind.INVALID_URL, (api.authenticate("http", "tok", "d") as ApiClient.AuthResult.Failure).kind)
        assertEquals(ApiErrorKind.INVALID_URL, (api.submitBatch("http", "t", listOf(m)) as ApiClient.BatchResult.NetworkError).kind)
    }

    @Test
    fun `non-JSON version body is BAD_RESPONSE`() {
        server.enqueue(MockResponse().setBody("<html>hello</html>"))
        assertEquals(ApiErrorKind.BAD_RESPONSE, (api.checkApiVersion(host) as ApiClient.VersionResult.Failure).kind)
    }

    @Test
    fun `version 404 is HTTP_ERROR with code detail`() {
        server.enqueue(MockResponse().setResponseCode(404))
        assertEquals(ApiClient.VersionResult.Failure(ApiErrorKind.HTTP_ERROR, "HTTP 404"), api.checkApiVersion(host))
    }

    @Test
    fun `authenticate sends the API token and parses token, sub and lifetime`() {
        val jwt = fakeJwt("human-1")
        server.enqueue(MockResponse().setBody("""{"token":"$jwt","session_guid":"s","expires_in":3600}"""))

        val result = api.authenticate(host, "sct_abc", "dev-1")

        assertEquals(ApiClient.AuthResult.Success(jwt, "human-1", 3600), result)
        val request = server.takeRequest()
        assertEquals("/api/devices/auth", request.path)
        val body = JSONObject(request.body.readUtf8())
        assertEquals("sct_abc", body.getString("api_token"))
        assertEquals("dev-1", body.getString("device_guid"))
        assertEquals("stepcounter", body.getString("device_type"))
        assertEquals(false, body.has("username"))
        assertEquals(false, body.has("password"))
    }

    @Test
    fun `authenticate maps 401 and 400 to InvalidToken, 403 to DeviceRejected, others to Failure`() {
        server.enqueue(MockResponse().setResponseCode(401).setBody("""{"error":"INVALID_TOKEN"}"""))
        server.enqueue(MockResponse().setResponseCode(400).setBody("""{"error":"MALFORMED"}"""))
        server.enqueue(MockResponse().setResponseCode(403).setBody("""{"error":"DEVICE_INACTIVE"}"""))
        server.enqueue(MockResponse().setResponseCode(429))
        server.enqueue(MockResponse().setResponseCode(500))

        assertEquals(ApiClient.AuthResult.InvalidToken, api.authenticate(host, "t", "d"))
        assertEquals(ApiClient.AuthResult.InvalidToken, api.authenticate(host, "t", "d"))
        assertEquals(ApiClient.AuthResult.DeviceRejected, api.authenticate(host, "t", "d"))
        assertEquals(ApiClient.AuthResult.Failure(ApiErrorKind.HTTP_ERROR, "HTTP 429"), api.authenticate(host, "t", "d"))
        assertEquals(ApiClient.AuthResult.Failure(ApiErrorKind.HTTP_ERROR, "HTTP 500"), api.authenticate(host, "t", "d"))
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
