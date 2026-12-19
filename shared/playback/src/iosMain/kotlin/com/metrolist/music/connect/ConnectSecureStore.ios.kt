/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import com.metrolist.music.core.PlatformContext
import kotlinx.cinterop.alloc
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.value
import kotlinx.serialization.json.Json
import platform.CoreFoundation.CFDictionaryAddValue
import platform.CoreFoundation.CFDictionaryCreateMutable
import platform.CoreFoundation.CFMutableDictionaryRef
import platform.CoreFoundation.CFRelease
import platform.CoreFoundation.CFTypeRefVar
import platform.CoreFoundation.kCFBooleanFalse
import platform.CoreFoundation.kCFBooleanTrue
import platform.CoreFoundation.kCFTypeDictionaryKeyCallBacks
import platform.CoreFoundation.kCFTypeDictionaryValueCallBacks
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Security.SecItemAdd
import platform.Security.SecItemCopyMatching
import platform.Security.SecItemDelete
import platform.Security.errSecSuccess
import platform.Security.kSecAttrAccessible
import platform.Security.kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
import platform.Security.kSecAttrAccount
import platform.Security.kSecAttrService
import platform.Security.kSecAttrSynchronizable
import platform.Security.kSecClass
import platform.Security.kSecClassGenericPassword
import platform.Security.kSecMatchLimit
import platform.Security.kSecMatchLimitOne
import platform.Security.kSecReturnData
import platform.Security.kSecValueData

/** Keychain items that never leave this device: not synchronised, and not restored onto another phone. */
actual class ConnectSecureStore actual constructor(context: PlatformContext) {
    actual val deviceId: String =
        read(KEY_DEVICE_ID)?.decodeToString()
            ?: ConnectCrypto.randomBytes(8).toHexString().also { write(KEY_DEVICE_ID, it.encodeToByteArray()) }

    private var storedGroupKey: ByteArray? = read(KEY_GROUP_KEY)

    actual val groupKey: ByteArray? get() = storedGroupKey

    actual fun setGroupKey(key: ByteArray?) {
        storedGroupKey = key
        write(KEY_GROUP_KEY, key)
    }

    actual fun linkedDevices(): Map<String, String> =
        read(KEY_LINKED)?.let { runCatching { Json.decodeFromString<Map<String, String>>(it.decodeToString()) }.getOrNull() }
            ?: emptyMap()

    actual fun setLinkedDevices(devices: Map<String, String>) {
        write(KEY_LINKED, Json.encodeToString(devices).encodeToByteArray())
    }

    private fun read(account: String): ByteArray? =
        withItem(account) { query ->
            CFDictionaryAddValue(query, kSecReturnData, kCFBooleanTrue)
            CFDictionaryAddValue(query, kSecMatchLimit, kSecMatchLimitOne)
            memScoped {
                val result = alloc<CFTypeRefVar>()
                if (SecItemCopyMatching(query, result.ptr) != errSecSuccess) return@withItem null
                (CFBridgingRelease(result.value) as? NSData)?.toByteArray()
            }
        }

    private fun write(account: String, value: ByteArray?) {
        withItem(account) { query ->
            SecItemDelete(query)
            if (value == null) return@withItem
            val data = CFBridgingRetain(value.toNSData())
            CFDictionaryAddValue(query, kSecValueData, data)
            CFDictionaryAddValue(query, kSecAttrAccessible, kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly)
            SecItemAdd(query, null)
            CFRelease(data)
        }
    }

    private inline fun <T> withItem(account: String, block: (CFMutableDictionaryRef?) -> T): T {
        val query = CFDictionaryCreateMutable(null, 0, kCFTypeDictionaryKeyCallBacks.ptr, kCFTypeDictionaryValueCallBacks.ptr)
        val service = CFBridgingRetain(SERVICE)
        val name = CFBridgingRetain(account)
        CFDictionaryAddValue(query, kSecClass, kSecClassGenericPassword)
        CFDictionaryAddValue(query, kSecAttrService, service)
        CFDictionaryAddValue(query, kSecAttrAccount, name)
        CFDictionaryAddValue(query, kSecAttrSynchronizable, kCFBooleanFalse)
        try {
            return block(query)
        } finally {
            CFRelease(name)
            CFRelease(service)
            CFRelease(query)
        }
    }

    private companion object {
        const val SERVICE = "metrolist.connect"
        const val KEY_DEVICE_ID = "deviceId"
        const val KEY_GROUP_KEY = "groupKey"
        const val KEY_LINKED = "linked"
    }
}
