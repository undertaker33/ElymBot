package com.elymbot.android.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import java.io.File
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CheckpointRestartConsistencyTest {
    @Test
    fun committedRestoreIntentRecoversBeforeOrAfterPhysicalTruncation() = runBlocking {
        for (alreadyTruncated in listOf(false, true)) {
            val app = ApplicationProvider.getApplicationContext<Context>()
            val root = File(app.cacheDir, "checkpoint-restart-${UUID.randomUUID()}").apply { mkdirs() }
            val context = object : ContextWrapper(app) {
                override fun getApplicationContext(): Context = this
                override fun getFilesDir(): File = root
            }
            val name = "checkpoint-restart-${UUID.randomUUID()}.db"
            val historyRoot = File(root, "history")
            var database: ElymBotDatabase? = null
            try {
                val original = Room.databaseBuilder(app, ElymBotDatabase::class.java, name).build()
                database = original
                original.personaDao().insert(
                    PersonaEntity("persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0),
                )
                original.conversationDao().insert(
                    ConversationEntity("session", "DEDICATED", "persona", "Session", null, "initial", 3, false, 1, 1),
                )
                val history = JsonlSessionHistoryStore(historyRoot)
                val repository = ElymBotDataRepository(context, original, historyStore = history)
                repository.initialize()
                val initial = history.checkpoints("session").single()
                val checkpoint = SessionHistoryCheckpoint("point", "session", 2, 1, 2, 10)
                val kept = repository.toolResultFileStore.persist("session", 1, "kept result")
                val removed = repository.toolResultFileStore.persist("session", 2, "removed result")
                val keptAttachment = SessionHistoryAttachment("kept", "kept-path", "image/png", 10)
                val removedAttachment = SessionHistoryAttachment("removed", "removed-path", "image/png", 20)
                history.appendMessage(SessionHistoryMessage("u1", "session", 1, 0, "USER", "HISTORY", kept.ref, 1,
                    attachments = listOf(keptAttachment)))
                history.appendTurnState("session", 1, "COMPLETED")
                original.checkpointDao().insert(CheckpointEntity("point", "session", 2, 1, 2, 10))
                history.appendCheckpoint(checkpoint)
                history.appendMessage(SessionHistoryMessage("u2", "session", 2, 0, "USER", "HISTORY", removed.ref, 2,
                    attachments = listOf(removedAttachment)))
                history.appendTurnState("session", 2, "COMPLETED")
                history.appendToolTrace(SessionToolTraceStep("session", 1, "trace1", "exec1", "attempt1", 0, 0,
                    "test", "SUCCEEDED", 1))
                history.appendToolTrace(SessionToolTraceStep("session", 2, "trace2", "exec2", "attempt2", 0, 0,
                    "test", "SUCCEEDED", 2))
                assertTrue(history.commit(HistorySummaryCandidate("session", 1, 2, "combined")) is SummaryCommitResult.Committed)
                assertEquals(setOf("kept-path", "removed-path"), history.allAttachmentPaths())
                val session = requireNotNull(original.conversationDao().get("session"))
                // Persist the same restore intent as the host transaction, then simulate process loss.
                original.conversationDao().update(session.copy(currentCheckpointId = checkpoint.id,
                    historyRestoreCheckpointId = checkpoint.id))
                if (alreadyTruncated) history.restoreCheckpoint("session", checkpoint.id)
                original.close()
                database = null

                val reopened = Room.databaseBuilder(app, ElymBotDatabase::class.java, name).build()
                database = reopened
                val restoredHistory = JsonlSessionHistoryStore(historyRoot)
                val restored = ElymBotDataRepository(context, reopened, historyStore = restoredHistory)
                restored.initialize()
                assertNull(reopened.conversationDao().get("session")?.historyRestoreCheckpointId)
                assertEquals(listOf("u1"), restoredHistory.messages("session").map { it.id })
                assertEquals(listOf("trace1"), restoredHistory.toolTraces("session").map { it.id })
                assertEquals(listOf(initial.id, checkpoint.id), restoredHistory.checkpoints("session").map { it.id })
                assertTrue(restoredHistory.read("session", 3).isEmpty())
                assertEquals(setOf("kept-path"), restoredHistory.allAttachmentPaths())
                assertEquals("kept result", restored.toolResultFileStore.readPage("session", kept.ref, 0, 32).content)
                val failure = runCatching { restored.toolResultFileStore.readPage("session", removed.ref, 0, 32) }.exceptionOrNull()
                assertEquals(ToolResultStoreErrorCode.NOT_FOUND, (failure as? ToolResultStoreException)?.code)
                val sessionDigest = MessageDigest.getInstance("SHA-256")
                    .digest("session".toByteArray(Charsets.UTF_8))
                    .joinToString("") { byte -> "%02x".format(byte) }
                val physicalLog = File(historyRoot, "$sessionDigest.jsonl")
                assertTrue(physicalLog.isFile)
                assertFalse(physicalLog.readText().contains("trace2"))
                assertFalse(physicalLog.readText().contains("removed-path"))
                val bytes = physicalLog.readBytes()
                ElymBotDataRepository(context, reopened, historyStore = JsonlSessionHistoryStore(historyRoot)).initialize()
                assertTrue(bytes.contentEquals(physicalLog.readBytes()))
            } finally {
                database?.close()
                app.deleteDatabase(name)
                check(!root.exists() || root.deleteRecursively())
            }
        }
    }
}
