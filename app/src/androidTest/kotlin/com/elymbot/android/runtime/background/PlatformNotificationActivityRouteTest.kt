package com.elymbot.android.runtime.background

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.elymbot.android.AndroidTestAppFixtureRule
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

@RunWith(AndroidJUnit4::class)
class PlatformNotificationActivityRouteTest {
    private val fixtureRule = AndroidTestAppFixtureRule()
    private val composeRule = createEmptyComposeRule()

    @get:Rule
    val rule: TestRule = RuleChain.outerRule(fixtureRule).around(composeRule)

    @Test
    fun coldStartFromLegalNotificationIntentConsumesRealRoomSessionRoute() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sessionTitle = syntheticSessionTitle("cold")
        val sessionId = createTestSession(context, sessionTitle)
        val intent = notificationIntent(context, sessionId)

        val activity = launchResumedActivity(intent)
        try {
            awaitRouteConsumption(activity)
            awaitChatSessionDisplayed(sessionTitle)
            onMain {
                assertNull(activity.platformNotificationRouteState.pending.value)
                assertEquals(1, activity.platformNotificationRouteState.consumedRequestIds().size)
                assertNull(activity.intent.action)
                assertNull(activity.intent.data)
            }
        } finally {
            finishAndAwaitDestroyed(activity)
        }
    }

    @Test
    fun warmNotificationPendingIntentReachesExistingActivityThroughOnNewIntent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sessionTitle = syntheticSessionTitle("warm")
        val sessionId = createTestSession(context, sessionTitle)
        val activity = launchResumedActivity(Intent(context, MainActivity::class.java))
        try {
            onMain {
                assertNull(activity.platformNotificationRouteState.pending.value)
                assertEquals(Stage.RESUMED, lifecycleMonitor().getLifecycleStageOf(activity))
            }

            notificationPendingIntent(context, sessionId).send()
            awaitRouteConsumption(activity)
            awaitChatSessionDisplayed(sessionTitle)

            onMain {
                assertEquals(Stage.RESUMED, lifecycleMonitor().getLifecycleStageOf(activity))
                assertEquals(1, activity.platformNotificationRouteState.consumedRequestIds().size)
                assertNull(activity.intent.action)
                assertNull(activity.intent.data)
            }
        } finally {
            finishAndAwaitDestroyed(activity)
        }
    }

    @Test
    fun malformedNotificationIntentDoesNotCreateOrConsumeANavigationRoute() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sessionId = createTestSession(context, syntheticSessionTitle("malformed"))
        val invalidIntent = notificationIntent(context, sessionId).apply {
            data = Uri.parse("elymbot://open-session/${sessionId}-different")
        }

        val activity = launchResumedActivity(invalidIntent)
        try {
            onMain {
                assertNull(activity.platformNotificationRouteState.pending.value)
                assertTrue(activity.platformNotificationRouteState.consumedRequestIds().isEmpty())
                assertEquals(PLATFORM_MESSAGE_NOTIFICATION_OPEN_SESSION_ACTION, activity.intent.action)
                assertEquals(invalidIntent.data, activity.intent.data)
            }
        } finally {
            finishAndAwaitDestroyed(activity)
        }
    }

    private fun createTestSession(context: Context, title: String): String {
        val app = context.applicationContext as ElymBotApplication
        val sessionId = runBlocking { app.uiService.newSession(fixtureRule.fixture.personaId) }
        assertEquals(fixtureRule.fixture.personaId, runBlocking { app.uiService.resolveSessionOwner(sessionId) })
        runBlocking { app.uiService.renameSession(sessionId, title) }
        return sessionId
    }

    private fun syntheticSessionTitle(prefix: String): String = "notification-route-$prefix-${java.util.UUID.randomUUID()}"

    private fun awaitChatSessionDisplayed(sessionTitle: String) {
        composeRule.waitUntil(timeoutMillis = ROUTE_CONSUMPTION_TIMEOUT_MILLIS) {
            composeRule.onAllNodesWithText(sessionTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onNodeWithText(sessionTitle).assertIsDisplayed()
    }

    private fun notificationPendingIntent(context: Context, sessionId: String): PendingIntent =
        PendingIntent.getActivity(
            context,
            sessionId.hashCode(),
            notificationIntent(context, sessionId),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

    private fun notificationIntent(context: Context, sessionId: String): Intent {
        val navigation = requireNotNull(platformMessageNotificationNavigationSpec(sessionId))
        return Intent(context, MainActivity::class.java).apply {
            action = navigation.action
            data = Uri.parse(navigation.dataUri)
            flags = Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra(EXTRA_PLATFORM_NOTIFICATION_SESSION_ID, navigation.sessionId)
        }
    }

    private fun launchResumedActivity(intent: Intent): MainActivity {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = lifecycleMonitor()
        val resumed = CountDownLatch(1)
        val resumedActivity = AtomicReference<MainActivity?>()
        val callback = ActivityLifecycleCallback { candidate, stage ->
            if (candidate is MainActivity && stage == Stage.RESUMED) {
                resumedActivity.set(candidate)
                resumed.countDown()
            }
        }
        monitor.addLifecycleCallback(callback)
        try {
            val startedActivity = instrumentation.startActivitySync(
                Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            assertTrue(
                "MainActivity did not reach RESUMED",
                resumed.await(ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            assertSame(startedActivity, resumedActivity.get())
            onMain { assertEquals(Stage.RESUMED, monitor.getLifecycleStageOf(startedActivity)) }
            return startedActivity
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
    }

    private fun awaitRouteConsumption(activity: MainActivity) {
        composeRule.waitUntil(timeoutMillis = ROUTE_CONSUMPTION_TIMEOUT_MILLIS) {
            var consumed = false
            onMain {
                consumed = activity.platformNotificationRouteState.pending.value == null &&
                    activity.platformNotificationRouteState.consumedRequestIds().isNotEmpty() &&
                    activity.intent.action == null && activity.intent.data == null
            }
            consumed
        }
    }

    private fun finishAndAwaitDestroyed(activity: MainActivity) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = lifecycleMonitor()
        val destroyed = CountDownLatch(1)
        val callback = ActivityLifecycleCallback { candidate, stage ->
            if (candidate === activity && stage == Stage.DESTROYED) destroyed.countDown()
        }
        monitor.addLifecycleCallback(callback)
        try {
            instrumentation.runOnMainSync { activity.finish() }
            assertTrue("MainActivity did not reach DESTROYED", destroyed.await(ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
    }

    private fun onMain(action: () -> Unit) {
        InstrumentationRegistry.getInstrumentation().runOnMainSync(action)
    }

    private fun lifecycleMonitor() = ActivityLifecycleMonitorRegistry.getInstance()

    private companion object {
        const val ROUTE_CONSUMPTION_TIMEOUT_MILLIS = 10_000L
        const val ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS = 10L
    }
}
