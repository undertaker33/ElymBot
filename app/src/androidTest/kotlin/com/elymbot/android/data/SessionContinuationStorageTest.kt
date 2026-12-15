package com.elymbot.android.data

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.core.contract.*
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SessionContinuationStorageTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()

    @Test
    fun checkpointAndFrozenInputSurviveStoreRecreationAndClaimOnce() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        try {
            seedSession(db)
            val request = request()
            val checkpoint = checkpoint(request)
            val writer = RoomSessionContinuationStore(db)
            assertFalse(writer.commit(checkpoint))
            writer.register(request, listOf("attachment"), "inbox")
            assertTrue(writer.commit(checkpoint))
            writer.unregister(request.executionKey)

            val reader = RoomSessionContinuationStore(db)
            val summary = reader.summaries().single()
            assertEquals(request.executionKey, summary.executionKey)
            assertEquals("inbox", summary.platformInboxId)
            assertEquals(AgentContinuationSuspension.WAITING_FOR_ANSWER, summary.suspension)
            val restored = reader.read(request.executionKey)!!
            assertEquals(checkpoint.checkpointId, restored.checkpointId)
            assertEquals(checkpoint.turnInitiator, restored.turnInitiator)
            assertEquals(checkpoint.closedBatches, restored.closedBatches)
            assertEquals("reasoning", restored.closedBatches.single().single().reasoningContent)
            val input = reader.readInput(request.executionKey, checkpoint.checkpointId)!!
            val current = input.restoreCurrentInput { id ->
                assertEquals("attachment", id)
                byteArrayOf(1, 2, 3)
            }
            assertArrayEquals(byteArrayOf(1, 2, 3), (current.content[1] as ModelContentPart.Image).bytes)
            assertEquals(request.persona, input.persona)
            assertNull(reader.readInput(request.executionKey, "old"))
            assertNull(reader.read(request.executionKey.copy(attemptId = "other")))
            assertFalse(reader.discard(request.executionKey, "old"))
            val claims = (1..8).map { async { reader.claim(request.executionKey, checkpoint.checkpointId) } }.awaitAll()
            assertEquals(1, claims.count { it })
            assertNull(reader.read(request.executionKey))
            assertTrue(reader.summaries().isEmpty())
            assertTrue(db.sessionContinuationDao().chunks("session").isEmpty())
        } finally {
            db.close()
        }
    }

    @Test
    fun replacementRejectsOldClaimAndLargeClosedContentIsChunked() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        try {
            seedSession(db)
            val request = request()
            val store = RoomSessionContinuationStore(db)
            store.register(request, listOf("attachment"))
            val first = checkpoint(request)
            assertTrue(store.commit(first))
            val second = first.copy(checkpointId = "second")
            assertTrue(store.commit(second))
            assertFalse(store.claim(request.executionKey, first.checkpointId))
            assertTrue(db.sessionContinuationDao().chunks("session").size > 1)
            assertTrue(store.discard(request.executionKey, second.checkpointId))
            assertFalse(store.discard(request.executionKey, second.checkpointId))
        } finally {
            db.close()
        }
    }

    private suspend fun seedSession(db: ElymBotDatabase) {
        db.personaDao().insert(PersonaEntity(
            "persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0,
        ))
        db.conversationDao().insert(ConversationEntity("session", "MAIN", "persona", null, null, "empty", 1, false, 0, 0))
    }

    private fun request(): AgentRequest {
        val model = ModelReference("service", "model")
        return AgentRequest(
            sessionId = "session", executionId = "execution", attemptId = "attempt", turnSequence = 2,
            historyUpperBoundExclusive = 2, persona = PersonaPrompt("persona", "name", "prompt"),
            primaryModel = ModelSelection(model, ModelCapabilityReport(model, CapabilityStatus.SUPPORTED,
                CapabilityStatus.UNKNOWN, CapabilityStatus.SUPPORTED)),
            currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("hello"),
                ModelContentPart.Image(byteArrayOf(1, 2, 3), "image/png"))),
            toolScope = ToolScope.MAIN_SESSION,
            replySubmitter = ReplySubmitter { error("Unused") },
            turnInitiator = AgentTurnInitiator(MessageRoute("qq", "chat", "account", "actor"), "message"),
        )
    }

    private fun checkpoint(request: AgentRequest) = AgentContinuationCheckpoint(
        checkpointId = "checkpoint", executionKey = request.executionKey, turnInitiator = request.turnInitiator,
        requestFingerprint = "fingerprint", suspension = AgentContinuationSuspension.WAITING_FOR_ANSWER,
        closedBatches = listOf(listOf(ModelMessage(ModelRole.ASSISTANT,
            listOf(ModelContentPart.Text("x".repeat(150_000))), null, emptyList(), "reasoning"))),
        toolBatchSummary = null, modelCallCount = 1, toolCallCount = 0, maxModelCalls = 5, maxToolCalls = 5,
        toolStepOrdinal = 0, replyToolAttempted = false, acceptedReplyCount = 0, acceptedReplyTextSequences = emptyList(),
        acceptedReplyTailSafeToClose = false, unresolvedReplyRejection = false, missingReplyCorrectionUsed = false,
        repairableReplyCorrectionUsed = false, replyCorrectionInstruction = null, contextRecoveryUsed = false,
        closeoutUsed = false, toolCloseoutFailureKind = null, consecutiveToolFailures = 0, repeatedBatchCount = 0,
        failureCorrectionIssued = false, stagnationCorrectionIssued = false, toolLoopCorrectionInstruction = null,
        recentBatchFingerprints = emptyList(), unknownEffectCallFingerprints = emptySet(), acceptedControlIds = emptyList(),
        pendingAskUserSubmissionId = null, pendingAskUserDeliveryConfirmed = false, lastDeliveredAskUserSubmissionId = "ask",
    )
}
