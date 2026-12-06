package com.elymbot.android.plugins.qq

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqOneBotRuntimeEventParserTest {
    @Test
    fun parsesOneBotV11HeartbeatStatusWithoutNumericIdentityLoss() {
        val heartbeat = QqOneBotRuntimeEventParser.heartbeat(
            """{"time":1730000000,"self_id":12345678901234567890,"post_type":"meta_event","meta_event_type":"heartbeat","status":{"online":true,"good":true},"interval":30000}""",
        )

        assertEquals(
            QqOneBotHeartbeat(
                accountId = "12345678901234567890",
                online = true,
                good = true,
                intervalMillis = 30_000L,
            ),
            heartbeat,
        )
        assertTrue(heartbeat?.isHealthy == true)
    }

    @Test
    fun recognizesOfflineAndDegradedHeartbeatStatus() {
        val offline = QqOneBotRuntimeEventParser.heartbeat(
            """{"post_type":"meta_event","meta_event_type":"heartbeat","status":{"online":false,"good":true}}""",
        )
        val degraded = QqOneBotRuntimeEventParser.heartbeat(
            """{"post_type":"meta_event","meta_event_type":"heartbeat","status":{"online":true,"good":false}}""",
        )

        assertFalse(offline?.isHealthy ?: true)
        assertFalse(degraded?.isHealthy ?: true)
    }

    @Test
    fun ignoresOtherEventsAndMalformedHeartbeats() {
        assertNull(QqOneBotRuntimeEventParser.heartbeat("not-json"))
        assertNull(QqOneBotRuntimeEventParser.heartbeat("""{"post_type":"message","message_type":"private"}"""))
        assertNull(
            QqOneBotRuntimeEventParser.heartbeat(
                """{"post_type":"meta_event","meta_event_type":"lifecycle","sub_type":"connect"}""",
            ),
        )
        assertNull(
            QqOneBotRuntimeEventParser.heartbeat(
                """{"post_type":"meta_event","meta_event_type":"heartbeat","status":{"good":"yes"}}""",
            ),
        )
    }
}
