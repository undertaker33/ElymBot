package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolScope

/** Searches bounded UTF-8 lines using RE2/J regular expressions. */
class GrepToolSource(
    rootResolver: ReadOnlyTextFileRootResolver,
) : ReadOnlyToolSource {
    private val access = ReadOnlyTextFileAccess(rootResolver)

    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "Search UTF-8 text files with a bounded RE2 regular expression. Use pathGlob to narrow files; unsupported regex features are rejected.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override fun isReadOnly(call: ModelToolCall): Boolean = true

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult = access.grep(call, context)

    companion object {
        const val TOOL_ID = "core.grep"
        const val TOOL_NAME = "Grep"
        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "root": {"type": "string", "pattern": "^(session|workspace)$"},
                "pattern": {"type": "string", "minLength": 1, "maxLength": 512},
                "pathGlob": {"type": "string", "minLength": 1, "maxLength": 256},
                "offset": {"type": "integer", "minimum": 0, "maximum": 10000},
                "limit": {"type": "integer", "minimum": 1, "maximum": 100}
              },
              "required": ["root", "pattern"],
              "additionalProperties": false
            }
        """
    }
}
