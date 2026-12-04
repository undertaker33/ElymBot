package com.elymbot.android.session

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import java.time.Clock
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/** Host-owned read-only clock tool, available only in turns with time awareness enabled. */
internal class CurrentTimeToolSource(
    private val clock: Clock = Clock.systemUTC(),
    private val zoneId: () -> ZoneId = { ZoneId.systemDefault() },
) : ReadOnlyToolSource {
    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "Returns the current instant, device time zone, local date and time, and UTC offset.",
        parametersJsonSchema = """{"type":"object","properties":{},"additionalProperties":false}""",
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override fun isReadOnly(call: ModelToolCall): Boolean = true

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        val currentInstant = clock.instant().truncatedTo(ChronoUnit.SECONDS)
        val currentZone = zoneId()
        val localDateTime = currentInstant.atZone(currentZone).toLocalDateTime()
        val utcOffset = currentZone.rules.getOffset(currentInstant).id
        return ToolExecutionResult(
            callId = call.callId,
            status = ToolResultStatus.SUCCESS,
            content = """{"instant":"$currentInstant","timeZoneId":"${currentZone.id}","localDateTime":"${DateTimeFormatter.ISO_LOCAL_DATE_TIME.format(localDateTime)}","utcOffset":"$utcOffset"}""",
        )
    }

    companion object {
        const val TOOL_ID = "elymbot.current-time"
        const val TOOL_NAME = "CurrentTime"
    }
}
