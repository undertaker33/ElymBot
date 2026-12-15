package com.elymbot.android.session

import android.net.ConnectivityManager
import android.net.Network
import android.os.Parcel
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.runtime.container.ProotGuestLauncher
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertNotEquals
import org.junit.Test

class AppPlatformNetworkRecoveryEventsTest {
    @Test
    fun appRuntimeHostExposesTheAndroidNetworkFlow() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = AppPlatformRuntimeHost(
            ToolInstallationIdentity("test-platform", "test-installation"),
            PluginRuntimeManager(context),
            ProotGuestLauncher(context),
            networkRecoveryContext = context,
        )
        val initialEvent = withTimeoutOrNull(250) { host.networkRestoredEvents().first() }
        assertTrue("Initial network state must not emit a recovery", initialEvent == null)
    }

    @Test
    fun hostWithoutNetworkContextCompletesWithoutRegistering() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = AppPlatformRuntimeHost(
            ToolInstallationIdentity("test-platform", "test-installation"),
            PluginRuntimeManager(context),
            ProotGuestLauncher(context),
            networkRecoveryContext = null,
        )
        assertTrue(withTimeout(5_000) { host.networkRestoredEvents().toList() }.isEmpty())
    }

    @Test
    fun realDefaultCallbackIsRegisteredAndUnregisteredOnCancellation() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registered = CompletableDeferred<Unit>()
        val unregistered = CompletableDeferred<Unit>()
        val provider = AppPlatformNetworkRecoveryEvents(
            context,
            register = { manager, callback ->
                manager.registerDefaultNetworkCallback(callback)
                registered.complete(Unit)
            },
            unregister = { manager, callback ->
                manager.unregisterNetworkCallback(callback)
                unregistered.complete(Unit)
            },
        )
        val events = Channel<Unit>(Channel.UNLIMITED)
        val job = launch { provider.networkRestoredEvents().collect { events.send(Unit) } }
        try {
            withTimeout(5_000) { registered.await() }
            delay(250)
            assertTrue("Initial availability must not emit a recovery", events.tryReceive().isFailure)
        } finally {
            job.cancelAndJoin()
        }
        assertTrue(unregistered.isCompleted)
    }

    @Test
    fun injectedCallbacksEmitOnlyOnRecoveryAndAreReleased() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val firstNetwork = syntheticNetwork(101)
        val secondNetwork = syntheticNetwork(102)
        assertNotEquals(firstNetwork, secondNetwork)
        val registered = CompletableDeferred<ConnectivityManager.NetworkCallback>()
        val unregistered = CompletableDeferred<Unit>()
        val provider = AppPlatformNetworkRecoveryEvents(
            context,
            register = { _, callback -> registered.complete(callback) },
            unregister = { _, _ -> unregistered.complete(Unit) },
            activeNetwork = { firstNetwork },
        )
        val events = Channel<Unit>(Channel.UNLIMITED)
        val job = launch { provider.networkRestoredEvents().collect { events.send(Unit) } }
        try {
            val callback = withTimeout(5_000) { registered.await() }
            callback.onAvailable(firstNetwork)
            delay(100)
            assertTrue(events.tryReceive().isFailure)
            // A replacement may arrive before the old network's loss callback.
            callback.onAvailable(secondNetwork)
            callback.onLost(firstNetwork)
            callback.onAvailable(secondNetwork)
            delay(100)
            assertTrue(events.tryReceive().isFailure)
            // The snapshot still reports the old network during loss delivery.
            callback.onLost(secondNetwork)
            callback.onAvailable(firstNetwork)
            withTimeout(5_000) { events.receive() }
            callback.onAvailable(firstNetwork)
            delay(100)
            assertTrue(events.tryReceive().isFailure)
        } finally {
            job.cancelAndJoin()
        }
        assertTrue(unregistered.isCompleted)
    }

    @Test
    fun initiallyOfflineEmitsWhenFirstNetworkBecomesAvailable() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val registered = CompletableDeferred<ConnectivityManager.NetworkCallback>()
        val provider = AppPlatformNetworkRecoveryEvents(
            context,
            register = { _, callback -> registered.complete(callback) },
            unregister = { _, _ -> },
            activeNetwork = { null },
        )
        val events = Channel<Unit>(Channel.UNLIMITED)
        val job = launch { provider.networkRestoredEvents().collect { events.send(Unit) } }
        try {
            val callback = withTimeout(5_000) { registered.await() }
            callback.onAvailable(syntheticNetwork(103))
            withTimeout(5_000) { events.receive() }
        } finally {
            job.cancelAndJoin()
        }
    }

    @Test
    fun registrationFailureClosesFlowWithCause() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var unregistered = false
        val provider = AppPlatformNetworkRecoveryEvents(
            context,
            register = { _, _ -> throw SecurityException("Injected registration failure") },
            unregister = { _, _ -> unregistered = true },
        )
        val result = runCatching { provider.networkRestoredEvents().collect {} }
        assertTrue(result.exceptionOrNull() is SecurityException)
        assertFalse(unregistered)
    }

    /** Creates a test-only Parcelable network identity without changing device networking. */
    private fun syntheticNetwork(id: Int): Network {
        val parcel = Parcel.obtain()
        return try {
            parcel.writeInt(id)
            parcel.writeInt(0)
            parcel.setDataPosition(0)
            Network.CREATOR.createFromParcel(parcel)
        } finally {
            parcel.recycle()
        }
    }
}
