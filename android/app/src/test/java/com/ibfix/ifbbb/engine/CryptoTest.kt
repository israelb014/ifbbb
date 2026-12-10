package com.ibfix.ifbbb.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CryptoTest {
    private val key = "000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f"

    @Test fun roundTrip() {
        val plain = """{"type":"history","text":"שלום עולם"}"""
        val a = Crypto.encrypt(plain, key)
        val b = Crypto.encrypt(plain, key)
        assertTrue(a.startsWith("E1."))
        assertTrue(!a.contains('=') && !a.contains('+') && !a.contains('/'))
        assertNotEquals(a, b) // random IV
        assertEquals(plain, Crypto.decrypt(a, key))
    }

    @Test fun decryptsNodeVector() {
        // Produced with Node 18 crypto (aes-256-gcm, iv||ct||tag, base64url) for plaintext {"a":1}
        val node = "E1.1Y6tdO3ZrJMRdNB7YyQnzQjmxRNfcon90hiKJ7W2i5Qgrwk"
        assertEquals("""{"a":1}""", Crypto.decrypt(node, key))
    }

    @Test(expected = Exception::class) fun rejectsTampered() {
        val a = Crypto.encrypt("hello", key)
        val last = a.last()
        Crypto.decrypt(a.dropLast(1) + (if (last == 'A') 'B' else 'A'), key)
    }

    @Test fun semver() {
        assertTrue(Semver.newer("v1.0.0", "0.0.0-dev"))
        assertTrue(Semver.newer("v1.2.10", "1.2.9"))
        assertTrue(!Semver.newer("v1.2.0", "1.2.0"))
        assertTrue(!Semver.newer("v1.1.9", "1.2.0"))
        assertTrue(Semver.newer("1.2.0", "1.2.0-rc1"))
    }
}
