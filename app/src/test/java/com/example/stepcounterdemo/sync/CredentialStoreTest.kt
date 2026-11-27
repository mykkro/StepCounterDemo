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
}
