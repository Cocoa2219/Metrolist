package com.metrolist.music.connect

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ConnectCryptoTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun hkdfMatchesRfc5869TestCase3() {
        val okm = ConnectCrypto.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), "", 42)
        assertContentEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            okm,
        )
    }

    /** Fixed vectors computed outside the app, so every platform has to produce the same bytes. */
    @Test
    fun linkCodeAndKeyMatchFixedVectors() {
        val secret = ByteArray(32) { it.toByte() }
        val keyA = hex("ffffffff")
        val keyB = hex("01020304")
        assertEquals("338211", ConnectCrypto.linkCode(secret, keyA, keyB))
        assertEquals("338211", ConnectCrypto.linkCode(secret, keyB, keyA))

        val linkKey = ConnectCrypto.linkKey(secret)
        assertContentEquals(hex("0a058337ee8bf6782bf4dafa4264658c3bcd4ebfa513d503bc501aa52f545070"), linkKey)
    }

    @Test
    fun constantTimeEqualsComparesContent() {
        assertTrue(ConnectCrypto.constantTimeEquals(hex("0102"), hex("0102")))
        assertFalse(ConnectCrypto.constantTimeEquals(hex("0102"), hex("0103")))
        assertFalse(ConnectCrypto.constantTimeEquals(hex("0102"), hex("01")))
    }
}
