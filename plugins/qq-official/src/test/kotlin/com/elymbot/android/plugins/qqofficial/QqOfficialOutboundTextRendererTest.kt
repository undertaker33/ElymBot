package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.AgentMessageSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class QqOfficialOutboundTextRendererTest {
    @Test
    fun mediaWithoutCaptionMayRenderEmptyContent() {
        assertEquals("", QqOfficialOutboundTextRenderer.render(emptyList(), allowEmpty = true))
    }

    @Test
    fun plainTextStillRejectsWhitespaceOnlyContent() {
        assertNull(
            QqOfficialOutboundTextRenderer.render(
                listOf(AgentMessageSegment.Text("  \n\t")),
            ),
        )
    }

    @Test
    fun outgoingMentionsAreRejectedWithoutAnOfficialEncoding() {
        assertNull(QqOfficialOutboundTextRenderer.render(listOf(AgentMessageSegment.Mention("member!one"))))
        assertNull(QqOfficialOutboundTextRenderer.render(listOf(AgentMessageSegment.Mention("member!one", all = true))))
    }

    @Test
    fun unknownSegmentsAreRejected() {
        assertNull(
            QqOfficialOutboundTextRenderer.render(
                listOf(AgentMessageSegment.Unknown("qq.segment.future")),
            ),
        )
    }
}
