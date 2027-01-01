package com.elymbot.core.tool

import com.elymbot.core.contract.*
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Test

class CommunityDeliveryTest {
    private val context = CommunityMessageContext("author", "Public post")
    private val action = PlatformActionArguments(MessageRoute("community", "forum", "account"), "comment")

    @Test
    fun onlyDeliveredEffectsAreRecordedAndStorageFailureCannotBeRetried() = runTest {
        var calls = 0
        val recorder: suspend (PlatformActionArguments, CommunityActionReceipt) -> Boolean = { _, _ -> calls++; false }
        val base = ToolExecutionResult("call", ToolResultStatus.FAILED, "original")
        for (outcome in listOf(
            PlatformDeliveryResult.Failed(PlatformDeliveryFailure.INVALID_TARGET, false),
            PlatformDeliveryResult.Unknown(PlatformDeliveryFailure.CONNECTION_LOST),
        )) {
            val result = base.withCommunityDelivery(outcome, context)
            assertSame(result, recordCommunityDelivery(result, action, recorder))
        }
        assertEquals(0, calls)
        val delivered = ToolExecutionResult("call", ToolResultStatus.SUCCESS, "sent")
            .withCommunityDelivery(PlatformDeliveryResult.Delivered("remote"), context)
        val failedRecord = recordCommunityDelivery(delivered, action, recorder)
        assertEquals(1, calls)
        assertEquals(ToolEffectCertainty.APPLIED, failedRecord.executionError?.effectCertainty)
        assertEquals(ToolRetryDisposition.DO_NOT_RETRY, failedRecord.executionError?.retryDisposition)
        assertSame(delivered, recordCommunityDelivery(delivered, action) { _, _ -> true })
    }

    @Test
    fun dispatchWithoutHostAuthorizationIsDenied() = runTest {
        var clicked = false
        val outbound = PlatformOutboundMessage(action.target, listOf(AgentMessageSegment.Text("comment")))
        assertEquals(CommunityDispatchResult.Rejected, outbound.dispatchCommunityAction { clicked = true; true })
        assertFalse(clicked)
    }
}
