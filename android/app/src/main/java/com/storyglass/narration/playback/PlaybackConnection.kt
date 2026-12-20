package com.storyglass.narration.playback

import android.content.ComponentName
import android.content.Context
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

object PlaybackConnection {
    private val activeUiConnections = AtomicInteger(0)
    private val owned = Collections.newSetFromMap(
        ConcurrentHashMap<ListenableFuture<MediaController>, Boolean>()
    )

    fun build(context: Context): ListenableFuture<MediaController> {
        val future = MediaController.Builder(
            context.applicationContext,
            SessionToken(context.applicationContext, ComponentName(context, NarrationService::class.java))
        ).buildAsync()
        owned += future
        activeUiConnections.incrementAndGet()
        future.addListener({
            if (future.isCancelled || runCatching { future.get() }.isFailure) release(future)
        }, MoreExecutors.directExecutor())
        return future
    }

    fun release(future: ListenableFuture<MediaController>) {
        if (!owned.remove(future)) return
        MediaController.releaseFuture(future)
        activeUiConnections.decrementAndGet()
    }

    fun activeUiConnectionsForTest(): Int = activeUiConnections.get()
}
