package com.elymbot.android.session

import com.elymbot.android.ui.ChatDisplayPart
import com.elymbot.android.ui.ChatMediaKind
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformSegmentDetails
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatHistoryProjectionTest {
    @Test
    fun retainedAttachmentIdsStayDistinctWhenNamesMatchAndOriginalsAreUnavailable() {
        val resource = MediaResourceReference("resource", "image/png", displayName = "same.png")
        val parts = chatDisplayParts(listOf(AgentMessageSegment.Image(resource), AgentMessageSegment.Image(resource)),
            emptyMap(), { null }, false, recordIdAt = { listOf("first-id", "second-id")[it] })
        val attachments = parts.filterIsInstance<ChatDisplayPart.Attachment>()
        assertEquals(listOf("first-id", "second-id"), attachments.map { it.recordId })
        assertTrue(attachments.all { it.uri == null })
    }

    @Test
    fun inlineQuoteAndVoiceStaySeparateFromBody() {
        val segments = listOf(
            AgentMessageSegment.Text("quoted"), AgentMessageSegment.Text("first"),
            AgentMessageSegment.Audio(MediaResourceReference("a", "audio/ogg")),
            AgentMessageSegment.Text("last"), AgentMessageSegment.Unknown("future"),
        )
        val details = mapOf(0 to PlatformSegmentDetails(inlineQuote = true), 2 to PlatformSegmentDetails(voice = true))
        assertEquals(listOf(ChatDisplayPart.Text("quoted")), chatDisplayParts(segments, details, { null }, true))
        assertEquals(listOf(ChatDisplayPart.Text("first"), ChatDisplayPart.Attachment(null, ChatMediaKind.VOICE),
            ChatDisplayPart.Text("last"), ChatDisplayPart.Unsupported("future")),
            chatDisplayParts(segments, details, { null }, false))
    }

    @Test
    fun referencesCannotCrossInstallationAccountConversationOrActor() {
        val origin = MessageRoute("p", "conversation", "account", "actor", ToolInstallationIdentity("p", "one"))
        assertTrue(matchesReferenceRoute(origin.copy(actorId = null), origin))
        assertTrue(matchesReferenceRoute(origin, origin))
        assertFalse(matchesReferenceRoute(origin.copy(installationIdentity = ToolInstallationIdentity("p", "two")), origin))
        assertFalse(matchesReferenceRoute(origin.copy(accountId = "other"), origin))
        assertFalse(matchesReferenceRoute(origin.copy(conversationId = "other"), origin))
        assertFalse(matchesReferenceRoute(origin.copy(actorId = "other"), origin))
    }
}
