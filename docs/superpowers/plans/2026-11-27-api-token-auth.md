# API Token Authentication Implementation Plan

> **For agentic workers:** REQUIRED SUB-SKILL: Use superpowers:subagent-driven-development (recommended) or superpowers:executing-plans to implement this plan task-by-task. Steps use checkbox (`- [ ]`) syntax for tracking.

**Goal:** Replace username + password sync login with a server-generated, pasted API token that is exchanged for the existing JWT (server API 1.1).

**Architecture:** The API contract gains a 1.1 version whose `POST /api/devices/auth` takes `api_token` instead of `username`/`password`; everything after auth (JWT, sessions, batch upload) is unchanged. In the app, `CredentialStore` swaps username/password for an encrypted `apiToken` and wipes legacy credentials on upgrade (flagging re-entry), `ApiClient`/`SyncEngine` send the token, and Settings shows a single masked token field.

**Tech Stack:** Kotlin, Jetpack Compose (Material 3, `material-icons-core` only), OkHttp + MockWebServer, Robolectric, SharedPreferences + Android Keystore (`SecretCipher`), Gradle (AGP 9.1, JDK 21).

**Spec:** [docs/superpowers/specs/2026-11-27-api-token-auth-design.md](../specs/2026-11-27-api-token-auth-design.md)

## Global Constraints

- App requires server API version **≥ 1.1**; `1.0` and below are `Incompatible`.
- Auth request body is exactly `{ "api_token", "device_guid", "device_type": "stepcounter" }` — no `username`/`password`.
- HTTP 400 and 401 from auth → `AuthResult.InvalidToken`.
- The app treats the token as opaque: trims surrounding whitespace, checks non-empty, never validates the `sct_` prefix.
- API token stored encrypted under pref key `api_token_enc`; JWT stays under `jwt_token_enc`, expiry under `jwt_expires_at`.
- Legacy keys removed on upgrade: `server_username`, `server_password_enc`, `server_password`, `jwt_token`.
- `migrate()` runs on every app start and must never touch the API token or cached JWT of an already-migrated install.
- Strings exist in Czech (`values/strings.xml`, default) and English (`values-en/strings.xml`); every added string goes in both.
- Only `material-icons-core` is a dependency — do not use `Icons.Filled.Visibility` (extended set).
- Commits end with `Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>`.
- Auth 403 → `AuthResult.DeviceRejected` → `SyncFailure.DEVICE_REJECTED`.
- Windows of a previous user are marked `sync_error = 'OTHER_USER'`, never uploaded, kept locally, and not counted as "rejected by server".
- Work on branch `feature/api-token-auth`.

## Review Focus

1. **Already-migrated install restarting the app** — `migrate()` on every launch must keep the API token and cached JWT (otherwise every launch re-auths and opens a new server session). Pinned in Task 2 CredentialStoreTest.
2. **Install where Settings was saved with blank fields** (empty `server_username` key exists) — must not be treated as a password install, so no spurious "re-enter token" state. Pinned in Task 2 CredentialStoreTest.
3. **Token pasted with a trailing newline/spaces** — stored and sent trimmed. Pinned in Task 2 CredentialStoreTest (setter trims) and SyncEngineTest (token sent on the wire).
4. **Token revoked while a JWT is cached** — submit 401 → one re-auth → auth 401 → `AUTH_FAILED` with JWT cleared, measurements stay pending. Pinned in Task 2 SyncEngineTest.
5. **Upgraded user with unsynced steps** — after upgrade sync reports `AUTH_FAILED`; once a token is saved the pending windows upload. Pinned in Task 2 SyncEngineTest.

---

## Gradle environment (read before running any Gradle command)

On this machine Avast HTTPS scanning breaks JVM TLS (`PKIX path building failed`) for Gradle and Robolectric downloads, and `java` is not on PATH. Create a helper once (the `.superpowers/` folder is gitignored):

```bash
mkdir -p /c/Work/StepCounterDemo/.superpowers/sdd/2026-11-27-api-token-auth
cat > /c/Work/StepCounterDemo/.superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh <<'EOF'
JBR="/c/Program Files/Android/Android Studio/jbr"
TS="/c/Work/StepCounterDemo/.superpowers/sdd/2026-11-27-api-token-auth/ts.jks"
if [ ! -f "$TS" ]; then
  cp "$JBR/lib/security/cacerts" "$TS"
  "$JBR/bin/keytool" -importcert -noprompt -alias avast \
    -file "/c/ProgramData/Avast Software/Avast/wscert.pem" -keystore "$TS" -storepass changeit
fi
export JAVA_HOME="$JBR"
export JAVA_TOOL_OPTIONS="-Djavax.net.ssl.trustStore=$TS -Djavax.net.ssl.trustStorePassword=changeit"
export GRADLE_OPTS="$JAVA_TOOL_OPTIONS"
EOF
```

Prefix every Gradle command with `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh &&` (run from the repo root in Git Bash). If `wscert.pem` does not exist, the machine has no Avast and you can skip the truststore lines.

---

### Task 1: API 1.1 contract document

**Files:**
- Create: `server/1.1/API.md` (copied from `server/1.0/API.md`, then edited)

**Interfaces:**
- Consumes: nothing.
- Produces: the contract the app implements in Task 2 (auth body fields `api_token`, `device_guid`, `device_type`; version `"1.1"`).

- [ ] **Step 1: Copy the 1.0 document**

```bash
mkdir -p server/1.1 && cp server/1.0/API.md server/1.1/API.md
```

- [ ] **Step 2: Update the header**

In `server/1.1/API.md` replace

```markdown
**API version:** 1.0 (released 2026-04-15)  
```

with

```markdown
**API version:** 1.1 (released 2026-11-27)  
**Changes from 1.0:** device authentication uses a server-generated API token instead of username + password (section 2). All other endpoints are unchanged.  
```

- [ ] **Step 3: Update the version response in section 1**

Replace

```json
{
  "api":      "stepcounter",
  "version":  "1.0",
  "released": "2026-04-15"
}
```

with

```json
{
  "api":      "stepcounter",
  "version":  "1.1",
  "released": "2026-11-27"
}
```

- [ ] **Step 4: Replace the request part of section 2**

Replace everything from the line `Call once per session before submitting measurements.` up to (not including) `### Response 200` with:

````markdown
Call once per session before submitting measurements. The server auto-registers the device on first successful auth (upsert on `device_guid`).

### Request body

