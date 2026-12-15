package com.elymbot.android.session

import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformRuntimePhase
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class QqHistoryRecoveryPolicyTest {
    @Test
    fun historyWaitsForConnectedAccountAndRejectsChangedAccount() {
        assertEquals(
            PlatformAccountGate.WAITING_FOR_ACCOUNT,
            platformHistoryRestoreGate(PlatformRuntimePhase.CONNECTING, "42", "42"),
        )
        assertEquals(
            PlatformAccountGate.WAITING_FOR_ACCOUNT,
            platformHistoryRestoreGate(PlatformRuntimePhase.CONNECTED, null, "42"),
        )
        assertEquals(
            PlatformAccountGate.MATCH,
            platformHistoryRestoreGate(PlatformRuntimePhase.CONNECTED, "42", "42"),
        )
        assertEquals(
            PlatformAccountGate.ACCOUNT_CHANGED,
            platformHistoryRestoreGate(PlatformRuntimePhase.CONNECTING, "43", "42"),
        )
    }

    @Test
    fun contextCannotTriggerAndLiveTriggerCanReplaceOnlyContext() {
        val context = PlatformInboundInboxEntity(
            id = "context", pluginId = "qq", installationInstanceId = "install", channelId = "qq",
            accountId = "42", conversationId = "group:100", actorId = "7", messageId = "message",
            sessionId = "group-session", processing = "CONTEXT_ONLY", historyVisibility = "GROUP_PUBLIC",
            policyRevision = 1, status = "STORED_CONTEXT", text = "hello",
            targetChannelId = null, targetConversationId = null, targetAccountId = null,
            targetActorId = null, referenceMessageId = null, turnSequence = null,
            receivedAtEpochMillis = 1, updatedAtEpochMillis = 1,
        )
        val trigger = context.copy(id = "trigger", processing = "TRIGGER_AGENT", conversationId = "group:100:member:7")
        assertFalse(isDuplicateGroupHistoryCopy(emptyList(), PlatformInboundProcessing.CONTEXT_ONLY))
        assertTrue(isDuplicateGroupHistoryCopy(listOf(context), PlatformInboundProcessing.CONTEXT_ONLY))
        assertFalse(isDuplicateGroupHistoryCopy(listOf(context), PlatformInboundProcessing.TRIGGER_AGENT))
        assertTrue(isDuplicateGroupHistoryCopy(listOf(trigger), PlatformInboundProcessing.CONTEXT_ONLY))
        assertTrue(isDuplicateGroupHistoryCopy(listOf(trigger), PlatformInboundProcessing.TRIGGER_AGENT))
    }
}
