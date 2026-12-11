/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import kotlinx.cinterop.BetaInteropApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.convert
import kotlinx.cinterop.usePinned
import platform.CoreCrypto.CCHmac
import platform.CoreCrypto.CC_SHA256_DIGEST_LENGTH
import platform.CoreCrypto.kCCHmacAlgSHA256
import platform.Foundation.NSData
import platform.Foundation.create
import platform.Security.SecRandomCopyBytes
import platform.Security.errSecSuccess
import platform.Security.kSecRandomDefault
import platform.posix.memcpy

actual open class ConnectCryptoException actual constructor(message: String) : Exception(message)

actual class ConnectKeyPair internal constructor(internal val privateKey: NSData, actual val publicKey: ByteArray)

/**
 * P-256 and AES-GCM exist on iOS only in CryptoKit, which has no C interface, so the app implements this in Swift.
 * Keys are raw bytes: [p256NewPrivateKey] is the 32-byte scalar, public keys are SubjectPublicKeyInfo DER.
 * Functions return null instead of throwing.
 */
interface ConnectCryptoBridge {
    fun p256NewPrivateKey(): NSData

    fun p256PublicKey(privateKey: NSData): NSData?

    fun p256Agree(privateKey: NSData, peerPublicKey: NSData): NSData?

    fun aesGcmSeal(key: NSData, iv: NSData, plaintext: NSData): NSData?

    fun aesGcmOpen(key: NSData, iv: NSData, sealed: NSData): NSData?
}

actual object ConnectCryptoPrimitives {
    var bridge: ConnectCryptoBridge? = null

    private fun bridge(): ConnectCryptoBridge = bridge ?: throw ConnectCryptoException("Connect crypto bridge not installed")

    actual fun randomBytes(size: Int): ByteArray {
        val out = ByteArray(size)
        if (size > 0) {
            val status = out.usePinned { SecRandomCopyBytes(kSecRandomDefault, size.convert(), it.addressOf(0)) }
            if (status != errSecSuccess) throw ConnectCryptoException("SecRandomCopyBytes failed: $status")
        }
        return out
    }

    actual fun newKeyPair(): ConnectKeyPair {
        val privateKey = bridge().p256NewPrivateKey()
        val publicKey = bridge().p256PublicKey(privateKey) ?: throw ConnectCryptoException("P-256 key generation failed")
        return ConnectKeyPair(privateKey, publicKey.toByteArray())
    }

    actual fun agree(own: ConnectKeyPair, peerPublicKey: ByteArray): ByteArray =
        bridge().p256Agree(own.privateKey, peerPublicKey.toNSData())?.toByteArray()
            ?: throw ConnectCryptoException("Invalid P-256 public key")

    actual fun hmacSha256(key: ByteArray, data: ByteArray): ByteArray {
        val out = ByteArray(CC_SHA256_DIGEST_LENGTH)
        // One padding byte keeps addressOf(0) valid for empty input; the lengths passed exclude it.
        (key + 0).usePinned { k ->
            (data + 0).usePinned { d ->
                out.usePinned { o ->
                    CCHmac(kCCHmacAlgSHA256, k.addressOf(0), key.size.convert(), d.addressOf(0), data.size.convert(), o.addressOf(0))
                }
            }
        }
        return out
    }

    actual fun aesGcmEncrypt(key: ByteArray, iv: ByteArray, plaintext: ByteArray): ByteArray =
        bridge().aesGcmSeal(key.toNSData(), iv.toNSData(), plaintext.toNSData())?.toByteArray()
            ?: throw ConnectCryptoException("AES-GCM encryption failed")

    actual fun aesGcmDecrypt(key: ByteArray, iv: ByteArray, sealed: ByteArray): ByteArray =
        bridge().aesGcmOpen(key.toNSData(), iv.toNSData(), sealed.toNSData())?.toByteArray()
            ?: throw ConnectCryptoException("AES-GCM authentication failed")
}

@OptIn(BetaInteropApi::class)
internal fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData() else usePinned { NSData.create(bytes = it.addressOf(0), length = size.convert()) }

internal fun NSData.toByteArray(): ByteArray {
    val out = ByteArray(length.toInt())
    if (out.isNotEmpty()) out.usePinned { memcpy(it.addressOf(0), bytes, length) }
    return out
}
