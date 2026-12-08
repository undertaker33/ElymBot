package com.elymbot.android.runtime.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformNotificationRouteStateTest {
    @Test
    fun duplicatePendingTargetDoesNotCreateSecondNavigationRequest() {
        val state = PlatformNotificationRouteState()
        val destination = PlatformNotificationDestination("session-1")

        assertTrue(state.offer(destination))
        val first = state.pending.value ?: throw AssertionError("route should be pending")
        assertFalse(state.offer(destination))

        assertEquals(first, state.pending.value)
    }

    @Test
    fun newerTargetReplacesPendingAndStaleConsumerCannotTakeIt() {
        val state = PlatformNotificationRouteState()
        state.offer(PlatformNotificationDestination("session-1"))
        val firstRequestId = state.pending.value?.requestId ?: throw AssertionError("route should be pending")

        assertTrue(state.offer(PlatformNotificationDestination("session-2")))
        val second = state.pending.value ?: throw AssertionError("new route should be pending")
        assertNull(state.consume(firstRequestId, "persona-1"))
        assertEquals(second, state.pending.value)

        assertEquals(
            PlatformNotificationSessionRoute(second.requestId, "session-2", "persona-2"),
            state.consume(second.requestId, "persona-2"),
        )
        assertNull(state.pending.value)
    }

    @Test
    fun consumedTargetIsOneShotButCanBeAcceptedAgainAfterAnotherClick() {
        val state = PlatformNotificationRouteState()
        val destination = PlatformNotificationDestination("session-1")
        state.offer(destination)
        val firstRequestId = state.pending.value?.requestId ?: throw AssertionError("route should be pending")

        assertEquals(
            PlatformNotificationSessionRoute(firstRequestId, "session-1", "persona-1"),
            state.consume(firstRequestId, "persona-1"),
        )
        assertTrue(state.offer(destination))
        val secondRequestId = state.pending.value?.requestId ?: throw AssertionError("new click should be pending")
        assertTrue(secondRequestId != firstRequestId)
        assertNull(state.consume(firstRequestId, "persona-1"))
        assertEquals(secondRequestId, state.pending.value?.requestId)
    }

    @Test
    fun unresolvedOrUnsafeOwnerDiscardsOnlyItsMatchingTarget() {
        val state = PlatformNotificationRouteState()
        state.offer(PlatformNotificationDestination("session-1"))
        val requestId = state.pending.value?.requestId ?: throw AssertionError("route should be pending")

        assertNull(state.consume(requestId, null))
        assertNull(state.pending.value)

        state.offer(PlatformNotificationDestination("session-2"))
        val nextRequestId = state.pending.value?.requestId ?: throw AssertionError("route should be pending")
        assertNull(state.consume(nextRequestId, "  "))
        assertNull(state.pending.value)
    }

    @Test
    fun restoredTargetKeepsItsRequestIdAndCanOnlyBeConsumedOnce() {
        val original = PlatformNotificationRouteState()
        original.offer(PlatformNotificationDestination("session-1"))
        val request = original.pending.value ?: throw AssertionError("route should be pending")
        val recreated = PlatformNotificationRouteState()

        assertTrue(recreated.restore(request.requestId, request.destination))
        assertEquals(request, recreated.pending.value)
        assertFalse(recreated.restore(request.requestId, request.destination))
        assertEquals(
            PlatformNotificationSessionRoute(request.requestId, "session-1", "persona-1"),
            recreated.consume(request.requestId, "persona-1"),
        )
        assertNull(recreated.pending.value)
        assertFalse(recreated.restore(request.requestId, request.destination))
    }

    @Test
    fun savedConsumedRequestIdCannotBeRestoredIntoRecreatedActivityState() {
        val original = PlatformNotificationRouteState()
        original.offer(PlatformNotificationDestination("session-1"))
        val request = original.pending.value ?: throw AssertionError("route should be pending")
        original.consume(request.requestId, "persona-1")

        val recreated = PlatformNotificationRouteState()
        recreated.restoreConsumed(original.consumedRequestIds())

        assertFalse(recreated.restore(request.requestId, request.destination))
        assertNull(recreated.pending.value)
    }

    @Test
    fun restoreRejectsMalformedRequestIdsAndUnsafeSessionIds() {
        val state = PlatformNotificationRouteState()

        assertFalse(state.restore("not-a-uuid", PlatformNotificationDestination("session-1")))
        assertFalse(state.restore("2a9c8e6a-3d40-4da2-b801-c0ae48d99bd0", PlatformNotificationDestination("\n")))
        assertNull(state.pending.value)
    }
}
