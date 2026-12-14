package com.elymbot.android.runtime.background

import android.Manifest
import android.app.ActivityManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.util.Log
import android.os.PowerManager
import androidx.core.content.ContextCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.elymbot.android.AndroidTestAppFixtureRule
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.MainActivity
import com.elymbot.android.session.ElymBotSessionService
import com.elymbot.android.session.PlatformNotificationProducerDeviceFixture
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeFalse
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.Rule
import org.junit.runner.RunWith
import org.junit.rules.TestRule

@RunWith(AndroidJUnit4::class)
class A2BackgroundNotificationDeviceTest {
    @Test
    fun syntheticPlatformForegroundServiceSurvivesOptionalObservationThenStopsWithoutRestart() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val context = targetContext()
            val state = platformForegroundRuntimeState
            val baseline = runBlocking { awaitProjectedRequirement(context) }
            assumeFalse("A real platform runtime is already active", baseline == ForegroundRuntimeRequirement.REQUIRED)
            assumeFalse("A foreground runtime service is already running", isServiceRunning(context))

            var requestId: Long? = null
            try {
                scenario.onActivity { activity ->
                    state.publish(ForegroundRuntimeRequirement.REQUIRED)
                    requestId = state.beginStartRequest()
                    assertNotNull("synthetic active platform state should issue a start request", requestId)
                    ContextCompat.startForegroundService(
                        activity,
                        serviceIntent(activity, requestId ?: throw AssertionError("missing start request")),
                    )
                }

                assertTrue(
                    "the Android Service should be promoted while the synthetic platform is active",
                    awaitCondition { isServiceRunning(context, requireForeground = true) },
                )
                awaitOptionalObservation("a2_foreground_observe_seconds", "A2_FOREGROUND_OBSERVATION_READY")
                assertTrue(
                    "The foreground Service should remain active through the background or lock-screen observation window",
                    awaitCondition { isServiceRunning(context, requireForeground = true) },
                )

                state.publish(ForegroundRuntimeRequirement.NOT_REQUIRED)
                assertTrue(
                    "the foreground runtime controller should accept the stop after the platform becomes inactive",
                    state.stopServiceIfNotRequired { context.stopService(serviceIntent(context)) },
                )
                assertTrue(
                    "the Service should stop after the synthetic platform becomes inactive",
                    awaitCondition { !isServiceRunning(context) },
                )
                SystemClock.sleep(SERVICE_RESTART_OBSERVATION_MILLIS)
                assertFalse("the stopped Service must not restart without an active platform", isServiceRunning(context))
            } finally {
                cleanup(context, state, baseline, listOfNotNull(requestId))
            }
        }
    }

    @Test
    fun realNotificationHostPostsMergedEventsAndRespectsVisibleSession() {
        val context = targetContext()
        assumeTrue("A notification channel is required", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        assumeTrue("Android NotificationManager is unavailable", notificationManager != null)
        val manager = requireNotNull(notificationManager)
        assumeTrue("App notifications must be enabled for this device check", manager.areNotificationsEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assumeTrue(
                "POST_NOTIFICATIONS must be granted in the isolated Android user",
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
            )
        }

        val hadChannel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
        ensurePlatformMessageNotificationChannel(context)
        val channel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
        assumeTrue(
            "The platform message channel must exist and be enabled",
            channel?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true,
        )

        val store = InMemoryNotificationPreferenceStore()
        val host = PlatformMessageNotificationHost(context, store)
        val sessionA = "a2-notification-${UUID.randomUUID()}"
        val sessionB = "a2-notification-${UUID.randomUUID()}"
        val ownedTags = setOf(notificationTag(sessionA), notificationTag(sessionB))

        try {
            host.updateForegroundVisibility(
                PlatformNotificationForegroundVisibility(isAppVisible = false, visibleSessionId = null),
            )
            submit(host, sessionA, "inbound-a-1")
            submit(host, sessionA, "inbound-a-2")
            submit(host, sessionB, "inbound-b-1")

            assertEquals(2, awaitNotification(context, sessionA, expectedNumber = 2)?.number)
            assertEquals(1, awaitNotification(context, sessionB, expectedNumber = 1)?.number)

            // The window leaves both live Android notifications posted for optional manual inspection.
            awaitOptionalObservation("a2_notification_observe_seconds", "A2_NOTIFICATION_OBSERVATION_READY")

            val keyguardManager = context.getSystemService(KeyguardManager::class.java)
            assumeTrue("Keyguard state must be observable", keyguardManager != null)
            assumeFalse(
                "Unlock the device before checking suppression for the currently viewed session",
                keyguardManager!!.isKeyguardLocked,
            )
            host.updateForegroundVisibility(
                PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = sessionA),
            )
            submit(host, sessionA, "inbound-a-visible")
            assertTrue(
                "A notification for the session currently visible in the unlocked App should be removed",
                awaitCondition { activeNotification(context, sessionA) == null },
            )

            submit(host, sessionB, "inbound-b-other-session")
            submit(host, sessionB, "inbound-b-other-session-merged")
            assertEquals(
                "Viewing another session must not suppress this session's merged notification",
                3,
                awaitNotification(context, sessionB, expectedNumber = 3)?.number,
            )

            host.updateForegroundVisibility(
                PlatformNotificationForegroundVisibility(isAppVisible = false, visibleSessionId = null),
            )
            submit(
                host,
                sessionA,
                "inbound-a-after-clear",
                PlatformMessageNotificationContent(
                    personaName = "Synthetic persona",
                    conversationName = "Synthetic contact",
                    senderName = "Synthetic contact",
                    body = "New after clear",
                    createdAtEpochMillis = System.currentTimeMillis(),
                ),
            )
            val restartedSessionNotification = awaitNotification(context, sessionA, expectedNumber = 1)
            assertTrue("Cleared messages must not return in a later notification", notificationText(restartedSessionNotification).contains("New after clear"))
            assertFalse("A later notification must not revive cleared private content", notificationText(restartedSessionNotification).contains("Synthetic message"))
        } finally {
            host.close()
            ownedTags.forEach { tag -> manager.cancel(tag, SESSION_NOTIFICATION_ID) }
            if (!hadChannel && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.deleteNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
            }
        }
    }

    @Test
    fun lockedDevicePostsNotificationForVisibleSessionWhenOptedIn() {
        assumeTrue(
            "Pass -e $LOCKED_NOTIFICATION_OPT_IN_ARGUMENT true to run the lock-screen observation",
            InstrumentationRegistry.getArguments().getString(LOCKED_NOTIFICATION_OPT_IN_ARGUMENT) == "true",
        )

        val context = targetContext()
        assumeTrue("A notification channel is required", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        assumeTrue("Android NotificationManager is unavailable", notificationManager != null)
        val manager = requireNotNull(notificationManager)
        assumeTrue("App notifications must be enabled for this device check", manager.areNotificationsEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assumeTrue(
                "POST_NOTIFICATIONS must be granted in the isolated Android user",
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
            )
        }

        val keyguardManager = context.getSystemService(KeyguardManager::class.java)
        assumeTrue("Keyguard state must be observable", keyguardManager != null)
        val keyguard = requireNotNull(keyguardManager)
        val hadChannel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
        ensurePlatformMessageNotificationChannel(context)
        val channel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
        assumeTrue(
            "The platform message channel must exist and be enabled",
            channel?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true,
        )

        val store = InMemoryNotificationPreferenceStore()
        val host = PlatformMessageNotificationHost(context, store)
        val sessionA = "a2-locked-notification-${UUID.randomUUID()}"
        val ownedTag = notificationTag(sessionA)

        try {
            host.updateForegroundVisibility(
                PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = sessionA),
            )
            assertTrue(
                "Lock the device within 60 seconds; the visible session is prepared before the wait",
                awaitCondition(LOCKED_NOTIFICATION_LOCK_WAIT_MILLIS) { keyguard.isKeyguardLocked },
            )

            submit(host, sessionA, "inbound-locked-a-1")
            submit(host, sessionA, "inbound-locked-a-2")
            assertEquals(2, awaitNotification(context, sessionA, expectedNumber = 2)?.number)
            assertTrue("The device must still be locked when its notification is posted", keyguard.isKeyguardLocked)
            Log.i(OBSERVATION_LOG_TAG, LOCKED_NOTIFICATION_READY_MARKER)

            if (awaitCondition(LOCKED_NOTIFICATION_UNLOCK_WAIT_MILLIS) { !keyguard.isKeyguardLocked }) {
                Log.i(OBSERVATION_LOG_TAG, LOCKED_NOTIFICATION_UNLOCKED_MARKER)
            } else {
                Log.i(OBSERVATION_LOG_TAG, LOCKED_NOTIFICATION_TIMEOUT_MARKER)
            }
        } finally {
            host.close()
            manager.cancel(ownedTag, SESSION_NOTIFICATION_ID)
            if (!hadChannel && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.deleteNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
            }
        }
    }

    @Test
    fun screenOffNotificationKeepsPrivateMessageQueryableAfterWake() {
        assumeTrue(
            "Pass -e $LOCKED_MESSAGE_CONTENT_OPT_IN_ARGUMENT true to run the locked-display notification check",
            InstrumentationRegistry.getArguments().getString(LOCKED_MESSAGE_CONTENT_OPT_IN_ARGUMENT) == "true",
        )

        val context = targetContext()
        assumeTrue("A notification channel is required", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        assumeTrue("Android NotificationManager is unavailable", notificationManager != null)
        val manager = requireNotNull(notificationManager)
        assumeTrue("App notifications must be enabled for this device check", manager.areNotificationsEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assumeTrue(
                "POST_NOTIFICATIONS must be granted in the isolated Android user",
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
            )
        }

        val powerManager = context.getSystemService(PowerManager::class.java)
        assumeTrue("PowerManager is unavailable", powerManager != null)
        val power = requireNotNull(powerManager)
        assumeFalse("Turn the display off with adb shell input keyevent 26 before this selector", power.isInteractive)
        val keyguardManager = context.getSystemService(KeyguardManager::class.java)
        assumeTrue("Keyguard state must be observable", keyguardManager != null)
        val keyguard = requireNotNull(keyguardManager)
        assumeTrue("Lock the device before this selector", keyguard.isKeyguardLocked)

        val hadChannel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
        ensurePlatformMessageNotificationChannel(context)
        val channel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
        assumeTrue(
            "The platform message channel must exist and be enabled",
            channel?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true,
        )

        val store = InMemoryNotificationPreferenceStore()
        val host = PlatformMessageNotificationHost(context, store)
        val token = UUID.randomUUID().toString()
        val sessionId = "a2-locked-content-$token"
        val body = "Private body $token"
        val contactName = "Private contact $token"
        val personaName = "Private persona $token"
        val eventId = "private-event-$token"
        val ownedTag = notificationTag(sessionId)
        val wasInteractive = power.isInteractive

        try {
            host.updateForegroundVisibility(
                PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = sessionId),
            )
            assertFalse("The display must remain non-interactive while the message is posted", power.isInteractive)
            submit(
                host = host,
                sessionId = sessionId,
                eventId = eventId,
                content = PlatformMessageNotificationContent(
                    personaName = personaName,
                    conversationName = contactName,
                    senderName = contactName,
                    body = body,
                    createdAtEpochMillis = 0L,
                ),
            )

            val lockedNotification = awaitNotification(context, sessionId, expectedNumber = 1)
                ?: throw AssertionError("The synthetic notification was not posted")
            assertFalse("Posting the notification must not wake the display", power.isInteractive)
            assertTrue("The notification should be visible only after device authentication", keyguard.isKeyguardLocked)
            assertEquals(Notification.VISIBILITY_PRIVATE, lockedNotification.visibility)
            val privateContent = notificationText(lockedNotification)
            assertTrue("The private notification should contain the real message preview", privateContent.contains(body))
            assertTrue("The private notification should identify its contact", privateContent.contains(contactName))
            assertTrue("The private notification should identify its persona", privateContent.contains(personaName))

            val publicVersion = lockedNotification.publicVersion
                ?: throw AssertionError("A sanitized public notification version is required")
            val publicContent = notificationText(publicVersion)
            assertFalse("The public version must not expose the message body", publicContent.contains(body))
            assertFalse("The public version must not expose the contact name", publicContent.contains(contactName))
            assertFalse("The public version must not expose the persona name", publicContent.contains(personaName))
            assertFalse("The public version must not expose the event identity", publicContent.contains(eventId))

            sendKeyEvent(KEYCODE_WAKEUP)
            assertTrue("The device should wake to the still locked screen", awaitCondition { power.isInteractive })
            assertTrue("Waking must not unlock the device", keyguard.isKeyguardLocked)
            val awakeNotification = activeNotification(context, sessionId)
                ?: throw AssertionError("The notification should remain queryable after waking")
            assertTrue("The real message should remain available to the authenticated notification view", notificationText(awakeNotification).contains(body))
            assertFalse("The public version must remain redacted after waking", notificationText(awakeNotification.publicVersion).contains(body))
        } finally {
            host.close()
            manager.cancel(ownedTag, SESSION_NOTIFICATION_ID)
            if (!hadChannel && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.deleteNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
            }
            if (!wasInteractive && power.isInteractive) {
                sendKeyEvent(KEYCODE_SLEEP)
                awaitCondition { !power.isInteractive }
            }
        }
    }

    private suspend fun awaitProjectedRequirement(context: Context): ForegroundRuntimeRequirement {
        val application = context.applicationContext as ElymBotApplication
        val session = withTimeout(15_000L) { application.uiService.mainSession.first() }
        val projected = if (session == null) {
            ForegroundRuntimeRequirement.UNKNOWN
        } else {
            val connections = withTimeout(15_000L) {
                application.uiService.platformConnections(session.id).first()
            }
            connections.foregroundRuntimeRequirement()
        }
        assertTrue(
            "Application foreground projection should settle before the synthetic state is published",
            awaitCondition { platformForegroundRuntimeState.current() == projected },
        )
        return projected
    }

    private fun submit(
        host: PlatformMessageNotificationHost,
        sessionId: String,
        eventId: String,
        content: PlatformMessageNotificationContent = PlatformMessageNotificationContent(
            personaName = "Synthetic persona",
            conversationName = "Synthetic contact",
            senderName = "Synthetic contact",
            body = "Synthetic message",
            createdAtEpochMillis = System.currentTimeMillis(),
        ),
    ) {
        assertEquals(
            PlatformNotificationSubmissionResult.QUEUED,
            host.submit(
                PlatformMessageNotificationEvent(
                    eventId = "$eventId-${UUID.randomUUID()}",
                    sessionId = sessionId,
                    origin = PlatformNotificationEventOrigin.LIVE_INBOUND,
                    state = PlatformNotificationEventState.COMMITTED,
                    content = content,
                ),
            ),
        )
    }

    private fun notificationText(notification: Notification?): String {
        if (notification == null) return ""
        return listOf(
            notification.extras.getCharSequence(Notification.EXTRA_TITLE),
            notification.extras.getCharSequence(Notification.EXTRA_TEXT),
            notification.extras.getCharSequence(Notification.EXTRA_BIG_TEXT),
        ).filterNotNull().joinToString(separator = " ")
    }

    private fun sendKeyEvent(keyCode: Int) {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation
            .executeShellCommand("input keyevent $keyCode")
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    private fun awaitNotification(
        context: Context,
        sessionId: String,
        expectedNumber: Int,
    ): Notification? {
        var notification: Notification? = null
        assertTrue(
            "Expected an Android notification with number=$expectedNumber for the synthetic session",
            awaitCondition {
                notification = activeNotification(context, sessionId)
                notification?.number == expectedNumber
            },
        )
        return notification
    }

    private fun activeNotification(context: Context, sessionId: String): Notification? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        return manager.activeNotifications.firstOrNull { active ->
            active.tag == notificationTag(sessionId) && active.id == SESSION_NOTIFICATION_ID
        }?.notification
    }

    private fun notificationTag(sessionId: String): String = "$NOTIFICATION_TAG_PREFIX$sessionId"

    private fun awaitOptionalObservation(argumentName: String, readyMarker: String) {
        val rawSeconds = InstrumentationRegistry.getArguments().getString(argumentName) ?: return
        val seconds = rawSeconds.toLongOrNull()
            ?: throw AssertionError("$argumentName must be a number of seconds")
        if (seconds !in 1L..MAX_OBSERVATION_SECONDS) {
            throw AssertionError("$argumentName must be between 1 and $MAX_OBSERVATION_SECONDS seconds")
        }
        Log.i(OBSERVATION_LOG_TAG, readyMarker)
        SystemClock.sleep(seconds * 1_000L)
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

    private fun awaitCondition(timeoutMillis: Long = CONDITION_TIMEOUT_MILLIS, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(CONDITION_POLL_INTERVAL_MILLIS)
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

    private class InMemoryNotificationPreferenceStore : PlatformMessageNotificationPreferenceStore {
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

    private companion object {
        const val SESSION_NOTIFICATION_ID = 201
        const val NOTIFICATION_TAG_PREFIX = "session:"
        const val CONDITION_TIMEOUT_MILLIS = 10_000L
        const val CONDITION_POLL_INTERVAL_MILLIS = 25L
        const val SERVICE_RESTART_OBSERVATION_MILLIS = 6_000L
        const val MAX_OBSERVATION_SECONDS = 180L
        const val OBSERVATION_LOG_TAG = "A2DeviceEvidence"
        const val LOCKED_NOTIFICATION_OPT_IN_ARGUMENT = "a2_locked_notification_opt_in"
        const val LOCKED_NOTIFICATION_LOCK_WAIT_MILLIS = 60_000L
        const val LOCKED_NOTIFICATION_UNLOCK_WAIT_MILLIS = 180_000L
        const val LOCKED_NOTIFICATION_READY_MARKER = "A2_LOCKED_NOTIFICATION_READY"
        const val LOCKED_NOTIFICATION_UNLOCKED_MARKER = "A2_LOCKED_NOTIFICATION_UNLOCKED"
        const val LOCKED_NOTIFICATION_TIMEOUT_MARKER = "A2_LOCKED_NOTIFICATION_UNLOCK_TIMEOUT"
        const val LOCKED_MESSAGE_CONTENT_OPT_IN_ARGUMENT = "a2_locked_message_content_opt_in"
        const val KEYCODE_WAKEUP = 224
        const val KEYCODE_SLEEP = 223
    }
}

@RunWith(AndroidJUnit4::class)
class A08NotificationMatrixDeviceTest {
    private val appFixtureRule = AndroidTestAppFixtureRule()

    @get:Rule
    val fixtureRule: TestRule = appFixtureRule

    @Test
    fun roomProducedEventsRespectBackgroundLockedAndForegroundSessionVisibility() = runBlocking<Unit> {
        assumeTrue(
            "Pass -e $LOCKED_NOTIFICATION_MATRIX_OPT_IN_ARGUMENT true; keep the device unlocked until the test asks to lock it",
            InstrumentationRegistry.getArguments().getString(LOCKED_NOTIFICATION_MATRIX_OPT_IN_ARGUMENT) == "true",
        )

        val context = InstrumentationRegistry.getInstrumentation().targetContext
        assumeTrue("A notification channel is required", Build.VERSION.SDK_INT >= Build.VERSION_CODES.O)
        val notificationManager = context.getSystemService(NotificationManager::class.java)
        assumeTrue("Android NotificationManager is unavailable", notificationManager != null)
        val manager = requireNotNull(notificationManager)
        assumeTrue("App notifications must be enabled for this device check", manager.areNotificationsEnabled())
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            assumeTrue(
                "POST_NOTIFICATIONS must be granted in the isolated Android user",
                ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED,
            )
        }
        val powerManager = context.getSystemService(PowerManager::class.java)
        assumeTrue("PowerManager is unavailable", powerManager != null)
        val power = requireNotNull(powerManager)
        assumeTrue("Start the selector with the display on", power.isInteractive)
        val keyguardManager = context.getSystemService(KeyguardManager::class.java)
        assumeTrue("Keyguard state must be observable", keyguardManager != null)
        val keyguard = requireNotNull(keyguardManager)
        assumeFalse("Unlock the device before starting this selector", keyguard.isKeyguardLocked)

        val hadChannel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
        assumeTrue("The platform message notification channel must be enabled", ensurePlatformMessageNotificationChannel(context) == true)
        val channel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
        assumeTrue(
            "The platform message channel must exist and be enabled",
            channel?.importance?.let { it != NotificationManager.IMPORTANCE_NONE } == true,
        )

        val application = context.applicationContext as ElymBotApplication
        val appService = application.uiService as ElymBotSessionService
        val host = application.platformMessageNotificationHost
        val sessionId = withTimeout(15_000L) { appService.mainSession.first()?.id }
            ?: throw AssertionError("The App main conversation must exist in the isolated fixture")
        val otherSessionId = application.uiService.newSession(appFixtureRule.fixture.personaId)
        val token = UUID.randomUUID().toString()
        var activity: MainActivity? = null
        var producerA: PlatformNotificationProducerDeviceFixture? = null
        var producerB: PlatformNotificationProducerDeviceFixture? = null
        val ownedTags = setOf(notificationTag(sessionId), notificationTag(otherSessionId))

        try {
            ownedTags.forEach { tag -> manager.cancel(tag, SESSION_NOTIFICATION_ID) }
            assumeTrue(
                "Start this selector with MainActivity stopped so the first row exercises background delivery",
                mainActivityAtStage(Stage.STARTED) == null && mainActivityAtStage(Stage.RESUMED) == null,
            )
            assertTrue("MainActivity must clear the viewed conversation after stopping", awaitCondition {
                appService.viewedConversation.value == null
            })

            val activeProducerA = PlatformNotificationProducerDeviceFixture.create(
                context = context,
                personaId = appFixtureRule.fixture.personaId,
                sessionId = sessionId,
                notificationEventSink = { event -> host.submit(event) },
            )
            producerA = activeProducerA
            val activeProducerB = PlatformNotificationProducerDeviceFixture.create(
                context = context,
                personaId = appFixtureRule.fixture.personaId,
                sessionId = otherSessionId,
                notificationEventSink = { event -> host.submit(event) },
            )
            producerB = activeProducerB

            val background = sendEventPair(activeProducerA, token, "background")
            assertMatrixEvents(background, sessionId, "background")
            assertEquals(2, awaitNotification(context, sessionId, expectedNumber = 2)?.number)
            assertSingleSessionNotification(manager, sessionId)
            Log.i(OBSERVATION_LOG_TAG, BACKGROUND_READY_MARKER)

            activity = startActivityFromNotificationContentIntent(context, manager, sessionId)
            assertVisibleSession(appService, sessionId, "The posted notification must open target session A")
            assertTrue(
                "Lock the device and turn the display off within 60 seconds",
                awaitCondition(LOCKED_NOTIFICATION_LOCK_WAIT_MILLIS) { keyguard.isKeyguardLocked && !power.isInteractive },
            )
            val locked = sendEventPair(activeProducerA, token, "locked")
            assertMatrixEvents(locked, sessionId, "locked")
            val lockedNotification = awaitNotification(context, sessionId, expectedNumber = 2)
                ?: throw AssertionError("Room-produced notifications were not merged while the device was locked")
            assertTrue("The notification was posted while the device remained locked", keyguard.isKeyguardLocked)
            assertEquals(Notification.VISIBILITY_PRIVATE, lockedNotification.visibility)
            assertSingleSessionNotification(manager, sessionId)
            Log.i(OBSERVATION_LOG_TAG, LOCKED_MATRIX_READY_MARKER)
            assertTrue(
                "Unlock the device within 180 seconds to continue the foreground rows",
                awaitCondition(LOCKED_NOTIFICATION_UNLOCK_WAIT_MILLIS) { !keyguard.isKeyguardLocked },
            )

            assertVisibleSession(appService, sessionId, "Unlocking must return to session A")
            val otherSeed = activeProducerB.acceptLiveInbound(
                "notification-matrix-foreground-other-route-$token",
                "foreground other route inbound $token",
            )
            assertEquals(PlatformNotificationEventOrigin.LIVE_INBOUND, otherSeed.origin)
            assertEquals(PlatformNotificationEventState.COMMITTED, otherSeed.state)
            assertEquals(otherSessionId, otherSeed.sessionId)
            assertEquals(1, awaitNotification(context, otherSessionId, expectedNumber = 1)?.number)
            clickNotificationContentIntent(context, manager, otherSessionId)
            assertVisibleSession(appService, otherSessionId, "The posted notification must open target session B")

            manager.cancel(notificationTag(sessionId), SESSION_NOTIFICATION_ID)
            val other = sendEventPair(activeProducerA, token, "foreground-other")
            assertMatrixEvents(other, sessionId, "foreground-other")
            assertEquals(2, awaitNotification(context, sessionId, expectedNumber = 2)?.number)
            assertSingleSessionNotification(manager, sessionId)
            Log.i(OBSERVATION_LOG_TAG, FOREGROUND_OTHER_READY_MARKER)

            clickNotificationContentIntent(context, manager, sessionId)
            assertVisibleSession(appService, sessionId, "The posted notification must return to session A")
            val current = sendEventPair(activeProducerA, token, "foreground-current")
            assertMatrixEvents(current, sessionId, "foreground-current")
            SystemClock.sleep(NOTIFICATION_DEBOUNCE_OBSERVATION_MILLIS)
            assertTrue(
                "Inbound and delivered events for the currently visible session must suppress its notification after debounce",
                activeNotification(context, sessionId) == null,
            )
            assertEquals(PlatformNotificationSubmissionResult.QUEUED, host.submit(current[0]))
            assertEquals(PlatformNotificationSubmissionResult.QUEUED, host.submit(current[1]))
            SystemClock.sleep(NOTIFICATION_DEBOUNCE_OBSERVATION_MILLIS)
            assertTrue("Replaying handled event IDs must not revive the notification", activeNotification(context, sessionId) == null)
            Log.i(OBSERVATION_LOG_TAG, FOREGROUND_CURRENT_READY_MARKER)
        } finally {
            val activeActivity = activity
            if (activeActivity != null) {
                if (keyguard.isKeyguardLocked) {
                    InstrumentationRegistry.getInstrumentation().runOnMainSync { activeActivity.finish() }
                } else {
                    finishAndAwaitDestroyed(activeActivity)
                }
            }
            producerA?.close()
            producerB?.close()
            ownedTags.forEach { tag -> manager.cancel(tag, SESSION_NOTIFICATION_ID) }
            if (!hadChannel && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                manager.deleteNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
            }
        }
    }

    private suspend fun sendEventPair(
        producer: PlatformNotificationProducerDeviceFixture,
        token: String,
        phase: String,
    ): List<com.elymbot.android.runtime.background.PlatformMessageNotificationEvent> {
        val inboundBody = "$phase inbound $token"
        val inbound = producer.acceptLiveInbound("notification-matrix-$phase-$token", inboundBody)
        val delivered = producer.sendAndAwaitConfirmedReply("notification matrix $phase $token")
        return listOf(inbound, delivered)
    }

    private fun assertMatrixEvents(
        events: List<com.elymbot.android.runtime.background.PlatformMessageNotificationEvent>,
        sessionId: String,
        phase: String,
    ) {
        assertEquals("$phase must produce live inbound and delivered reply events", 2, events.size)
        val inbound = events.single { it.origin == PlatformNotificationEventOrigin.LIVE_INBOUND }
        val delivered = events.single { it.origin == PlatformNotificationEventOrigin.REPLY_DELIVERY }
        assertEquals(sessionId, inbound.sessionId)
        assertEquals(PlatformNotificationEventState.COMMITTED, inbound.state)
        assertTrue(inbound.content?.body.orEmpty().contains("$phase inbound"))
        assertEquals(sessionId, delivered.sessionId)
        assertEquals(PlatformNotificationEventState.DELIVERED, delivered.state)
    }

    private fun clickNotificationContentIntent(context: Context, manager: NotificationManager, sessionId: String) {
        val notification = activeNotification(context, sessionId)
            ?: throw AssertionError("Expected a posted notification for $sessionId before clicking it")
        val contentIntent = notification.contentIntent
            ?: throw AssertionError("The posted notification must carry its real contentIntent")
        contentIntent.send()
        manager.cancel(notificationTag(sessionId), SESSION_NOTIFICATION_ID)
    }

    private fun startActivityFromNotificationContentIntent(
        context: Context,
        manager: NotificationManager,
        sessionId: String,
    ): MainActivity {
        val notification = activeNotification(context, sessionId)
            ?: throw AssertionError("Expected a posted notification for $sessionId before clicking it")
        val contentIntent = notification.contentIntent
            ?: throw AssertionError("The posted notification must carry its real contentIntent")
        return startAndAwaitResumedActivity {
            contentIntent.send()
            manager.cancel(notificationTag(sessionId), SESSION_NOTIFICATION_ID)
        }
    }

    private fun startAndAwaitResumedActivity(start: () -> Unit): MainActivity {
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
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
            assertTrue("MainActivity did not reach RESUMED", resumed.await(ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS, TimeUnit.SECONDS))
            val activity = requireNotNull(resumedActivity.get())
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                assertEquals(Stage.RESUMED, monitor.getLifecycleStageOf(activity))
            }
            return activity
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
    }

    private fun finishAndAwaitDestroyed(activity: MainActivity) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val destroyed = CountDownLatch(1)
        val callback = ActivityLifecycleCallback { candidate, stage ->
            if (candidate === activity && stage == Stage.DESTROYED) destroyed.countDown()
        }
        monitor.addLifecycleCallback(callback)
        try {
            instrumentation.runOnMainSync { activity.finish() }
            assertTrue(
                "MainActivity did not reach DESTROYED",
                destroyed.await(ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS, TimeUnit.SECONDS),
            )
        } finally {
            monitor.removeLifecycleCallback(callback)
        }
    }

    private fun mainActivityAtStage(stage: Stage): MainActivity? {
        var mainActivity: MainActivity? = null
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            mainActivity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(stage)
                .filterIsInstance<MainActivity>()
                .firstOrNull()
        }
        return mainActivity
    }

    private fun assertVisibleSession(
        service: ElymBotSessionService,
        sessionId: String,
        message: String,
    ) {
        assertTrue(
            message,
            awaitCondition {
                mainActivityAtStage(Stage.RESUMED) != null && service.viewedConversation.value == sessionId
            },
        )
    }

    private fun assertSingleSessionNotification(manager: NotificationManager, sessionId: String) {
        val matches = manager.activeNotifications.filter { notification ->
            notification.tag == notificationTag(sessionId) && notification.id == SESSION_NOTIFICATION_ID
        }
        assertEquals("A session must have one merged Android notification", 1, matches.size)
    }

    private fun notificationTag(sessionId: String): String = "$NOTIFICATION_TAG_PREFIX$sessionId"

    private fun activeNotification(context: Context, sessionId: String): Notification? {
        val manager = context.getSystemService(NotificationManager::class.java) ?: return null
        return manager.activeNotifications.firstOrNull { active ->
            active.tag == notificationTag(sessionId) && active.id == SESSION_NOTIFICATION_ID
        }?.notification
    }

    private fun awaitNotification(context: Context, sessionId: String, expectedNumber: Int): Notification? {
        var notification: Notification? = null
        assertTrue(
            "Expected a real Android notification with event count $expectedNumber",
            awaitCondition {
                notification = activeNotification(context, sessionId)
                notification?.number == expectedNumber
            },
        )
        return notification
    }

    private fun awaitCondition(timeoutMillis: Long = CONDITION_TIMEOUT_MILLIS, condition: () -> Boolean): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMillis
        while (SystemClock.elapsedRealtime() < deadline) {
            if (condition()) return true
            SystemClock.sleep(CONDITION_POLL_INTERVAL_MILLIS)
        }
        return condition()
    }

    private companion object {
        const val SESSION_NOTIFICATION_ID = 201
        const val NOTIFICATION_TAG_PREFIX = "session:"
        const val CONDITION_TIMEOUT_MILLIS = 10_000L
        const val CONDITION_POLL_INTERVAL_MILLIS = 25L
        const val LOCKED_NOTIFICATION_MATRIX_OPT_IN_ARGUMENT = "a2_notification_matrix_lock_opt_in"
        const val LOCKED_NOTIFICATION_LOCK_WAIT_MILLIS = 60_000L
        const val LOCKED_NOTIFICATION_UNLOCK_WAIT_MILLIS = 180_000L
        const val ACTIVITY_LIFECYCLE_TIMEOUT_SECONDS = 10L
        const val NOTIFICATION_DEBOUNCE_OBSERVATION_MILLIS = 1_000L
        const val OBSERVATION_LOG_TAG = "A2DeviceEvidence"
        const val BACKGROUND_READY_MARKER = "A2_REAL_NOTIFICATION_MATRIX_BACKGROUND_READY"
        const val LOCKED_MATRIX_READY_MARKER = "A2_REAL_NOTIFICATION_MATRIX_LOCKED_READY"
        const val FOREGROUND_OTHER_READY_MARKER = "A2_REAL_NOTIFICATION_MATRIX_FOREGROUND_OTHER_READY"
        const val FOREGROUND_CURRENT_READY_MARKER = "A2_REAL_NOTIFICATION_MATRIX_FOREGROUND_CURRENT_READY"
    }
}
