package com.elymbot.android.runtime.background

import android.content.Intent
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.UUID

/** One pending notification target for the Activity to hand to its Compose navigation owner. */
internal class PlatformNotificationRouteState {
    private val lock = Any()
    private val mutablePending = MutableStateFlow<PlatformNotificationRouteRequest?>(null)
    private val consumedRequestIds = LinkedHashSet<String>()

    val pending: StateFlow<PlatformNotificationRouteRequest?> = mutablePending.asStateFlow()

    fun accept(intent: Intent): Boolean {
        val destination = decodePlatformMessageNotificationDestination(
            action = intent.action,
            sessionIdExtra = intent.getStringExtra(EXTRA_PLATFORM_NOTIFICATION_SESSION_ID),
            dataUri = intent.dataString,
        ) ?: return false
        return offer(destination)
    }

    fun offer(destination: PlatformNotificationDestination): Boolean = synchronized(lock) {
        if (mutablePending.value?.destination == destination) return false
        val request = PlatformNotificationRouteRequest(UUID.randomUUID().toString(), destination)
        mutablePending.value = request
        true
    }

    fun restore(requestId: String, destination: PlatformNotificationDestination): Boolean {
        if (!requestId.isCanonicalNotificationRequestId()) return false
        val navigation = platformMessageNotificationNavigationSpec(destination.sessionId) ?: return false
        if (decodePlatformMessageNotificationDestination(
                navigation.action,
                navigation.sessionId,
                navigation.dataUri,
            ) != destination
        ) {
            return false
        }
        return synchronized(lock) {
            if (mutablePending.value != null || requestId in consumedRequestIds) return false
            mutablePending.value = PlatformNotificationRouteRequest(requestId, destination)
            true
        }
    }

    fun restoreConsumed(requestIds: List<String>) = synchronized(lock) {
        requestIds.filter { it.isCanonicalNotificationRequestId() }.forEach(::rememberConsumed)
    }

    fun consumedRequestIds(): List<String> = synchronized(lock) { consumedRequestIds.toList() }

    /**
     * Consumes only the request that the caller resolved. A null or invalid owner discards that
     * request, so a deleted or unknown session cannot be retried as a navigation target.
     */
    fun consume(requestId: String, resolvedOwnerId: String?): PlatformNotificationSessionRoute? =
        synchronized(lock) {
            val request = mutablePending.value?.takeIf { it.requestId == requestId } ?: return null
            rememberConsumed(requestId)
            mutablePending.value = null
            val ownerId = resolvedOwnerId?.takeIf { it.isSafeNotificationOwnerId() } ?: return null
            PlatformNotificationSessionRoute(
                requestId = request.requestId,
                sessionId = request.destination.sessionId,
                ownerId = ownerId,
            )
        }

    private fun rememberConsumed(requestId: String) {
        consumedRequestIds.remove(requestId)
        consumedRequestIds.add(requestId)
        while (consumedRequestIds.size > MAX_REMEMBERED_CONSUMED_REQUESTS) {
            consumedRequestIds.remove(consumedRequestIds.first())
        }
    }

    private companion object {
        const val MAX_REMEMBERED_CONSUMED_REQUESTS = 32
    }
}

internal data class PlatformNotificationRouteRequest(
    val requestId: String,
    val destination: PlatformNotificationDestination,
)

/** The route shape required by the existing per-persona session destination. */
internal data class PlatformNotificationSessionRoute(
    val requestId: String,
    val sessionId: String,
    val ownerId: String,
)

private fun String.isSafeNotificationOwnerId(): Boolean =
    isNotBlank() && length <= 128 && none(Char::isISOControl)

private fun String.isCanonicalNotificationRequestId(): Boolean =
    runCatching { UUID.fromString(this).toString() == this }.getOrDefault(false)
