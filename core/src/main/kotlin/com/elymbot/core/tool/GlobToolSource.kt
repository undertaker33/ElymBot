package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolScope

/** Lists logical relative paths from current host-authorized text roots with bounded traversal. */
class GlobToolSource(
    rootResolver: ReadOnlyTextFileRootResolver,
) : ReadOnlyToolSource {
    private val access = ReadOnlyTextFileAccess(rootResolver)

    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "List matching UTF-8 text paths under the current session root or main-session workspace. Patterns support *, **, and ?; paths are logical relative paths.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override fun isReadOnly(call: ModelToolCall): Boolean = true

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult = access.glob(call, context)

    companion object {
        const val TOOL_ID = "core.glob"
        const val TOOL_NAME = "Glob"
        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "root": {"type": "string", "pattern": "^(session|workspace)$"},
                "pattern": {"type": "string", "minLength": 1, "maxLength": 256},
                "offset": {"type": "integer", "minimum": 0, "maximum": 10000},
                "limit": {"type": "integer", "minimum": 1, "maximum": 100}
              },
              "required": ["root", "pattern"],
              "additionalProperties": false
            }
        """
    }
}
