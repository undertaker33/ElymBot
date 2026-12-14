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
internal class AppPlatformNetworkRecoveryEvents(context: Context) : PlatformNetworkRecoveryProvider {
    private val connectivityManager =
        context.applicationContext.getSystemService(ConnectivityManager::class.java)

    override fun networkRestoredEvents(): Flow<Unit> {
        val manager = connectivityManager ?: return emptyFlow()
        return callbackFlow {
            val lock = Any()
            var networkAvailable = manager.activeNetwork != null

            fun updateAvailability(available: Boolean) {
                synchronized(lock) {
                    if (!networkAvailable && available) trySend(Unit)
                    networkAvailable = available
                }
            }

            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    updateAvailability(true)
                }

                override fun onLost(network: Network) {
                    updateAvailability(manager.activeNetwork != null)
                }

                override fun onUnavailable() {
                    updateAvailability(false)
                }
            }

            try {
                manager.registerDefaultNetworkCallback(callback)
            } catch (failure: RuntimeException) {
                close(failure)
                return@callbackFlow
            }

            updateAvailability(manager.activeNetwork != null)
            awaitClose { manager.unregisterNetworkCallback(callback) }
        }
    }
}
