package com.storyglass.narration.chat

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.runBlocking

class ChatRemoteInputReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION_REPLY || !LockScreenAskActivation.SURFACE_ENABLED) return
        val raw = RemoteInput.getResultsFromIntent(intent)?.getCharSequence(ChatNotifications.REMOTE_INPUT_KEY)?.toString() ?: return
        val pending = goAsync()
        val finished = AtomicBoolean()
        fun finish() { if (finished.compareAndSet(false, true)) pending.finish() }
        Handler(Looper.getMainLooper()).postDelayed(::finish, CAPTURE_TIMEOUT_MS)
        captureExecutor.execute {
            try {
                runBlocking {
                    LockScreenAskCapture(context).capture(raw)?.let {
                        PendingAskStore(context).create(it)
                        LockScreenAskScheduler(context).enqueue(it.jobId)
                    }
                }
            } finally { finish() }
        }
    }
    companion object {
        const val ACTION_REPLY = "com.storyglass.narration.chat.REMOTE_REPLY"
        const val CAPTURE_TIMEOUT_MS = 8_000L
        private val captureExecutor = Executors.newSingleThreadExecutor()
    }
}
