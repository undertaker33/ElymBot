package com.elymbot.android.data

import android.content.Context
import android.content.ContextWrapper
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import java.io.File
import java.util.UUID
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ToolResultRestoreIntegrationTest {
    @Test
    fun startupCompletesInterruptedRestoreUsingSurvivingHistory() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Context>()
        val root = File(app.cacheDir, "restore-${UUID.randomUUID()}")
        val context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
        }
        val db = Room.inMemoryDatabaseBuilder(app, ElymBotDatabase::class.java).build()
        try {
            val history = JsonlSessionHistoryStore(File(root, "history"))
            val repository = ElymBotDataRepository(context, database = db, historyStore = history)
            db.personaDao().insert(
                PersonaEntity("persona", "Persona", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0),
            )
            db.conversationDao().insert(
                ConversationEntity("session", "MAIN", "persona", null, "main", "point", 3, false, 0, 0)
                    .copy(historyRestoreCheckpointId = "point"),
            )
            val store = repository.toolResultFileStore
            val previous = ToolResultFileStore(root, sessionExists = { true }, sessionSuspended = { true })
            val pending = previous.persist("session", 1, "pending")
            previous.reclaimAfterRestore("session", 0, emptySet())
            assertEquals("pending", previous.readPage("session", pending.ref, 0, 32).content)
            val kept = store.persist("session", 2, "kept")
            val discarded = store.persist("session", 2, "discarded")
            history.appendMessage(
                SessionHistoryMessage("first", "session", 1, 0, "user", "text", kept.ref, 1),
            )
            history.appendCheckpoint(SessionHistoryCheckpoint("point", "session", 1, 1, 1, 1))
            history.appendMessage(
                SessionHistoryMessage("second", "session", 2, 0, "user", "text", discarded.ref, 2),
            )
            repository.initialize()
            assertNull(requireNotNull(db.conversationDao().get("session")).historyRestoreCheckpointId)
            assertEquals(listOf("first"), history.messages("session").map { it.id })
            assertEquals("kept", store.readPage("session", kept.ref, 0, 32).content)
            for (reference in listOf(discarded, pending)) {
                val failure = runCatching { store.readPage("session", reference.ref, 0, 32) }.exceptionOrNull()
                assertEquals(ToolResultStoreErrorCode.NOT_FOUND, (failure as? ToolResultStoreException)?.code)
            }
        } finally {
            db.close()
            check(!root.exists() || root.deleteRecursively())
        }
    }
}
