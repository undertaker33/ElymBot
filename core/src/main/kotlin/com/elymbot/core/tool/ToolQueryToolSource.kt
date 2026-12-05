package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionError
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope

/** Reserved host tool. ToolRegistry implements it so query receipts cannot come from a source. */
internal class ToolQueryToolSource : ReadOnlyToolSource {
    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "Inspect current plugin tool installation and access. Call before using a plugin tool.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override fun isReadOnly(call: ModelToolCall): Boolean = true

    /** Calls are intercepted by ToolRegistry, which is the only component allowed to issue receipts. */
    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult = ToolExecutionResult(
        callId = call.callId,
        status = ToolResultStatus.REJECTED,
        content = "ToolQuery must be executed through the host registry.",
    ).withExecutionError(
        ToolExecutionError(
            code = ToolExecutionErrorCode.SOURCE_REJECTED,
            retryDisposition = com.elymbot.core.contract.ToolRetryDisposition.DO_NOT_RETRY,
            effectCertainty = com.elymbot.core.contract.ToolEffectCertainty.NO_EFFECT,
        ),
    )

    companion object {
        const val TOOL_ID = "core.tool_query"
        const val TOOL_NAME = "ToolQuery"

        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "toolName": {"type": "string", "minLength": 1, "maxLength": 128}
              },
              "additionalProperties": false
            }
        """
    }
}
