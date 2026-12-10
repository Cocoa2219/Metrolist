package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext
import kotlinx.coroutines.flow.StateFlow

expect class NetworkConnectivityObserver(context: PlatformContext) {
    val networkStatus: StateFlow<Boolean>

    /** True on cellular and other connections the system marks as costly. */
    val isMetered: Boolean

    fun isCurrentlyConnected(): Boolean

    fun unregister()
}
