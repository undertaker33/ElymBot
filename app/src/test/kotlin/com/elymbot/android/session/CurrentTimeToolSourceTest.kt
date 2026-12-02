package com.elymbot.android.session

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.time.ZoneOffset
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.runBlocking

class CurrentTimeToolSourceTest {
    @Test
    fun usesInjectedInstantAndDeviceZoneAtSecondPrecision() = runBlocking {
        val source = CurrentTimeToolSource(
            clock = Clock.fixed(Instant.parse("2026-06-01T12:34:56.987Z"), ZoneOffset.UTC),
            zoneId = { ZoneId.of("America/Los_Angeles") },
        )
        val call = ModelToolCall("time-call", CurrentTimeToolSource.TOOL_NAME, "{}")
        val result = source.execute(
            call = call,
            context = ToolExecutionContext(
                sessionId = "main",
                turnSequence = 1,
                attemptId = "attempt",
                historyUpperBoundExclusive = 1,
                scope = ToolScope.MAIN_SESSION,
            ),
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals(
            """{"instant":"2026-06-01T12:34:56Z","timeZoneId":"America/Los_Angeles","localDateTime":"2026-06-01T05:34:56","utcOffset":"-07:00"}""",
            result.content,
        )
        assertTrue(source.isReadOnly(call))
    }
}
