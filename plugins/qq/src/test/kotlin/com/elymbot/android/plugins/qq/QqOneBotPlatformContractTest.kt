package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformInboundResult
import com.elymbot.core.contract.PlatformInboundSource
import com.elymbot.core.contract.PlatformInboundSourceAwareSink
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.QqPlatformSettings
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOneBotPlatformContractTest {
    @Test
    fun liveMessagesReachHostWithoutLegacyPolicyOrAutomaticNotices() = runBlocking {
        val received = mutableListOf<PlatformInboundEnvelope>()
        var notices = 0
        val adapter = QqOneBotInboundAdapter(commandReplySender = { _, _ ->
            notices++
            error("Unexpected external notice")
        })
        val sink = object : PlatformInboundSourceAwareSink {
            override suspend fun accept(message: PlatformInboundEnvelope, source: PlatformInboundSource, policyRevision: String?): PlatformInboundResult {
                assertEquals(PlatformInboundSource.REAL_TIME, source)
                received += message
                return PlatformInboundResult.Accepted
            }
        }
        val payload = """{"post_type":"message","message_type":"group","self_id":"1000","user_id":"2000","group_id":"3000","message_id":"4000","message":[{"type":"text","data":{"text":"literal @1000"}},{"type":"at","data":{"qq":"1000"}},{"type":"image","data":{"file":"image-token"}},{"type":"json","data":{"data":"{\"title\":\"share\",\"url\":\"https://example.com/x\"}"}},{"type":"unsupported","data":{}}]}"""
        val settings = QqPlatformSettings(whitelistEnabled = true)
        assertEquals(QqOneBotIngressResult.Ignored, adapter.accept(payload, settings, sink, verifiedAccountIdProvider = { "9999" }))
        assertTrue(adapter.accept(payload, settings, sink, verifiedAccountIdProvider = { "1000" }) is QqOneBotIngressResult.Forwarded)
        assertEquals(QqOneBotIngressResult.Duplicate, adapter.accept(payload, settings, sink, verifiedAccountIdProvider = { "1000" }))
        val envelope = received.single()
        assertEquals(PlatformMessageAuthorship.OTHER, envelope.authorship)
        assertEquals(PlatformMessageScene.GROUP, envelope.message.origin.scene)
        assertEquals("group:3000", envelope.message.origin.conversationId)
        assertEquals("2000", envelope.message.origin.actorId)
        assertEquals(null, envelope.message.target?.actorId)
        assertEquals(PlatformInboundProcessing.TRIGGER_AGENT, envelope.processing)
        assertEquals(PlatformHistoryVisibility.GROUP_MEMBER, envelope.historyVisibility)
        val segments = envelope.message.segments
        assertTrue(segments[0] is AgentMessageSegment.Text)
        assertEquals(AgentMessageSegment.Mention("1000"), segments[1])
        assertTrue(segments[2] is AgentMessageSegment.Image)
        assertTrue(segments[3] is AgentMessageSegment.Card)
        assertEquals(AgentMessageSegment.Unknown("unsupported"), segments[4])
        assertEquals(0, notices)
    }

    @Test
    fun selfSentIsUncertainUnlessConfirmedAsEcho() {
        val payload = """{"post_type":"message_sent","message_type":"private","self_id":"1000","user_id":"1000","target_id":"2000","message_id":"4000","message":"hello"}"""
        val event = (OneBotMessageParser().parse(payload) as OneBotPayloadParseResult.Message).event
        val envelope = event.toEnvelope(PlatformInboundProcessing.TRIGGER_AGENT, PlatformHistoryVisibility.PRIVATE)
        assertEquals("private:2000", event.message.origin.conversationId)
        assertEquals("1000", event.message.origin.actorId)
        assertEquals("2000", event.message.target?.actorId)
        assertEquals(PlatformMessageAuthorship.SELF_UNCERTAIN, envelope.authorship)
    }
}
