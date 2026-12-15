package com.elymbot.android.session

import com.elymbot.android.data.PlatformInboundSegmentEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.core.contract.AgentSupplementalContext
import com.elymbot.core.contract.AgentSupplementalContextMessage
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AuthorizedHistoryImagesTest {
    private fun inbox(id: String, time: Long) = PlatformInboundInboxEntity(
        id = id, pluginId = "qq", installationInstanceId = "install", channelId = "qq",
        accountId = "42", conversationId = "private:7", actorId = "7", messageId = id,
        sessionId = "main", processing = "CONTEXT_ONLY", historyVisibility = "PRIVATE",
        policyRevision = 1, status = "STORED_CONTEXT", text = "text$id",
        targetChannelId = null, targetConversationId = null, targetAccountId = null,
        targetActorId = null, referenceMessageId = null, turnSequence = null,
        receivedAtEpochMillis = time, updatedAtEpochMillis = time,
    )

    @Test
    fun frozenDescriptionsRequireTheSameAuthorizedRowsInOrder() {
        val first = inbox("a", 1)
        val second = inbox("b", 2)
        val frozen = listOf(AgentSupplementalContext("QQ private:7", listOf(
            AgentSupplementalContextMessage("7", "texta[Image locator=token; description: frozen]", 1),
            AgentSupplementalContextMessage("7", "textb", 2),
        )))
        assertEquals(listOf("a", "b"), matchFrozenHistoryContext("QQ private:7", listOf(first, second), frozen, listOf("a", "b")))
        assertNull(matchFrozenHistoryContext("QQ private:7", listOf(second), frozen, listOf("a", "b")))
        assertNull(matchFrozenHistoryContext("QQ private:7", listOf(second, first), frozen, listOf("a", "b")))
        assertNull(matchFrozenHistoryContext("other", listOf(first, second), frozen, listOf("a", "b")))
        assertNull(matchFrozenHistoryContext("QQ private:7", listOf(first, second), frozen, emptyList()))
    }

    @Test
    fun legacyTextMustMatchAnUnambiguousAuthorizedRow() {
        val row = inbox("a", 1)
        val frozen = listOf(AgentSupplementalContext("QQ private:7", listOf(
            AgentSupplementalContextMessage("7", "texta", 1),
        )))
        assertEquals(listOf("a"), matchFrozenHistoryContext("QQ private:7", listOf(row), frozen, emptyList()))
        assertNull(matchFrozenHistoryContext("QQ private:7", listOf(row, row.copy(id = "b")), frozen, emptyList()))
    }

    private fun segment(index: Int, kind: String) = PlatformInboundSegmentEntity(
        inboxId = "inbox",
        segmentIndex = index,
        kind = kind,
        textValue = if (kind == "TEXT") "text$index" else null,
        resourceId = null,
        mediaType = if (kind == "IMAGE") "image/png" else null,
        displayName = null,
        declaredSizeBytes = null,
        privatePath = if (kind == "IMAGE") "private/$index" else null,
        byteSize = null,
        projectionStatus = "READY",
    )

    @Test
    fun projectsImagesIndependentlyInSegmentOrderAndKeepsFailedLocator() = runBlocking {
        val described = mutableListOf<Int>()
        val text = projectHistorySegments(
            listOf(segment(3, "IMAGE"), segment(0, "TEXT"), segment(2, "IMAGE"), segment(1, "TEXT")),
        ) {
            described += it.segmentIndex
            if (it.segmentIndex == 2) "first image" else null
        }
        assertEquals(listOf(2, 3), described)
        assertEquals(
            "text0text1[Image locator=${historyImageLocator("inbox", 2)}; description: first image]" +
                "[Image locator=${historyImageLocator("inbox", 3)}]",
            text,
        )
        assertFalse(text.contains("private/"))
        assertTrue(historyImageLocator("inbox", 2).matches(Regex("[A-Za-z0-9_-]{1,256}")))
        assertFalse(historyImageLocator("inbox", 2) == historyImageLocator("other", 2))
    }

    @Test
    fun gatewayReceivesOneImageAndFailuresRemainRecoverable() = runBlocking {
        val requests = mutableListOf<ModelRequest>()
        var fail = false
        val gateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String) = emptyList<String>()
            override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("unused")
            override suspend fun complete(request: ModelRequest): ModelResponse {
                requests += request
                if (fail) error("unavailable")
                return ModelResponse(" a picture ", ModelFinishReason.STOP)
            }
        }
        val model = ModelReference("service", "vision")
        val image = ModelContentPart.Image(byteArrayOf(1), "image/png")
        assertEquals("a picture", describeHistoryImage(gateway, model, image))
        assertEquals(1, requests.single().messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Image>().size)
        fail = true
        assertNull(describeHistoryImage(gateway, model, image))
        assertNull(describeHistoryImage(gateway, null, image))
    }

    @Test(expected = CancellationException::class)
    fun cancellationPropagates() = runBlocking {
        val gateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String) = emptyList<String>()
            override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("unused")
            override suspend fun complete(request: ModelRequest): ModelResponse = throw CancellationException()
        }
        describeHistoryImage(gateway, ModelReference("service", "vision"), ModelContentPart.Image(byteArrayOf(1), "image/png"))
        Unit
    }
}
