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
