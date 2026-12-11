/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.listentogether

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.PowerManager
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.content.getSystemService
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.metrolist.music.R
import kotlinx.coroutines.flow.MutableStateFlow
import timber.log.Timber
import java.util.concurrent.ConcurrentHashMap

/** Notifications, toasts, the wake lock and the process lifecycle for [ListenTogetherClient]. Create it on the main thread. */
class AndroidListenTogetherPlatform(
    private val context: Context,
) : ListenTogetherNotifier,
    BackgroundKeepAlive,
    AppLifecycle {
    override val isForeground =
        MutableStateFlow(ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))

    private var wakeLock: PowerManager.WakeLock? = null

    // Notification IDs by user and by suggestion, to dismiss them from both the UI and the notification actions
    private val joinRequestNotifications = ConcurrentHashMap<String, Int>()
    private val suggestionNotifications = ConcurrentHashMap<String, Int>()

    init {
        ensureNotificationChannel()
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    isForeground.value = true
                }

                override fun onStop(owner: LifecycleOwner) {
                    isForeground.value = false
                }
            },
        )
    }

    @Synchronized
    override fun acquire() {
        if (wakeLock == null) {
            wakeLock =
                context.getSystemService<PowerManager>()?.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "Metrolist:ListenTogether",
                )
        }
        // Always release before acquiring so that the timeout is reset on each call.
        // This is safe because the ping job acquires every 25 s, ensuring the lock is refreshed
        // well before the 10-minute window elapses. Without the release-and-reacquire pattern the
        // first acquire() sets the countdown and subsequent calls while isHeld is true are no-ops,
        // so the lock would still expire after 10 minutes of continuous screen-off sessions.
        if (wakeLock?.isHeld == true) {
            wakeLock?.release()
        }
        wakeLock?.acquire(10 * 60 * 1000L)
    }

    @Synchronized
    override fun release(): Boolean {
        if (wakeLock?.isHeld != true) return false
        wakeLock?.release()
        return true
    }

    private fun ensureNotificationChannel() {
        try {
            val nm = context.getSystemService(NotificationManager::class.java)
            val existing = nm?.getNotificationChannel(NOTIFICATION_CHANNEL_ID)
            if (existing == null) {
                val channel =
                    NotificationChannel(
                        NOTIFICATION_CHANNEL_ID,
                        context.getString(R.string.listen_together_notification_channel_name),
                        NotificationManager.IMPORTANCE_HIGH,
                    )
                channel.description = context.getString(R.string.listen_together_notification_channel_desc)
                nm?.createNotificationChannel(channel)
            }
        } catch (e: Exception) {
            Timber.tag(TAG).w(e, "Failed to create notification channel")
        }
    }

    override fun showJoinRequest(
        userId: String,
        username: String,
    ) {
        val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        joinRequestNotifications[userId] = notifId
        notify(
            notifId,
            context.getString(R.string.listen_together_join_request_notification, username),
            actionIntent(ACTION_APPROVE_JOIN, EXTRA_USER_ID, userId, notifId, userId.hashCode()),
            actionIntent(ACTION_REJECT_JOIN, EXTRA_USER_ID, userId, notifId, userId.hashCode().inv()),
        )
    }

    override fun showSuggestion(
        suggestionId: String,
        fromUsername: String,
        title: String,
    ) {
        val notifId = (System.currentTimeMillis() % Int.MAX_VALUE).toInt()
        suggestionNotifications[suggestionId] = notifId
        notify(
            notifId,
            context.getString(R.string.listen_together_suggestion_received, fromUsername, title),
            actionIntent(ACTION_APPROVE_SUGGESTION, EXTRA_SUGGESTION_ID, suggestionId, notifId, suggestionId.hashCode()),
            actionIntent(ACTION_REJECT_SUGGESTION, EXTRA_SUGGESTION_ID, suggestionId, notifId, suggestionId.hashCode().inv()),
        )
    }

    private fun actionIntent(
        action: String,
        extraName: String,
        extraValue: String,
        notifId: Int,
        requestCode: Int,
    ): PendingIntent =
        PendingIntent.getBroadcast(
            context,
            requestCode,
            Intent(context, ListenTogetherActionReceiver::class.java).apply {
                this.action = action
                putExtra(extraName, extraValue)
                putExtra(EXTRA_NOTIFICATION_ID, notifId)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notify(
        notifId: Int,
        content: String,
        approve: PendingIntent,
        reject: PendingIntent,
    ) {
        if (ActivityCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        val builder =
            NotificationCompat
                .Builder(context, NOTIFICATION_CHANNEL_ID)
                .setSmallIcon(R.drawable.share)
                .setContentTitle(context.getString(R.string.listen_together))
                .setContentText(content)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .addAction(0, context.getString(R.string.approve), approve)
                .addAction(0, context.getString(R.string.reject), reject)
        NotificationManagerCompat.from(context).notify(notifId, builder.build())
    }

    override fun cancelJoinRequest(userId: String) {
        joinRequestNotifications.remove(userId)?.let(NotificationManagerCompat.from(context)::cancel)
    }

    override fun cancelSuggestion(suggestionId: String) {
        suggestionNotifications.remove(suggestionId)?.let(NotificationManagerCompat.from(context)::cancel)
    }

    override fun roomCreated(roomCode: String) = toast(context.getString(R.string.listen_together_room_created, roomCode), Toast.LENGTH_LONG)

    override fun suggestionSent() = toast(context.getString(R.string.listen_together_suggestion_sent), Toast.LENGTH_SHORT)

    private fun toast(
        text: String,
        length: Int,
    ) = ContextCompat.getMainExecutor(context).execute { Toast.makeText(context, text, length).show() }

    companion object {
        private const val TAG = "ListenTogether"
        private const val NOTIFICATION_CHANNEL_ID = "listen_together_channel"
        const val ACTION_APPROVE_JOIN = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_JOIN"
        const val ACTION_REJECT_JOIN = "com.metrolist.music.LISTEN_TOGETHER_REJECT_JOIN"
        const val ACTION_APPROVE_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_APPROVE_SUGGESTION"
        const val ACTION_REJECT_SUGGESTION = "com.metrolist.music.LISTEN_TOGETHER_REJECT_SUGGESTION"
        const val EXTRA_USER_ID = "extra_user_id"
        const val EXTRA_SUGGESTION_ID = "extra_suggestion_id"
        const val EXTRA_NOTIFICATION_ID = "extra_notification_id"
    }
}