```json
{
  "api_token":   "sct_Q2hhbmdlTWVQbGVhc2VUaGlzSXNBbkV4YW1wbGU",
  "device_guid": "550e8400-e29b-41d4-a716-446655440002",
  "device_type": "stepcounter"
}
```

| Field         | Type   | Required | Description |
|---------------|--------|----------|-------------|
| `api_token`   | string | ✓        | API token of the client user, generated by the server (see *API tokens* below) |
| `device_guid` | string | ✓        | UUID identifying the physical device (generated once by the app and persisted) |
| `device_type` | string | ✓        | Must be `"stepcounter"` |

`username` and `password` are not accepted in 1.1.

### API tokens

Requirements for the server:

- A token is opaque and server-generated, with at least 128 bits of cryptographic randomness.
- Suggested format: `sct_` followed by base64url characters, so tokens are recognizable when pasted or found in logs. This is a recommendation only; clients must not depend on the prefix.
- Each client user has exactly one active token. Generating a new token immediately revokes the previous one.
- The server stores only a SHA-256 hash of the token, never the token itself. A fast hash is sufficient because the token is high-entropy.
- A token does not expire on its own; it is valid until revoked or regenerated.
- One token may be used from any number of devices; each device is registered on its first auth.
- **Known limitation:** revoking a token does not invalidate JWTs already issued from it. They stay valid until their normal expiry (at most 1 hour).

````

- [ ] **Step 5: Update `expires_in`, the auth error table, and add the open question**

In the section 2 response table replace

```markdown
| `expires_in`   | Token lifetime in seconds (always 3600). |
```

(the exact column padding may differ — match the `expires_in` row) with

```markdown
| `expires_in`   | JWT lifetime in seconds (currently 3600). Clients must use the returned value, not assume 3600. |
```

Replace the whole `### Error responses` table of section 2 (the rows for 400, 401, 422) with:

```markdown
Every error response has a JSON body `{"error": "<CODE>", "detail": "<optional text>"}`.

| HTTP | `error`               | Condition |
|------|-----------------------|-----------|
| 400  | `MALFORMED`           | Missing or invalid fields |
| 401  | `INVALID_TOKEN`       | Unknown or revoked API token |
| 403  | `DEVICE_INACTIVE`     | The device is registered but deactivated |
| 422  | `UNKNOWN_DEVICE_TYPE` | Unknown `device_type` |
| 429  | `RATE_LIMITED`        | Too many auth attempts; may include a `Retry-After` header |

The server must not log the request body of this endpoint, because it contains the API token.
```

At the end of section 5 (*Session Linking*) append:

```markdown

> **Open question (not changed in 1.1):** background sync re-authenticates whenever the JWT expires, so a session is an arbitrary slice of about an hour, not a meaningful unit such as a workout. This was already true in 1.0. If training-plan pairing needs sessions to mean something, that needs its own design.
```

- [ ] **Step 6: Check nothing else mentions username/password**

Run: `grep -n -i "username\|password\|always 3600" server/1.1/API.md`
Expected: only the line `` `username` and `password` are not accepted in 1.1. ``

- [ ] **Step 7: Commit**

