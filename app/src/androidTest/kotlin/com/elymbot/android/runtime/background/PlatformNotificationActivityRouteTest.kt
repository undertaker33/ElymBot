package com.elymbot.android.runtime.background

import android.app.PendingIntent
import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat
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
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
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
import org.junit.Assume.assumeTrue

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
        val posted = postNotificationForSession(context, sessionId)

        val activity = launchFromNotificationContentIntent(posted.notification.contentIntent)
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
            posted.close()
        }
    }

    @Test
    fun warmNotificationPendingIntentReachesExistingActivityThroughOnNewIntent() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val sessionTitle = syntheticSessionTitle("warm")
        val sessionId = createTestSession(context, sessionTitle)
        val posted = postNotificationForSession(context, sessionId)
        val activity = launchResumedActivity(Intent(context, MainActivity::class.java))
        try {
            onMain {
                assertNull(activity.platformNotificationRouteState.pending.value)
                assertEquals(Stage.RESUMED, lifecycleMonitor().getLifecycleStageOf(activity))
            }

            requireNotNull(posted.notification.contentIntent).send()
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
            posted.close()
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
        return startAndAwaitResumedActivity {
            InstrumentationRegistry.getInstrumentation().startActivitySync(
                Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            )
        }
    }

    private fun launchFromNotificationContentIntent(contentIntent: PendingIntent?): MainActivity {
        val realContentIntent = requireNotNull(contentIntent) {
            "A notification posted by the production host must expose contentIntent"
        }
        return startAndAwaitResumedActivity { realContentIntent.send() }
    }

    private fun startAndAwaitResumedActivity(start: () -> Unit): MainActivity {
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
            start()
            assertTrue(
                "MainActivity did not reach RESUMED",
                resumed.await(ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
            val startedActivity = requireNotNull(resumedActivity.get())
            assertSame(startedActivity, resumedActivity.get())
            onMain { assertEquals(Stage.RESUMED, monitor.getLifecycleStageOf(startedActivity)) }
            return startedActivity
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
    }

    private fun postNotificationForSession(context: Context, sessionId: String): PostedNotification {
        assumeTrue("Android notification channels require API 26 or newer", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        assumeTrue("Active notification inspection requires API 23 or newer", Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
        val manager = context.getSystemService(NotificationManager::class.java)
        assumeTrue("Android NotificationManager is unavailable", manager != null)
        val notificationManager = requireNotNull(manager)
        assumeTrue("App notifications must be enabled for notification-route verification", notificationManager.areNotificationsEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assumeTrue(
                "POST_NOTIFICATIONS must be granted in the isolated Android user",
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
            )
        }
        val hadChannel = notificationManager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
        assumeTrue("The production notification channel must be available", ensurePlatformMessageNotificationChannel(context) == true)
        assumeTrue(
            "The production notification channel must be enabled",
            notificationManager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
                ?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true,
        )

        val host = PlatformMessageNotificationHost(context, RouteInMemoryNotificationPreferenceStore())
        val tag = notificationTag(sessionId)
        val eventId = "route-${UUID.randomUUID()}"
        try {
            assertEquals(
                PlatformNotificationSubmissionResult.QUEUED,
                host.submit(
                    PlatformMessageNotificationEvent(
                        eventId = eventId,
                        sessionId = sessionId,
                        origin = PlatformNotificationEventOrigin.LIVE_INBOUND,
                        state = PlatformNotificationEventState.COMMITTED,
                        content = PlatformMessageNotificationContent(
                            personaName = "Route persona",
                            conversationName = "Route conversation",
                            senderName = "Route sender",
                            body = "Route notification body",
                            createdAtEpochMillis = System.currentTimeMillis(),
                        ),
                    ),
                ),
            )
            var notification: Notification? = null
            composeRule.waitUntil(timeoutMillis = ROUTE_CONSUMPTION_TIMEOUT_MILLIS) {
                notification = notificationManager.activeNotifications.firstOrNull { active ->
                    active.tag == tag && active.id == SESSION_NOTIFICATION_ID
                }?.notification
                notification?.contentIntent != null
            }
            val posted = requireNotNull(notification) { "The real system notification was not posted" }
            return PostedNotification(host, notificationManager, tag, hadChannel, posted)
        } catch (failure: Throwable) {
            host.close()
            notificationManager.cancel(tag, SESSION_NOTIFICATION_ID)
            if (!hadChannel) notificationManager.deleteNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
            throw failure
        }
    }

    private fun notificationTag(sessionId: String): String = "$NOTIFICATION_TAG_PREFIX$sessionId"

    private data class PostedNotification(
        val host: PlatformMessageNotificationHost,
        val manager: NotificationManager,
        val tag: String,
        val hadChannel: Boolean,
        val notification: Notification,
    ) : AutoCloseable {
        override fun close() {
            host.close()
            manager.cancel(tag, SESSION_NOTIFICATION_ID)
            if (!hadChannel) manager.deleteNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
        }
    }

    private class RouteInMemoryNotificationPreferenceStore : PlatformMessageNotificationPreferenceStore {
        private val handledEventKeys = mutableSetOf<String>()
        private val listeners = CopyOnWriteArrayList<(Boolean) -> Unit>()
        @Volatile private var enabled = true

        override fun areEnabled(): Boolean = enabled

        override suspend fun setEnabled(enabled: Boolean): Boolean {
            this.enabled = enabled
            listeners.forEach { listener -> listener(enabled) }
            return true
        }

        override fun hasHandledEvent(eventKey: String): Boolean = synchronized(handledEventKeys) {
            eventKey in handledEventKeys
        }

        override fun recordHandledEvents(eventKeys: Set<String>): Boolean = synchronized(handledEventKeys) {
            handledEventKeys.addAll(eventKeys)
            true
        }

        override fun addListener(listener: (Boolean) -> Unit): AutoCloseable {
            listeners += listener
            return AutoCloseable { listeners -= listener }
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
        const val SESSION_NOTIFICATION_ID = 201
        const val NOTIFICATION_TAG_PREFIX = "session:"
        const val ROUTE_CONSUMPTION_TIMEOUT_MILLIS = 10_000L
        const val ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS = 10L
    }
}
