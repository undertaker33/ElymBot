package com.elymbot.core.contract

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CoreContractsTest {
    @Test
    fun accessContextPreservesOnlyHostStampedInitiatorAcrossInstallation() {
        val route = MessageRoute("community", "thread", "account", "actor")
        val initiator = AgentTurnInitiator(route, "message")
        val base = ToolAccessContext(ToolScope.MAIN_SESSION)
        assertNull(base.turnInitiator)
        val authorized = base.withTurnInitiator(initiator, scheduled = true)
        assertEquals(initiator, authorized.turnInitiator)
        assertEquals(initiator, authorized.withInstallation(ToolInstallationIdentity("plugin", "instance")).turnInitiator)
        assertTrue(authorized.isScheduledTurn)
        assertNull(authorized.copy().turnInitiator)
        assertNull(base.turnInitiator)
    }

    @Test
    fun structuredMessagesRetainScopeAndRejectUnsupportedActions() {
        val route = MessageRoute(
            "community", "conversation", "account", "author",
            ToolInstallationIdentity("community", "installation"),
            PlatformMessageScene.COMMENT, "content", "thread",
        )
        val reference = MessageReference(route, "child", rootMessageId = "root", parentMessageId = "parent")
        val resource = MediaResourceReference("image", "image/png", scope = route)
        val segments = listOf(
            AgentMessageSegment.Text("hello"),
            AgentMessageSegment.Mention("recipient", "Name"),
            AgentMessageSegment.Emoji("smile"),
            AgentMessageSegment.Link("https://example.org"),
            AgentMessageSegment.Card("title", resource = resource),
            AgentMessageSegment.Location(1.0, 2.0),
            AgentMessageSegment.Forward(listOf(AgentMessage(origin = route, segments = listOf(AgentMessageSegment.Text("nested"))))),
            AgentMessageSegment.Unknown("future"),
        )
        val message = AgentMessage("id", 123, route, reference = reference, segments = segments)
        assertEquals(segments, message.segments)
        assertEquals(route, resource.scope)
        assertEquals("root", message.reference?.rootMessageId)
        val outbound = PlatformOutboundMessage(route, segments.take(2), reference)
        val scene = PlatformSceneCapability(send = true, reply = true, segmentTypes = setOf(PlatformSegmentType.TEXT))
        val capabilities = PlatformCapabilities(scenes = mapOf(PlatformMessageScene.COMMENT to scene))
        assertEquals(PlatformDeliveryFailure.UNSUPPORTED_REPLY, capabilities.outboundRejection(outbound))
        val nested = capabilities.copy(scenes = mapOf(PlatformMessageScene.COMMENT to scene.copy(nestedReply = true)))
        assertEquals(PlatformDeliveryFailure.UNSUPPORTED_MENTION, nested.outboundRejection(outbound))
        val supported = nested.copy(scenes = mapOf(PlatformMessageScene.COMMENT to scene.copy(
            nestedReply = true, segmentTypes = setOf(PlatformSegmentType.TEXT, PlatformSegmentType.MENTION),
        )))
        assertNull(supported.outboundRejection(outbound))
        assertEquals(
            PlatformDeliveryFailure.INVALID_TARGET,
            supported.outboundRejection(outbound.copy(target = route.copy(contentId = "other"))),
        )
        assertEquals(
            PlatformDeliveryFailure.UNSUPPORTED_SCENE,
            PlatformCapabilities().outboundRejection(outbound),
        )
        val otherAccount = route.copy(accountId = "other-account")
        val otherInstallation = route.copy(installationIdentity = ToolInstallationIdentity("community", "replacement"))
        assertEquals(
            PlatformDeliveryFailure.INVALID_TARGET,
            supported.outboundRejection(outbound.copy(target = otherAccount)),
        )
        assertEquals(
            PlatformDeliveryFailure.INVALID_TARGET,
            supported.outboundRejection(outbound.copy(target = otherInstallation)),
        )
        val privateCapabilities = supported.copy(scenes = mapOf(
            PlatformMessageScene.PRIVATE to PlatformSceneCapability(send = true, segmentTypes = setOf(PlatformSegmentType.TEXT)),
        ))
        assertEquals(PlatformDeliveryFailure.UNSUPPORTED_SCENE, privateCapabilities.outboundRejection(outbound))
    }

    @Test
    fun agentMessageCarriesIdentityReferenceAndFiveTypedMediaKinds() {
        val origin = MessageRoute(
            channelId = "qq",
            conversationId = "group-7",
            accountId = "bot-account",
            actorId = "user-9",
        )
        val target = MessageRoute("qq", "group-7", accountId = "bot-account")
        val resource = MediaResourceReference("asset-1", "application/octet-stream", "attachment.bin", 3)
        val message = AgentMessage(
            messageId = "platform-message-11",
            createdAtEpochMillis = 1_800_000_000_000,
            origin = origin,
            target = target,
            reference = MessageReference(target, "quoted-message-4"),
            segments = listOf(
                AgentMessageSegment.Text("question"),
                AgentMessageSegment.Image(resource.copy(resourceId = "image-1", mediaType = "image/jpeg")),
                AgentMessageSegment.Audio(resource.copy(resourceId = "audio-1", mediaType = "audio/ogg")),
                AgentMessageSegment.Video(resource.copy(resourceId = "video-1", mediaType = "video/mp4")),
                AgentMessageSegment.File(resource),
            ),
        )

        assertEquals("platform-message-11", message.messageId)
        assertEquals("user-9", message.origin.actorId)
        assertEquals("group-7", message.target?.conversationId)
        assertEquals("quoted-message-4", message.reference?.messageId)
        assertEquals(5, message.segments.size)
        assertTrue(message.segments[1] is AgentMessageSegment.Image)
        assertTrue(message.segments[2] is AgentMessageSegment.Audio)
        assertTrue(message.segments[3] is AgentMessageSegment.Video)
        assertTrue(message.segments[4] is AgentMessageSegment.File)
    }

    @Test
    fun replySubmissionOrdinalsDisambiguateRepeatedProviderCallIds() {
        val first = ReplySubmissionContext(
            sessionId = "main",
            executionId = "execution-1",
            attemptId = "attempt-1",
            turnSequence = 12,
            toolStepOrdinal = 0,
            toolCallOrdinal = 0,
            toolCallId = "provider-call-1",
        )
        val later = first.copy(toolStepOrdinal = 1)
        val result: ReplySubmissionResult = ReplySubmissionResult.Accepted(listOf("reply-message-1"))

        assertNotEquals(first, later)
        assertEquals(first.toolCallId, later.toolCallId)
        assertTrue(result is ReplySubmissionResult.Accepted)
    }

    @Test
    fun executionControlAndSnapshotRetainStableHostIdentity() {
        val route = MessageRoute("qq", "private:friend-8", "account-2", "friend-8")
        val key = AgentExecutionKey(
            sessionId = "session-3",
            executionId = "execution-5",
            attemptId = "attempt-2",
            turnSequence = 17,
        )
        val initiator = AgentTurnInitiator(route, "message-19")
        val answer = AgentMessage(
            messageId = "message-20",
            origin = route,
            segments = listOf(AgentMessageSegment.Text("Continue")),
        )
        val control = AgentControlRequest(
            executionKey = key,
            controlId = "message-20",
            principal = route,
            action = AgentControlAction.Answer(answer),
        )
        val event = AgentEvent.Snapshot(
            AgentExecutionSnapshot(
                executionKey = key,
                phase = AgentExecutionPhase.WAITING_FOR_ANSWER,
                modelCallCount = 2,
                toolCallCount = 3,
            ),
        )

        assertEquals(route, initiator.route)
        assertEquals("message-19", initiator.messageId)
        assertEquals(key, control.executionKey)
        assertEquals("message-20", control.controlId)
        assertEquals(key.executionId, event.executionId)
        assertEquals(key.attemptId, event.attemptId)
        assertEquals(AgentExecutionPhase.WAITING_FOR_ANSWER, event.value.phase)
        assertEquals(2, event.value.modelCallCount)
        assertEquals(3, event.value.toolCallCount)
    }

    @Test
    fun scheduledTaskOriginIsHostStampedProjectedWithoutRouteAndFailsClosedOnCopies() {
        val route = MessageRoute("qq", "private:friend-8", "account-2", "friend-8")
        val plain = AgentTurnInitiator(route, "message-19")
        assertNull(plain.scheduledTaskManagementOrigin)

        val authorized = plain.withHostScheduledTaskManagementOrigin(
            ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE,
        )
        assertEquals(ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE, authorized.scheduledTaskManagementOrigin)
        assertNull(plain.scheduledTaskManagementOrigin)
        assertNull(authorized.copy().scheduledTaskManagementOrigin)
        assertEquals(
            ScheduledTaskManagementOrigin.APP_MAIN,
            plain.withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.APP_MAIN)
                .scheduledTaskManagementOrigin,
        )
        assertEquals(
            2,
            AgentTurnInitiator::class.java.getConstructor(MessageRoute::class.java, String::class.java).parameterCount,
        )

        val baseContext = ToolExecutionContext(
            sessionId = "main",
            turnSequence = 1,
            attemptId = "attempt-1",
            historyUpperBoundExclusive = 2,
            scope = ToolScope.MAIN_SESSION,
            executionId = "execution-1",
        )
        assertNull(baseContext.scheduledTaskManagementOrigin)
        val enriched = baseContext.withTurnInitiator(authorized)
        assertEquals(ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE, enriched.scheduledTaskManagementOrigin)
        assertEquals(
            ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE,
            enriched.withInstallation(ToolInstallationIdentity("scheduled-tasks", "instance-1"))
                .scheduledTaskManagementOrigin,
        )
        assertNull(enriched.copy().scheduledTaskManagementOrigin)

        val plainAccess = ToolAccessContext(ToolScope.MAIN_SESSION, sessionId = "main")
            .withTurnInitiator(plain)
        assertNull(plainAccess.scheduledTaskManagementOrigin)
        val authorizedAccess = ToolAccessContext(ToolScope.MAIN_SESSION, sessionId = "main")
            .withTurnInitiator(authorized)
        assertEquals(
            ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE,
            authorizedAccess.scheduledTaskManagementOrigin,
        )
        assertNull(authorizedAccess.copy().scheduledTaskManagementOrigin)
        assertEquals(
            ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE,
            authorizedAccess.withInstallation(ToolInstallationIdentity("scheduled-tasks", "instance-1"))
                .scheduledTaskManagementOrigin,
        )
    }

    @Test
    fun legacyPlatformSinkKeepsLiveCallShapeAndBackfillIsExplicit() = runBlocking {
        val route = MessageRoute("qq", "private:friend-8", "account-2", "friend-8")
        val message = AgentMessage(
            messageId = "message-21",
            origin = route,
            segments = listOf(AgentMessageSegment.Text("history")),
        )
        val envelope = PlatformInboundEnvelope(
            message = message,
            processing = PlatformInboundProcessing.TRIGGER_AGENT,
            historyVisibility = PlatformHistoryVisibility.PRIVATE,
        )
        val legacySink: PlatformInboundSink = PlatformInboundSink { PlatformInboundResult.Accepted }
        assertEquals(PlatformInboundResult.Accepted, legacySink.accept(envelope))

        val calls = mutableListOf<Pair<PlatformInboundSource, String?>>()
        val sourceAwareSink = object : PlatformInboundSourceAwareSink {
            override suspend fun accept(
                message: PlatformInboundEnvelope,
                source: PlatformInboundSource,
                policyRevision: String?,
            ): PlatformInboundResult {
                calls += source to policyRevision
                return PlatformInboundResult.Accepted
            }
        }

        assertEquals(PlatformInboundResult.Accepted, sourceAwareSink.accept(envelope))
        assertEquals(
            listOf(PlatformInboundSource.REAL_TIME to null),
            calls,
        )

        val backfillEnvelope = envelope.copy(processing = PlatformInboundProcessing.CONTEXT_ONLY)
        assertEquals(
            PlatformInboundResult.Accepted,
            sourceAwareSink.acceptBackfill(backfillEnvelope, "policy-7"),
        )
        assertEquals(
            listOf(
                PlatformInboundSource.REAL_TIME to null,
                PlatformInboundSource.BACKFILL to "policy-7",
            ),
            calls,
        )

        var missingRevisionRejected = false
        try {
            sourceAwareSink.acceptBackfill(backfillEnvelope, " ")
        } catch (_: IllegalArgumentException) {
            missingRevisionRejected = true
        }
        assertTrue(missingRevisionRejected)

        var triggerBackfillRejected = false
        try {
            sourceAwareSink.acceptBackfill(envelope, "policy-7")
        } catch (_: IllegalArgumentException) {
            triggerBackfillRejected = true
        }
        assertTrue(triggerBackfillRejected)

        val publicGroupScope = PlatformHistoryScope(
            route = MessageRoute("qq", "group:group-4", "account-2"),
            historyVisibility = PlatformHistoryVisibility.GROUP_PUBLIC,
            lastOwnReplyMessageId = "reply-18",
            lastOwnReplyMessageSequence = 37,
        )
        val scopeSnapshot = PlatformHistoryScopeSnapshot(
            verifiedAccountId = "account-2",
            policyRevision = "policy-7",
            scopes = listOf(publicGroupScope),
        )
        assertEquals("account-2", scopeSnapshot.verifiedAccountId)
        assertEquals("policy-7", scopeSnapshot.policyRevision)
        assertEquals("reply-18", scopeSnapshot.scopes.single().lastOwnReplyMessageId)
        assertEquals(37L, scopeSnapshot.scopes.single().lastOwnReplyMessageSequence)
    }

    @Test
    fun optionalQqAutoLoginSettingsDefaultsEnabledWithoutChangingLegacySettingsShape() {
        val legacySettings = QqPlatformSettings(
            allowedPrivateUserIds = setOf("friend-8"),
        )
        val legacySnapshot = QqPlatformSettingsSnapshot(revision = 3, settings = legacySettings)
        val autoLoginSnapshot = QqAutoLoginSettingsSnapshot(revision = 0)

        assertEquals(legacySettings, legacySnapshot.settings)
        assertEquals(3L, legacySnapshot.revision)
        assertTrue(autoLoginSnapshot.enabled)
    }
}
