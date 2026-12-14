package com.elymbot.android.runtime.background

import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.nio.charset.StandardCharsets

internal enum class PlatformNotificationEventOrigin {
    LIVE_INBOUND,
    REPLY_DELIVERY,
    SCHEDULED_RESULT,
    CONTEXT_ONLY,
    UNKNOWN,
}

internal enum class PlatformNotificationEventState {
    COMMITTED,
    DELIVERED,
    NOT_DELIVERED,
    UNKNOWN,
}

/** Carries deduplication identity and transient display data for confirmed user-facing events. */
internal data class PlatformMessageNotificationEvent(
    val eventId: String,
    val sessionId: String,
    val origin: PlatformNotificationEventOrigin,
    val state: PlatformNotificationEventState,
    /** Transient display data. It is never written to the notification preference store. */
    val content: PlatformMessageNotificationContent? = null,
) {
    override fun toString(): String =
        "PlatformMessageNotificationEvent(origin=$origin, state=$state, hasContent=${content != null})"
}

internal enum class PlatformNotificationSubmissionResult {
    QUEUED,
    INVALID_EVENT_ID,
    INVALID_SESSION_ID,
    UNSUPPORTED_EVENT,
    HOST_CLOSED,
}

internal fun validatePlatformNotificationEvent(
    event: PlatformMessageNotificationEvent,
): PlatformNotificationSubmissionResult? = when {
    !event.eventId.isSafeNotificationIdentifier(MAX_NOTIFICATION_EVENT_ID_LENGTH) ->
        PlatformNotificationSubmissionResult.INVALID_EVENT_ID
    !event.sessionId.isSafeNotificationIdentifier(MAX_NOTIFICATION_SESSION_ID_LENGTH) ->
        PlatformNotificationSubmissionResult.INVALID_SESSION_ID
    !event.isConfirmedUserFacingEvent() -> PlatformNotificationSubmissionResult.UNSUPPORTED_EVENT
    else -> null
}

internal fun platformNotificationEventKey(event: PlatformMessageNotificationEvent): String =
    "${event.origin.name}:${event.sessionId}:${event.eventId}"

private fun PlatformMessageNotificationEvent.isConfirmedUserFacingEvent(): Boolean = when (origin) {
    PlatformNotificationEventOrigin.LIVE_INBOUND -> state == PlatformNotificationEventState.COMMITTED
    PlatformNotificationEventOrigin.REPLY_DELIVERY,
    PlatformNotificationEventOrigin.SCHEDULED_RESULT -> state == PlatformNotificationEventState.DELIVERED
    PlatformNotificationEventOrigin.CONTEXT_ONLY,
    PlatformNotificationEventOrigin.UNKNOWN -> false
}

private fun String.isSafeNotificationIdentifier(maxLength: Int): Boolean =
    isNotBlank() && length <= maxLength && none(Char::isISOControl)

internal data class PlatformNotificationForegroundVisibility(
    val isAppVisible: Boolean?,
    val visibleSessionId: String?,
)

internal enum class PlatformNotificationSuppressionReason {
    APP_SWITCH_DISABLED,
    PERMISSION_DENIED,
    APP_NOTIFICATIONS_DISABLED,
    CHANNEL_UNAVAILABLE,
    CHANNEL_DISABLED,
    TARGET_SESSION_VISIBLE,
    PLATFORM_STATE_UNKNOWN,
}

internal data class PlatformNotificationEligibility(
    val appSwitchEnabled: Boolean?,
    val notificationPermissionGranted: Boolean?,
    val appNotificationsEnabled: Boolean?,
    val messageChannelExists: Boolean?,
    val messageChannelEnabled: Boolean?,
    val deviceUnlocked: Boolean?,
    val foregroundVisibility: PlatformNotificationForegroundVisibility,
)

internal fun notificationSuppressionReason(
    sessionId: String,
    eligibility: PlatformNotificationEligibility,
): PlatformNotificationSuppressionReason? = when {
    eligibility.appSwitchEnabled == false -> PlatformNotificationSuppressionReason.APP_SWITCH_DISABLED
    eligibility.appSwitchEnabled == null -> PlatformNotificationSuppressionReason.PLATFORM_STATE_UNKNOWN
    eligibility.notificationPermissionGranted == false -> PlatformNotificationSuppressionReason.PERMISSION_DENIED
    eligibility.notificationPermissionGranted == null -> PlatformNotificationSuppressionReason.PLATFORM_STATE_UNKNOWN
    eligibility.appNotificationsEnabled == false -> PlatformNotificationSuppressionReason.APP_NOTIFICATIONS_DISABLED
    eligibility.appNotificationsEnabled == null -> PlatformNotificationSuppressionReason.PLATFORM_STATE_UNKNOWN
    eligibility.messageChannelExists == false || eligibility.messageChannelExists == null ->
        PlatformNotificationSuppressionReason.CHANNEL_UNAVAILABLE
    eligibility.messageChannelEnabled == false -> PlatformNotificationSuppressionReason.CHANNEL_DISABLED
    eligibility.messageChannelEnabled == null -> PlatformNotificationSuppressionReason.PLATFORM_STATE_UNKNOWN
    eligibility.foregroundVisibility.isAppVisible == true &&
        eligibility.foregroundVisibility.visibleSessionId == sessionId &&
        eligibility.deviceUnlocked == true ->
        PlatformNotificationSuppressionReason.TARGET_SESSION_VISIBLE
    else -> null
}

internal data class PlatformMessageNotificationBatch(
    val sessionId: String,
    val eventKeys: Set<String>,
    val messages: List<PlatformMessageNotificationEntry> = emptyList(),
) {
    val eventCount: Int get() = eventKeys.size

    override fun toString(): String =
        "PlatformMessageNotificationBatch(eventCount=$eventCount, messageCount=${messages.size})"
}

