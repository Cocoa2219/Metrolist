/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.connect

import com.metrolist.music.core.PlatformContext

/** Connect identity and secrets, kept in device-bound storage that backups never carry to another device. */
expect class ConnectSecureStore(context: PlatformContext) {
    val deviceId: String

    val groupKey: ByteArray?

    fun setGroupKey(key: ByteArray?)

    /** deviceId -> last known name of every device this one has authenticated with. */
    fun linkedDevices(): Map<String, String>

    fun setLinkedDevices(devices: Map<String, String>)
}
