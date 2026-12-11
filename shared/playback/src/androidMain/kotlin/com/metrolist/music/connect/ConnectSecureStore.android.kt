/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import android.content.Context
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import co.touchlab.kermit.Logger
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

/**
 * Connect identity and secrets. Kept out of the settings DataStore so app backups never carry them;
 * the group key is additionally wrapped by a non-exportable Keystore key, so a copy restored onto
 * another phone can't be decrypted and that phone simply starts unlinked with a fresh identity.
 */
actual class ConnectSecureStore actual constructor(context: Context) {
    private val prefs = context.getSharedPreferences("connect", Context.MODE_PRIVATE)

    actual val deviceId: String

    private var storedGroupKey: ByteArray? = null

    actual val groupKey: ByteArray? get() = storedGroupKey

    init {
        storedGroupKey = prefs.getString(KEY_GROUP_KEY, null)?.let { stored ->
            runCatching { unwrap(Base64.decode(stored, Base64.NO_WRAP)) }
                .onFailure { Logger.w(it, tag = TAG) { "Group key unreadable, resetting Connect identity" } }
                .getOrNull()
                ?: run {
                    prefs.edit().clear().apply()
                    null
                }
        }
        deviceId = prefs.getString(KEY_DEVICE_ID, null)
            ?: ConnectCrypto.randomBytes(8).joinToString("") { "%02x".format(it) }
                .also { prefs.edit().putString(KEY_DEVICE_ID, it).apply() }
    }

    actual fun setGroupKey(key: ByteArray?) {
        storedGroupKey = key
        prefs.edit().apply {
            if (key == null) remove(KEY_GROUP_KEY)
            else putString(KEY_GROUP_KEY, Base64.encodeToString(wrap(key), Base64.NO_WRAP))
        }.apply()
    }

    actual fun linkedDevices(): Map<String, String> =
        prefs.getStringSet(KEY_LINKED, emptySet()).orEmpty().associate {
            it.substringBefore('\t') to it.substringAfter('\t')
        }

    actual fun setLinkedDevices(devices: Map<String, String>) {
        prefs.edit().putStringSet(KEY_LINKED, devices.map { (id, name) -> "$id\t$name" }.toSet()).apply()
    }

    private fun keystoreKey(): SecretKey {
        val keyStore = KeyStore.getInstance(ANDROID_KEYSTORE).apply { load(null) }
        (keyStore.getKey(KEYSTORE_ALIAS, null) as? SecretKey)?.let { return it }
        return KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, ANDROID_KEYSTORE).run {
            init(
                KeyGenParameterSpec.Builder(KEYSTORE_ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                    .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                    .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                    .setKeySize(256)
                    .build(),
            )
            generateKey()
        }
    }

    private fun wrap(plain: ByteArray): ByteArray {
        val cipher = Cipher.getInstance("AES/GCM/NoPadding").apply { init(Cipher.ENCRYPT_MODE, keystoreKey()) }
        return cipher.iv + cipher.doFinal(plain)
    }

    private fun unwrap(wrapped: ByteArray): ByteArray =
        Cipher.getInstance("AES/GCM/NoPadding").run {
            init(Cipher.DECRYPT_MODE, keystoreKey(), GCMParameterSpec(128, wrapped, 0, 12))
            doFinal(wrapped, 12, wrapped.size - 12)
        }

    private companion object {
        const val TAG = "ConnectStore"
        const val ANDROID_KEYSTORE = "AndroidKeyStore"
        const val KEYSTORE_ALIAS = "metrolist_connect"
        const val KEY_DEVICE_ID = "deviceId"
        const val KEY_GROUP_KEY = "groupKey"
        const val KEY_LINKED = "linked"
    }
}
