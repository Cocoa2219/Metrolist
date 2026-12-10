package com.metrolist.music.utils

import com.metrolist.music.core.PlatformContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import platform.Network.nw_path_get_status
import platform.Network.nw_path_is_expensive
import platform.Network.nw_path_monitor_cancel
import platform.Network.nw_path_monitor_create
import platform.Network.nw_path_monitor_set_queue
import platform.Network.nw_path_monitor_set_update_handler
import platform.Network.nw_path_monitor_start
import platform.Network.nw_path_status_satisfied
import platform.darwin.dispatch_get_main_queue

actual class NetworkConnectivityObserver actual constructor(context: PlatformContext) {
    private val monitor = nw_path_monitor_create()

    // Assume connected until the first path update, as the Android fallback does.
    private val _networkStatus = MutableStateFlow(true)
    actual val networkStatus: StateFlow<Boolean> = _networkStatus.asStateFlow()

    private var metered = false
    actual val isMetered: Boolean get() = metered

    init {
        nw_path_monitor_set_update_handler(monitor) { path ->
            _networkStatus.value = nw_path_get_status(path) == nw_path_status_satisfied
            metered = nw_path_is_expensive(path)
        }
        nw_path_monitor_set_queue(monitor, dispatch_get_main_queue())
        nw_path_monitor_start(monitor)
    }

    actual fun isCurrentlyConnected(): Boolean = networkStatus.value

    actual fun unregister() = nw_path_monitor_cancel(monitor)
}
