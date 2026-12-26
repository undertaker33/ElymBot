package com.elymbot.core.tool

import com.elymbot.core.contract.HistoryCursor
import com.elymbot.core.contract.AuthorizedHistoryMaterialReader
import com.elymbot.core.contract.HistoryAttachmentKey
import com.elymbot.core.contract.HistoryMaterialPage
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AuthorizedHistoryImageReader
import com.elymbot.core.contract.HistoryImageReadRequest
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.put

class HistoryReadToolSource(
    private val historyReader: HistoryReader,
    private val maxPageSize: Int = DEFAULT_MAX_PAGE_SIZE,
    private val tokenBudget: Int = DEFAULT_TOKEN_BUDGET,
) : ToolSource {
    init {
        require(maxPageSize > 0)
        require(tokenBudget > 0)
    }

    override val definition = ToolDefinition(
        id = "core.history-read",
        name = "HistoryRead",
        description = "Read retained conversation history. List visible sessions, select a session, or search a page by query. " +
            "Read a listed attachment with messageId and attachmentId. Use imageLocator for a host-issued historical image.",
        parametersJsonSchema = PARAMETERS_SCHEMA,
        scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
    )

    override suspend fun execute(
        call: com.elymbot.core.contract.ModelToolCall,
        context: ToolExecutionContext,
        onProgress: suspend (ToolProgress) -> Unit,
    ): ToolExecutionResult {
        val args = Json.parseToJsonElement(call.argumentsJson) as JsonObject
        fun invalid(message: String) = ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, message)
        if (args.keys.any { it !in ARGUMENTS }) return invalid("Unknown history argument.")
        val materialReader = historyReader as? AuthorizedHistoryMaterialReader
        val targetSession = args.stringOrNull("sessionId") ?: context.sessionId
        if (targetSession.isBlank() || targetSession.length > 128) return invalid("Invalid sessionId.")
        if ("listSessions" in args) {
            if ((args["listSessions"] as? JsonPrimitive)?.booleanOrNull != true ||
                args.keys.any { it !in setOf("listSessions", "sessionOffset", "limit") } || materialReader == null
            ) return invalid("Provide listSessions with an optional sessionOffset and limit.")
            val offset = args.intOrNull("sessionOffset") ?: 0
            val limit = args.intOrNull("limit") ?: DEFAULT_PAGE_SIZE
            if (offset !in 0..MAX_SESSION_OFFSET || limit !in 1..minOf(maxPageSize, 64)) return invalid("Invalid session page.")
            val sessions = materialReader.listHistorySessions(context)
            val page = sessions.drop(offset).take(limit)
            return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, buildJsonObject {
                put("sessions", buildJsonArray { page.forEach { session ->
                    add(buildJsonObject { put("sessionId", session.id.take(128)); put("title", session.title?.take(256)?.let(::JsonPrimitive) ?: JsonNull) })
                } })
                if (offset + page.size < sessions.size) put("nextOffset", offset + page.size) else put("nextOffset", JsonNull)
            }.toString())
        }
        if ("messageId" in args || "attachmentId" in args) {
            val messageId = args.stringOrNull("messageId")
            val attachmentId = args.stringOrNull("attachmentId")
            if (args.keys.any { it !in setOf("sessionId", "messageId", "attachmentId", "attachmentOffset", "attachmentLimit", "attachmentPage") } ||
                messageId.isNullOrBlank() || messageId.length > 128 || materialReader == null
            ) return invalid("Provide a valid messageId.")
            val offset = if ("attachmentOffset" in args) args.intOrNull("attachmentOffset") ?: return invalid("Invalid attachmentOffset.") else 0
            if (attachmentId == null && "attachmentId" !in args) {
                if ("attachmentPage" in args) return invalid("An attachment page requires attachmentId.")
                val limit = if ("attachmentLimit" in args) args.intOrNull("attachmentLimit") ?: return invalid("Invalid attachmentLimit.") else 16
                if (offset !in 0..100_000 || limit !in 1..32) return invalid("Invalid attachment page.")
                val page = materialReader.listHistoryAttachments(context, targetSession, messageId, offset, limit)
                    ?: return invalid("The historical attachments are unavailable or unauthorized.")
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, buildJsonObject {
                    put("attachments", buildJsonArray { page.items.forEach { attachment -> add(buildJsonObject {
                        put("attachmentId", attachment.id.take(128)); put("mediaType", attachment.mediaType.take(128)); put("byteSize", attachment.byteSize)
                    }) } })
                    put("nextOffset", page.nextOffset?.let(::JsonPrimitive) ?: JsonNull)
                }.toString())
            }
            if (attachmentId.isNullOrBlank() || attachmentId.length > 128 || offset !in 0..MAX_TEXT_ATTACHMENT_CHARS) {
                return invalid("Provide a valid attachmentId and offset.")
            }
            val limit = if ("attachmentLimit" in args) args.intOrNull("attachmentLimit") ?: return invalid("Invalid attachmentLimit.") else 1_024
            val page = if ("attachmentPage" in args) args.intOrNull("attachmentPage")?.takeIf { it in 1..64 }
                ?: return invalid("Invalid attachmentPage.") else null
            if (limit !in 1..8_192) return invalid("Invalid attachmentLimit.")
            val part = materialReader.readHistoryAttachment(context, HistoryAttachmentKey(targetSession, messageId, attachmentId, page))
                ?: return invalid("The historical attachment is unavailable or unauthorized.")
            return when (part) {
                is ModelContentPart.Text -> {
                    if (page != null) return invalid("Text attachments do not support page images.")
                    val value = part.value
                    if (offset > value.length || offset in 1 until value.length && value[offset].isLowSurrogate()) return invalid("Invalid text offset.")
                    var end = minOf(value.length, offset + limit)
                    if (end < value.length && end > offset && value[end].isLowSurrogate()) end--
                    if (end == offset && offset < value.length) end += 2
                    ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, buildJsonObject {
                        put("text", value.substring(offset, end)); put("offset", offset); put("totalChars", value.length)
                        if (end < value.length) put("nextOffset", end) else put("nextOffset", JsonNull)
                    }.toString())
                }
                is ModelContentPart.Image -> if ("attachmentOffset" in args || "attachmentLimit" in args) invalid("Images do not support text offsets.")
                    else ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, HISTORY_ATTACHMENT_IMAGE_AVAILABLE)
            }
        }
        if ("imageLocator" in args) {
            val locator = args.stringOrNull("imageLocator")
            if (args.size != 1 || locator == null || !HISTORY_IMAGE_LOCATOR.matches(locator)) {
                return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Provide only a valid imageLocator.")
            }
            val image = readHistoryImage(
                historyReader,
                HistoryImageReadRequest(
                    AgentExecutionKey(context.sessionId, context.executionId, context.attemptId, context.turnSequence),
                    context.historyUpperBoundExclusive,
                    locator,
                    context.publicScopeId,
                ),
            )
            return if (image == null) {
                ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "The historical image is unavailable or unauthorized.")
            } else {
                // Bytes never enter tool results or persisted closed batches. The host is checked again at delivery.
                ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, HISTORY_IMAGE_AVAILABLE)
            }
        }
        val fromTurn = args.longOrNull("fromTurn")
        val toTurn = args.longOrNull("toTurn")
        if ((fromTurn == null) != (toTurn == null)) {
            return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Provide both fromTurn and toTurn, or neither.")
        }
        if ((fromTurn != null && fromTurn < 0) || (toTurn != null && toTurn < 0)) {
            return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Turn bounds must be non-negative.")
        }
        if (fromTurn != null && toTurn != null && fromTurn > toTurn) {
            return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "fromTurn must not exceed toTurn.")
        }
        val cursorTurn = args.longOrNull("cursorTurn")
        val cursorMessageIndex = args.intOrNull("cursorMessageIndex")
        if ((cursorTurn == null) != (cursorMessageIndex == null) ||
            (cursorTurn != null && cursorTurn < 0) ||
            (cursorMessageIndex != null && cursorMessageIndex < 0)
        ) {
            return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "A valid cursor requires cursorTurn and cursorMessageIndex.")
        }
        val requestedLimit = args.intOrNull("limit") ?: DEFAULT_PAGE_SIZE
        if (requestedLimit !in 1..maxPageSize) {
            return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "limit must be between 1 and $maxPageSize.")
        }
        val direction = when (args.stringOrNull("direction")) {
            null -> if (fromTurn == null) HistoryDirection.NEWEST_TO_OLDEST else HistoryDirection.OLDEST_TO_NEWEST
            "OLDEST_TO_NEWEST" -> HistoryDirection.OLDEST_TO_NEWEST
            "NEWEST_TO_OLDEST" -> HistoryDirection.NEWEST_TO_OLDEST
            else -> return ToolExecutionResult(call.callId, ToolResultStatus.REJECTED, "Invalid history direction.")
        }
        val query = args.stringOrNull("query")
        if ("query" in args && (query.isNullOrBlank() || query.length > 256)) return invalid("Invalid history query.")
        if ("sessionOffset" in args || ("sessionId" in args && args.stringOrNull("sessionId") == null)) {
            return invalid("Invalid history session arguments.")
        }
        onProgress(ToolProgress("Reading retained conversation history"))
        val request = HistoryReadRequest(
                sessionId = targetSession,
                upperBoundExclusive = context.historyUpperBoundExclusive,
                turnRange = if (fromTurn != null && toTurn != null) {
                    com.elymbot.core.contract.HistoryTurnRange(fromTurn, toTurn)
                } else {
                    null
                },
                direction = direction,
                cursor = if (cursorTurn != null && cursorMessageIndex != null) {
                    HistoryCursor(cursorTurn, cursorMessageIndex)
                } else {
                    null
                },
                pageSize = requestedLimit,
                tokenBudget = tokenBudget,
                visibilityScopeId = context.publicScopeId,
            )
        val material = if (materialReader != null) {
            materialReader.readHistoryMaterial(context, request) ?: return invalid("The history is unavailable or unauthorized.")
        } else {
            if (targetSession != context.sessionId) return invalid("Cross-session history is unavailable.")
            HistoryMaterialPage(historyReader.read(request), context.historyUpperBoundExclusive)
        }
        val page = material.page
        val visibleRecords = page.records.filter { record ->
            (context.publicScopeId == null || record.visibilityScopeId == context.publicScopeId) &&
                record.turnSequence < material.upperBoundExclusive &&
                (fromTurn == null || record.turnSequence >= fromTurn) &&
                (toTurn == null || record.turnSequence <= toTurn) &&
                (query == null || record.text.contains(query, ignoreCase = true))
        }
        var metadataBudget = 8_192
        val records = JsonArray(visibleRecords.map { record ->
            val available = material.attachments[record.messageId].orEmpty().takeWhile { attachment ->
                val cost = minOf(attachment.id.length, 128) + minOf(attachment.mediaType.length, 128) + 80
                if (cost > metadataBudget) false else { metadataBudget -= cost; true }
            }
            val count = material.attachmentCounts[record.messageId] ?: available.size
            buildJsonObject {
                put("messageId", record.messageId)
                put("turnSequence", record.turnSequence)
                put("messageIndex", record.messageIndex)
                put("role", record.role.name)
                put("status", record.status.name)
                put("text", record.text)
                put("truncated", record.truncated)
                put("successfulSilence", record.successfulSilence)
                put("attachmentCount", count)
                if (available.size < count) put("nextAttachmentOffset", available.size) else put("nextAttachmentOffset", JsonNull)
                put("attachments", buildJsonArray { available.forEach { attachment ->
                    add(buildJsonObject {
                        put("attachmentId", attachment.id.take(128)); put("mediaType", attachment.mediaType.take(128)); put("byteSize", attachment.byteSize)
                    })
                } })
            }
        })
        val continuation: JsonElement = page.continuation?.let { cursor ->
            buildJsonObject {
                put("turnSequence", cursor.turnSequence)
                put("messageIndex", cursor.messageIndex)
            }
        } ?: JsonNull
        val result = buildJsonObject {
            put("sessionScope", if (targetSession == context.sessionId) "current" else targetSession)
            put("direction", direction.name)
            put("upperBoundExclusive", material.upperBoundExclusive)
            put("scannedCount", page.records.size)
            put("scannedFromTurn", page.records.minOfOrNull { it.turnSequence }?.let(::JsonPrimitive) ?: JsonNull)
            put("scannedToTurn", page.records.maxOfOrNull { it.turnSequence }?.let(::JsonPrimitive) ?: JsonNull)
            put("fromTurn", visibleRecords.minOfOrNull { it.turnSequence }?.let(::JsonPrimitive) ?: JsonNull)
            put("toTurn", visibleRecords.maxOfOrNull { it.turnSequence }?.let(::JsonPrimitive) ?: JsonNull)
            put("records", records)
            put("continuation", continuation)
            put("hasMore", page.hasMore && page.continuation != null)
        }
        return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, result.toString())
    }

    private fun JsonObject.longOrNull(name: String): Long? = (this[name] as? JsonPrimitive)
        ?.contentOrNull
        ?.toLongOrNull()

    private fun JsonObject.intOrNull(name: String): Int? = (this[name] as? JsonPrimitive)
        ?.contentOrNull
        ?.toIntOrNull()

    private fun JsonObject.stringOrNull(name: String): String? = (this[name] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.contentOrNull

    companion object {
        const val DEFAULT_PAGE_SIZE = 64
        const val DEFAULT_MAX_PAGE_SIZE = 128
        const val DEFAULT_TOKEN_BUDGET = 4_000
        private const val MAX_SESSION_OFFSET = 100_000
        private const val MAX_TEXT_ATTACHMENT_CHARS = 4 * 1024 * 1024
        private val ARGUMENTS = setOf("imageLocator", "fromTurn", "toTurn", "limit", "direction", "cursorTurn",
            "cursorMessageIndex", "listSessions", "sessionOffset", "sessionId", "query", "messageId", "attachmentId", "attachmentOffset", "attachmentLimit", "attachmentPage")

        private const val PARAMETERS_SCHEMA = """
            {
              "type": "object",
              "properties": {
                "imageLocator": {"type": "string", "minLength": 1, "maxLength": 256, "pattern": "^[A-Za-z0-9_-]+$"},
                "listSessions": {"type": "boolean"},
                "sessionOffset": {"type": "integer", "minimum": 0, "maximum": 100000},
                "sessionId": {"type": "string", "minLength": 1, "maxLength": 128},
                "query": {"type": "string", "minLength": 1, "maxLength": 256},
                "messageId": {"type": "string", "minLength": 1, "maxLength": 128},
                "attachmentId": {"type": "string", "minLength": 1, "maxLength": 128},
                "attachmentOffset": {"type": "integer", "minimum": 0, "maximum": 4194304},
                "attachmentLimit": {"type": "integer", "minimum": 1, "maximum": 8192},
                "attachmentPage": {"type": "integer", "minimum": 1, "maximum": 64},
                "fromTurn": {"type": "integer", "minimum": 0},
                "toTurn": {"type": "integer", "minimum": 0},
                "limit": {"type": "integer", "minimum": 1, "maximum": 128},
                "direction": {"type": "string", "enum": ["OLDEST_TO_NEWEST", "NEWEST_TO_OLDEST"]},
                "cursorTurn": {"type": "integer", "minimum": 0},
                "cursorMessageIndex": {"type": "integer", "minimum": 0}
              },
              "additionalProperties": false
            }
        """
    }
}

