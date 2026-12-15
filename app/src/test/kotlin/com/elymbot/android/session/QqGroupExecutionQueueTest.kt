package com.elymbot.android.session

import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqGroupExecutionQueueTest {
    private val identity = ToolInstallationIdentity("qq", "install")

    private fun inbound(actor: String, id: String, status: String = "QUEUED") = PlatformInboundInboxEntity(
        id = id,
        pluginId = "qq",
        installationInstanceId = "install",
        channelId = "qq",
        accountId = "42",
        conversationId = "group:100:member:$actor",
        actorId = actor,
        messageId = "message-$id",
        sessionId = "session-$actor",
        processing = "TRIGGER_AGENT",
        historyVisibility = "GROUP_MEMBER",
        policyRevision = 1,
        status = status,
        text = "text",
        targetChannelId = "qq",
        targetConversationId = "group:100",
        targetAccountId = "42",
        targetActorId = actor,
        referenceMessageId = null,
        turnSequence = null,
        receivedAtEpochMillis = 0,
        updatedAtEpochMillis = 0,
    )

    private fun scope(item: PlatformInboundInboxEntity, groups: Set<String> = setOf("100")) =
        qqGroupExecutionScope(item, identity, "42", groups)

    @Test
    fun sharingRequiresCurrentAuthenticatedInstallationAccountAndEnabledGroup() {
        val a = inbound("1", "a")
        val b = inbound("2", "b")
        assertEquals(scope(a), scope(b))
        assertNull(scope(a, emptySet()))
        assertNull(qqGroupExecutionScope(a, identity, "43", setOf("100")))
        assertNull(qqGroupExecutionScope(a, ToolInstallationIdentity("qq", "other"), "42", setOf("100")))
        assertNull(scope(a.copy(conversationId = "group:100:member:2")))
        assertNull(scope(a.copy(historyVisibility = "GROUP_PUBLIC", processing = "CONTEXT_ONLY")))
        assertNull(scope(a.copy(conversationId = "private:1")))
        assertTrue(scope(a) != scope(a.copy(conversationId = "group:101:member:1"), setOf("101")))
        assertTrue(
            scope(a) != qqGroupExecutionScope(
                a.copy(accountId = "43"), identity, "43", setOf("100"),
            ),
        )
    }

    @Test
    fun queueUsesHostProvidedOrderAndRunningBlocksOtherMembers() {
        val a = inbound("1", "a", "RUNNING")
        val b = inbound("2", "b").copy(receivedAtEpochMillis = 1)
        val c = inbound("3", "c").copy(receivedAtEpochMillis = 0)
        assertFalse(canStartQqGroupTrigger(b, listOf(a, b, c)))
        assertTrue(canStartQqGroupTrigger(b, listOf(b, c)))
        assertFalse(canStartQqGroupTrigger(c, listOf(b, c)))
        assertFalse(canStartQqGroupTrigger(b, emptyList()))
    }

    @Test
    fun onlyTheOriginalMemberInTheSameSessionCanControlTheTurn() {
        val a = inbound("1", "a", "RUNNING")
        val initiator = AgentTurnInitiator(MessageRoute("qq", a.conversationId, "42", "1"), a.messageId)
        val followUp = inbound("1", "follow-up")
        val b = inbound("2", "b")
        fun allowed(candidate: PlatformInboundInboxEntity, original: AgentTurnInitiator? = initiator) =
            isAuthorizedQqMemberTurnControl(a, candidate, original, identity, "42")
        assertTrue(allowed(followUp))
        assertFalse(allowed(b))
        assertFalse(allowed(followUp.copy(sessionId = b.sessionId)))
        assertFalse(allowed(followUp.copy(installationInstanceId = "other")))
        assertFalse(allowed(followUp.copy(status = "STORED_CONTEXT", processing = "CONTEXT_ONLY")))
        assertFalse(allowed(followUp, initiator.copy(messageId = "other")))
        assertFalse(allowed(followUp, null))
        assertFalse(isAuthorizedQqMemberTurnControl(a, followUp, initiator, identity, "43"))
    }
}