```bash
git add server/1.1/API.md
git commit -m "docs: server API 1.1 contract with API token authentication

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 2: App authenticates with an API token

This task changes `ApiClient`, `CredentialStore`, and `SyncEngine` together, plus the minimum Settings changes needed to compile, because removing `username`/`password` breaks every caller at once. Tests for all three come first.

**Files:**
- Modify: `app/src/main/java/com/example/stepcounterdemo/sync/ApiClient.kt`
- Modify (full rewrite): `app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt:98-118`
- Modify: `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt:33`
- Modify: `app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt:107-121`
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-en/strings.xml`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/ApiClientTest.kt`
- Test (full rewrite): `app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt`

**Interfaces:**
- Consumes: Task 1 contract.
- Produces (used by Task 3):
  - `ApiClient.authenticate(host: String, apiToken: String, deviceGuid: String): ApiClient.AuthResult`
  - `ApiClient.AuthResult.InvalidToken` (data object; replaces `InvalidCredentials`), `ApiClient.AuthResult.DeviceRejected` (data object, HTTP 403)
  - `CredentialStore.apiToken: String` (encrypted; setter trims; non-empty value clears `needsReentry`)
  - `CredentialStore.jwt: String` (was `token`), `CredentialStore.jwtExpiresAt: Long` (was `tokenExpiresAt`)
  - `CredentialStore.needsReentry: Boolean` (unchanged), `CredentialStore.hasCredentials(): Boolean` = host non-blank && apiToken non-empty
  - `CredentialStore.migrate()` (replaces `migratePlaintext()`)
  - `SettingsViewModel.apiToken: String` (Compose state; replaces `username` and `password`)
  - String resource `R.string.settings_api_token`

- [ ] **Step 1: Update ApiClientTest**

In `app/src/test/java/com/example/stepcounterdemo/sync/ApiClientTest.kt`:

Replace the test `version 1_0 and newer are compatible, older is not` with:

```kotlin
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
```

In `unreachable host is UNREACHABLE for version, auth and submit` and `invalid URL is INVALID_URL`, change `api.authenticate(host, "u", "p", "d")` → `api.authenticate(host, "tok", "d")` and `api.authenticate("http", "u", "p", "d")` → `api.authenticate("http", "tok", "d")`.

Replace the test `authenticate parses token, sub and lifetime` with:

```kotlin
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
```

Replace the test `authenticate 401 is InvalidCredentials, 500 is Failure` with:

```kotlin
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
```

- [ ] **Step 2: Rewrite CredentialStoreTest**

Replace the whole content of `app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt` with:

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
        store.apiToken = "sct_secret"
        store.jwt = "jwt-abc"

        assertEquals("sct_secret", store.apiToken)
        assertEquals("jwt-abc", store.jwt)
        assertTrue(prefs.contains("api_token_enc"))
        assertFalse(prefs.all.values.any { it.toString().contains("sct_secret") })
        assertFalse(prefs.all.values.any { it.toString().contains("jwt-abc") })
    }

    @Test
    fun `api token is trimmed on write`() {
        val store = CredentialStore(prefs, TestCipher())
        store.apiToken = "  sct_abc\n"
        assertEquals("sct_abc", store.apiToken)
    }

    @Test
    fun `whitespace-only api token is stored as empty`() {
        val store = CredentialStore(prefs, TestCipher())
        store.apiToken = " \n "
        assertEquals("", store.apiToken)
        assertFalse(prefs.contains("api_token_enc"))
    }

    @Test
    fun `hasCredentials needs host and api token`() {
        val store = CredentialStore(prefs, TestCipher())
        assertFalse(store.hasCredentials())
        store.host = "https://example.org"
        assertFalse(store.hasCredentials())
        store.apiToken = "sct_abc"
        assertTrue(store.hasCredentials())
        store.host = " "
        assertFalse(store.hasCredentials())
    }

    @Test
    fun `migrate from a password install wipes legacy credentials and requires re-entry`() {
        val store = CredentialStore(prefs, TestCipher())
        store.host = "https://example.org"
        store.humanId = "human-1"
        store.jwt = "old-jwt"
        store.jwtExpiresAt = 123L
        prefs.edit()
            .putString("server_username", "alice")
            .putString("server_password_enc", "ZW5jcnlwdGVk")
            .commit()

        store.migrate()

        assertFalse(prefs.contains("server_username"))
        assertFalse(prefs.contains("server_password_enc"))
        assertEquals("", store.jwt)
        assertEquals(0L, store.jwtExpiresAt)
        assertTrue(store.needsReentry)
        assertEquals("https://example.org", store.host)
        assertEquals("human-1", store.humanId)
        assertFalse(store.hasCredentials())
    }

    @Test
    fun `migrate from a v1 plaintext install wipes legacy values and requires re-entry`() {
        prefs.edit().putString("server_password", "old-pass").putString("jwt_token", "old-jwt").commit()
        val store = CredentialStore(prefs, TestCipher())

        store.migrate()

        assertFalse(prefs.contains("server_password"))
        assertFalse(prefs.contains("jwt_token"))
        assertTrue(store.needsReentry)
    }

    @Test
    fun `migrate on a clean install changes nothing`() {
        val store = CredentialStore(prefs, TestCipher())

        store.migrate()

        assertFalse(store.needsReentry)
        assertTrue(prefs.all.isEmpty())
    }

    @Test
    fun `migrate keeps api token and cached jwt of an already migrated install`() {
        val store = CredentialStore(prefs, TestCipher())
        store.host = "https://example.org"
        store.apiToken = "sct_abc"
        store.jwt = "live-jwt"
        store.jwtExpiresAt = 999L

        store.migrate()
        store.migrate()

        assertEquals("sct_abc", store.apiToken)
        assertEquals("live-jwt", store.jwt)
        assertEquals(999L, store.jwtExpiresAt)
        assertFalse(store.needsReentry)
    }

    @Test
    fun `migrate is idempotent after wiping a password install`() {
        prefs.edit().putString("server_username", "alice").commit()
        val store = CredentialStore(prefs, TestCipher())
        store.migrate()
        store.apiToken = "sct_new"
        store.jwt = "fresh-jwt"

        store.migrate()

        assertEquals("sct_new", store.apiToken)
        assertEquals("fresh-jwt", store.jwt)
        assertFalse(store.needsReentry)
    }

    @Test
    fun `blank legacy username alone is not a configured install`() {
        prefs.edit().putString("server_username", "").commit()
        val store = CredentialStore(prefs, TestCipher())

        store.migrate()

        assertFalse(prefs.contains("server_username"))
        assertFalse(store.needsReentry)
    }

    @Test
    fun `undecryptable secret is cleared and reads as empty`() {
        CredentialStore(prefs, TestCipher()).apiToken = "sct_abc"
        val withOtherKey = CredentialStore(prefs, TestCipher())

        assertEquals("", withOtherKey.apiToken)
        assertFalse(prefs.contains("api_token_enc"))
    }

    private class ThrowingCipher(private val error: Exception) : SecretCipher {
        override fun encrypt(plain: ByteArray): ByteArray = TestCipher().encrypt(plain)
        override fun decrypt(data: ByteArray): ByteArray = throw error
    }

    @Test
    fun `permanent decryption failure clears secrets and requires re-entry`() {
        CredentialStore(prefs, TestCipher()).apiToken = "sct_abc"
        val store = CredentialStore(prefs, TestCipher())
        assertFalse(store.needsReentry)

        assertEquals("", store.apiToken)

        assertTrue(store.needsReentry)
        assertFalse(prefs.contains("api_token_enc"))
    }

    @Test
    fun `transient decryption failure does not clear secrets`() {
        CredentialStore(prefs, TestCipher()).apiToken = "sct_abc"
        val store = CredentialStore(prefs, ThrowingCipher(RuntimeException("keystore busy")))

        assertEquals("", store.apiToken)

        assertFalse(store.needsReentry)
        assertTrue(prefs.contains("api_token_enc"))
    }

    @Test
    fun `isPermanentFailure classifies exceptions`() {
        assertTrue(CredentialStore.isPermanentFailure(javax.crypto.AEADBadTagException()))
        assertTrue(CredentialStore.isPermanentFailure(java.security.UnrecoverableKeyException()))
        assertTrue(CredentialStore.isPermanentFailure(android.security.keystore.KeyPermanentlyInvalidatedException()))
        assertTrue(CredentialStore.isPermanentFailure(KeyMissingException("gone")))
        assertTrue(CredentialStore.isPermanentFailure(RuntimeException(javax.crypto.AEADBadTagException())))
        assertFalse(CredentialStore.isPermanentFailure(RuntimeException("x")))
        assertFalse(CredentialStore.isPermanentFailure(IllegalStateException("x")))
    }

    @Test
    fun `setting an api token clears the re-entry flag`() {
        CredentialStore(prefs, TestCipher()).apiToken = "sct_abc"
        val store = CredentialStore(prefs, TestCipher())
        store.apiToken
        assertTrue(store.needsReentry)

        store.apiToken = "sct_new"

        assertFalse(store.needsReentry)
        assertEquals("sct_new", store.apiToken)
    }

    @Test
    fun `setting an empty api token keeps the re-entry flag`() {
        prefs.edit().putString("server_username", "alice").commit()
        val store = CredentialStore(prefs, TestCipher())
        store.migrate()

        store.apiToken = "  "

        assertTrue(store.needsReentry)
    }
}
```

- [ ] **Step 3: Update SyncEngineTest**

In `app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt`:

1. Fake server comment and version — replace

```kotlin
    /** Fake API v1.0 server. Accepts everything (answering in compact GUID form) unless told otherwise. */
    private class FakeServer : Dispatcher() {
        var versionBody = """{"api":"stepcounter","version":"1.0"}"""
        var authCode = 200
        val authCalls = AtomicInteger()
```

with

