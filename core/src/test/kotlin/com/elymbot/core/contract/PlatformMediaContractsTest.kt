package com.elymbot.core.contract

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformMediaContractsTest {
    private val envelope = PlatformInboundEnvelope(
        message = AgentMessage(
            origin = MessageRoute(channelId = "test", conversationId = "room"),
            segments = listOf(
                AgentMessageSegment.Text("quoted text"),
                AgentMessageSegment.Audio(MediaResourceReference("audio", "audio/ogg")),
            ),
        ),
        processing = PlatformInboundProcessing.TRIGGER_AGENT,
        historyVisibility = PlatformHistoryVisibility.PRIVATE,
    )

    @Test
    fun detailsAreIndexedAndDefensivelyCopied() {
        val details = mutableMapOf(
            0 to PlatformSegmentDetails(inlineQuote = true),
            1 to PlatformSegmentDetails(voice = true, transcript = "hello", durationMillis = 1200),
        )
        val annotated = envelope.withSegmentDetails(details)
        details.clear()
        assertNotSame(envelope, annotated)
        assertTrue(envelope.segmentDetails.isEmpty())
        assertTrue(annotated.segmentDetails.getValue(0).inlineQuote)
        assertEquals("hello", annotated.segmentDetails.getValue(1).transcript)
        assertEquals(1200L, annotated.segmentDetails.getValue(1).durationMillis ?: -1L)
        assertThrows(UnsupportedOperationException::class.java) {
            @Suppress("UNCHECKED_CAST")
            (annotated.segmentDetails as MutableMap<Int, PlatformSegmentDetails>).clear()
        }
    }

    @Test
    fun invalidIndicesAndDurationsAreRejected() {
        assertThrows(IllegalArgumentException::class.java) {
            envelope.withSegmentDetails(mapOf(2 to PlatformSegmentDetails()))
        }
        assertThrows(IllegalArgumentException::class.java) { PlatformSegmentDetails(durationMillis = -1) }
    }

    @Test
    fun oldConstructorAndCopySignaturesRemainAvailable() {
        val types = arrayOf(
            AgentMessage::class.java,
            PlatformInboundProcessing::class.java,
            PlatformHistoryVisibility::class.java,
            PlatformMessageAuthorship::class.java,
        )
        PlatformInboundEnvelope::class.java.getConstructor(*types)
        PlatformInboundEnvelope::class.java.getMethod("copy", *types)
        val copyDefault = PlatformInboundEnvelope::class.java.getDeclaredMethod(
            "copy\$default", PlatformInboundEnvelope::class.java, *types,
            Int::class.javaPrimitiveType ?: error("Missing JVM int type"), Any::class.java,
        )
        assertTrue(java.lang.reflect.Modifier.isStatic(copyDefault.modifiers))
        val annotated = envelope.withSegmentDetails(mapOf(0 to PlatformSegmentDetails(inlineQuote = true)))
        assertFalse(annotated.segmentDetails.isEmpty())
        assertTrue(annotated.copy().segmentDetails.isEmpty())
        assertEquals(annotated.segmentDetails, annotated.copy().withSegmentDetails(annotated.segmentDetails).segmentDetails)
    }
}
