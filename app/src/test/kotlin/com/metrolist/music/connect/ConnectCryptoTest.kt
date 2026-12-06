package com.metrolist.music.connect

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import java.security.GeneralSecurityException

class ConnectCryptoTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    @Test
    fun hkdfMatchesRfc5869TestCase3() {
        val okm = ConnectCrypto.hkdf(ByteArray(22) { 0x0b }, ByteArray(0), "", 42)
        assertArrayEquals(
            hex("8da4e775a563c18f715f802a063c5a31b8a11f5c5ee1879ec3454e5f3c738d2d9d201395faa4b61a96c8"),
            okm,
        )
    }

    @Test
    fun bothSidesOfALinkAgreeOnCodeAndKey() {
        val a = ConnectCrypto.newKeyPair()
        val b = ConnectCrypto.newKeyPair()
        val secretA = ConnectCrypto.agree(a, b.public.encoded)
        val secretB = ConnectCrypto.agree(b, a.public.encoded)
        val codeA = ConnectCrypto.linkCode(secretA, a.public.encoded, b.public.encoded)
        val codeB = ConnectCrypto.linkCode(secretB, b.public.encoded, a.public.encoded)
        assertEquals(codeA, codeB)
        assertEquals(6, codeA.length)

        val groupKey = ConnectCrypto.randomBytes(32)
        val sealed = ConnectCrypto.seal(ConnectCrypto.linkKey(secretA), groupKey)
        assertArrayEquals(groupKey, ConnectCrypto.open(ConnectCrypto.linkKey(secretB), sealed))

        // A man in the middle ends up with a different secret on each side, so the codes differ.
        val mitm = ConnectCrypto.newKeyPair()
        val codeViaMitm = ConnectCrypto.linkCode(ConnectCrypto.agree(a, mitm.public.encoded), a.public.encoded, mitm.public.encoded)
        assertNotEquals(codeA, codeViaMitm)
    }

    @Test
    fun sessionFramesRejectTamperingReplayAndWrongGroup() {
        val groupKey = ConnectCrypto.randomBytes(32)
        val nonceA = ConnectCrypto.randomBytes(32)
        val nonceB = ConnectCrypto.randomBytes(32)
        val keyA = ConnectCrypto.sessionKey(groupKey, nonceA, nonceB)
        assertArrayEquals(keyA, ConnectCrypto.sessionKey(groupKey, nonceB, nonceA))

        val frame = ConnectCrypto.sealFrame(keyA, 0, 0, "hello".toByteArray())
        assertEquals("hello", ConnectCrypto.openFrame(keyA, 0, 0, frame).decodeToString())

        val tampered = frame.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertThrows(GeneralSecurityException::class.java) { ConnectCrypto.openFrame(keyA, 0, 0, tampered) }
        assertThrows(GeneralSecurityException::class.java) { ConnectCrypto.openFrame(keyA, 0, 1, frame) }
        assertThrows(GeneralSecurityException::class.java) { ConnectCrypto.openFrame(keyA, 1, 0, frame) }

        val otherSession = ConnectCrypto.sessionKey(groupKey, ConnectCrypto.randomBytes(32), nonceB)
        assertThrows(GeneralSecurityException::class.java) { ConnectCrypto.openFrame(otherSession, 0, 0, frame) }
        val otherGroup = ConnectCrypto.sessionKey(ConnectCrypto.randomBytes(32), nonceA, nonceB)
        assertThrows(GeneralSecurityException::class.java) { ConnectCrypto.openFrame(otherGroup, 0, 0, frame) }
    }
}
