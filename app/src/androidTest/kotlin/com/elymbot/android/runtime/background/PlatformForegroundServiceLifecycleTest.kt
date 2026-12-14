package com.elymbot.android.runtime.background

import android.app.ActivityManager
import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlatformForegroundServiceLifecycleTest {
    @Test
    fun firstLaunchWithoutPersonaSettlesToStoppedWithoutStartingForegroundService() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = targetContext()
            val application = context.applicationContext as ElymBotApplication
            val observation = runBlocking {
                withTimeout(15_000L) {
                    application.observePlatformRuntime().first { snapshot ->
                        snapshot.restorationComplete &&
                            snapshot.foregroundRuntimeRequirement() == ForegroundRuntimeRequirement.NOT_REQUIRED
                    }
                }
            }
            val personas = runBlocking { application.uiService.personas.first() }
            val mainSession = runBlocking { application.uiService.mainSession.first() }

            assertTrue("a clean first launch should not seed a persona", personas.isEmpty())
            assertNull("a clean first launch should not create a main session", mainSession)
            assertTrue(observation.restorationComplete)
            assertTrue(
                "the real Application projection should settle to a stopped service",
                awaitCondition {
                    platformForegroundRuntimeState.current() == ForegroundRuntimeRequirement.NOT_REQUIRED &&
                        platformForegroundRuntimeState.observation().service == ForegroundServiceObservation.STOPPED
                },
            )
            assertEquals(
                ForegroundRuntimeRequirement.NOT_REQUIRED,
                platformForegroundRuntimeState.current(),
            )
            assertEquals(
                ForegroundServiceObservation.STOPPED,
                platformForegroundRuntimeState.observation().service,
            )
            assertFalse("the real Application should not start a foreground service without platforms", isServiceRunning(context))
        }
    }

    @Test
    fun servicePromotesBeforeStoppingWhenRequirementExpiresBeforeOnStartDecision() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val context = targetContext()
            val state = platformForegroundRuntimeState
            val baseline = awaitProjectedRequirement(context)
            assumeFalse("A real platform runtime is already active", baseline == ForegroundRuntimeRequirement.REQUIRED)
            assumeFalse("A foreground runtime service is already running", isServiceRunning(context))

            var requestId: Long? = null
            try {
                scenario.onActivity { activity ->
                    state.publish(ForegroundRuntimeRequirement.REQUIRED)
                    requestId = state.beginStartRequest()
                    assertNotNull("synthetic REQUIRED state should issue a request", requestId)

                    ContextCompat.startForegroundService(
                        activity,
                        serviceIntent(activity, requestId ?: throw AssertionError("missing synthetic request")),
                    )
                    state.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
                }

                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertTrue(
                    "the stale Service must stop after promoting against the latest requirement",
                    awaitCondition { !isServiceRunning(context) },
                )
                Thread.sleep(6_000L)
                assertFalse(
                    "the Service must not miss the Android foreground-promotion deadline",
                    isServiceRunning(context),
                )

                state.publish(ForegroundRuntimeRequirement.REQUIRED)
                val retryRequest = state.beginStartRequest()
                assertNotNull("the stopped Service instance must not remain active", retryRequest)
                retryRequest?.let(state::cancelUnsentStartRequest)
            } finally {
                cleanup(context, state, baseline, listOfNotNull(requestId))
            }
        }
    }

    @Test
    fun secondStartStopsSamePromotedServiceInstanceAndAllowsRetry() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = targetContext()
            val state = platformForegroundRuntimeState
            val baseline = awaitProjectedRequirement(context)
            assumeFalse("A real platform runtime is already active", baseline == ForegroundRuntimeRequirement.REQUIRED)
            assumeFalse("A foreground runtime service is already running", isServiceRunning(context))

            var request1: Long? = null
            var request2: Long? = null
            try {
                synchronized(state) {
                    state.publish(ForegroundRuntimeRequirement.REQUIRED)
                    val firstRequest = state.beginStartRequest()
                        ?: throw AssertionError("first synthetic REQUIRED start should be issued")
                    request1 = firstRequest
                    assertTrue("first pending start should expire before retry", state.expirePendingStartRequest(firstRequest))
                    state.allowStartRetry()
                    request2 = state.beginStartRequest()
                        ?: throw AssertionError("second synthetic start should be pending")
                }

                startService(context, request1 ?: throw AssertionError("missing first request"))
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertTrue(
                    "request 1 must promote the real Service instance while request 2 remains pending",
                    awaitCondition { isServiceRunning(context, requireForeground = true) },
                )

                state.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
                assertFalse(
                    "the controller must defer stop while request 2 is pending",
                    state.stopServiceIfNotRequired { context.stopService(serviceIntent(context)) },
                )

                startService(context, request2 ?: throw AssertionError("missing second request"))
                InstrumentationRegistry.getInstrumentation().waitForIdleSync()
                assertTrue(
                    "request 2 must promote, stop the same Service instance, and finish destruction",
                    awaitCondition { !isServiceRunning(context) },
                )

                state.publish(ForegroundRuntimeRequirement.REQUIRED)
                val retryRequest = state.beginStartRequest()
                assertNotNull("destroying the instance must clear its earlier active state", retryRequest)
                retryRequest?.let(state::cancelUnsentStartRequest)
            } finally {
                cleanup(context, state, baseline, listOfNotNull(request1, request2))
            }
        }
    }

    @Test
    fun persistedWakeLockPreferenceChangesTheActiveServiceLockAndStopReleasesIt() {
        ActivityScenario.launch(MainActivity::class.java).use {
            val context = targetContext()
            val state = platformForegroundRuntimeState
            val preferences = SharedPreferencesPlatformWakeLockPreferenceStore(context)
            val originalWakeLockPreference = preferences.isEnabled()
            val baseline = awaitProjectedRequirement(context)
            assumeFalse("A real platform runtime is already active", baseline == ForegroundRuntimeRequirement.REQUIRED)
            assumeFalse("A foreground runtime service is already running", isServiceRunning(context))

            var requestId: Long? = null
            try {
                assertTrue("the private wake-lock preference should persist its disabled value", runBlocking {
                    preferences.setEnabled(false)
                })
                assertFalse(SharedPreferencesPlatformWakeLockPreferenceStore(context).isEnabled())

                state.publish(ForegroundRuntimeRequirement.REQUIRED)
                requestId = state.beginStartRequest()
                assertNotNull("synthetic REQUIRED state should issue a request", requestId)
                startService(context, requestId ?: throw AssertionError("missing request"))
                assertTrue(
                    "the service should promote even with the app wake-lock preference disabled",
                    awaitCondition { isServiceRunning(context, requireForeground = true) },
                )
                assertTrue(
                    "a disabled preference should leave the running service without the partial wake lock",
                    awaitCondition { state.observation().wakeLock == ForegroundWakeLockObservation.NOT_HELD },
                )

                assertTrue("the private wake-lock preference should persist its enabled value", runBlocking {
                    preferences.setEnabled(true)
                })
                assertTrue(
                    "enabling the preference should acquire the active service lock",
                    awaitCondition { state.observation().wakeLock == ForegroundWakeLockObservation.HELD },
                )

                assertTrue("the private wake-lock preference should persist its disabled value", runBlocking {
                    preferences.setEnabled(false)
                })
                assertTrue(
                    "disabling the preference should release the active service lock",
                    awaitCondition { state.observation().wakeLock == ForegroundWakeLockObservation.NOT_HELD },
                )
            } finally {
                cleanup(context, state, baseline, listOfNotNull(requestId))
                runBlocking { preferences.setEnabled(originalWakeLockPreference) }
            }
        }
    }

    private fun awaitProjectedRequirement(context: Context): ForegroundRuntimeRequirement {
        val application = context.applicationContext as ElymBotApplication
        val projected = runBlocking {
            withTimeout(15_000L) {
                application.observePlatformRuntime()
                    .first { observation -> observation.restorationComplete }
                    .foregroundRuntimeRequirement()
            }
        }
        assertTrue(
            "Application foreground projection should settle before synthetic state is published",
            awaitCondition { platformForegroundRuntimeState.current() == projected },
        )
        Thread.sleep(200L)
        return projected
    }

    private fun startService(context: Context, requestId: Long) {
        ContextCompat.startForegroundService(context, serviceIntent(context, requestId))
    }

    private fun serviceIntent(context: Context, requestId: Long? = null) =
        Intent(context, PlatformForegroundService::class.java)
            .setAction(PlatformForegroundService.ACTION_START)
            .apply {
                if (requestId != null) putExtra(PlatformForegroundService.EXTRA_START_REQUEST_ID, requestId)
            }

    @Suppress("DEPRECATION")
    private fun isServiceRunning(context: Context, requireForeground: Boolean = false): Boolean {
        val manager = context.getSystemService(ActivityManager::class.java) ?: return false
        return manager.getRunningServices(100).any { running ->
            running.service.className == PlatformForegroundService::class.java.name &&
                (!requireForeground || running.foreground)
        }
    }

    private fun awaitCondition(timeoutMillis: Long = 10_000L, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            Thread.sleep(25L)
        }
        return condition()
    }

    private fun cleanup(
        context: Context,
        state: PlatformForegroundRuntimeState,
        baseline: ForegroundRuntimeRequirement,
        requestIds: List<Long>,
    ) {
        synchronized(state) {
            requestIds.forEach(state::cancelUnsentStartRequest)
            state.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
            state.stopServiceIfNotRequired { context.stopService(serviceIntent(context)) }
        }
        context.stopService(serviceIntent(context))
        awaitCondition { !isServiceRunning(context) }
        state.publish(baseline)
    }

    private fun targetContext(): Context = InstrumentationRegistry.getInstrumentation().targetContext
}
