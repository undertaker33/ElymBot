package com.elymbot.android.data

import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.HistoryTurnRange
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.context.ContextBudget
import com.elymbot.core.context.ContextCompactionNoChangeReason
import com.elymbot.core.context.ContextCompactionResult
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.context.ContextOperationRequest
import com.elymbot.core.context.DefaultModelContextBudgetProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class JsonlSessionHistoryStoreTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun scopedSummariesCannotReadReplaceOrCoverOtherScopes() = runBlocking {
        val root = temporaryFolder.newFolder("scoped-summary")
        val history = store(root)
        for ((sequence, scope) in listOf(1L to "public-a", 2L to "public-b", 3L to null)) {
            history.appendTurnState("main", sequence, "COMPLETED")
            history.appendMessage(message("u$sequence", sequence, 0, "USER", "input").copy(visibilityScopeId = scope))
            history.appendMessage(message("a$sequence", sequence, 1, "ASSISTANT", "reply").copy(visibilityScopeId = scope))
        }
        val candidate = HistorySummaryCandidate("main", 1, 1, "summary", visibilityScopeId = "public-a")
        val first = history.commitScoped(candidate) as SummaryCommitResult.Committed
        assertTrue(history.read("main", 4).isEmpty())
        assertTrue(history.readScoped("main", 4, "public-b").isEmpty())
        assertEquals(listOf(first.summary), store(root).readScoped("main", 4, "public-a"))
        assertTrue(history.commitScoped(candidate.copy(toTurnInclusive = 2, replacesSummaryIds = setOf(first.summary.id)))
            is SummaryCommitResult.RejectedStaleCoverage)
        assertTrue(history.commitScoped(candidate.copy(visibilityScopeId = "public-b", replacesSummaryIds = setOf(first.summary.id)))
            is SummaryCommitResult.RejectedStaleCoverage)
        val page = history.read(HistoryReadRequest("main", 4, pageSize = 20, tokenBudget = 100, visibilityScopeId = "public-a"))
        assertEquals(listOf("u1", "a1"), page.records.map { it.messageId })
    }

    @Test
    fun toolTracesSurviveReopenAndAreRemovedAtCheckpointBoundary() = runBlocking {
        val root = temporaryFolder.newFolder("tool-traces")
        val history = store(root)
        val first = SessionToolTraceStep(
            sessionId = "main", turnSequence = 1, id = "execution:attempt:0:0",
            executionId = "execution", attemptId = "attempt", stepOrdinal = 0, callOrdinal = 0,
            toolName = "ReadFile", state = "Running", createdAt = 1,
            argumentsSummary = "limit=10",
        )
        history.appendToolTrace(first)
        val completed = first.copy(state = "Succeeded", artifactRefId = "a".repeat(32))
        history.appendToolTrace(completed)
        history.appendToolTrace(completed)
        history.appendCheckpoint(SessionHistoryCheckpoint("point", "main", 1, 1, 1, 1))
        val later = first.copy(turnSequence = 2, id = "other:attempt:0:0", executionId = "other")
        history.appendToolTrace(later)
        val reopened = store(root)
        assertEquals(listOf(completed, later), reopened.toolTraces("main"))
        assertTrue(reopened.toolTraces("other-session").isEmpty())
        assertTrue(reopened.messages("main").isEmpty())
        reopened.restoreCheckpoint("main", "point")
        assertEquals(listOf(completed), store(root).toolTraces("main"))
        reopened.truncateAfter("main", 0)
        assertTrue(store(root).toolTraces("main").isEmpty())
    }

    @Test
    fun appendIsIdempotentAcrossReopenRepairsTailAndPagesWithoutOverlap() = runBlocking {
        val root = temporaryFolder.newFolder("session-history")
        val firstStore = store(root)
        firstStore.appendTurnState("main", 1, "COMPLETED")
        firstStore.appendTurnState("main", 2, "INTERRUPTED")
        val messages = listOf(
            message("u1", 1, 0, "USER", "first input"),
            message("a1", 1, 1, "ASSISTANT", "first answer"),
            message("u2", 2, 0, "USER", "second input"),
        )
        messages.forEach { assertTrue(firstStore.appendMessage(it)) }

        val duplicateResults = (1..8).map {
            async(Dispatchers.Default) { firstStore.appendMessage(messages.last()) }
        }.awaitAll()
        assertEquals(0, duplicateResults.count { it })

        val log = root.listFiles()!!.single()
        val validLength = log.length()
        log.appendText("{\"version\":1")

        val reopenedStore = store(root)
        val firstPage = reopenedStore.read(
            HistoryReadRequest(
                sessionId = "main",
                upperBoundExclusive = 3,
                direction = HistoryDirection.NEWEST_TO_OLDEST,
                pageSize = 2,
                tokenBudget = 64,
            ),
        )
        assertEquals(listOf("a1", "u2"), firstPage.records.map { it.messageId })
        assertTrue(firstPage.hasMore)
        assertEquals(1L, firstPage.continuation?.turnSequence)
        assertEquals(1, firstPage.continuation?.messageIndex)

        val secondPage = reopenedStore.read(
            HistoryReadRequest(
                sessionId = "main",
                upperBoundExclusive = 3,
                direction = HistoryDirection.NEWEST_TO_OLDEST,
                cursor = firstPage.continuation,
                pageSize = 2,
                tokenBudget = 64,
            ),
        )
        assertEquals(listOf("u1"), secondPage.records.map { it.messageId })
        assertFalse(secondPage.hasMore)
        assertEquals(validLength, log.length())
        assertEquals(messages, reopenedStore.messages("main"))
    }

    @Test
    fun summaryCommitReplacementIsIdempotentAndCheckpointTruncateDropsLaterFacts() = runBlocking {
        val root = temporaryFolder.newFolder("summary-history")
        val store = store(root)
        (1L..2L).forEach { sequence ->
            store.appendTurnState("session-a", sequence, "COMPLETED")
            store.appendMessage(message("u$sequence", sequence, 0, "USER", "input $sequence", "session-a"))
            store.appendMessage(message("a$sequence", sequence, 1, "ASSISTANT", "answer $sequence", "session-a"))
            store.appendCheckpoint(
                SessionHistoryCheckpoint(
                    id = "checkpoint-$sequence",
                    sessionId = "session-a",
                    displayNumber = sequence.toInt(),
                    boundaryTurnSequence = sequence,
                    creationOrder = sequence,
                    createdAtEpochMillis = sequence * 100,
                ),
            )
        }
        store.appendCheckpoint(
            SessionHistoryCheckpoint("empty", "session-a", 3, 0, 3, 50),
        )
        val candidate = HistorySummaryCandidate(
            sessionId = "session-a",
            fromTurnInclusive = 1,
            toTurnInclusive = 2,
            text = "condensed history",
        )
        val committed = store.commit(candidate) as com.elymbot.core.contract.SummaryCommitResult.Committed
        val retried = store.commit(candidate) as com.elymbot.core.contract.SummaryCommitResult.Committed
        assertEquals(committed.summary, retried.summary)

        val replaced = store.commit(
            candidate.copy(
                text = "replaced history",
                replacesSummaryIds = setOf(committed.summary.id),
            ),
        ) as com.elymbot.core.contract.SummaryCommitResult.Committed
        assertEquals(listOf(replaced.summary), store.read("session-a", 3))

        val removedMessages = store.truncateAfter("session-a", boundaryTurnInclusive = 1)
        assertEquals(listOf("u2", "a2"), removedMessages.map { it.id })
        assertEquals(listOf("u1", "a1"), store.messages("session-a").map { it.id })
        assertEquals(listOf("checkpoint-1", "empty"), store.checkpoints("session-a").map { it.id })
        assertTrue(store.read("session-a", 3).isEmpty())
    }

    @Test
    fun summaryCommitAcceptsCompletedTurnsAcrossRollbackSequenceGap() = runBlocking {
        val store = store(temporaryFolder.newFolder("rollback-gap"))
        store.appendTurnState("main", 1, "COMPLETED")
        store.appendMessage(message("u1", 1, 0, "USER", "input 1"))
        store.appendMessage(message("a1", 1, 1, "ASSISTANT", "answer 1"))
        store.appendTurnState("main", 2, "COMPLETED")
        store.appendMessage(message("u2", 2, 0, "USER", "rolled back input"))
        store.appendMessage(message("a2", 2, 1, "ASSISTANT", "rolled back answer"))
        store.truncateAfter("main", boundaryTurnInclusive = 1)

        store.appendTurnState("main", 3, "INTERRUPTED")
        store.appendMessage(message("u3", 3, 0, "USER", "input 3"))
        store.appendMessage(message("a3", 3, 1, "ASSISTANT", "answer 3"))
        val candidate = HistorySummaryCandidate(
            sessionId = "main",
            fromTurnInclusive = 1,
            toTurnInclusive = 3,
            text = "turns 1 through 3",
        )

        assertTrue(store.commit(candidate) is SummaryCommitResult.RejectedStaleCoverage)
        store.appendTurnState("main", 3, "COMPLETED")
        assertTrue(store.commit(candidate) is SummaryCommitResult.Committed)
        assertTrue(
            store.commit(candidate.copy(fromTurnInclusive = 2)) is SummaryCommitResult.RejectedStaleCoverage,
        )
    }

    @Test
    fun retryCoverageAllowsCompactionThroughAnsweredFailedTurnsAndStopsAtUncoveredTurn() = runBlocking {
        val root = temporaryFolder.newFolder("retry-coverage-compaction")
        val store = store(root)
        val inputOne = "failed input one " + "a".repeat(180)
        val inputTwo = "failed input two " + "b".repeat(180)
        val retryInput = "retry input three " + "c".repeat(180)
        val retryReply = "retry reply " + "d".repeat(2_400)
        val unansweredInput = "unretried failed input four"

        store.appendTurnState("main", 1, "FAILED")
        store.appendMessage(message("u1", 1, 0, "USER", inputOne))
        store.appendTurnState("main", 2, "FAILED")
        store.appendMessage(message("u2", 2, 0, "USER", inputTwo))
        store.appendMessage(message("u3", 3, 0, "USER", retryInput))
        store.appendMessage(message("a3", 3, 1, "ASSISTANT", retryReply))
        store.appendTurnState(
            "main",
            3,
            "COMPLETED",
            answeredInputTurnSequences = setOf(1L, 2L),
        )
        store.appendTurnState("main", 4, "FAILED")
        store.appendMessage(message("u4", 4, 0, "USER", unansweredInput))
        val originalMessages = store.messages("main")

        val linkedHistory = store.read(
            HistoryReadRequest(
                sessionId = "main",
                upperBoundExclusive = 5,
                direction = HistoryDirection.OLDEST_TO_NEWEST,
                pageSize = 32,
                tokenBudget = 4_000,
            ),
        ).records
        assertEquals(3L, linkedHistory.single { it.messageId == "u1" }.answeredByReplyTurnSequence)
        assertEquals(3L, linkedHistory.single { it.messageId == "u2" }.answeredByReplyTurnSequence)
        assertTrue(linkedHistory.single { it.messageId == "u4" }.answeredByReplyTurnSequence == null)

        assertEquals(
            SummaryCommitResult.RejectedStaleCoverage,
            store.commit(HistorySummaryCandidate("main", 1, 2, "candidate without its reply")),
        )
        assertEquals(
            SummaryCommitResult.RejectedStaleCoverage,
            store.commit(HistorySummaryCandidate("main", 1, 4, "candidate crosses unretried failure")),
        )

        val operationRequest = ContextOperationRequest(
            sessionId = "main",
            historyUpperBoundExclusive = 5,
            model = ModelReference("test-service", "test-model"),
            persona = PersonaPrompt("test-persona", "Test persona", ""),
        )
        var limitedBudgetCalls = 0
        val limitedBudgetGateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = emptyList()

            override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.UNKNOWN,
                vision = CapabilityStatus.UNKNOWN,
                structuredToolCalls = CapabilityStatus.UNKNOWN,
            )

            override suspend fun complete(request: ModelRequest): ModelResponse {
                limitedBudgetCalls += 1
                return ModelResponse("This linked group should not fit.", ModelFinishReason.STOP)
            }
        }
        val limitedBudgetResult = ContextCompiler(
            historyReader = store,
            summaryStore = store,
            modelGateway = limitedBudgetGateway,
            budgetProvider = DefaultModelContextBudgetProvider(
                ContextBudget(
                    contextWindowTokens = 1_200,
                    outputReserveTokens = 300,
                    safetyMarginTokens = 300,
                    recentCompleteTurnsToKeep = 0,
                ),
            ),
        ).compactHistory(operationRequest)
        assertEquals(
            ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.NO_SAFE_PREFIX),
            limitedBudgetResult,
        )
        assertEquals("An oversized reply-linked group must not be split before summary creation", 0, limitedBudgetCalls)
        assertTrue(store.read("main", 5).isEmpty())

        val summaryRequests = mutableListOf<ModelRequest>()
        val gateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = emptyList()

            override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.UNKNOWN,
                vision = CapabilityStatus.UNKNOWN,
                structuredToolCalls = CapabilityStatus.UNKNOWN,
            )

            override suspend fun complete(request: ModelRequest): ModelResponse {
                summaryRequests += request
                return ModelResponse("Earlier failed inputs and their successful retry reply.", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            historyReader = store,
            summaryStore = store,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 0)),
        )
        val result = compiler.compactHistory(operationRequest)

        assertTrue(result is ContextCompactionResult.Compacted)
        val compacted = result as ContextCompactionResult.Compacted
        assertEquals(1L, compacted.fromTurnInclusive)
        assertEquals(3L, compacted.toTurnInclusive)
        assertEquals(1, summaryRequests.size)
        val summaryInput = summaryRequests.single().messages
            .flatMap { it.content }
            .filterIsInstance<com.elymbot.core.contract.ModelContentPart.Text>()
            .joinToString("\n") { it.value }
        assertTrue(summaryInput.contains(inputOne))
        assertTrue(summaryInput.contains(inputTwo))
        assertTrue(summaryInput.contains(retryReply))
        assertFalse(summaryInput.contains(unansweredInput))
        assertEquals(originalMessages, store.messages("main"))
        assertEquals(listOf("u1", "u2", "u3", "a3", "u4"), store.messages("main").map { it.id })
        assertEquals(1, store.read("main", 5).size)
        assertEquals(1L, store.read("main", 5).single().fromTurnInclusive)
        assertEquals(3L, store.read("main", 5).single().toTurnInclusive)

        val turnStateEvents = root.listFiles().orEmpty().single().readLines()
            .filter { it.contains("\"type\":\"turn_state\"") }
        assertEquals(1, turnStateEvents.count { it.contains("\"turnSequence\":1") && it.contains("\"status\":\"FAILED\"") })
        assertEquals(1, turnStateEvents.count { it.contains("\"turnSequence\":2") && it.contains("\"status\":\"FAILED\"") })
    }

    @Test
    fun retryCoverageRequiresCompletedNonSilentAssistantReplyAndStaysSessionScoped() = runBlocking {
        val store = store(temporaryFolder.newFolder("retry-coverage-scope"))
        store.appendTurnState("main", 1, "FAILED")
        store.appendMessage(message("main-u1", 1, 0, "USER", "main failed input"))
        store.appendTurnState("main", 2, "COMPLETED")
        store.appendMessage(message("main-u2", 2, 0, "USER", "ordinary later input"))
        store.appendMessage(message("main-a2", 2, 1, "ASSISTANT", "ordinary later reply"))
        store.appendTurnState("main", 3, "FAILED")
        store.appendMessage(message("main-u3", 3, 0, "USER", "failed retry input"))
        store.appendTurnState("main", 4, "COMPLETED", successfulSilence = true)
        store.appendMessage(message("main-u4", 4, 0, "USER", "successful silent input"))

        store.appendTurnState("other", 1, "FAILED")
        store.appendMessage(message("other-u1", 1, 0, "USER", "other session failed input", "other"))
        store.appendMessage(message("other-u2", 2, 0, "USER", "other session retry input", "other"))
        store.appendMessage(message("other-a2", 2, 1, "ASSISTANT", "other session retry reply", "other"))
        store.appendTurnState("other", 2, "COMPLETED", answeredInputTurnSequences = setOf(1L))

        store.appendTurnState("no-reply", 1, "FAILED")
        store.appendMessage(message("no-reply-u1", 1, 0, "USER", "source with no reply", "no-reply"))
        store.appendMessage(message("no-reply-u2", 2, 0, "USER", "completion without assistant", "no-reply"))
        store.appendTurnState("no-reply", 2, "COMPLETED", answeredInputTurnSequences = setOf(1L))

        val mainHistory = store.read(
            HistoryReadRequest("main", 5, direction = HistoryDirection.OLDEST_TO_NEWEST, pageSize = 16, tokenBudget = 1_000),
        ).records
        val otherHistory = store.read(
            HistoryReadRequest("other", 3, direction = HistoryDirection.OLDEST_TO_NEWEST, pageSize = 16, tokenBudget = 1_000),
        ).records
        val noReplyHistory = store.read(
            HistoryReadRequest("no-reply", 3, direction = HistoryDirection.OLDEST_TO_NEWEST, pageSize = 16, tokenBudget = 1_000),
        ).records
        assertTrue(mainHistory.single { it.messageId == "main-u1" }.answeredByReplyTurnSequence == null)
        assertTrue(mainHistory.single { it.messageId == "main-u3" }.answeredByReplyTurnSequence == null)
        assertTrue(mainHistory.single { it.messageId == "main-u4" }.answeredByReplyTurnSequence == null)
        assertTrue(mainHistory.single { it.messageId == "main-u4" }.successfulSilence)
        assertEquals(2L, otherHistory.single { it.messageId == "other-u1" }.answeredByReplyTurnSequence)
        assertTrue(noReplyHistory.single { it.messageId == "no-reply-u1" }.answeredByReplyTurnSequence == null)
    }

    @Test
    fun stoppedInputRemainsStoppedWhileAnExplicitSuccessfulReplyMakesItCompactable() = runBlocking {
        val root = temporaryFolder.newFolder("stopped-input-coverage")
        val store = store(root)
        val stoppedInput = "stopped input was included in a later successful model request " + "s".repeat(200)
        val replyText = "successful reply to the stopped input " + "r".repeat(200)
        val uncoveredStoppedInput = "a stopped input without a later reply"

        store.appendTurnState("main", 1, "STOPPED")
        store.appendMessage(message("u1", 1, 0, "USER", stoppedInput))
        store.appendMessage(message("u2", 2, 0, "USER", "replying turn input"))
        store.appendMessage(message("a2", 2, 1, "ASSISTANT", replyText))
        store.appendTurnState("main", 2, "COMPLETED", answeredInputTurnSequences = setOf(1L))
        store.appendTurnState("main", 3, "STOPPED")
        store.appendMessage(message("u3", 3, 0, "USER", uncoveredStoppedInput))
        val originalMessages = store.messages("main")

        val linkedHistory = store.read(
            HistoryReadRequest(
                sessionId = "main",
                upperBoundExclusive = 4,
                direction = HistoryDirection.OLDEST_TO_NEWEST,
                pageSize = 16,
                tokenBudget = 2_000,
            ),
        ).records
        assertEquals(2L, linkedHistory.single { it.messageId == "u1" }.answeredByReplyTurnSequence)
        assertTrue(linkedHistory.single { it.messageId == "u1" }.status == com.elymbot.core.contract.HistoryMessageStatus.COMPLETE)
        assertTrue(linkedHistory.single { it.messageId == "u3" }.answeredByReplyTurnSequence == null)

        val gateway = object : ModelGateway {
            override suspend fun listModels(serviceId: String): List<String> = emptyList()

            override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
                model = model,
                availability = CapabilityStatus.UNKNOWN,
                vision = CapabilityStatus.UNKNOWN,
                structuredToolCalls = CapabilityStatus.UNKNOWN,
            )

            override suspend fun complete(request: ModelRequest): ModelResponse =
                ModelResponse("A stopped input with its successful reply.", ModelFinishReason.STOP)
        }
        val result = ContextCompiler(
            historyReader = store,
            summaryStore = store,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 0)),
        ).compactHistory(
            ContextOperationRequest(
                sessionId = "main",
                historyUpperBoundExclusive = 4,
                model = ModelReference("test-service", "test-model"),
                persona = PersonaPrompt("test-persona", "Test persona", ""),
            ),
        )

        assertTrue(result is ContextCompactionResult.Compacted)
        val compacted = result as ContextCompactionResult.Compacted
        assertEquals(1L, compacted.fromTurnInclusive)
        assertEquals(2L, compacted.toTurnInclusive)
        assertEquals(originalMessages, store.messages("main"))
        assertEquals(1L, store.read("main", 4).single().fromTurnInclusive)
        assertEquals(2L, store.read("main", 4).single().toTurnInclusive)
        assertTrue(
            store.commit(HistorySummaryCandidate("main", 3, 3, "uncovered stopped input")) is
                SummaryCommitResult.RejectedStaleCoverage,
        )

        val turnStateEvents = root.listFiles().orEmpty().single().readLines()
            .filter { it.contains("\"type\":\"turn_state\"") }
        assertEquals(1, turnStateEvents.count { it.contains("\"turnSequence\":1") && it.contains("\"status\":\"STOPPED\"") })
        assertEquals(1, turnStateEvents.count { it.contains("\"turnSequence\":3") && it.contains("\"status\":\"STOPPED\"") })
    }

    @Test
    fun appendAllowsPhysicalTurnOrderToDifferFromTranscriptOrder() = runBlocking {
        val store = store(temporaryFolder.newFolder("out-of-order-append"))
        val laterUser = message("u2", 2, 0, "USER", "input 2")
        assertTrue(store.appendMessage(laterUser))
        assertTrue(store.appendMessage(message("a1", 1, 1, "ASSISTANT", "answer 1")))
        assertTrue(store.appendMessage(message("u1", 1, 0, "USER", "input 1")))
        assertFalse(store.appendMessage(laterUser))

        var idCollisionRejected = false
        try {
            store.appendMessage(laterUser.copy(turnSequence = 3))
        } catch (_: IllegalStateException) {
            idCollisionRejected = true
        }
        assertTrue(idCollisionRejected)

        var positionCollisionRejected = false
        try {
            store.appendMessage(message("another-u2", 2, 0, "USER", "different input"))
        } catch (_: IllegalStateException) {
            positionCollisionRejected = true
        }
        assertTrue(positionCollisionRejected)

        val page = store.read(
            HistoryReadRequest(
                sessionId = "main",
                upperBoundExclusive = 3,
                direction = HistoryDirection.OLDEST_TO_NEWEST,
                pageSize = 3,
                tokenBudget = 64,
            ),
        )
        assertEquals(listOf("u1", "a1", "u2"), page.records.map { it.messageId })
        assertEquals(listOf("u1", "a1", "u2"), store.messages("main").map { it.id })
    }

    @Test
    fun historyPagesRespectTurnRangeAndTokenTruncation() = runBlocking {
        val store = store(temporaryFolder.newFolder("range-history"))
        store.appendTurnState("main", 1, "COMPLETED")
        store.appendTurnState("main", 2, "STOPPED")
        store.appendMessage(message("u1", 1, 0, "USER", "😀中文AB"))
        store.appendMessage(message("a1", 1, 1, "ASSISTANT", "answer"))
        store.appendMessage(message("u2", 2, 0, "USER", "later"))

        val page = store.read(
            HistoryReadRequest(
                sessionId = "main",
                upperBoundExclusive = 3,
                turnRange = HistoryTurnRange(1, 1),
                direction = HistoryDirection.OLDEST_TO_NEWEST,
                pageSize = 2,
                tokenBudget = 1,
            ),
        )
        assertEquals(listOf("u1"), page.records.map { it.messageId })
        assertTrue(page.records.single().truncated)
        assertEquals("😀中文A", page.records.single().text)
        assertTrue(page.hasMore)
    }

    private fun store(root: File) = JsonlSessionHistoryStore(root)

    private fun message(
        id: String,
        turnSequence: Long,
        messageIndex: Int,
        role: String,
        text: String,
        sessionId: String = "main",
    ) = SessionHistoryMessage(
        id = id,
        sessionId = sessionId,
        turnSequence = turnSequence,
        messageIndex = messageIndex,
        role = role,
        category = "HISTORY",
        text = text,
        createdAtEpochMillis = turnSequence * 100 + messageIndex,
    )
}
