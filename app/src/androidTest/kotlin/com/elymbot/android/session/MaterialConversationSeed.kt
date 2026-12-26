package com.elymbot.android.session

import com.elymbot.android.data.PlatformAssetImportResult
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.core.contract.PlatformMediaReadResult
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeout

/** Real Room, JSONL and asset writes used by the isolated page and history checks. */
internal object MaterialConversationSeed {
    const val FIRST_MESSAGE = "fixture-message-3"
    const val SECOND_MESSAGE = "fixture-message-190"
    const val FIRST_ATTACHMENT = "fixture-attachment-first"
    const val SECOND_ATTACHMENT = "fixture-attachment-second"
    const val FIRST_TEXT = "first attachment payload"
    const val SECOND_TEXT = "second attachment payload"
    const val COUNT = 260

    suspend fun create(fixture: MaterialSessionHarness): String {
        val main = requireNotNull(fixture.database.conversationDao().getMain())
        check(fixture.history.appendMessage(SessionHistoryMessage("fixture-main-message", "main", 1, 0,
            "USER", "HISTORY", "main-only fixture", 1_700_000_000_001L)))
        fixture.database.conversationDao().update(main.copy(nextTurnSequence = 2))
        val session = fixture.service.newSession(MaterialSessionHarness.PERSONA)
        fixture.service.renameSession(session, "Material page fixture")
        for (index in 1..COUNT) {
            val attachment = when (index) {
                3 -> attachment(fixture, session, FIRST_ATTACHMENT, "same.txt", FIRST_TEXT)
                190 -> attachment(fixture, session, SECOND_ATTACHMENT, "same.txt", SECOND_TEXT)
                else -> null
            }
            try {
                check(fixture.history.appendMessage(SessionHistoryMessage("fixture-message-$index", session,
                    index.toLong(), 0, "USER", "HISTORY", "fixture line $index", 1_700_000_000_000L + index,
                    attachments = listOfNotNull(attachment?.first))))
            } finally { attachment?.second?.close() }
        }
        val conversation = requireNotNull(fixture.database.conversationDao().get(session))
        fixture.database.conversationDao().update(conversation.copy(nextTurnSequence = COUNT + 1L))
        fixture.repository.materialArchive.reconcileAll()
        withTimeout(60_000) {
            while (!fixture.documents.provider.hasCopy(".jsonl", "fixture-message-260")) delay(100)
        }
        return session
    }

    private suspend fun attachment(
        fixture: MaterialSessionHarness, session: String, id: String, name: String, text: String,
    ): Pair<SessionHistoryAttachment, AutoCloseable?> {
        val bytes = text.toByteArray(Charsets.UTF_8)
        val imported = fixture.assets.importPlatformMedia(session, name, 1024, "text/plain") { output ->
            output.write(bytes)
            PlatformMediaReadResult.Copied("text/plain", bytes.size.toLong())
        } as PlatformAssetImportResult.Stored
        return SessionHistoryAttachment(id, imported.asset.relativePath, "text/plain", bytes.size.toLong()) to imported.asset.referenceLease
    }
}
