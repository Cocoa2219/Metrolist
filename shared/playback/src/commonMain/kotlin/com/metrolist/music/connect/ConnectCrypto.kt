/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

/** Connect crypto: P-256 ECDH, HKDF-SHA256 and AES-256-GCM. */
object ConnectCrypto {
    fun randomBytes(size: Int): ByteArray = ConnectCryptoPrimitives.randomBytes(size)

    fun newKeyPair(): ConnectKeyPair = ConnectCryptoPrimitives.newKeyPair()

    fun agree(own: ConnectKeyPair, peerPublicKey: ByteArray): ByteArray = ConnectCryptoPrimitives.agree(own, peerPublicKey)

    /** RFC 5869 HKDF-SHA256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = 32): ByteArray {
        val prk = hmac(salt.takeIf { it.isNotEmpty() } ?: ByteArray(32), ikm)
        val out = ByteArray(length)
        var block = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            block = hmac(prk, block + info.encodeToByteArray() + counter.toByte())
            block.copyInto(out, offset, 0, minOf(block.size, length - offset))
            offset += block.size
            counter++
        }
        return out
    }

    /** Same 6-digit code on both sides of a link, whichever side computes it. */
    fun linkCode(secret: ByteArray, publicKeyA: ByteArray, publicKeyB: ByteArray): String {
        val (first, second) = listOf(publicKeyA, publicKeyB).sortedWith(::compareBytes)
        val bytes = hkdf(secret, first + second, "metrolist-connect-link-code", 4)
        val value = bytes.fold(0L) { acc, byte -> (acc shl 8) or (byte.toLong() and 0xFF) }
        return (value % 1_000_000).toString().padStart(6, '0')
    }

    fun linkKey(secret: ByteArray): ByteArray = hkdf(secret, ByteArray(0), "metrolist-connect-link-key")

    fun groupHint(groupKey: ByteArray): ByteArray = hkdf(groupKey, ByteArray(0), "metrolist-connect-hint", 8)

    /** Key for one socket session, bound to both sides' fresh nonces so old traffic can't be replayed. */
    fun sessionKey(groupKey: ByteArray, nonceA: ByteArray, nonceB: ByteArray): ByteArray {
        val (first, second) = listOf(nonceA, nonceB).sortedWith(::compareBytes)
        return hkdf(groupKey, first + second, "metrolist-connect-session")
    }

    /** One-shot seal with a random IV, output is iv || ciphertext. */
    fun seal(key: ByteArray, plaintext: ByteArray): ByteArray {
        val iv = randomBytes(12)
        return iv + ConnectCryptoPrimitives.aesGcmEncrypt(key, iv, plaintext)
    }

    fun open(key: ByteArray, sealed: ByteArray): ByteArray {
        if (sealed.size < 12) throw ConnectCryptoException("Sealed data too short")
        return ConnectCryptoPrimitives.aesGcmDecrypt(key, sealed.copyOfRange(0, 12), sealed.copyOfRange(12, sealed.size))
    }

    /** Seal for a session stream: the IV is (direction, counter) so it never repeats and frames can't be reordered. */
    fun sealFrame(key: ByteArray, direction: Int, counter: Long, plaintext: ByteArray): ByteArray =
        ConnectCryptoPrimitives.aesGcmEncrypt(key, frameIv(direction, counter), plaintext)

    fun openFrame(key: ByteArray, direction: Int, counter: Long, sealed: ByteArray): ByteArray =
        ConnectCryptoPrimitives.aesGcmDecrypt(key, frameIv(direction, counter), sealed)

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean {
        if (a.size != b.size) return false
        var diff = 0
        for (i in a.indices) diff = diff or (a[i].toInt() xor b[i].toInt())
        return diff == 0
    }

    private fun frameIv(direction: Int, counter: Long): ByteArray =
        ByteArray(12) { i ->
            if (i < 4) (direction ushr (8 * (3 - i))).toByte() else (counter ushr (8 * (11 - i))).toByte()
        }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray = ConnectCryptoPrimitives.hmacSha256(key, data)

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return a.size - b.size
    }
}
