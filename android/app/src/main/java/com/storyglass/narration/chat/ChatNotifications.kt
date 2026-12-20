package com.storyglass.narration.chat

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.RemoteInput
import android.content.Context
import android.content.Intent
import android.os.Build
import com.storyglass.narration.R

object ChatNotifications {
    const val CHANNEL_ID = "storyglass_private_chat"
    const val NOTIFICATION_ID = 5405
    const val REMOTE_INPUT_KEY = "storyglass_normalized_question"
    const val LIVE_NETWORKING_DISABLED = true

    fun cancel(context: Context) {
        context.getSystemService(NotificationManager::class.java).cancel(NOTIFICATION_ID)
    }

    fun show(context: Context, answer: NormalizedAnswer? = null) {
        val preferences = ChatPreferences(context).lockScreen()
        if (!preferences.textEnabled && !preferences.answerPreviewEnabled) {
            cancel(context)
            return
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(CHANNEL_ID, "Private StoryGlass questions", NotificationManager.IMPORTANCE_DEFAULT))
        val publicVersion = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ask)
            .setContentTitle("StoryGlass")
            .setContentText("Open StoryGlass")
            .build()
        val builder = Notification.Builder(context, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_ask)
            .setContentTitle("StoryGlass")
            .setContentText(if (answer != null && preferences.answerPreviewEnabled) AnswerPreview.from(answer) else "An answer is ready in StoryGlass")
            .setVisibility(Notification.VISIBILITY_PRIVATE)
            .setPublicVersion(publicVersion)
            .setAutoCancel(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setAllowSystemGeneratedContextualActions(false)
        }
        if (preferences.textEnabled && LockScreenAskActivation.SURFACE_ENABLED) builder.addAction(replyAction(context))
        runCatching { manager.notify(NOTIFICATION_ID, builder.build()) }
    }

    private fun replyAction(context: Context): Notification.Action {
        val intent = Intent(context, ChatRemoteInputReceiver::class.java).setAction(ChatRemoteInputReceiver.ACTION_REPLY)
        val pending = PendingIntent.getBroadcast(
            context, 5405, intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE
        )
        val input = RemoteInput.Builder(REMOTE_INPUT_KEY).setLabel("Ask StoryGlass").build()
        val builder = Notification.Action.Builder(R.drawable.ic_ask, "Ask", pending)
            .addRemoteInput(input)
            .setAllowGeneratedReplies(false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            builder.setAuthenticationRequired(false)
        }
        return builder.build()
    }
}