```kotlin
    /** Fake API v1.1 server. Accepts everything (answering in compact GUID form) unless told otherwise. */
    private class FakeServer : Dispatcher() {
        var versionBody = """{"api":"stepcounter","version":"1.1"}"""
        var authCode = 200
        val authCalls = AtomicInteger()
        val authBodies = mutableListOf<JSONObject>()
```

2. Record auth bodies — replace

```kotlin
            "/api/devices/auth" -> {
                authCalls.incrementAndGet()
```

with

```kotlin
            "/api/devices/auth" -> {
                authCalls.incrementAndGet()
                authBodies += JSONObject(request.body.readUtf8())
```

3. In `setUp()`, replace

```kotlin
            username = "u"
            password = "p"
```

with

```kotlin
            apiToken = "sct_test"
```

4. In `not configured makes no request`, replace `credentials.password = ""` with `credentials.apiToken = ""`.

5. In `needs re-entry fails with AUTH_FAILED and makes no request`, replace `assertEquals("", wrongKeyStore.password)` with `assertEquals("", wrongKeyStore.apiToken)`.

6. Everywhere in the file: `credentials.token` → `credentials.jwt`, `credentials.tokenExpiresAt` → `credentials.jwtExpiresAt`. Check with `grep -n "\.token\b\|tokenExpiresAt\|password\|username" app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt` — expected: no matches.

7. Rename the test `wrong credentials fail with AUTH_FAILED` to `` `invalid api token fails with AUTH_FAILED and clears the jwt` `` and replace its body with:

```kotlin
        fake.authCode = 401
        credentials.jwt = "expired"
        credentials.jwtExpiresAt = now - hour
        insertContiguous(now - hour, 5)

        assertEquals(SyncOutcome.Failed(SyncFailure.AUTH_FAILED), engine.run())
        assertEquals("", credentials.jwt)
        assertEquals(0, fake.submitted.size)
```

8. Add these tests at the end of the class (before the final `}`):

```kotlin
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
```

- [ ] **Step 4: Run the sync tests to verify they fail**

Run: `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh && ./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.*"`
Expected: FAIL — test compilation errors (`Unresolved reference 'apiToken'`, `'jwt'`, `'InvalidToken'`, `'migrate'`, wrong `authenticate` argument count).

- [ ] **Step 5: Update ApiClient**

In `app/src/main/java/com/example/stepcounterdemo/sync/ApiClient.kt`:

Replace the KDoc line

```kotlin
/** Blocking client for Step Counter API v1.0 (server/1.0/API.md). Call from a background thread. */
```

with

```kotlin
/** Blocking client for Step Counter API v1.1 (server/1.1/API.md). Call from a background thread. */
```

Replace `data object InvalidCredentials : AuthResult` with

```kotlin
        data object InvalidToken : AuthResult
        data object DeviceRejected : AuthResult
```

In `checkApiVersion`, replace `isAtLeast(version, 1, 0)` with `isAtLeast(version, 1, 1)`.

Replace the start of `authenticate` up to `.toString().toRequestBody(JSON)`:

```kotlin
    fun authenticate(host: String, username: String, password: String, deviceGuid: String): AuthResult = try {
        val body = JSONObject()
            .put("username", username)
            .put("password", password)
            .put("device_guid", deviceGuid)
```

with

```kotlin
    fun authenticate(host: String, apiToken: String, deviceGuid: String): AuthResult = try {
        val body = JSONObject()
            .put("api_token", apiToken)
            .put("device_guid", deviceGuid)
```

Replace `400, 401 -> AuthResult.InvalidCredentials` with

```kotlin
                400, 401 -> AuthResult.InvalidToken
                403 -> AuthResult.DeviceRejected
```

- [ ] **Step 6: Rewrite CredentialStore**

Replace the whole content of `app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt` with:

```kotlin
package com.example.stepcounterdemo.sync

import android.content.SharedPreferences
import android.security.keystore.KeyPermanentlyInvalidatedException
import android.util.Log
import java.security.UnrecoverableKeyException
import java.util.Base64
import javax.crypto.AEADBadTagException

/** Server settings. API token and JWT are encrypted; host and humanId are plain. */
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher,
) {
    var host: String
        get() = prefs.getString(K_HOST, "") ?: ""
        set(value) = prefs.edit().putString(K_HOST, value).apply()

    var humanId: String
        get() = prefs.getString(K_HUMAN_ID, "") ?: ""
        set(value) = prefs.edit().putString(K_HUMAN_ID, value).apply()

    /** Server-generated API token pasted by the user. Surrounding whitespace is trimmed on write. */
    var apiToken: String
        get() = readSecret(K_API_TOKEN_ENC)
        set(value) {
            val trimmed = value.trim()
            writeSecret(K_API_TOKEN_ENC, trimmed)
            if (trimmed.isNotEmpty()) prefs.edit().remove(K_NEEDS_REENTRY).apply()
        }

    /** True after the API token was wiped (lost Keystore key or upgrade from password login); the user must paste it again. */
    val needsReentry: Boolean
        get() = prefs.getBoolean(K_NEEDS_REENTRY, false)

    /** Short-lived JWT obtained by exchanging the API token. */
    var jwt: String
        get() = readSecret(K_JWT_ENC)
        set(value) = writeSecret(K_JWT_ENC, value)

    var jwtExpiresAt: Long
        get() = prefs.getLong(K_JWT_EXPIRES, 0L)
        set(value) = prefs.edit().putLong(K_JWT_EXPIRES, value).apply()

    fun hasCredentials(): Boolean = host.isNotBlank() && apiToken.isNotEmpty()

    fun clearSecrets() {
        prefs.edit().remove(K_API_TOKEN_ENC).remove(K_JWT_ENC).remove(K_JWT_EXPIRES).apply()
    }

    /**
     * Removes username/password-era credentials. Runs on every start, so it only touches the
     * API token's JWT cache when a legacy credential was actually found.
     */
    fun migrate() {
        val hadLegacy = LEGACY_CREDENTIAL_KEYS.any { !prefs.getString(it, null).isNullOrEmpty() }
        val edit = prefs.edit().remove(LEGACY_PLAIN_JWT)
        LEGACY_CREDENTIAL_KEYS.forEach { edit.remove(it) }
        if (hadLegacy) {
            edit.remove(K_JWT_ENC).remove(K_JWT_EXPIRES).putBoolean(K_NEEDS_REENTRY, true)
        }
        edit.apply()
    }

    private fun readSecret(key: String): String {
        val stored = prefs.getString(key, null) ?: return ""
        return try {
            String(cipher.decrypt(Base64.getDecoder().decode(stored)), Charsets.UTF_8)
        } catch (e: Exception) {
            if (isPermanentFailure(e)) {
                Log.w(TAG, "Stored secret is permanently undecryptable; clearing credentials", e)
                clearSecrets()
                prefs.edit().putBoolean(K_NEEDS_REENTRY, true).apply()
            } else {
                Log.w(TAG, "Stored secret could not be decrypted (transient?); keeping it", e)
            }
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
        private const val K_NEEDS_REENTRY = "credentials_need_reentry"

        /** Failures that will never succeed on retry (wrong/invalidated/missing key). */
        fun isPermanentFailure(e: Throwable?): Boolean {
            var t = e
            var depth = 0
            while (t != null && depth++ < 8) {
                if (t is AEADBadTagException || t is KeyPermanentlyInvalidatedException ||
                    t is UnrecoverableKeyException || t is KeyMissingException
                ) return true
                t = t.cause
            }
            return false
        }

        private const val TAG = "CredentialStore"
        private const val K_HOST = "server_host"
        private const val K_HUMAN_ID = "human_id"
        private const val K_API_TOKEN_ENC = "api_token_enc"
        private const val K_JWT_ENC = "jwt_token_enc"
        private const val K_JWT_EXPIRES = "jwt_expires_at"

        /** Username/password-era keys; a non-empty value means the install used password login. */
        private val LEGACY_CREDENTIAL_KEYS = listOf("server_username", "server_password_enc", "server_password")
        private const val LEGACY_PLAIN_JWT = "jwt_token"
    }
}
```

