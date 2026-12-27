package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import com.elymbot.core.contract.PlatformRuntimeFailure
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOfficialConnectionRecoveryTest {
    @Test
    fun restoreEventInterruptsBackoffWithoutAnInitialOrReplayedSignal() = runBlocking {
        val provider = TestNetworkRecoveryProvider()
        val callback = CompletableDeferred<Unit>()
        val callbacks = AtomicInteger()
        val recovery = QqOfficialConnectionRecovery(this, provider) {
            callbacks.incrementAndGet()
            callback.complete(Unit)
        }
        recovery.start()
        recovery.start()

        assertFalse(recovery.consumePendingRestore())
        val waiting = async {
            recovery.awaitBackoff(5_000)
            true
        }
        provider.restored.emit(Unit)

        assertTrue(withTimeout(1_000) { waiting.await() })
        withTimeout(1_000) { callback.await() }
        assertEquals(1, callbacks.get())
        assertFalse(recovery.consumePendingRestore())
        recovery.stop()
    }

    @Test
    fun duplicateRestoreSignalsAreConflatedAndStopUnsubscribes() = runBlocking {
        val provider = TestNetworkRecoveryProvider()
        val callbacks = AtomicInteger()
        val recovery = QqOfficialConnectionRecovery(this, provider) { callbacks.incrementAndGet() }
        recovery.start()
        provider.restored.emit(Unit)
        provider.restored.emit(Unit)

        withTimeout(1_000) {
            while (callbacks.get() < 2) delay(1)
        }
        assertTrue(recovery.consumePendingRestore())
        assertFalse(recovery.consumePendingRestore())
        assertEquals(2, callbacks.get())

        recovery.stop()
        provider.restored.emit(Unit)
        assertEquals(2, callbacks.get())
        assertFalse(recovery.consumePendingRestore())
    }

    @Test
    fun onlyRetryableConnectionFailureForTheSameAccountCanRecover() {
        val retryableConnection = PlatformRuntimeState(
            phase = PlatformRuntimePhase.FAILED,
            accountId = "app!unit",
            failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = true),
        )
        assertTrue(retryableConnection.allowsQqNetworkRecovery("app!unit"))
        assertFalse(retryableConnection.allowsQqNetworkRecovery("app!other"))
        assertFalse(
            retryableConnection.copy(
                failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.AUTHENTICATION, retryable = true),
            ).allowsQqNetworkRecovery("app!unit"),
        )
        assertFalse(
            retryableConnection.copy(failure = PlatformRuntimeFailure(PlatformRuntimeFailureReason.CONNECTION, retryable = false))
                .allowsQqNetworkRecovery("app!unit"),
        )
        assertFalse(
            retryableConnection.copy(phase = PlatformRuntimePhase.STOPPED).allowsQqNetworkRecovery("app!unit"),
        )
    }

    private class TestNetworkRecoveryProvider : PlatformNetworkRecoveryProvider {
        val restored = MutableSharedFlow<Unit>(replay = 0, extraBufferCapacity = 8)

        override fun networkRestoredEvents(): Flow<Unit> = restored
    }
}
