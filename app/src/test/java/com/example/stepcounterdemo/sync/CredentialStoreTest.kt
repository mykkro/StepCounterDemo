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

    private class ThrowingCipher(private val error: Exception) : SecretCipher {
        override fun encrypt(plain: ByteArray): ByteArray = TestCipher().encrypt(plain)
        override fun decrypt(data: ByteArray): ByteArray = throw error
    }

    @Test
    fun `permanent decryption failure clears secrets and requires re-entry`() {
        CredentialStore(prefs, TestCipher()).password = "p"
        val store = CredentialStore(prefs, TestCipher())
        assertFalse(store.needsReentry)

        assertEquals("", store.password)

        assertTrue(store.needsReentry)
        assertFalse(prefs.contains("server_password_enc"))
    }

    @Test
    fun `transient decryption failure does not clear secrets`() {
        CredentialStore(prefs, TestCipher()).password = "p"
        val store = CredentialStore(prefs, ThrowingCipher(RuntimeException("keystore busy")))

        assertEquals("", store.password)

        assertFalse(store.needsReentry)
        assertTrue(prefs.contains("server_password_enc"))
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
    fun `setting a password clears the re-entry flag`() {
        CredentialStore(prefs, TestCipher()).password = "p"
        val store = CredentialStore(prefs, TestCipher())
        store.password
        assertTrue(store.needsReentry)

        store.password = "new"

        assertFalse(store.needsReentry)
        assertEquals("new", store.password)
    }
}
