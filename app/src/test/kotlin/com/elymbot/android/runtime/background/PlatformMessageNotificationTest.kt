package com.elymbot.android.runtime.background

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformMessageNotificationTest {
    @Test
    fun notificationBatchDiagnosticsDoNotExposePrivateMessageOrRoutingData() {
        val content = PlatformMessageNotificationContent(
            personaName = "private-persona",
            conversationName = "private-conversation",
            senderName = "private-sender",
            body = "private-body",
            createdAtEpochMillis = 1L,
            scheduledTaskName = "private-task",
        )
        val entry = PlatformMessageNotificationEntry(PlatformNotificationEventOrigin.LIVE_INBOUND, content)
        val batch = PlatformMessageNotificationBatch("private-session", setOf("private-event"), listOf(entry))
        assertEquals(1, batch.eventCount)
        listOf(content.toString(), entry.toString(), batch.toString()).forEach { diagnostic ->
            listOf("private-persona", "private-conversation", "private-sender", "private-body", "private-task", "private-session", "private-event")
                .forEach { assertFalse(diagnostic.contains(it)) }
        }
    }

    @Test
    fun appMessageNotificationsRemainEnabledByDefault() {
        assertTrue(DEFAULT_PLATFORM_MESSAGE_NOTIFICATIONS_ENABLED)
    }

    @Test
    fun onlyCommittedLiveInboundAndDeliveredHostResultsAreAccepted() {
        assertNull(
            validatePlatformNotificationEvent(
                event(
                    origin = PlatformNotificationEventOrigin.LIVE_INBOUND,
                    state = PlatformNotificationEventState.COMMITTED,
                ),
            ),
        )
        assertNull(
            validatePlatformNotificationEvent(
                event(
                    origin = PlatformNotificationEventOrigin.REPLY_DELIVERY,
                    state = PlatformNotificationEventState.DELIVERED,
                ),
            ),
        )
        assertNull(
            validatePlatformNotificationEvent(
                event(
                    origin = PlatformNotificationEventOrigin.SCHEDULED_RESULT,
                    state = PlatformNotificationEventState.DELIVERED,
                ),
            ),
        )
        listOf(
            event(PlatformNotificationEventOrigin.CONTEXT_ONLY, PlatformNotificationEventState.COMMITTED),
            event(PlatformNotificationEventOrigin.UNKNOWN, PlatformNotificationEventState.DELIVERED),
            event(PlatformNotificationEventOrigin.LIVE_INBOUND, PlatformNotificationEventState.UNKNOWN),
            event(PlatformNotificationEventOrigin.LIVE_INBOUND, PlatformNotificationEventState.NOT_DELIVERED),
            event(PlatformNotificationEventOrigin.REPLY_DELIVERY, PlatformNotificationEventState.COMMITTED),
            event(PlatformNotificationEventOrigin.SCHEDULED_RESULT, PlatformNotificationEventState.UNKNOWN),
        ).forEach { rejected ->
            assertEquals(
                PlatformNotificationSubmissionResult.UNSUPPORTED_EVENT,
                validatePlatformNotificationEvent(rejected),
            )
        }
    }

    @Test
    fun notificationEventsRequireBoundedStableIdsAndKeepSourceInDeduplicationKey() {
        assertEquals(
            PlatformNotificationSubmissionResult.INVALID_EVENT_ID,
            validatePlatformNotificationEvent(event(eventId = "  ")),
        )
        assertEquals(
            PlatformNotificationSubmissionResult.INVALID_EVENT_ID,
            validatePlatformNotificationEvent(event(eventId = "a\nb")),
        )
        assertEquals(
            PlatformNotificationSubmissionResult.INVALID_SESSION_ID,
            validatePlatformNotificationEvent(event(sessionId = "\u0000session")),
        )
        val inbound = event(origin = PlatformNotificationEventOrigin.LIVE_INBOUND)
        val reply = inbound.copy(origin = PlatformNotificationEventOrigin.REPLY_DELIVERY)
        val otherSession = inbound.copy(sessionId = "session-2")
        assertTrue(platformNotificationEventKey(inbound).isNotBlank())
        assertFalse(platformNotificationEventKey(inbound) == platformNotificationEventKey(reply))
        assertFalse(platformNotificationEventKey(inbound) == platformNotificationEventKey(otherSession))
    }

    @Test
    fun notificationMessagePreviewIncludesAttachmentsAndRedactsDiagnosticStrings() {
        assertEquals(
            "Here is the report · Image · File",
            platformNotificationBodyText(
                text = "Here is the report\n",
                attachmentLabels = listOf("Image", "File"),
                fallback = "New message",
            ),
        )
        assertEquals(
            "Image",
            platformNotificationBodyText("", listOf("Image"), "New message"),
        )
        assertEquals(
            "New message",
            platformNotificationBodyText("\u0000", emptyList(), "New message"),
        )
        val longPreview = platformNotificationBodyText(
            text = "message body ".repeat(80),
            attachmentLabels = listOf("Image", "Image", "File"),
            fallback = "New message",
        )
        assertTrue(longPreview.endsWith(" · Image · File"))
        assertTrue(longPreview.codePointCount(0, longPreview.length) <= 240)

        val privateBody = "private body from session"
        val content = PlatformMessageNotificationContent(
            personaName = "private persona",
            conversationName = "private contact",
            senderName = "private sender",
            body = privateBody,
            createdAtEpochMillis = 1L,
        )
        val event = event(eventId = "internal-event-id", sessionId = "internal-session-id").copy(content = content)
        assertFalse(content.toString().contains(privateBody))
        assertFalse(event.toString().contains(privateBody))
        assertFalse(event.toString().contains("internal-event-id"))
        assertFalse(event.toString().contains("internal-session-id"))
    }

    @Test
    fun notificationsAreSuppressedByPermissionSwitchChannelAndUnlockedVisibleTarget() {
        val allowed = eligibility()
        assertNull(notificationSuppressionReason("session-1", allowed))
        assertEquals(
            PlatformNotificationSuppressionReason.APP_SWITCH_DISABLED,
            notificationSuppressionReason("session-1", allowed.copy(appSwitchEnabled = false)),
        )
        assertEquals(
            PlatformNotificationSuppressionReason.PERMISSION_DENIED,
            notificationSuppressionReason("session-1", allowed.copy(notificationPermissionGranted = false)),
        )
        assertEquals(
            PlatformNotificationSuppressionReason.APP_NOTIFICATIONS_DISABLED,
            notificationSuppressionReason("session-1", allowed.copy(appNotificationsEnabled = false)),
        )
        assertEquals(
            PlatformNotificationSuppressionReason.CHANNEL_DISABLED,
            notificationSuppressionReason("session-1", allowed.copy(messageChannelEnabled = false)),
        )
        assertEquals(
            PlatformNotificationSuppressionReason.TARGET_SESSION_VISIBLE,
            notificationSuppressionReason(
                "session-1",
                allowed.copy(
                    deviceUnlocked = true,
                    foregroundVisibility = PlatformNotificationForegroundVisibility(
                        isAppVisible = true,
                        visibleSessionId = "session-1",
                    ),
                ),
            ),
        )
        assertNull(
            notificationSuppressionReason(
                "session-1",
                allowed.copy(
                    deviceUnlocked = true,
                    foregroundVisibility = PlatformNotificationForegroundVisibility(
                        isAppVisible = true,
                        visibleSessionId = "session-2",
                    ),
                ),
            ),
        )
        assertNull(
            notificationSuppressionReason(
                "session-1",
                allowed.copy(
                    deviceUnlocked = false,
                    foregroundVisibility = PlatformNotificationForegroundVisibility(
                        isAppVisible = true,
                        visibleSessionId = "session-1",
                    ),
                ),
            ),
        )
        assertNull(
            notificationSuppressionReason(
                "session-1",
                allowed.copy(
                    deviceUnlocked = null,
                    foregroundVisibility = PlatformNotificationForegroundVisibility(
                        isAppVisible = true,
                        visibleSessionId = "session-1",
                    ),
                ),
            ),
        )
        assertNull(
            notificationSuppressionReason(
                "session-1",
                allowed.copy(
                    deviceUnlocked = true,
                    foregroundVisibility = PlatformNotificationForegroundVisibility(
                        isAppVisible = false,
                        visibleSessionId = "session-1",
                    ),
                ),
            ),
        )
    }

    @Test
    fun notificationDebouncerMergesBySessionAndResetsQuietPeriod() {
        val scheduler = FakeNotificationDelayScheduler()
        val batches = mutableListOf<PlatformMessageNotificationBatch>()
        val debouncer = PlatformMessageNotificationDebouncer(
            scheduler = scheduler,
            quietPeriodMillis = 700,
            maxBatchDelayMillis = 2_500,
            dispatch = batches::add,
        )

        assertTrue(debouncer.offer("session-1", "event-1"))
        scheduler.advanceBy(200)
        assertFalse(debouncer.offer("session-1", "event-1"))
        assertTrue(debouncer.offer("session-1", "event-2"))
        assertTrue(debouncer.offer("session-2", "event-3"))
        scheduler.advanceBy(699)
        assertTrue(batches.isEmpty())
        scheduler.advanceBy(1)

        assertEquals(
            listOf(
                PlatformMessageNotificationBatch("session-1", setOf("event-1", "event-2")),
                PlatformMessageNotificationBatch("session-2", setOf("event-3")),
            ),
            batches.sortedBy { it.sessionId },
        )
    }

    @Test
    fun notificationDebouncerBoundsDelayDuringContinuousTraffic() {
        val scheduler = FakeNotificationDelayScheduler()
        val batches = mutableListOf<PlatformMessageNotificationBatch>()
        val debouncer = PlatformMessageNotificationDebouncer(
            scheduler = scheduler,
            quietPeriodMillis = 700,
            maxBatchDelayMillis = 2_500,
            dispatch = batches::add,
        )

        repeat(4) {
            assertTrue(debouncer.offer("session-1", "event-$it"))
            scheduler.advanceBy(600)
        }
        scheduler.advanceBy(100)

        assertEquals(
            listOf(PlatformMessageNotificationBatch("session-1", setOf("event-0", "event-1", "event-2", "event-3"))),
            batches,
        )
    }

    @Test
    fun notificationClickContractRequiresExplicitActionAndMatchingStableSessionId() {
        val spec = platformMessageNotificationNavigationSpec("session id/with+symbols")
            ?: throw AssertionError("safe local session id should be routable")

        assertEquals(
            PlatformNotificationDestination("session id/with+symbols"),
            decodePlatformMessageNotificationDestination(spec.action, spec.sessionId, spec.dataUri),
        )
        assertNull(decodePlatformMessageNotificationDestination("other", spec.sessionId, spec.dataUri))
        assertNull(
            decodePlatformMessageNotificationDestination(
                spec.action,
                "another-session",
                spec.dataUri,
            ),
        )
        assertNull(decodePlatformMessageNotificationDestination(spec.action, spec.sessionId, "elymbot://wrong/session"))
    }

    private fun event(
        origin: PlatformNotificationEventOrigin = PlatformNotificationEventOrigin.LIVE_INBOUND,
        state: PlatformNotificationEventState = PlatformNotificationEventState.COMMITTED,
        eventId: String = "event-1",
        sessionId: String = "session-1",
    ) = PlatformMessageNotificationEvent(eventId, sessionId, origin, state)

    private fun eligibility() = PlatformNotificationEligibility(
        appSwitchEnabled = true,
        notificationPermissionGranted = true,
        appNotificationsEnabled = true,
        messageChannelExists = true,
        messageChannelEnabled = true,
        deviceUnlocked = false,
        foregroundVisibility = PlatformNotificationForegroundVisibility(
            isAppVisible = false,
            visibleSessionId = null,
        ),
    )

    private class FakeNotificationDelayScheduler : PlatformNotificationDelayScheduler {
        private data class Scheduled(
            val dueAtMillis: Long,
            val sequence: Long,
            val task: () -> Unit,
            var cancelled: Boolean = false,
        )

        private val scheduled = mutableListOf<Scheduled>()
        private var now = 0L
        private var nextSequence = 0L

        override fun nowMillis(): Long = now

        override fun schedule(delayMillis: Long, task: () -> Unit): PlatformNotificationCancellable {
            val item = Scheduled(now + delayMillis, nextSequence++, task)
            scheduled += item
            return PlatformNotificationCancellable { item.cancelled = true }
        }

        fun advanceBy(durationMillis: Long) {
            val targetTime = now + durationMillis
            while (true) {
                val next = scheduled
                    .filter { !it.cancelled && it.dueAtMillis <= targetTime }
                    .minWithOrNull(compareBy<Scheduled> { it.dueAtMillis }.thenBy { it.sequence }) ?: break
                scheduled.remove(next)
                now = next.dueAtMillis
                next.task()
            }
            now = targetTime
            scheduled.removeAll { it.cancelled }
        }
    }
}
