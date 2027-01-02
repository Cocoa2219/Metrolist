package com.metrolist.music.connect

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotEquals

/** The parts that need P-256 and AES-GCM, which on iOS only exist behind the Swift bridge. */
class ConnectCryptoSealingTest {
    private fun hex(s: String) = s.chunked(2).map { it.toInt(16).toByte() }.toByteArray()

    /** Fixed vector computed outside the app; the iOS bridge has to produce the same bytes. */
    @Test
    fun frameSealingMatchesFixedVector() {
        val linkKey = hex("0a058337ee8bf6782bf4dafa4264658c3bcd4ebfa513d503bc501aa52f545070")
        val frame = ConnectCrypto.sealFrame(linkKey, 1, 2, "hello".encodeToByteArray())
        assertContentEquals(hex("99120db5a5f6f1830d09a3bdca00ddc2f342852745"), frame)
        assertEquals("hello", ConnectCrypto.openFrame(linkKey, 1, 2, frame).decodeToString())
    }

    @Test
    fun bothSidesOfALinkAgreeOnCodeAndKey() {
        val a = ConnectCrypto.newKeyPair()
        val b = ConnectCrypto.newKeyPair()
        val secretA = ConnectCrypto.agree(a, b.publicKey)
        val secretB = ConnectCrypto.agree(b, a.publicKey)
        val codeA = ConnectCrypto.linkCode(secretA, a.publicKey, b.publicKey)
        val codeB = ConnectCrypto.linkCode(secretB, b.publicKey, a.publicKey)
        assertEquals(codeA, codeB)
        assertEquals(6, codeA.length)

        val groupKey = ConnectCrypto.randomBytes(32)
        val sealed = ConnectCrypto.seal(ConnectCrypto.linkKey(secretA), groupKey)
        assertContentEquals(groupKey, ConnectCrypto.open(ConnectCrypto.linkKey(secretB), sealed))

        // A man in the middle ends up with a different secret on each side, so the codes differ.
        val mitm = ConnectCrypto.newKeyPair()
        val codeViaMitm = ConnectCrypto.linkCode(ConnectCrypto.agree(a, mitm.publicKey), a.publicKey, mitm.publicKey)
        assertNotEquals(codeA, codeViaMitm)
    }

    @Test
    fun sessionFramesRejectTamperingReplayAndWrongGroup() {
        val groupKey = ConnectCrypto.randomBytes(32)
        val nonceA = ConnectCrypto.randomBytes(32)
        val nonceB = ConnectCrypto.randomBytes(32)
        val keyA = ConnectCrypto.sessionKey(groupKey, nonceA, nonceB)
        assertContentEquals(keyA, ConnectCrypto.sessionKey(groupKey, nonceB, nonceA))

        val frame = ConnectCrypto.sealFrame(keyA, 0, 0, "hello".encodeToByteArray())
        assertEquals("hello", ConnectCrypto.openFrame(keyA, 0, 0, frame).decodeToString())

        val tampered = frame.copyOf().also { it[0] = (it[0].toInt() xor 1).toByte() }
        assertFailsWith<ConnectCryptoException> { ConnectCrypto.openFrame(keyA, 0, 0, tampered) }
        assertFailsWith<ConnectCryptoException> { ConnectCrypto.openFrame(keyA, 0, 1, frame) }
        assertFailsWith<ConnectCryptoException> { ConnectCrypto.openFrame(keyA, 1, 0, frame) }

        val otherSession = ConnectCrypto.sessionKey(groupKey, ConnectCrypto.randomBytes(32), nonceB)
        assertFailsWith<ConnectCryptoException> { ConnectCrypto.openFrame(otherSession, 0, 0, frame) }
        val otherGroup = ConnectCrypto.sessionKey(ConnectCrypto.randomBytes(32), nonceA, nonceB)
        assertFailsWith<ConnectCryptoException> { ConnectCrypto.openFrame(otherGroup, 0, 0, frame) }
    }
}
