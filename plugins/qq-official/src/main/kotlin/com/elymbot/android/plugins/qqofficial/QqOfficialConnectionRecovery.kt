package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A bounded backoff can be interrupted by the host's non-replaying default-network restore flow. */
internal class QqOfficialConnectionRecovery(
    private val scope: CoroutineScope,
    private val provider: PlatformNetworkRecoveryProvider,
    private val onNetworkRestored: suspend () -> Unit,
) {
    private val restoredSignals = Channel<Unit>(Channel.CONFLATED)
    private val lock = Any()
    private var listener: Job? = null

    val isActive: Boolean
        get() = synchronized(lock) { listener?.isActive == true }

    fun start() {
        synchronized(lock) {
            if (listener?.isActive == true) return
            listener = scope.launch(start = CoroutineStart.UNDISPATCHED) {
                try {
                    provider.networkRestoredEvents().collect {
                        restoredSignals.trySend(Unit)
                        onNetworkRestored()
                    }
                } catch (canceled: CancellationException) {
                    throw canceled
                } catch (_: Exception) {
                    // A host signal is optional. The bounded timer still provides manual recovery.
                }
            }
        }
    }

    suspend fun awaitBackoff(delayMillis: Long) {
        if (delayMillis <= 0) return
        if (!isActive) {
            delay(delayMillis)
        } else {
            withTimeoutOrNull(delayMillis) { restoredSignals.receive() }
        }
    }

    fun consumePendingRestore(): Boolean = restoredSignals.tryReceive().isSuccess

    fun clearPendingRestore() {
        while (restoredSignals.tryReceive().isSuccess) Unit
    }

    suspend fun stop() {
        val job = synchronized(lock) {
            listener.also { listener = null }
        }
        job?.cancelAndJoin()
        clearPendingRestore()
    }

    fun cancel() {
        val job = synchronized(lock) {
            listener.also { listener = null }
        }
        job?.cancel()
        clearPendingRestore()
    }
}

internal fun PlatformRuntimeState.allowsQqNetworkRecovery(accountId: String): Boolean {
    val currentFailure = failure ?: return false
    return phase == PlatformRuntimePhase.FAILED &&
        this.accountId == accountId &&
        currentFailure.reason == PlatformRuntimeFailureReason.CONNECTION &&
        currentFailure.retryable
}
