package com.metrolist.music.listentogether

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import org.koin.core.context.GlobalContext

class ListenTogetherActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val client = GlobalContext.getOrNull()?.get<ListenTogetherClient>() ?: return
        val notifId = intent.getIntExtra(AndroidListenTogetherPlatform.EXTRA_NOTIFICATION_ID, 0)

        // Cancel the notification immediately
        NotificationManagerCompat.from(context).cancel(notifId)

        when (intent.action) {
            AndroidListenTogetherPlatform.ACTION_APPROVE_JOIN -> {
                val userId = intent.getStringExtra(AndroidListenTogetherPlatform.EXTRA_USER_ID) ?: return
                scope.launch {
                    client.approveJoin(userId)
                }
            }
            AndroidListenTogetherPlatform.ACTION_REJECT_JOIN -> {
                val userId = intent.getStringExtra(AndroidListenTogetherPlatform.EXTRA_USER_ID) ?: return
                scope.launch {
                    client.rejectJoin(userId, null)
                }
            }
            AndroidListenTogetherPlatform.ACTION_APPROVE_SUGGESTION -> {
                val suggestionId = intent.getStringExtra(AndroidListenTogetherPlatform.EXTRA_SUGGESTION_ID) ?: return
                scope.launch {
                    client.approveSuggestion(suggestionId)
                }
            }
            AndroidListenTogetherPlatform.ACTION_REJECT_SUGGESTION -> {
                val suggestionId = intent.getStringExtra(AndroidListenTogetherPlatform.EXTRA_SUGGESTION_ID) ?: return
                scope.launch {
                    client.rejectSuggestion(suggestionId, null)
                }
            }
        }
    }

    companion object {
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
