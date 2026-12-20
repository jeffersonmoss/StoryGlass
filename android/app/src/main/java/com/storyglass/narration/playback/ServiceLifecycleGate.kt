package com.storyglass.narration.playback

import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.ListeningExecutorService
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executors

class ServiceLifecycleGate internal constructor(
    private val executor: ListeningExecutorService = MoreExecutors.listeningDecorator(Executors.newSingleThreadExecutor())
) {
    enum class State { OPEN, DRAINING, CLOSED }

    class Permit internal constructor(internal val ownerIdentity: Any)

    private val ownerIdentity = Any()
    private var state = State.OPEN

    @Synchronized
    fun permit(): Permit? = if (state == State.OPEN) Permit(ownerIdentity) else null

    @Synchronized
    fun accepts(permit: Permit): Boolean = state == State.OPEN && permit.ownerIdentity === ownerIdentity

    @Synchronized
    fun <T> submit(permit: Permit, work: () -> T): ListenableFuture<T>? {
        if (state != State.OPEN || permit.ownerIdentity !== ownerIdentity) return null
        return executor.submit<T>(work)
    }

    @Synchronized
    fun beginDraining(): ListenableFuture<Unit> {
        check(state == State.OPEN) { "Lifecycle is not open" }
        state = State.DRAINING
        val terminal = executor.submit<Unit> {
            synchronized(this) {
                check(state == State.DRAINING)
                state = State.CLOSED
            }
        }
        executor.shutdown()
        return terminal
    }

    @Synchronized
    fun state(): State = state
}