internal const val HISTORY_IMAGE_AVAILABLE = "Historical image authorized for delivery."
internal const val HISTORY_ATTACHMENT_IMAGE_AVAILABLE = "Historical attachment image authorized for delivery."
internal val HISTORY_IMAGE_LOCATOR = Regex("[A-Za-z0-9_-]{1,256}")

/** Recheck at delivery and after restoration. Host failures do not expose private paths. */
internal suspend fun readHistoryImage(
    reader: HistoryReader,
    request: HistoryImageReadRequest,
): ModelContentPart.Image? {
    if (!HISTORY_IMAGE_LOCATOR.matches(request.locator)) return null
    val authorizedReader = reader as? AuthorizedHistoryImageReader ?: return null
    if (request.visibilityScopeId != null && reader !is com.elymbot.core.contract.AuthorizedPublicHistoryImageReader) return null
    val image = try {
        if (request.visibilityScopeId != null) {
            (reader as com.elymbot.core.contract.AuthorizedPublicHistoryImageReader).readPublicAuthorizedImage(request)
        } else authorizedReader.readAuthorizedImage(request)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        null
    } ?: return null
    return image.takeIf {
        it.mediaType.matches(Regex("image/[A-Za-z0-9.+-]{1,64}")) && it.bytes.isNotEmpty() && it.bytes.size <= 10 * 1024 * 1024
    }
}
