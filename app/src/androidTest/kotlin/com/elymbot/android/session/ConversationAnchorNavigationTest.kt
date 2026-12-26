package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.*
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.contract.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ConversationAnchorNavigationTest {
    @Test fun exactAnchorUsesBoundedWindowsAndCanPageOrReturnToLatest() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val root = File(context.cacheDir, "anchor-test-${UUID.randomUUID()}")
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).allowMainThreadQueries().build()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            db.personaDao().insert(PersonaEntity("anchor-persona", "Anchor", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            val history = JsonlSessionHistoryStore(File(root, "history"))
            val repository = ElymBotDataRepository(context, db, historyStore = history)
            repository.initialize()
            val main = requireNotNull(db.conversationDao().getMain())
            db.conversationDao().insert(main.copy(id = "dedicated", kind = "DEDICATED", mainKey = null))
            for (index in 1..500) history.appendMessage(SessionHistoryMessage("m$index", "main", index.toLong(), 0,
                "USER", "HISTORY", "message $index", index.toLong()))
            val gateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String): List<String> = error("No model calls")
                override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("No model calls")
                override suspend fun complete(request: ModelRequest): ModelResponse = error("No model calls")
            }
            val service = ElymBotSessionService(context, repository, RoomModelServiceConnectionProvider(repository), gateway,
                AgentRuntime { flowOf() }, DefaultSlashCommandParser(), scope = scope)
            assertFalse(service.setViewedConversationAtMessage("dedicated", "m250"))
            assertFalse(service.setViewedConversationAtMessage("main", "missing"))
            assertTrue(service.setViewedConversationAtMessage("main", "m250"))
            service.setViewedConversation("main")
            val anchor = withTimeout(10_000) { service.conversation("main").first { it.messages.any { m -> m.id == "m250" } } }
            assertEquals(51, anchor.messages.size)
            assertTrue(anchor.hasOlderMessages && anchor.hasNewerMessages)
            service.loadOlderMessages("main")
            val older = withTimeout(10_000) { service.conversation("main").first { it.messages.firstOrNull()?.id == "m175" } }
            assertTrue(older.messages.size <= 200)
            service.loadNewerMessages("main")
            val newer = withTimeout(10_000) { service.conversation("main").first { it.messages.lastOrNull()?.id != "m275" } }
            assertTrue(newer.messages.size <= 200)
            service.loadLatestMessages("main")
            val latest = withTimeout(10_000) { service.conversation("main").first { it.messages.lastOrNull()?.id == "m500" } }
            assertFalse(latest.hasNewerMessages)
            history.removeMessages("main", setOf("m250"))
            assertFalse(service.setViewedConversationAtMessage("main", "m250"))
        } finally {
            scope.cancel(); db.close(); root.deleteRecursively()
        }
    }
}