- [ ] **Step 7: Update SyncEngine.session()**

In `app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt`, replace the body of `private fun session(host: String, forceRefresh: Boolean): Session` with:

```kotlin
        val now = clock()
        if (!forceRefresh && credentials.jwt.isNotEmpty() && credentials.humanId.isNotEmpty() &&
            credentials.jwtExpiresAt - TOKEN_MARGIN_MS > now
        ) {
            return Session(credentials.jwt, credentials.humanId)
        }
        return when (val auth = api.authenticate(host, credentials.apiToken, deviceGuid())) {
            is ApiClient.AuthResult.Success -> {
                credentials.jwt = auth.token
                credentials.humanId = auth.humanId
                credentials.jwtExpiresAt = now + auth.expiresInSec * 1_000
                Session(auth.token, auth.humanId)
            }
            ApiClient.AuthResult.InvalidToken -> {
                credentials.jwt = ""
                throw Stop(SyncOutcome.Failed(SyncFailure.AUTH_FAILED))
            }
            ApiClient.AuthResult.DeviceRejected -> throw Stop(SyncOutcome.Failed(SyncFailure.DEVICE_REJECTED))
            is ApiClient.AuthResult.Failure -> throw Stop(retry("auth", auth.kind, auth.detail))
        }
```

- [ ] **Step 8: Call migrate() at startup**

In `app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt` line 33, replace `.also { it.migratePlaintext() }` with `.also { it.migrate() }`.

- [ ] **Step 9: Swap the Settings fields (minimum to compile)**

In `app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt`:

Replace

```kotlin
    var username by mutableStateOf(credentials.username)
    var password by mutableStateOf(credentials.password)
```

with

```kotlin
    var apiToken by mutableStateOf(credentials.apiToken)
```

Replace

```kotlin
                    when (val a = app.apiClient.authenticate(h, username.trim(), password, app.deviceGuid)) {
                        is ApiClient.AuthResult.Success -> TestState.Success
                        ApiClient.AuthResult.InvalidCredentials -> TestState.Failure(app.getString(R.string.sync_auth_failed))
```

with

```kotlin
                    when (val a = app.apiClient.authenticate(h, apiToken.trim(), app.deviceGuid)) {
                        is ApiClient.AuthResult.Success -> TestState.Success
                        ApiClient.AuthResult.InvalidToken -> TestState.Failure(app.getString(R.string.sync_auth_failed))
                        ApiClient.AuthResult.DeviceRejected -> TestState.Failure(app.getString(R.string.sync_device_rejected))
```

Replace the body of `fun save()` with:

```kotlin
        credentials.host = host.trim()
        credentials.apiToken = apiToken
        apiToken = credentials.apiToken
        credentials.jwt = ""
        hasCredentials = credentials.hasCredentials()
        if (hasCredentials) SyncScheduler.schedulePeriodic(app) else SyncScheduler.cancelPeriodic(app)
        _saved.value = true
```

In `app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt`, replace the two `OutlinedTextField`s for username and password (the blocks using `viewModel.username` and `viewModel.password`) with:

```kotlin
        OutlinedTextField(
            value = viewModel.apiToken,
            onValueChange = { viewModel.apiToken = it },
            label = { Text(stringResource(R.string.settings_api_token)) },
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
```

In `app/src/main/res/values/strings.xml`, replace

```xml
    <string name="settings_username">Uživatelské jméno</string>
    <string name="settings_password">Heslo</string>
```

with

```xml
    <string name="settings_api_token">API token</string>
```

In `app/src/main/res/values-en/strings.xml`, replace

```xml
    <string name="settings_username">Username</string>
    <string name="settings_password">Password</string>
```

with

```xml
    <string name="settings_api_token">API token</string>
```

- [ ] **Step 10: Check no stale references remain**

Run: `grep -rn "InvalidCredentials\|migratePlaintext\|credentials\.token\b\|tokenExpiresAt\|credentials\.password\|credentials\.username\|settings_username\|settings_password\|viewModel\.username\|viewModel\.password" app/src`
Expected: no output.

- [ ] **Step 11: Run the sync tests to verify they pass**

Run: `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh && ./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.*"`
Expected: BUILD SUCCESSFUL, all tests in `ApiClientTest`, `CredentialStoreTest`, `SyncEngineTest` pass.

- [ ] **Step 12: Run the full unit test suite**

