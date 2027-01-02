package com.elymbot.android.session

import com.elymbot.android.data.AgentMessageJson
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformInboundSegmentEntity
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOfficialModelMentionProjectionTest {
    private val appId = "bot-app-id-should-not-reach-model"
    private val installation = ToolInstallationIdentity(QQ_OFFICIAL_PLUGIN_ID, "install-1")
    private val origin = com.elymbot.core.contract.MessageRoute(
        QQ_OFFICIAL_PLUGIN_ID, "group:one", appId, "member-openid", installation, PlatformMessageScene.GROUP,
    )
    private val groupTarget = origin.copy(actorId = null)

    @Test
    fun botOnlyMentionKeepsSelfSemanticsWithoutApplicationId() {
        val source = message(listOf(AgentMessageSegment.Mention(appId, "Visible Bot")))

        val projected = projectQqOfficialSelfMentionForModel(inbox(), source)

        assertEquals(listOf(AgentMessageSegment.Text("@Visible Bot")), projected.segments)
        assertFalse(projected.segments.toString().contains(appId))
        val idOnlyDisplay = projectQqOfficialSelfMentionForModel(
            inbox(), message(listOf(AgentMessageSegment.Mention(appId, appId))),
        )
        assertEquals(listOf(AgentMessageSegment.Text("[The bot was mentioned]")), idOnlyDisplay.segments)
    }

    @Test
    fun bodyAndOtherMemberMentionRemainVisible() {
        val otherMention = AgentMessageSegment.Mention("other-member-openid", "Other Member")
        val source = message(listOf(
            AgentMessageSegment.Text("Please check this"),
            AgentMessageSegment.Mention(appId, "Visible Bot"),
            otherMention,
        ))

        val projected = projectQqOfficialSelfMentionForModel(inbox(), source)

        assertEquals("Please check this", (projected.segments[0] as AgentMessageSegment.Text).value)
        assertEquals("@Visible Bot", (projected.segments[1] as AgentMessageSegment.Text).value)
        assertSame(otherMention, projected.segments[2])
        assertTrue(AgentMessageJson.describe(projected.segments[2]).contains("other-member-openid"))
        assertFalse(AgentMessageJson.describe(projected.segments[1]).contains(appId))
    }

    @Test
    fun admittedContextOnlyHistoryMentionIsProjectedWithoutApplicationId() = runBlocking {
        val row = inbox(PlatformInboundProcessing.CONTEXT_ONLY, target = null)
        val source = message(listOf(AgentMessageSegment.Mention(appId, "Visible Bot")), target = null)
        val segment = PlatformInboundSegmentEntity(
            inboxId = row.id,
            segmentIndex = 7,
            kind = "STRUCTURED",
            textValue = AgentMessageJson.encodeSegment(source.segments.single()).toString(),
            resourceId = null,
            mediaType = null,
            displayName = null,
            declaredSizeBytes = null,
            privatePath = null,
            byteSize = null,
            projectionStatus = "NOT_PROJECTED",
        )

        val projected = projectHistorySegments(
            listOf(segment),
            describe = { null },
            modelInbox = row,
            modelMessage = source,
        )

        assertTrue(projected.contains("@Visible Bot"))
        assertFalse(projected.contains(appId))
    }

    @Test
    fun nonQqAndUnmatchedRoutesStayUnchanged() {
        val source = message(listOf(AgentMessageSegment.Mention(appId, "Visible Bot")))
        val withoutTarget = source.copy(target = null)
        val mismatchedRoute = source.copy(origin = origin.copy(conversationId = "group:other"))

        assertSame(source, projectQqOfficialSelfMentionForModel(inbox().copy(pluginId = "qq"), source))
        assertSame(withoutTarget, projectQqOfficialSelfMentionForModel(inbox(), withoutTarget))
        assertSame(mismatchedRoute, projectQqOfficialSelfMentionForModel(inbox(), mismatchedRoute))
    }

    private fun message(
        segments: List<AgentMessageSegment>,
        target: com.elymbot.core.contract.MessageRoute? = groupTarget,
    ) = AgentMessage("raw-group-message", origin = origin, target = target, segments = segments)

    private fun inbox(
        processing: PlatformInboundProcessing = PlatformInboundProcessing.TRIGGER_AGENT,
        target: com.elymbot.core.contract.MessageRoute? = groupTarget,
    ) = PlatformInboundInboxEntity(
        id = "inbox-1",
        pluginId = QQ_OFFICIAL_PLUGIN_ID,
        installationInstanceId = installation.instanceId,
        channelId = QQ_OFFICIAL_PLUGIN_ID,
        accountId = appId,
        conversationId = origin.conversationId,
        actorId = origin.actorId.orEmpty(),
        messageId = "raw-group-message",
        sessionId = "session-1",
        processing = processing.name,
        historyVisibility = PlatformHistoryVisibility.GROUP_MEMBER.name,
        policyRevision = 1,
        status = if (processing == PlatformInboundProcessing.CONTEXT_ONLY) "STORED_CONTEXT" else "QUEUED",
        text = "",
        targetChannelId = target?.channelId,
        targetConversationId = target?.conversationId,
        targetAccountId = target?.accountId,
        targetActorId = target?.actorId,
        referenceMessageId = null,
        turnSequence = 1,
        receivedAtEpochMillis = 1,
        updatedAtEpochMillis = 1,
    )
}
