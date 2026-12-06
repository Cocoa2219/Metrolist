/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import java.nio.ByteBuffer
import java.security.KeyFactory
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.spec.ECGenParameterSpec
import java.security.spec.X509EncodedKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** Platform-only crypto for Connect: P-256 ECDH, HKDF-SHA256 and AES-256-GCM. */
internal object ConnectCrypto {
    private val random = SecureRandom()

    fun randomBytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun newKeyPair(): KeyPair =
        KeyPairGenerator.getInstance("EC").apply { initialize(ECGenParameterSpec("secp256r1")) }.generateKeyPair()

    fun agree(own: KeyPair, peerPublicKey: ByteArray): ByteArray {
        val peer = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(peerPublicKey))
        return KeyAgreement.getInstance("ECDH").run {
            init(own.private)
            doPhase(peer, true)
            generateSecret()
        }
    }

    /** RFC 5869 HKDF-SHA256. */
    fun hkdf(ikm: ByteArray, salt: ByteArray, info: String, length: Int = 32): ByteArray {
        val prk = hmac(salt.takeIf { it.isNotEmpty() } ?: ByteArray(32), ikm)
        val out = ByteArray(length)
        var block = ByteArray(0)
        var offset = 0
        var counter = 1
        while (offset < length) {
            block = hmac(prk, block + info.toByteArray() + counter.toByte())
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
        val value = ByteBuffer.wrap(bytes).int.toLong() and 0xFFFFFFFFL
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
        return iv + gcm(Cipher.ENCRYPT_MODE, key, iv).doFinal(plaintext)
    }

    fun open(key: ByteArray, sealed: ByteArray): ByteArray =
        gcm(Cipher.DECRYPT_MODE, key, sealed.copyOfRange(0, 12)).doFinal(sealed, 12, sealed.size - 12)

    /** Seal for a session stream: the IV is (direction, counter) so it never repeats and frames can't be reordered. */
    fun sealFrame(key: ByteArray, direction: Int, counter: Long, plaintext: ByteArray): ByteArray =
        gcm(Cipher.ENCRYPT_MODE, key, frameIv(direction, counter)).doFinal(plaintext)

    fun openFrame(key: ByteArray, direction: Int, counter: Long, sealed: ByteArray): ByteArray =
        gcm(Cipher.DECRYPT_MODE, key, frameIv(direction, counter)).doFinal(sealed)

    fun constantTimeEquals(a: ByteArray, b: ByteArray): Boolean = MessageDigest.isEqual(a, b)

    private fun frameIv(direction: Int, counter: Long): ByteArray =
        ByteBuffer.allocate(12).putInt(direction).putLong(counter).array()

    private fun gcm(mode: Int, key: ByteArray, iv: ByteArray): Cipher =
        Cipher.getInstance("AES/GCM/NoPadding").apply {
            init(mode, SecretKeySpec(key, "AES"), GCMParameterSpec(128, iv))
        }

    private fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run {
            init(SecretKeySpec(key, "HmacSHA256"))
            doFinal(data)
        }

    private fun compareBytes(a: ByteArray, b: ByteArray): Int {
        for (i in 0 until minOf(a.size, b.size)) {
            val diff = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
            if (diff != 0) return diff
        }
        return a.size - b.size
    }
}
