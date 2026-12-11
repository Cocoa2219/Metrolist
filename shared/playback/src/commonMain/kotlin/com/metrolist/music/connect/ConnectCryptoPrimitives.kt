/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

/** Thrown when a key is malformed or sealed data fails authentication. */
expect open class ConnectCryptoException(message: String) : Exception

/** An ephemeral P-256 key pair; [publicKey] is the X.509 SubjectPublicKeyInfo DER encoding. */
expect class ConnectKeyPair {
    val publicKey: ByteArray
}

expect object ConnectCryptoPrimitives {
    fun randomBytes(size: Int): ByteArray

    fun newKeyPair(): ConnectKeyPair

    /** Raw ECDH shared secret (the 32-byte X coordinate). */
    fun agree(own: ConnectKeyPair, peerPublicKey: ByteArray): ByteArray

    fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray

    /** AES-256-GCM with a 12-byte IV; the result is ciphertext || 16-byte tag. */
    fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray

    fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, sealed: ByteArray): ByteArray
}