Run: `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh && ./gradlew :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL.

- [ ] **Step 13: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/sync/ApiClient.kt \
        app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt \
        app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt \
        app/src/main/java/com/example/stepcounterdemo/StepCounterApplication.kt \
        app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt \
        app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt \
        app/src/main/res/values/strings.xml app/src/main/res/values-en/strings.xml \
        app/src/test/java/com/example/stepcounterdemo/sync/ApiClientTest.kt \
        app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt \
        app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt
git commit -m "feat: authenticate sync with a server-issued API token (API 1.1)

Replaces username/password with an encrypted, trimmed API token exchanged
for the JWT. Upgrading installs drop the stored password and are asked to
paste a token; already-migrated installs keep their token and JWT.

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 3: Keep back the previous user's windows when another user's token is pasted

**Files:**
- Modify: `app/src/main/java/com/example/stepcounterdemo/data/StepDao.kt` (two new queries, one changed)
- Modify: `app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt` (clock, `tokenChangedAt`)
- Modify: `app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt` (`runLocked`, `session`, new `pendingUnits`)
- Test: `app/src/test/java/com/example/stepcounterdemo/data/StepDaoTest.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt`
- Test: `app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt`

**Interfaces:**
- Consumes: `CredentialStore.apiToken`, `jwt`, `humanId`, `ApiClient.AuthResult.Success(token, humanId, expiresInSec)` (Task 2).
- Produces (used by Task 4):
  - `StepDao.markOtherUser(cutoffMs: Long): Int` (suspend; returns rows marked)
  - `StepDao.observeOtherUserCount(): Flow<Int>` (rows with `sync_error = 'OTHER_USER'`)
  - `StepDao.OTHER_USER = "OTHER_USER"` (companion const)
  - `StepDao.observeRejectedCount()` now excludes `OTHER_USER`
  - `CredentialStore(prefs, cipher, clock: () -> Long = System::currentTimeMillis)`, `CredentialStore.tokenChangedAt: Long` (var)

- [ ] **Step 1: StepDaoTest**

Add to `app/src/test/java/com/example/stepcounterdemo/data/StepDaoTest.kt` (inside the class):

```kotlin
    @Test
    fun `markOtherUser marks unsynced windows before the cutoff and whole guid groups only`() = runTest {
        dao.insertWindows(
            listOf(
                w(0, 100),       // id 1: before cutoff, pending -> marked
                w(100, 200),     // id 2: before cutoff, synced -> untouched
                w(200, 300),     // id 3: before cutoff, rejected -> untouched
                w(900, 1_000),   // id 4: before cutoff, guid G
                w(1_000, 1_100), // id 5: after cutoff, guid G -> marked with its group
                w(2_000, 2_100), // id 6: after cutoff -> untouched
            )
        )
        dao.assignGuid(listOf(2), "S")
        dao.markSynced(listOf("S"), 5)
        dao.assignGuid(listOf(3), "R")
        dao.markRejected("R", "MALFORMED")
        dao.assignGuid(listOf(4, 5), "G")

        assertEquals(3, dao.markOtherUser(cutoffMs = 1_000))

        val byStart = dao.getOverlapping(0, 10_000).associateBy { it.startMs }
        assertEquals(StepDao.OTHER_USER, byStart.getValue(0).syncError)
        assertNull(byStart.getValue(100).syncError)
        assertEquals("MALFORMED", byStart.getValue(200).syncError)
        assertEquals(StepDao.OTHER_USER, byStart.getValue(900).syncError)
        assertEquals(StepDao.OTHER_USER, byStart.getValue(1_000).syncError)
        assertNull(byStart.getValue(2_000).syncError)
        assertEquals(3, dao.observeOtherUserCount().first())
        assertEquals(1, dao.observeRejectedCount().first())
        assertEquals(1, dao.observePendingCount().first())
    }

    @Test
    fun `markOtherUser is idempotent`() = runTest {
        dao.insertWindows(listOf(w(0, 100), w(100, 200)))

        assertEquals(2, dao.markOtherUser(cutoffMs = 1_000))
        assertEquals(0, dao.markOtherUser(cutoffMs = 1_000))
    }
```

- [ ] **Step 2: CredentialStoreTest**

Add to `app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt` (inside the class):

```kotlin
    @Test
    fun `tokenChangedAt records when a different non-empty token is written`() {
        var t = 1_000L
        val store = CredentialStore(prefs, TestCipher()) { t }
        assertEquals(0L, store.tokenChangedAt)

        store.apiToken = "sct_a"
        assertEquals(1_000L, store.tokenChangedAt)

        t = 2_000L
        store.apiToken = " sct_a\n"
        assertEquals(1_000L, store.tokenChangedAt)

        store.apiToken = "sct_b"
        assertEquals(2_000L, store.tokenChangedAt)

        t = 3_000L
        store.apiToken = ""
        assertEquals(2_000L, store.tokenChangedAt)
    }

    @Test
    fun `clearSecrets and migrate keep tokenChangedAt`() {
        val store = CredentialStore(prefs, TestCipher()) { 5_000L }
        store.apiToken = "sct_a"
        prefs.edit().putString("server_username", "alice").commit()

        store.migrate()
        store.clearSecrets()

        assertEquals(5_000L, store.tokenChangedAt)
    }
