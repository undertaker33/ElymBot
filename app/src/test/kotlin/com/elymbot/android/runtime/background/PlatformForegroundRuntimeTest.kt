package com.elymbot.android.runtime.background

import com.elymbot.android.ui.PlatformAvailability
import com.elymbot.android.ui.PlatformConnectionState
import com.elymbot.android.ui.PlatformConnectionsState
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class PlatformForegroundRuntimeTest {
    @Test
    fun foregroundRequirementTracksActualRuntimeAndHoldsDuringStop() {
        val activePhases = listOf(
            PlatformRuntimePhase.PREPARING,
            PlatformRuntimePhase.STARTING,
            PlatformRuntimePhase.WAITING_FOR_LOGIN,
            PlatformRuntimePhase.CONNECTING,
            PlatformRuntimePhase.CONNECTED,
            PlatformRuntimePhase.STOPPING,
        )

        activePhases.forEach { phase ->
            assertEquals(ForegroundRuntimeRequirement.REQUIRED, state(phase).foregroundRuntimeRequirement())
        }
        assertEquals(
            ForegroundRuntimeRequirement.NOT_REQUIRED,
            state(PlatformRuntimePhase.STOPPED).foregroundRuntimeRequirement(),
        )
        assertEquals(
            ForegroundRuntimeRequirement.NOT_REQUIRED,
            state(PlatformRuntimePhase.FAILED).foregroundRuntimeRequirement(),
        )
    }

    @Test
    fun foregroundRequirementDoesNotStopBeforeRuntimeRestorationCompletes() {
        val state = state(PlatformRuntimePhase.STOPPED).copy(restorationComplete = false)

        assertEquals(ForegroundRuntimeRequirement.UNKNOWN, state.foregroundRuntimeRequirement())
        assertEquals(
            ForegroundRuntimeRequirement.UNKNOWN,
            state(PlatformRuntimePhase.CONNECTED).copy(authorized = false).foregroundRuntimeRequirement(),
        )
    }

    @Test
    fun processObservationResolvesNoPlatformsAfterRestorationWithoutUiAuthorization() {
        assertEquals(
            ForegroundRuntimeRequirement.UNKNOWN,
            PlatformRuntimeObservationSnapshot(restorationComplete = false).foregroundRuntimeRequirement(),
        )
        assertEquals(
            ForegroundRuntimeRequirement.NOT_REQUIRED,
            PlatformRuntimeObservationSnapshot(restorationComplete = true).foregroundRuntimeRequirement(),
        )
    }

    @Test
    fun processObservationRequiresTheServiceForRealActivePhasesAndKeepsUnknownUnavailable() {
        assertEquals(
            ForegroundRuntimeRequirement.REQUIRED,
            PlatformRuntimeObservationSnapshot(
                restorationComplete = true,
                connections = listOf(connection(PlatformAvailability.Active, PlatformRuntimePhase.CONNECTED)),
            ).foregroundRuntimeRequirement(),
        )
        assertEquals(
            ForegroundRuntimeRequirement.UNKNOWN,
            PlatformRuntimeObservationSnapshot(
                restorationComplete = true,
                connections = listOf(
                    PlatformConnectionState(
                        pluginId = "example-platform",
                        enabled = true,
                        availability = PlatformAvailability.Unavailable,
                    ),
                ),
            ).foregroundRuntimeRequirement(),
        )
        assertEquals(
            ForegroundRuntimeRequirement.REQUIRED,
            PlatformRuntimeObservationSnapshot(
                restorationComplete = true,
                connections = listOf(
                    connection(PlatformAvailability.Active, PlatformRuntimePhase.CONNECTED),
                    PlatformConnectionState(
                        pluginId = "unavailable-platform",
                        enabled = true,
                        availability = PlatformAvailability.Unavailable,
                    ),
                ),
            ).foregroundRuntimeRequirement(),
        )
    }

    @Test
    fun queuedActivityRetryUsesTheNewestStoppedStateAndCannotRestartService() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val runtimeState = PlatformForegroundRuntimeState()
        val firstStartEntered = CountDownLatch(1)
        val releaseFirstStart = CountDownLatch(1)
        val stoppedApplied = CountDownLatch(1)
        val firstAction = AtomicBoolean(true)
        val applied = CopyOnWriteArrayList<ForegroundRuntimeRequirement>()
        val queue = LatestForegroundRequirementQueue(scope, runtimeState) { requirement ->
            if (firstAction.compareAndSet(true, false)) {
                firstStartEntered.countDown()
                releaseFirstStart.await()
            }
            if (runtimeState.current() == requirement) {
                applied += requirement
                if (requirement == ForegroundRuntimeRequirement.NOT_REQUIRED) stoppedApplied.countDown()
            }
        }

        try {
            queue.update(ForegroundRuntimeRequirement.REQUIRED)
            assertTrue(firstStartEntered.await(2, TimeUnit.SECONDS))

            queue.update(ForegroundRuntimeRequirement.NOT_REQUIRED)
            queue.retryLatest()
            assertFalse(runtimeState.shouldRunService())
            releaseFirstStart.countDown()

            assertTrue(stoppedApplied.await(2, TimeUnit.SECONDS))
            assertEquals(ForegroundRuntimeRequirement.NOT_REQUIRED, queue.current())
            assertEquals(listOf(ForegroundRuntimeRequirement.NOT_REQUIRED), applied.toList())
        } finally {
            releaseFirstStart.countDown()
            scope.cancel()
        }
    }

    @Test
    fun requiredThenStoppedBeforeOnStartStillPromotesBeforeSelfStopping() {
        val runtimeState = PlatformForegroundRuntimeState()
        val serviceInstanceId = runtimeState.allocateServiceInstanceId()
        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val requestId = runtimeState.beginStartRequest() ?: throw AssertionError("start request was not issued")
        runtimeState.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
        val events = mutableListOf<String>()

        assertFalse(runtimeState.stopServiceIfNotRequired { events += "controller-stop" })

        promoteForegroundBeforeStateDecision(
            promote = { events += "promote" },
            decide = {
                runtimeState.servicePromoted(
                    serviceInstanceId = serviceInstanceId,
                    requestId = requestId,
                    keepService = { events += "wake-lock" },
                    stopStaleService = {
                        events += "self-stop"
                        true
                    },
                )
            },
        )

        assertEquals(listOf("promote", "self-stop"), events)
        assertFalse(runtimeState.stopServiceIfNotRequired { events += "controller-stop" })
    }

    @Test
    fun aStaleStopCannotStopWhenTheLatestStateHasReturnedToRequired() {
        val runtimeState = PlatformForegroundRuntimeState()
        val serviceInstanceId = runtimeState.allocateServiceInstanceId()
        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val requestId = runtimeState.beginStartRequest() ?: throw AssertionError("start request was not issued")
        runtimeState.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val events = mutableListOf<String>()

        promoteForegroundBeforeStateDecision(
            promote = { events += "promote" },
            decide = {
                runtimeState.servicePromoted(
                    serviceInstanceId = serviceInstanceId,
                    requestId = requestId,
                    keepService = { events += "wake-lock" },
                    stopStaleService = {
                        events += "self-stop"
                        true
                    },
                )
            },
        )

        assertEquals(listOf("promote", "wake-lock"), events)
        assertFalse(runtimeState.stopServiceIfNotRequired { events += "controller-stop" })
        assertEquals(ForegroundRuntimeRequirement.REQUIRED, runtimeState.current())
        assertEquals(null, runtimeState.beginStartRequest())
    }

    @Test
    fun latestStartRequestStoppingSameServiceClearsTheEarlierActiveRequestInstance() {
        val runtimeState = PlatformForegroundRuntimeState()
        val serviceInstanceId = runtimeState.allocateServiceInstanceId()
        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val request1 = runtimeState.beginStartRequest() ?: throw AssertionError("request 1 was not issued")

        assertTrue(runtimeState.expirePendingStartRequest(request1))
        runtimeState.allowStartRetry()
        val request2 = runtimeState.beginStartRequest() ?: throw AssertionError("request 2 was not issued")
        assertTrue(request2 > request1)

        assertTrue(
            runtimeState.servicePromoted(
                serviceInstanceId = serviceInstanceId,
                requestId = request1,
                keepService = {},
                stopStaleService = { throw AssertionError("required request should keep the service") },
            ),
        )
        runtimeState.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)

        assertFalse(
            runtimeState.servicePromoted(
                serviceInstanceId = serviceInstanceId,
                requestId = request2,
                keepService = { throw AssertionError("stopped request should not acquire a wake lock") },
                stopStaleService = { true },
            ),
        )
        runtimeState.serviceDestroyed(serviceInstanceId)

        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val request3 = runtimeState.beginStartRequest()
            ?: throw AssertionError("new REQUIRED state must be restartable after the instance stops")
        val nextServiceInstanceId = runtimeState.allocateServiceInstanceId()
        assertTrue(
            runtimeState.servicePromoted(
                serviceInstanceId = nextServiceInstanceId,
                requestId = request3,
                keepService = {},
                stopStaleService = { throw AssertionError("required request should keep the new instance") },
            ),
        )

        runtimeState.serviceDestroyed(serviceInstanceId)
        assertEquals("destroying the older instance must retain the new active instance", null, runtimeState.beginStartRequest())

        runtimeState.serviceDestroyed(nextServiceInstanceId)
        val request4 = runtimeState.beginStartRequest()
            ?: throw AssertionError("destroying the active instance must allow a later start")
        runtimeState.cancelUnsentStartRequest(request4)
    }

    @Test
    fun runtimeObservationTracksForegroundPromotionWakeLockAndStop() {
        val runtimeState = PlatformForegroundRuntimeState()

        assertEquals(ForegroundServiceObservation.UNKNOWN, runtimeState.observation().service)
        assertEquals(ForegroundWakeLockObservation.NOT_HELD, runtimeState.observation().wakeLock)

        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val requestId = runtimeState.beginStartRequest() ?: throw AssertionError("start request was not issued")
        assertEquals(ForegroundServiceObservation.STARTING, runtimeState.observation().service)

        val instanceId = runtimeState.allocateServiceInstanceId()
        assertTrue(
            runtimeState.servicePromoted(
                serviceInstanceId = instanceId,
                requestId = requestId,
                keepService = { runtimeState.serviceWakeLockChanged(instanceId, isHeld = true) },
                stopStaleService = { throw AssertionError("required request should keep the service") },
            ),
        )
        assertEquals(ForegroundServiceObservation.RUNNING, runtimeState.observation().service)
        assertEquals(ForegroundWakeLockObservation.HELD, runtimeState.observation().wakeLock)

        runtimeState.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
        assertTrue(runtimeState.stopServiceIfNotRequired { })
        assertEquals(ForegroundServiceObservation.STOPPING, runtimeState.observation().service)
        runtimeState.serviceWakeLockChanged(instanceId, isHeld = false)
        runtimeState.serviceDestroyed(instanceId)
        assertEquals(ForegroundServiceObservation.STOPPED, runtimeState.observation().service)
        assertEquals(ForegroundWakeLockObservation.NOT_HELD, runtimeState.observation().wakeLock)
    }

    @Test
    fun wakeLockObservationCanRemainUnknownWhenPlatformReadFails() {
        val runtimeState = PlatformForegroundRuntimeState()
        val instanceId = runtimeState.allocateServiceInstanceId()

        runtimeState.serviceWakeLockChanged(instanceId, isHeld = null)

        assertEquals(ForegroundWakeLockObservation.UNKNOWN, runtimeState.observation().wakeLock)
        runtimeState.serviceDestroyed(instanceId)
        assertEquals(ForegroundWakeLockObservation.UNKNOWN, runtimeState.observation().wakeLock)
    }

    @Test
    fun wakeLockPreferenceDefaultsToCurrentBehaviorAndOnlyAcquiresForActiveService() {
        assertTrue(DEFAULT_PLATFORM_WAKE_LOCK_ENABLED)
        assertTrue(shouldHoldForegroundWakeLock(serviceIsActive = true, preferenceEnabled = true))
        assertFalse(shouldHoldForegroundWakeLock(serviceIsActive = true, preferenceEnabled = false))
        assertFalse(shouldHoldForegroundWakeLock(serviceIsActive = false, preferenceEnabled = true))
        assertFalse(shouldHoldForegroundWakeLock(serviceIsActive = false, preferenceEnabled = false))
    }

    @Test
    fun anUnpromotedRequestExpiresWithoutStoppingAndCanRetryAfterActivityResume() {
        val runtimeState = PlatformForegroundRuntimeState()
        runtimeState.publish(ForegroundRuntimeRequirement.REQUIRED)
        val requestId = runtimeState.beginStartRequest() ?: throw AssertionError("start request was not issued")

        assertTrue(runtimeState.expirePendingStartRequest(requestId))
        assertFalse(runtimeState.stopServiceIfNotRequired { throw AssertionError("no service was promoted") })
        assertEquals(null, runtimeState.beginStartRequest())

        runtimeState.allowStartRetry()
        assertTrue(runtimeState.beginStartRequest() != null)
    }

    private fun state(phase: PlatformRuntimePhase) = PlatformConnectionsState(
        authorized = true,
        restorationComplete = true,
        connections = listOf(
            PlatformConnectionState(
                pluginId = "example-platform",
                enabled = true,
                availability = PlatformAvailability.Active,
                runtime = PlatformRuntimeState(phase),
            ),
        ),
    )

    private fun connection(availability: PlatformAvailability, phase: PlatformRuntimePhase) =
        PlatformConnectionState(
            pluginId = "example-platform",
            enabled = true,
            availability = availability,
            runtime = PlatformRuntimeState(phase),
        )
}
