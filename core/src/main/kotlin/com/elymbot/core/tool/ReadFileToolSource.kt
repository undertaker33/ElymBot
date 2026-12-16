package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolScope

/** Reads bounded UTF-8 pages from the current session or, for the main session only, workspace. */
class ReadFileToolSource(
    rootResolver: ReadOnlyTextFileRootResolver,
) : ReadOnlyToolSource {
    private val access = ReadOnlyTextFileAccess(rootResolver)

    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "Read a UTF-8 text file from the current session root or the main-session workspace. Continue with next_line and next_offset.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override fun isReadOnly(call: ModelToolCall): Boolean = true

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult = access.readFile(call, context)

    companion object {
        const val TOOL_ID = "core.read_file"
        const val TOOL_NAME = "ReadFile"
        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "root": {"type": "string", "pattern": "^(session|workspace)$"},
                "path": {"type": "string", "minLength": 1, "maxLength": 1024},
                "startLine": {"type": "integer", "minimum": 1, "maximum": 1000000},
                "offset": {"type": "integer", "minimum": 0, "maximum": 67108864},
                "limit": {"type": "integer", "minimum": 1, "maximum": 120}
              },
              "required": ["root", "path"],
              "additionalProperties": false
            }
        """
    }
}
