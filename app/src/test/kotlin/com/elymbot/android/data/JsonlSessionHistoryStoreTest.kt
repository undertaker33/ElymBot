package com.elymbot.android.data

import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.HistoryTurnRange
import com.elymbot.core.contract.SummaryCommitResult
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
