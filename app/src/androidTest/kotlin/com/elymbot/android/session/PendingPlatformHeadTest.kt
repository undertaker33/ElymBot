package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.elymbot.android.data.AttachmentEntity
import com.elymbot.android.data.ConversationEntity
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.MessageEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.ReplyDeliveryEntity
import com.elymbot.android.data.ReplySubmissionEntity
import com.elymbot.android.data.TurnEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PendingPlatformHeadTest {
    @Test fun missingImageHeadDoesNotBlockTheNextValidDelivery() = runBlocking {
        val db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext<Context>(), ElymBotDatabase::class.java).build()
        try {
            db.personaDao().insert(PersonaEntity("p", "P", "", "", "", false, null, 0, 0.5f, 0.5f, 0.5f, 0.5f, 0))
            db.conversationDao().insert(ConversationEntity("main", "MAIN", "p", null, "main", "checkpoint", 1, false, 0, 0))
            db.turnDao().insert(TurnEntity("main", 0, "execution", "attempt", "COMPLETED", 0, 0,
                "p", "P", "", null, null, null, null, null, false))
            for ((index, id) in listOf("missing", "valid").withIndex()) {
                db.messageDao().insert(MessageEntity(id, "main", 0, index, "ASSISTANT", "", "OUTBOX", null, null))
                db.replySubmissionDao().insert(ReplySubmissionEntity(id, "main", 0, "execution", "attempt", 0, index,
                    0, "manual:$id", 0, "target", index.toLong()))
                db.replyDeliveryDao().insert(ReplyDeliveryEntity("delivery-$id", id, "target", "PLATFORM", "wechat", "peer",
                    "account", "peer", "wechat", "install", "PENDING", true, 0, null, null, 0))
            }
            db.attachmentDao().insert(AttachmentEntity("asset", "valid", "media/valid.bin", "image/png", 10))
            assertFalse(failInvalidPendingPlatformHead(db, "delivery-valid", "target", 1))
            assertFalse(failInvalidPendingPlatformHead(db, "delivery-missing", "target", -1))
            assertTrue(failInvalidPendingPlatformHead(db, "delivery-missing", "target", 1))
            val dao = db.replyDeliveryDao()
            assertEquals("FAILED", dao.get("delivery-missing")?.status)
            assertEquals("delivery-valid", dao.pendingPlatformSnapshot().single().delivery.id)
            assertEquals(1, dao.markPlatformSendingIfDue("delivery-valid", 1))
            assertEquals("SENDING", dao.get("delivery-valid")?.status)
            assertEquals("asset", db.attachmentDao().forMessage("valid").single().id)
            assertFalse(failInvalidPendingPlatformHead(db, "delivery-missing", "target", 2))
        } finally {
            db.close()
        }
    }
}
