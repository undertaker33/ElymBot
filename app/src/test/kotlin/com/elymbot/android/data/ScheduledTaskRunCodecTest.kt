package com.elymbot.android.data

import com.elymbot.core.contract.*
import java.time.Instant
import org.junit.Assert.*
import org.junit.Test

class ScheduledTaskRunCodecTest {
    private val platform = ToolInstallationIdentity("bilibili", "install")
    private val source = MessageRoute("bilibili", "author", "owner", "author", platform, PlatformMessageScene.CONTENT)
    private val route = MessageRoute("bilibili", "comments", "owner", installationIdentity = platform,
        scene = PlatformMessageScene.COMMENT, contentId = "video")
    private val target = ScheduledTaskTarget(platform, route, MessageReference(route, "message", "root", "parent"), "recipient")
    private val grant = ScheduledTaskToolGrant(platform, "check", "owner", ScheduledTaskGrantOrigin.BOUND_OWNER_PLATFORM_PRIVATE,
        MessageRoute("bilibili", "private", "owner", "user", platform, PlatformMessageScene.PRIVATE))
    private val monitor = ScheduledTaskMonitor(source, grant, grant.copy(toolId = "comment"), ScheduledTaskMonitorMode.NEXT_CHANGE, target)
    private val request = ScheduledTaskRunRequest("task", "run", "occurrence", 2, Instant.EPOCH, Instant.EPOCH,
        "title", "prompt", "UTC", ScheduledTaskRunOrigin.SCHEDULED, ToolInstallationIdentity("scheduled-tasks", "task-install"),
        target, monitor, listOf(grant), "video")

    private fun entity() = ScheduledTaskRunInboxEntity(request.runId, request.taskId, request.occurrenceId,
        request.scheduleRevision, 0L, 0L, request.title, request.prompt, request.timeZoneId, request.origin.name,
        request.installationIdentity.pluginId, request.installationIdentity.instanceId, "QUEUED",
        updatedAtEpochMillis = 0L, taskPayloadJson = ScheduledTaskRunCodec.encodePayload(request))

    @Test
    fun payloadRoundTripAndCorruptionFailClosed() {
        val stored = entity()
        assertEquals(request, ScheduledTaskRunCodec.decodeRequest(stored))
        assertNull(ScheduledTaskRunCodec.decodeRequest(stored.copy(taskPayloadJson = "{}")))
        assertNull(ScheduledTaskRunCodec.decodeRequest(stored.copy(taskPayloadJson = "invalid")))
        assertNull(ScheduledTaskRunCodec.decodeRequest(stored.copy(taskPayloadJson = null))?.target)
        val retry = request.copy(retryActionIds = setOf("failed-action"))
        assertEquals(retry, ScheduledTaskRunCodec.decodeRequest(stored.copy(taskPayloadJson = ScheduledTaskRunCodec.encodePayload(retry))))
        assertNull(ScheduledTaskRunCodec.decodeRequest(stored.copy(taskPayloadJson =
            ScheduledTaskRunCodec.encodePayload(retry).replace("[\"failed-action\"]", "[]"))))
    }

    @Test
    fun deliveryIntentAndOutcomesSurviveRoundTrip() {
        val receipts = listOf(
            ScheduledTaskActionReceipt("video", ScheduledTaskActionStatus.PENDING, actionId = "a"),
            ScheduledTaskActionReceipt("video", ScheduledTaskActionStatus.SUCCEEDED, PlatformDeliveryResult.Delivered("remote"), "b"),
            ScheduledTaskActionReceipt("video", ScheduledTaskActionStatus.FAILED, PlatformDeliveryResult.Failed(PlatformDeliveryFailure.NOT_CONNECTED, true), "c"),
            ScheduledTaskActionReceipt("video", ScheduledTaskActionStatus.UNKNOWN, PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST), "d"),
        )
        assertEquals(receipts, ScheduledTaskRunCodec.decodeActions(ScheduledTaskRunCodec.encodeActions(receipts)))
        assertNull(ScheduledTaskRunCodec.decodeActions("{}"))
    }
}
