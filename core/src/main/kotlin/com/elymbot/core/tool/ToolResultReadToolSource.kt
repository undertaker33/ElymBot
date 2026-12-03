package com.elymbot.core.tool

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolResultPage
import com.elymbot.core.contract.ToolResultPolicy
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolResultStore
import com.elymbot.core.contract.ToolResultStoreErrorCode
import com.elymbot.core.contract.ToolResultStoreException
import com.elymbot.core.contract.ToolResultReferences
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

internal class ToolResultReadToolSource(
    private val store: ToolResultStore,
    private val policy: ToolResultPolicy = ToolResultPolicy(),
) : ReadOnlyToolSource {
    override val definition = ToolDefinition(
        id = TOOL_ID,
        name = TOOL_NAME,
        description = "Read a stored tool result by reference and UTF-8 byte offset.",
        parametersJsonSchema = """
            {
              "type": "object",
              "properties": {
                "ref": {"type": "string", "pattern": "${ToolResultReferences.REF_PATTERN}"},
                "offset": {"type": "integer", "minimum": 0, "maximum": ${policy.singleResultHardCapBytes}},
                "limit": {"type": "integer", "minimum": 1, "maximum": ${policy.readPageLimitBytes}}
              },
              "required": ["ref", "offset", "limit"],
              "additionalProperties": false
            }
        """.trimIndent(),
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override fun isReadOnly(call: ModelToolCall): Boolean = true

    override suspend fun execute(
        call: ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        currentCoroutineContext().ensureActive()
        val arguments = runCatching { Json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
            ?: return rejected(call.callId, "Tool result read arguments are invalid.")
        if (arguments.keys != setOf("ref", "offset", "limit")) {
            return rejected(call.callId, "Tool result read arguments are invalid.")
        }
        val refValue = (arguments["ref"] as? JsonPrimitive)
            ?.takeIf { it.isString }
            ?.content
        val offsetPrimitive = arguments["offset"] as? JsonPrimitive
        val limitPrimitive = arguments["limit"] as? JsonPrimitive
        val offset = offsetPrimitive?.takeIf { !it.isString }?.longOrNull
        val limit = limitPrimitive?.takeIf { !it.isString }?.longOrNull
        if (refValue == null || !ToolResultReferences.isValid(refValue) || offset == null ||
            offset !in 0..policy.singleResultHardCapBytes.toLong() ||
            limit == null || limit !in 1..policy.readPageLimitBytes.toLong()
        ) {
            return rejected(call.callId, "Tool result read arguments are invalid.")
        }

        val requestedLimit = limit.toInt()
        return try {
            var page = store.readPage(context.sessionId, refValue, offset, requestedLimit)
            validatePage(page, refValue, offset, requestedLimit)
            if (!page.eof && page.nextOffset == offset) {
                return rejected(call.callId, "The requested byte limit cannot fit the next UTF-8 character.")
            }

            var content = encodeEnvelope(page)
            if (ToolResultUtf8.byteLength(content) > policy.readPageLimitBytes) {
                val smaller = findLargestFittingPage(page)
                    ?: return rejected(call.callId, "The result page metadata exceeds the response limit.")
                page = smaller
                content = encodeEnvelope(page)
            }
            ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, content)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (failure: ToolResultStoreException) {
            storeFailure(call.callId, failure.code)
        } catch (_: Exception) {
            ToolExecutionResult(call.callId, ToolResultStatus.FAILED, "The stored tool result is unavailable.")
        }
    }

    private suspend fun findLargestFittingPage(page: ToolResultPage): ToolResultPage? {
        val originalBytes = ToolResultUtf8.byteLength(page.content).toInt()
        var low = 1
        var high = originalBytes - 1
        var best: ToolResultPage? = null
        while (low <= high) {
            currentCoroutineContext().ensureActive()
            val candidateBytes = low + (high - low) / 2
            val candidateContent = ToolResultUtf8.prefix(page.content, candidateBytes)
            val consumedBytes = ToolResultUtf8.byteLength(candidateContent)
            val candidateNextOffset = page.offset + consumedBytes
            val candidate = page.copy(
                content = candidateContent,
                nextOffset = candidateNextOffset,
                eof = candidateNextOffset == page.totalBytes,
            )
            val progresses = candidate.eof || candidate.nextOffset > page.offset
            val fits = ToolResultUtf8.byteLength(encodeEnvelope(candidate)) <= policy.readPageLimitBytes
            when {
                fits && progresses -> {
                    best = candidate
                    low = candidateBytes + 1
                }
                !progresses -> low = candidateBytes + 1
                else -> high = candidateBytes - 1
            }
        }
        return best
    }

    private fun validatePage(page: ToolResultPage, ref: String, offset: Long, requestedLimit: Int) {
        val contentBytes = ToolResultUtf8.byteLength(page.content)
        if (page.ref != ref || page.offset != offset || page.totalBytes < 0 ||
            page.nextOffset < offset || page.nextOffset > page.totalBytes ||
            contentBytes != page.nextOffset - offset || contentBytes > requestedLimit ||
            !page.sha256.matches(SHA256_PATTERN) || page.eof != (page.nextOffset == page.totalBytes) ||
            (offset == page.totalBytes && (!page.eof || contentBytes != 0L))
        ) {
            throw ToolResultStoreException(ToolResultStoreErrorCode.INTEGRITY_FAILURE)
        }
    }

    private fun encodeEnvelope(page: ToolResultPage): String = buildJsonObject {
        put("ref", page.ref)
        put("content", page.content)
        put("offset", page.offset)
        put("next_offset", page.nextOffset)
        put("total_bytes", page.totalBytes)
        put("sha256", page.sha256)
        put("eof", page.eof)
    }.toString()

    private fun storeFailure(callId: String, code: ToolResultStoreErrorCode): ToolExecutionResult = when (code) {
        ToolResultStoreErrorCode.NOT_FOUND,
        ToolResultStoreErrorCode.INVALID_REFERENCE,
        ToolResultStoreErrorCode.INVALID_OFFSET,
        -> rejected(callId, "The stored tool result reference is invalid or unavailable.")

        ToolResultStoreErrorCode.RESULT_TOO_LARGE,
        ToolResultStoreErrorCode.SESSION_QUOTA_EXCEEDED,
        ToolResultStoreErrorCode.INTEGRITY_FAILURE,
        ToolResultStoreErrorCode.STORAGE_UNAVAILABLE,
        ToolResultStoreErrorCode.INVALID_CONTENT,
        -> ToolExecutionResult(callId, ToolResultStatus.FAILED, "The stored tool result is unavailable.")
    }

    private fun rejected(callId: String, message: String) =
        ToolExecutionResult(callId, ToolResultStatus.REJECTED, message)

    companion object {
        const val TOOL_ID = "core.tool_result_read"
        const val TOOL_NAME = "ToolResultRead"
        private val SHA256_PATTERN = Regex("[0-9a-f]{64}")
    }
}
