package com.elymbot.android.data

import com.elymbot.core.contract.*
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Test

class AgentMessageJsonTest {
    @Test
    fun communityContextSurvivesHistoryEncoding() {
        val context = com.elymbot.core.contract.CommunityMessageContext("author", "Public post", "root")
        val message = AgentMessage(
            "comment", origin = MessageRoute("community", "forum"), segments = listOf(AgentMessageSegment.Text("reply")),
        ).withCommunityContext(context)
        val decoded = AgentMessageJson.decode(AgentMessageJson.encode(message))
        assertEquals(context, decoded.communityContext)
        assertEquals(message.segments, decoded.segments)
    }
    @Test
    fun roundTripPreservesRoutesReferencesAndSegmentOrder() {
        val identity = ToolInstallationIdentity("plugin", "install")
        val route = MessageRoute("platform", "conversation", "account", "actor", identity,
            PlatformMessageScene.COMMENT, "content", "thread")
        val media = MediaResourceReference("resource", "image/png", "image.png", 42, route)
        val nested = AgentMessage("nested", 123, route, segments = listOf(AgentMessageSegment.Text("forwarded")))
        val message = AgentMessage(
            messageId = "message", createdAtEpochMillis = 456, origin = route,
            target = route.copy(actorId = "target"), reference = MessageReference(route, "reply", "root", "parent"),
            segments = listOf(
                AgentMessageSegment.Text("before"), AgentMessageSegment.Mention("real-id", "name"),
                AgentMessageSegment.Image(media), AgentMessageSegment.Text("between"),
                AgentMessageSegment.Audio(media), AgentMessageSegment.Video(media), AgentMessageSegment.File(media),
                AgentMessageSegment.Emoji("code", "emoji"), AgentMessageSegment.Link("https://example.org", "title"),
                AgentMessageSegment.Card("card", "https://example.org", "description", media),
                AgentMessageSegment.Location(12.5, -45.0, "place"), AgentMessageSegment.Forward(listOf(nested)),
                AgentMessageSegment.Unknown("unsupported"), AgentMessageSegment.Text("after"),
            ),
        )
        val encoded = AgentMessageJson.encode(message).toString()
        assertEquals(message, AgentMessageJson.decode(Json.parseToJsonElement(encoded).jsonObject))
        message.segments.forEach { segment ->
            assertEquals(segment, AgentMessageJson.decodeSegment(AgentMessageJson.encodeSegment(segment)))
        }
    }

    @Test
    fun readsPreviousContinuationFormat() {
        val old = Json.parseToJsonElement("""{
            "id":"old","created":null,
            "origin":{"channel":"qq","conversation":"private:1","account":"2","actor":"1"},
            "target":null,"reference":{"route":{"channel":"qq","conversation":"private:1","account":"2","actor":"1"},"id":"r"},
            "segments":[{"type":"text","value":"hello"},{"type":"image","id":"img","media":"image/png","name":null,"size":5}]
        }""").jsonObject
        val route = MessageRoute("qq", "private:1", "2", "1")
        assertEquals(
            AgentMessage("old", null, route, reference = MessageReference(route, "r"), segments = listOf(
                AgentMessageSegment.Text("hello"), AgentMessageSegment.Image(MediaResourceReference("img", "image/png", sizeBytes = 5)),
            )),
            AgentMessageJson.decode(old),
        )
    }
}
