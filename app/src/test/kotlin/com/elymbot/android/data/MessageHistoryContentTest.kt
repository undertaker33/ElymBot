package com.elymbot.android.data

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformSegmentDetails
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MessageHistoryContentTest {
    @Test
    fun onlyActualOverLimitIndicesSurviveHistory() {
        val message = AgentMessage(
            origin = MessageRoute("platform", "conversation"),
            segments = listOf(
                AgentMessageSegment.Image(MediaResourceReference("image", "image/png")),
                AgentMessageSegment.Audio(MediaResourceReference("audio", "audio/ogg")),
                AgentMessageSegment.File(MediaResourceReference("file", "application/pdf")),
            ),
        )
        val encoded = MessageHistoryContent.encode(message, tooLargeIndices = setOf(0, 2, 99))
        assertEquals(setOf(0, 2), MessageHistoryContent.tooLargeIndices(encoded))
        assertTrue(MessageHistoryContent.tooLargeIndices(AgentMessageJson.encode(message).toString()).isEmpty())
    }

    @Test
    fun orderedSegmentsReferenceAndSourceDetailsSurviveRoundTrip() {
        val route = MessageRoute("platform", "conversation", "account", "actor",
            ToolInstallationIdentity("plugin", "installation"))
        val image = MediaResourceReference("image", "image/png", scope = route)
        val audio = MediaResourceReference("audio", "audio/ogg", scope = route)
        val message = AgentMessage(
            "message", origin = route, reference = MessageReference(route, "original"),
            segments = listOf(
                AgentMessageSegment.Text("quoted"), AgentMessageSegment.Image(image),
                AgentMessageSegment.Text("before"), AgentMessageSegment.Audio(audio),
                AgentMessageSegment.Text("after"), AgentMessageSegment.Unknown("future"),
                AgentMessageSegment.Image(image),
            ),
        )
        val details = mapOf(
            0 to PlatformSegmentDetails(inlineQuote = true),
            1 to PlatformSegmentDetails(inlineQuote = true),
            3 to PlatformSegmentDetails(voice = true, transcript = "spoken", durationMillis = 123),
        )
        val restored = MessageHistoryContent.decode(MessageHistoryContent.encode(message, details))
        assertEquals(message, restored.first)
        assertEquals(details, restored.second)
        assertTrue(MessageHistoryContent.decode(AgentMessageJson.encode(message).toString()).second.isEmpty())
    }
}
