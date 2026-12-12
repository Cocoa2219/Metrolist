package com.metrolist.music.ios

import co.touchlab.kermit.Logger
import com.metrolist.music.core.localizedString
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow

/**
 * The base of what a SwiftUI screen holds when it needs commands or live data: flows to observe,
 * functions to call, and [close] when the screen goes away. One-shot loads stay plain suspend functions.
 */
open class ScreenModel {
    // The shared holders launch their writes and fetches here; one that fails must not end the app.
    protected val scope =
        CoroutineScope(
            SupervisorJob() + Dispatchers.Main +
                CoroutineExceptionHandler { _, e -> Logger.e(e, "ScreenModel") { "A screen's background work failed" } },
        )

    fun close() = scope.cancel()
}

/** Whether the device has a network connection: a failed page says so instead of a generic failure. */
fun isOnline(): Boolean = SharedDependencies.networkConnectivity.isCurrentlyConnected()

/** [isOnline] as it changes. */
fun networkStatus(): Flow<Boolean> = flow { emitAll(SharedDependencies.networkConnectivity.networkStatus) }

/** What a screen says when its load failed: the holders keep the cause to themselves or give raw text. */
internal fun loadFailureText(): String =
    localizedString(if (SharedDependencies.networkConnectivity.isCurrentlyConnected()) "error_unknown" else "error_no_internet")