internal fun interface PlatformNotificationCancellable {
    fun cancel()
}

internal interface PlatformNotificationDelayScheduler {
    fun nowMillis(): Long

    fun schedule(delayMillis: Long, task: () -> Unit): PlatformNotificationCancellable
}

/** Debounces each session independently, with a fixed upper bound under continuous traffic. */
internal class PlatformMessageNotificationDebouncer(
    private val scheduler: PlatformNotificationDelayScheduler,
    private val quietPeriodMillis: Long = DEFAULT_NOTIFICATION_DEBOUNCE_MILLIS,
    private val maxBatchDelayMillis: Long = MAX_NOTIFICATION_BATCH_DELAY_MILLIS,
    private val dispatch: (PlatformMessageNotificationBatch) -> Unit,
) {
    private data class PendingBatch(
        val firstEventAtMillis: Long,
        val eventKeys: Set<String>,
        val messages: List<PlatformMessageNotificationEntry>,
        var scheduled: PlatformNotificationCancellable,
    )

    private val pending = LinkedHashMap<String, PendingBatch>()

    fun offer(
        sessionId: String,
        eventKey: String,
        message: PlatformMessageNotificationEntry? = null,
    ): Boolean {
        val now = scheduler.nowMillis()
        val current = pending[sessionId]
        if (current?.eventKeys?.contains(eventKey) == true) return false
        if ((current?.eventKeys?.size ?: 0) >= MAX_NOTIFICATION_EVENTS_PER_BATCH) return false
        val firstEventAt = current?.firstEventAtMillis ?: now
        val eventKeys = LinkedHashSet(current?.eventKeys.orEmpty()).apply { add(eventKey) }
        val messages = current?.messages.orEmpty() + listOfNotNull(message)
        current?.scheduled?.cancel()
        val dueAt = minOf(now + quietPeriodMillis, firstEventAt + maxBatchDelayMillis)
        val delay = (dueAt - now).coerceAtLeast(0L)
        val scheduled = scheduler.schedule(delay) { flush(sessionId) }
        pending[sessionId] = PendingBatch(firstEventAt, eventKeys, messages, scheduled)
        return true
    }

    fun clear() {
        pending.values.forEach { it.scheduled.cancel() }
        pending.clear()
    }

    private fun flush(sessionId: String) {
        val batch = pending.remove(sessionId) ?: return
        dispatch(PlatformMessageNotificationBatch(sessionId, batch.eventKeys, batch.messages))
    }

    private companion object {
        const val DEFAULT_NOTIFICATION_DEBOUNCE_MILLIS = 700L
        const val MAX_NOTIFICATION_BATCH_DELAY_MILLIS = 2_500L
        const val MAX_NOTIFICATION_EVENTS_PER_BATCH = 512
    }
}

internal data class PlatformMessageNotificationNavigationSpec(
    val action: String,
    val sessionId: String,
    val dataUri: String,
)

internal data class PlatformNotificationDestination(val sessionId: String)

internal fun platformMessageNotificationNavigationSpec(
    sessionId: String,
): PlatformMessageNotificationNavigationSpec? {
    if (!sessionId.isSafeNotificationIdentifier(MAX_NOTIFICATION_SESSION_ID_LENGTH)) return null
    val encodedSessionId = URLEncoder.encode(sessionId, StandardCharsets.UTF_8.name()).replace("+", "%20")
    return PlatformMessageNotificationNavigationSpec(
        action = PLATFORM_MESSAGE_NOTIFICATION_OPEN_SESSION_ACTION,
        sessionId = sessionId,
        dataUri = "$PLATFORM_MESSAGE_NOTIFICATION_URI_PREFIX$encodedSessionId",
    )
}

internal fun decodePlatformMessageNotificationDestination(
    action: String?,
    sessionIdExtra: String?,
    dataUri: String?,
): PlatformNotificationDestination? {
    if (action != PLATFORM_MESSAGE_NOTIFICATION_OPEN_SESSION_ACTION) return null
    val extra = sessionIdExtra?.takeIf { it.isSafeNotificationIdentifier(MAX_NOTIFICATION_SESSION_ID_LENGTH) }
        ?: return null
    val encodedPathSegment = runCatching {
        val uri = URI(dataUri ?: return null)
        if (uri.scheme != PLATFORM_MESSAGE_NOTIFICATION_URI_SCHEME ||
            uri.authority != PLATFORM_MESSAGE_NOTIFICATION_URI_AUTHORITY ||
            uri.rawQuery != null || uri.rawFragment != null
        ) {
            return null
        }
        uri.rawPath.removePrefix("/").takeIf { it.isNotEmpty() } ?: return null
    }.getOrNull() ?: return null
    val decoded = runCatching {
        URLDecoder.decode(encodedPathSegment.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrNull() ?: return null
    if (decoded != extra || !decoded.isSafeNotificationIdentifier(MAX_NOTIFICATION_SESSION_ID_LENGTH)) return null
    return PlatformNotificationDestination(decoded)
}

internal const val PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID = "platform_messages"
internal const val PLATFORM_MESSAGE_NOTIFICATION_OPEN_SESSION_ACTION =
    "com.elymbot.android.action.OPEN_SESSION_FROM_NOTIFICATION"

private const val PLATFORM_MESSAGE_NOTIFICATION_URI_SCHEME = "elymbot"
private const val PLATFORM_MESSAGE_NOTIFICATION_URI_AUTHORITY = "open-session"
private const val PLATFORM_MESSAGE_NOTIFICATION_URI_PREFIX = "elymbot://open-session/"
private const val MAX_NOTIFICATION_EVENT_ID_LENGTH = 256
private const val MAX_NOTIFICATION_SESSION_ID_LENGTH = 128
