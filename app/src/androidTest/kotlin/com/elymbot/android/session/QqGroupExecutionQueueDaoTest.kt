package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class QqGroupExecutionQueueDaoTest {
    @Test
    fun groupQueueUsesHostInsertionOrderAndExcludesHistoryAndOtherScopes() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java).build()
        try {
            db.personaDao().insert(
                PersonaEntity(
                    id = "persona", name = "Test", description = "", tagsValue = "", prompt = "",
                    favorite = false, coverPath = null, atlasTile = 0, coverX = 0f, coverY = 0f,
                    avatarX = 0f, avatarY = 0f, sortOrder = 0,
                ),
            )
            for (actor in listOf("1", "2", "3")) {
                db.conversationDao().insert(
                    ConversationEntity(
                        id = "session-$actor", kind = "DEDICATED", personaId = "persona", title = null,
                        mainKey = null, currentCheckpointId = "checkpoint-$actor", nextTurnSequence = 1,
                        unread = false, createdAt = 1, lastActivityAt = 1,
                    ),
                )
            }
            fun row(id: String, actor: String, time: Long) = PlatformInboundInboxEntity(
                id = id, pluginId = "qq", installationInstanceId = "install", channelId = "qq",
                accountId = "42", conversationId = "group:100:member:$actor", actorId = actor,
                messageId = id, sessionId = "session-$actor", processing = "TRIGGER_AGENT",
                historyVisibility = "GROUP_MEMBER", policyRevision = 1, status = "QUEUED",
                text = id, targetChannelId = "qq", targetConversationId = "group:100",
                targetAccountId = "42", targetActorId = actor, referenceMessageId = null,
                turnSequence = null, receivedAtEpochMillis = time, updatedAtEpochMillis = time,
            )
            val dao = db.platformRouteDao()
            dao.insertInbound(row("a", "1", 900).copy(status = "RUNNING"))
            dao.insertInbound(row("b", "2", 1))
            dao.insertInbound(row("c", "3", 0))
            dao.insertInbound(row("other-account", "1", 0).copy(accountId = "43"))
            dao.insertInbound(row("other-install", "1", 0).copy(installationInstanceId = "other"))
            dao.insertInbound(row("other-group", "1", 0).copy(conversationId = "group:101:member:1"))
            dao.insertInbound(
                row("history", "1", 0).copy(
                    conversationId = "group:100", processing = "CONTEXT_ONLY",
                    historyVisibility = "GROUP_PUBLIC", status = "STORED_CONTEXT",
                ),
            )
            fun ids(rows: List<PlatformInboundInboxEntity>) = rows.map { it.id }
            val pending = dao.pendingQqGroupTriggersInReceiptOrder("qq", "install", "qq", "42", "group:100")
            assertEquals(listOf("a", "b", "c"), ids(pending))
            assertEquals(false, canStartQqGroupTrigger(pending[1], pending))
            dao.updateInboundStatus("a", "COMPLETED", 1)
            val after = dao.pendingQqGroupTriggersInReceiptOrder("qq", "install", "qq", "42", "group:100")
            assertEquals(listOf("b", "c"), ids(after))
            assertEquals(true, canStartQqGroupTrigger(after[0], after))
            assertEquals(false, canStartQqGroupTrigger(after[1], after))
            assertEquals(listOf("session-2", "session-3", "session-1"), dao.queuedSessionIds())
            dao.updateInboundStatus("b", "STALE", 2)
            assertEquals(listOf("c", "other-account", "other-install", "other-group"), dao.queuedInboundIds())
            val afterRevocation = dao.pendingQqGroupTriggersInReceiptOrder("qq", "install", "qq", "42", "group:100")
            assertEquals(listOf("c"), ids(afterRevocation))
            assertEquals(true, canStartQqGroupTrigger(afterRevocation.single(), afterRevocation))
            dao.updateInboundStatus("c", "CONTROL_PENDING", 3)
            dao.recoverRunningAsUnknown(4)
            assertEquals("FAILED_UNKNOWN", dao.inboundById("c")?.status)
            assertEquals(emptyList<String>(), ids(dao.pendingQqGroupTriggersInReceiptOrder("qq", "install", "qq", "42", "group:100")))
        } finally {
            db.close()
        }
    }
}
