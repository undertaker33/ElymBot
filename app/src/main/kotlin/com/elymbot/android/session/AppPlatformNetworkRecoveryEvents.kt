package com.elymbot.android.session

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import com.elymbot.core.contract.PlatformNetworkRecoveryProvider
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.emptyFlow

/** Emits default-network restoration transitions while a plugin runtime collects the flow. */
internal class AppPlatformNetworkRecoveryEvents(
    context: Context,
    private val register: (ConnectivityManager, ConnectivityManager.NetworkCallback) -> Unit = { manager, callback ->
        manager.registerDefaultNetworkCallback(callback)
    },
    private val unregister: (ConnectivityManager, ConnectivityManager.NetworkCallback) -> Unit = { manager, callback ->
        manager.unregisterNetworkCallback(callback)
    },
    private val activeNetwork: (ConnectivityManager) -> Network? = { it.activeNetwork },
) : PlatformNetworkRecoveryProvider {
    private val connectivityManager =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun networkRestoredEvents(): Flow<Unit> {
        val manager = connectivityManager ?: return emptyFlow()
        return callbackFlow {
            val lock = Any()
            var currentNetwork = activeNetwork(manager)
            var callbackSeen = false

            fun updateNetwork(network: Network?) {
                synchronized(lock) {
                    if (currentNetwork == null && network != null) trySend(Unit)
                    currentNetwork = network
                }
            }

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    synchronized(lock) {
                        callbackSeen = true
                        updateNetwork(network)
                    }
                }

                override fun onLost(network: Network) {
                    synchronized(lock) {
                        callbackSeen = true
                        // A replacement may already be available when the old network is lost.
                        if (currentNetwork == network) updateNetwork(null)
                    }
                }
            }

            try {
                register(manager, callback)
            } catch (failure: RuntimeException) {
                close(failure)
                return@callbackFlow
            }

            // Reconcile changes during registration only if no callback has supplied newer state.
            synchronized(lock) {
                if (!callbackSeen) updateNetwork(activeNetwork(manager))
            }
            awaitClose { unregister(manager, callback) }
        }
    }
}
