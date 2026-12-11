/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import kotlinx.coroutines.flow.StateFlow

/** What the host is told outside the Listen Together screen. Calls may come from any thread. */
interface ListenTogetherNotifier {
    fun showJoinRequest(
        userId: String,
        username: String,
    )

    fun showSuggestion(
        suggestionId: String,
        fromUsername: String,
        title: String,
    )

    fun cancelJoinRequest(userId: String)

    fun cancelSuggestion(suggestionId: String)

    fun roomCreated(roomCode: String)

    fun suggestionSent()
}

/** Keeps the process running in the background while the client is in a room. */
interface BackgroundKeepAlive {
    /** Called again on every ping, so an implementation with a timeout can restart it. */
    fun acquire()

    /** True when something was held. */
    fun release(): Boolean
}

interface AppLifecycle {
    val isForeground: StateFlow<Boolean>
}
