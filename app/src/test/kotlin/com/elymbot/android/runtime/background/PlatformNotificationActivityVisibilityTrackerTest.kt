package com.elymbot.android.runtime.background

import java.util.concurrent.CountDownLatch
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformNotificationActivityVisibilityTrackerTest {
    @Test
    fun rapidStopAndRestartUsesCurrentActivityAndViewedConversation() {
        val tracker = PlatformNotificationActivityVisibilityTracker()
        val activity = Any()

        assertTrue(tracker.onActivityStarted(activity))
        assertEquals(
            PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = "session-a"),
            tracker.snapshot("session-a"),
        )

        assertTrue(tracker.onActivityStopped(activity))
        assertEquals(
            PlatformNotificationForegroundVisibility(isAppVisible = false, visibleSessionId = null),
            tracker.snapshot("session-a"),
        )

        assertTrue(tracker.onActivityStarted(activity))
        assertEquals(
            PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = "session-b"),
            tracker.snapshot("session-b"),
        )
    }

    @Test
    fun overlappingAndDuplicateLifecycleCallbacksKeepVisibilityUntilLastActivityStops() {
        val tracker = PlatformNotificationActivityVisibilityTracker()
        val firstActivity = Any()
        val secondActivity = Any()

        assertTrue(tracker.onActivityStarted(firstActivity))
        assertFalse(tracker.onActivityStarted(firstActivity))
        assertTrue(tracker.onActivityStarted(secondActivity))
        assertTrue(tracker.onActivityStopped(firstActivity))
        assertEquals(
            PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = "session-b"),
            tracker.snapshot("session-b"),
        )

        assertTrue(tracker.onActivityStopped(secondActivity))
        assertFalse(tracker.onActivityStopped(secondActivity))
        assertEquals(
            PlatformNotificationForegroundVisibility(isAppVisible = false, visibleSessionId = null),
            tracker.snapshot("session-b"),
        )
    }

    @Test
    fun stopCannotBeOverwrittenByVisibilityCapturedBeforeItsHostUpdate() {
        val tracker = PlatformNotificationActivityVisibilityTracker()
        val activity = Any()
        val firstPublishEntered = CountDownLatch(1)
        val allowFirstPublish = CountDownLatch(1)
        val stopAttempting = CountDownLatch(1)
        val stopPublished = CountDownLatch(1)
        val published = CopyOnWriteArrayList<PlatformNotificationForegroundVisibility>()

        tracker.onActivityStarted(activity)
        val earlierUpdate = Thread {
            tracker.publishCurrentVisibility(
                viewedConversationId = { "session-a" },
                publish = { visibility ->
                    firstPublishEntered.countDown()
                    check(allowFirstPublish.await(2, TimeUnit.SECONDS))
                    published += visibility
                },
            )
        }
        earlierUpdate.start()
        assertTrue(firstPublishEntered.await(2, TimeUnit.SECONDS))

        val stopUpdate = Thread {
            stopAttempting.countDown()
            tracker.onActivityStopped(activity)
            tracker.publishCurrentVisibility(
                viewedConversationId = { "session-a" },
                publish = { visibility -> published.add(visibility) },
            )
            stopPublished.countDown()
        }
        stopUpdate.start()

        assertTrue(stopAttempting.await(2, TimeUnit.SECONDS))
        assertFalse(stopPublished.await(100, TimeUnit.MILLISECONDS))
        allowFirstPublish.countDown()
        earlierUpdate.join(2_000)
        stopUpdate.join(2_000)

        assertFalse(earlierUpdate.isAlive)
        assertFalse(stopUpdate.isAlive)
        assertEquals(
            listOf(
                PlatformNotificationForegroundVisibility(isAppVisible = true, visibleSessionId = "session-a"),
                PlatformNotificationForegroundVisibility(isAppVisible = false, visibleSessionId = null),
            ),
            published.toList(),
        )
    }
}