```

- [ ] **Step 3: SyncEngineTest**

Add to `app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt` (inside the class):

```kotlin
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
```

- [ ] **Step 4: Run to verify failure**

Run: `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh && ./gradlew :app:testDebugUnitTest --tests "com.example.stepcounterdemo.sync.*" --tests "com.example.stepcounterdemo.data.StepDaoTest"`
Expected: FAIL — compilation errors (`markOtherUser`, `observeOtherUserCount`, `OTHER_USER`, `tokenChangedAt` unresolved; `CredentialStore` has no clock parameter).

- [ ] **Step 5: StepDao queries**

In `app/src/main/java/com/example/stepcounterdemo/data/StepDao.kt`, replace

```kotlin
    @Query("SELECT COUNT(DISTINCT sync_guid) FROM step_window WHERE sync_error IS NOT NULL")
    abstract fun observeRejectedCount(): Flow<Int>
}
```

with

```kotlin
    @Query("SELECT COUNT(DISTINCT sync_guid) FROM step_window WHERE sync_error IS NOT NULL AND sync_error != 'OTHER_USER'")
    abstract fun observeRejectedCount(): Flow<Int>

    /**
     * Marks pending windows of a previous user (started before [cutoffMs]) so they are never
     * uploaded. Windows sharing a sync_guid with such a window are marked too, so an upload
     * unit is never split. Returns the number of rows marked.
     */
    @Query(
        "UPDATE step_window SET sync_error = 'OTHER_USER' " +
            "WHERE synced_at IS NULL AND sync_error IS NULL AND (start_ms < :cutoffMs OR sync_guid IN (" +
            "SELECT sync_guid FROM step_window WHERE sync_guid IS NOT NULL AND synced_at IS NULL " +
            "AND sync_error IS NULL AND start_ms < :cutoffMs))"
    )
    abstract suspend fun markOtherUser(cutoffMs: Long): Int

    @Query("SELECT COUNT(*) FROM step_window WHERE sync_error = 'OTHER_USER'")
    abstract fun observeOtherUserCount(): Flow<Int>

    companion object {
        /** `sync_error` value of windows kept back because they belong to a previous user. */
        const val OTHER_USER = "OTHER_USER"
    }
}
```

- [ ] **Step 6: CredentialStore clock and tokenChangedAt**

In `app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt`:

Replace the constructor

```kotlin
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher,
) {
```

with

```kotlin
class CredentialStore(
    private val prefs: SharedPreferences,
    private val cipher: SecretCipher,
    private val clock: () -> Long = System::currentTimeMillis,
) {
```

Replace the `apiToken` property with:

```kotlin
    /**
     * Server-generated API token pasted by the user. Surrounding whitespace is trimmed on write.
     * Writing a different non-empty token records [tokenChangedAt].
     */
    var apiToken: String
        get() = readSecret(K_API_TOKEN_ENC)
        set(value) {
            val trimmed = value.trim()
            if (trimmed.isNotEmpty() && trimmed != readSecret(K_API_TOKEN_ENC)) tokenChangedAt = clock()
            writeSecret(K_API_TOKEN_ENC, trimmed)
            if (trimmed.isNotEmpty()) prefs.edit().remove(K_NEEDS_REENTRY).apply()
        }

    /** When a different API token was last saved; windows that started earlier may belong to a previous user. */
    var tokenChangedAt: Long
        get() = prefs.getLong(K_TOKEN_CHANGED_AT, 0L)
        set(value) = prefs.edit().putLong(K_TOKEN_CHANGED_AT, value).apply()
```

In the companion, after `private const val K_JWT_EXPIRES = "jwt_expires_at"` add:

```kotlin
        private const val K_TOKEN_CHANGED_AT = "api_token_changed_at"
```

- [ ] **Step 7: SyncEngine — detect the user change before uploading**

In `app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt`:

Replace `private data class Session(val token: String, val humanId: String)` with

```kotlin
    private data class Session(val token: String, val humanId: String, val userChanged: Boolean = false)
```

In `runLocked()`, replace everything from `val windows = dao.getUnsyncedClosed(clock() - CLOSE_DELAY_MS)` through `var session = session(host, forceRefresh = false)` with:

```kotlin
        val closedBefore = clock() - CLOSE_DELAY_MS
        var units = pendingUnits(closedBefore)
        if (units.isEmpty()) return SyncOutcome.Success(0, 0)

        var session = session(host, forceRefresh = false)
        if (session.userChanged) {
            units = pendingUnits(closedBefore) // the previous user's windows are now excluded
            if (units.isEmpty()) return SyncOutcome.Success(0, 0)
        }
```

In the batch loop, replace

```kotlin
            if (result is ApiClient.BatchResult.Unauthorized) {
                session = session(host, forceRefresh = true)
                result = api.submitBatch(host, session.token, batch.map { it.toMeasurement(session.humanId) })
            }
```

with

```kotlin
            if (result is ApiClient.BatchResult.Unauthorized) {
                session = session(host, forceRefresh = true)
                // Remaining units may contain the previous user's windows; the next run recomputes them.
                if (session.userChanged) return SyncOutcome.Success(accepted, rejected)
                result = api.submitBatch(host, session.token, batch.map { it.toMeasurement(session.humanId) })
            }
```

Add this method right after `runLocked()`:

```kotlin
    /** Coalesces closed pending windows and assigns + persists GUIDs before anything is sent. */
    private suspend fun pendingUnits(closedBefore: Long): List<UploadUnit> =
        WindowCoalescer.coalesce(dao.getUnsyncedClosed(closedBefore)).map { unit ->
            if (unit.guid != null) unit else {
                val guid = newGuid()
                dao.assignGuid(unit.windowIds, guid) // persisted before sending, so retries reuse it
                unit.copy(guid = guid)
            }
        }
```

Change `private fun session(host: String, forceRefresh: Boolean): Session` to `private suspend fun session(host: String, forceRefresh: Boolean): Session`, and replace its `is ApiClient.AuthResult.Success -> { ... }` branch with:

```kotlin
            is ApiClient.AuthResult.Success -> {
                val previous = credentials.humanId
                val userChanged = previous.isNotEmpty() && previous != auth.humanId
                if (userChanged) {
                    // Mark before storing the new humanId: if we die in between, the next run detects it again.
                    val held = dao.markOtherUser(credentials.tokenChangedAt)
                    Log.w("SyncEngine", "API token belongs to another user; kept back $held windows of the previous user")
                }
                credentials.jwt = auth.token
                credentials.humanId = auth.humanId
                credentials.jwtExpiresAt = now + auth.expiresInSec * 1_000
                Session(auth.token, auth.humanId, userChanged)
            }
```

- [ ] **Step 8: Run to verify pass**

Run: `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh && ./gradlew :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL (whole suite, including the new DAO, store and engine tests).

- [ ] **Step 9: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/data/StepDao.kt \
        app/src/main/java/com/example/stepcounterdemo/sync/CredentialStore.kt \
        app/src/main/java/com/example/stepcounterdemo/sync/SyncEngine.kt \
        app/src/test/java/com/example/stepcounterdemo/data/StepDaoTest.kt \
        app/src/test/java/com/example/stepcounterdemo/sync/CredentialStoreTest.kt \
        app/src/test/java/com/example/stepcounterdemo/sync/SyncEngineTest.kt
git commit -m "feat: never upload a previous user's unsynced steps after another user's token is saved

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

---

### Task 4: Settings token UX, messages, and README

**Files:**
- Modify: `app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt`
- Modify: `app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt`
- Modify: `app/src/main/res/values/strings.xml`, `app/src/main/res/values-en/strings.xml`
- Modify: `README.md`

**Interfaces:**
- Consumes: `CredentialStore.needsReentry`, `CredentialStore.apiToken`, `SettingsViewModel.apiToken`, `R.string.settings_api_token` (Task 2); `StepDao.observeOtherUserCount()` (Task 3).
- Produces: `SettingsViewModel.needsReentry: Boolean` (Compose state, read-only outside), `SettingsViewModel.otherUserCount: StateFlow<Int>`; strings `settings_show_token`, `settings_hide_token`, `settings_token_reentry_hint`, `sync_other_user`.

There are no ViewModel/Compose unit tests in this project; this task is verified by build, lint, and the manual check in Step 7.

- [ ] **Step 1: Strings**

In `app/src/main/res/values/strings.xml`:
- after `<string name="settings_api_token">API token</string>` add

```xml
    <string name="settings_show_token">Zobrazit</string>
    <string name="settings_hide_token">Skrýt</string>
    <string name="settings_token_reentry_hint">Vložte API token od správce</string>
```

- after `<string name="sync_rejected">Odmítnuto serverem: %1$d</string>` add

```xml
    <string name="sync_other_user">Záznamy předchozího uživatele, neodeslané: %1$d (jsou v exportu CSV)</string>
```

- replace `<string name="sync_auth_failed">Autentizace selhala</string>` with `<string name="sync_auth_failed">Neplatný nebo zrušený API token</string>`
- replace `<string name="settings_api_incompatible">Server API %s není podporováno (vyžadováno ≥ 1.0)</string>` with `<string name="settings_api_incompatible">Server API %s není podporováno (vyžadováno ≥ 1.1)</string>`

In `app/src/main/res/values-en/strings.xml`:
- after `<string name="settings_api_token">API token</string>` add

```xml
    <string name="settings_show_token">Show</string>
    <string name="settings_hide_token">Hide</string>
    <string name="settings_token_reentry_hint">Paste the API token from your administrator</string>
```

- after `<string name="sync_rejected">Rejected by server: %1$d</string>` add

```xml
    <string name="sync_other_user">Records of the previous user, not uploaded: %1$d (included in CSV export)</string>
```

- replace `<string name="sync_auth_failed">Authentication failed</string>` with `<string name="sync_auth_failed">Invalid or revoked API token</string>`
- replace `<string name="settings_api_incompatible">Server API %s is not supported (required ≥ 1.0)</string>` with `<string name="settings_api_incompatible">Server API %s is not supported (required ≥ 1.1)</string>`

- [ ] **Step 2: Expose needsReentry from the ViewModel**

In `app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt`, directly **after** the line `var apiToken by mutableStateOf(credentials.apiToken)` (order matters: reading `apiToken` first is what sets the flag if the Keystore key is gone), add:

```kotlin
    var needsReentry by mutableStateOf(credentials.needsReentry)
        private set
```

In `fun save()`, after `hasCredentials = credentials.hasCredentials()` add:

```kotlin
        needsReentry = credentials.needsReentry
```

After the `rejectedCount` property add:

```kotlin
    val otherUserCount: StateFlow<Int> = app.stepDao.observeOtherUserCount()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), 0)
```

- [ ] **Step 3: Token field with show/hide toggle and re-entry hint**

In `app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt`:

Add imports (keep the list sorted):

```kotlin
import androidx.compose.material3.TextButton
import androidx.compose.ui.text.input.VisualTransformation
```

Next to `var showExport by remember { mutableStateOf(false) }` add:

```kotlin
    var showToken by remember { mutableStateOf(false) }
```

Next to `val rejected by viewModel.rejectedCount.collectAsStateWithLifecycle()` add:

```kotlin
    val otherUser by viewModel.otherUserCount.collectAsStateWithLifecycle()
```

After the `if (rejected > 0) { ... }` block in the sync section add:

```kotlin
        if (otherUser > 0) {
            Text(stringResource(R.string.sync_other_user, otherUser), style = MaterialTheme.typography.bodySmall)
        }
```

Replace the API token `OutlinedTextField` added in Task 2 with:

```kotlin
        OutlinedTextField(
            value = viewModel.apiToken,
            onValueChange = { viewModel.apiToken = it },
            label = { Text(stringResource(R.string.settings_api_token)) },
            visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            trailingIcon = {
                TextButton(onClick = { showToken = !showToken }) {
                    Text(stringResource(if (showToken) R.string.settings_hide_token else R.string.settings_show_token))
                }
            },
            singleLine = true,
            modifier = Modifier.fillMaxWidth()
        )
        if (viewModel.needsReentry) {
            Text(
                stringResource(R.string.settings_token_reentry_hint),
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall
            )
        }
```

- [ ] **Step 4: README**

In `README.md`:
- line 3: replace `syncs to a REST server (API v1.0)` with `syncs to a REST server (API v1.1)`.
- line 13: replace `- **Security.** The password and token are encrypted with an Android Keystore key, and backups are disabled.` with `- **Security.** The API token and the session JWT are encrypted with an Android Keystore key, and backups are disabled.`
- line 37: replace `Server API: [server/1.0/API.md](server/1.0/API.md)` with `Server API: [server/1.1/API.md](server/1.1/API.md)`
- line 100: replace `- Configure the server in the app's **Settings → Server**, then use **Test Connection** and **Save**. Sync then runs every 30 minutes on any network.` with `- Configure the server in the app's **Settings → Server**: type the server URL, paste the API token generated for the user on the server, then use **Test Connection** and **Save**. The server must implement API 1.1 or newer. Sync then runs every 30 minutes on any network.`
- line 119: replace ``contains a Python client for checking a server against API v1.0 independently of the app.`` with ``contains a Python client for checking a server against API v1.0 (username/password auth) independently of the app; it has not been updated for 1.1.``

Then run `grep -n "v1.0\|1.0/API\|password" README.md` and confirm the only remaining hits are the test-client line and the release-keystore passwords line.

- [ ] **Step 5: Build, lint, and run all unit tests**

Run: `source .superpowers/sdd/2026-11-27-api-token-auth/gradle-env.sh && ./gradlew :app:assembleDebug :app:lintDebug :app:testDebugUnitTest`
Expected: BUILD SUCCESSFUL; lint reports no new errors (in particular no `MissingTranslation` for the four new strings).

- [ ] **Step 6: Commit**

```bash
git add app/src/main/java/com/example/stepcounterdemo/SettingsViewModel.kt \
        app/src/main/java/com/example/stepcounterdemo/ui/SettingsScreen.kt \
        app/src/main/res/values/strings.xml app/src/main/res/values-en/strings.xml README.md
git commit -m "feat: API token field with show/hide and re-entry hint; docs for API 1.1

Co-Authored-By: Claude Opus 5.5 <noreply@anthropic.com>"
```

- [ ] **Step 7: Manual check on an emulator (report the result; do not block on it if no emulator is available)**

1. Install the debug APK (`adb install -r app/build/outputs/apk/debug/app-debug.apk`) and open **Settings → Server**.
2. Paste a token with a trailing newline, toggle **Show**/**Hide**, and confirm the masking switches.
3. Tap **Save**; the field shows the trimmed token.
4. Point **Server URL** at a 1.0 server or a non-existent host and tap **Test Connection**: expect the incompatible-version or unreachable message, not a crash.
5. If no API 1.1 server is available, say so in the report — the token exchange is covered by the unit tests only.
