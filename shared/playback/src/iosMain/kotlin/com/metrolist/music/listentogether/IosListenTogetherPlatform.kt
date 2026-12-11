/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import com.metrolist.music.core.localizedString
import kotlinx.atomicfu.locks.SynchronizedObject
import kotlinx.atomicfu.locks.synchronized
import kotlinx.coroutines.flow.MutableStateFlow
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationDidEnterBackgroundNotification
import platform.UIKit.UIApplicationState
import platform.UIKit.UIApplicationWillEnterForegroundNotification
import platform.UIKit.UIBackgroundTaskInvalid
import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNMutableNotificationContent
import platform.UserNotifications.UNNotificationRequest
import platform.UserNotifications.UNUserNotificationCenter

/**
 * Local notifications, a background task and the app state for [ListenTogetherClient]. Create it on the main thread.
 *
 * ponytail: the notifications carry no approve/reject actions and iOS has no toast, so [roomCreated]
 * and [suggestionSent] do nothing; add a notification category and a banner with the Listen Together screen.
 */
class IosListenTogetherPlatform :
    ListenTogetherNotifier,
    BackgroundKeepAlive,
    AppLifecycle {
    private val app = UIApplication.sharedApplication
    private val center get() = UNUserNotificationCenter.currentNotificationCenter()
    private val lock = SynchronizedObject()
    private var task = UIBackgroundTaskInvalid

    override val isForeground = MutableStateFlow(app.applicationState != UIApplicationState.UIApplicationStateBackground)

    init {
        val notifications = NSNotificationCenter.defaultCenter
        notifications.addObserverForName(UIApplicationDidEnterBackgroundNotification, null, NSOperationQueue.mainQueue) { _ ->
            isForeground.value = false
        }
        notifications.addObserverForName(UIApplicationWillEnterForegroundNotification, null, NSOperationQueue.mainQueue) { _ ->
            isForeground.value = true
        }
    }

    // The system only grants a background task about half a minute; a playing queue keeps the app alive beyond that.
    override fun acquire() {
        val next = app.beginBackgroundTaskWithName("ListenTogether") { release() }
        val previous = synchronized(lock) { task.also { task = next } }
        if (previous != UIBackgroundTaskInvalid) app.endBackgroundTask(previous)
    }

    override fun release(): Boolean {
        val held = synchronized(lock) { task.also { task = UIBackgroundTaskInvalid } }
        if (held == UIBackgroundTaskInvalid) return false
        app.endBackgroundTask(held)
        return true
    }

    override fun showJoinRequest(
        userId: String,
        username: String,
    ) = notify(JOIN_PREFIX + userId, localizedString("listen_together_join_request_notification", username))

    override fun showSuggestion(
        suggestionId: String,
        fromUsername: String,
        title: String,
    ) = notify(SUGGESTION_PREFIX + suggestionId, localizedString("listen_together_suggestion_received", fromUsername, title))

    private fun notify(
        id: String,
        body: String,
    ) {
        val content =
            UNMutableNotificationContent().apply {
                setTitle(localizedString("listen_together"))
                setBody(body)
            }
        val request = UNNotificationRequest.requestWithIdentifier(id, content, trigger = null)
        center.requestAuthorizationWithOptions(UNAuthorizationOptionAlert or UNAuthorizationOptionSound) { granted, _ ->
            if (granted) center.addNotificationRequest(request, withCompletionHandler = null)
        }
    }

    override fun cancelJoinRequest(userId: String) = cancel(JOIN_PREFIX + userId)

    override fun cancelSuggestion(suggestionId: String) = cancel(SUGGESTION_PREFIX + suggestionId)

    private fun cancel(id: String) {
        center.removePendingNotificationRequestsWithIdentifiers(listOf(id))
        center.removeDeliveredNotificationsWithIdentifiers(listOf(id))
    }

    override fun roomCreated(roomCode: String) = Unit

    override fun suggestionSent() = Unit

    private companion object {
        const val JOIN_PREFIX = "listen-together-join-"
        const val SUGGESTION_PREFIX = "listen-together-suggestion-"
    }
}
