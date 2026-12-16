package com.elymbot.android.plugins.qq

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

internal sealed interface QqOneBotHistoryResult {
    data class Fetched(
        val records: List<OneBotHistoryRecord>,
        val trimmedThroughOwnReply: Boolean,
    ) : QqOneBotHistoryResult

    data class Failed(val reason: QqOneBotHistoryFailure) : QqOneBotHistoryResult
}

internal enum class QqOneBotHistoryFailure {
    INVALID_SCOPE,
    NOT_CONNECTED,
    UNKNOWN_RESULT,
    REMOTE_REJECTED,
    INVALID_RESPONSE,
}

/** Fetches one authorized route's bounded context window through the active reverse-WebSocket action channel. */
internal class QqOneBotHistoryClient(
    private val parser: OneBotMessageParser = OneBotMessageParser(),
    private val sendAction: suspend (String, JsonObject) -> QqOneBotActionResult,
) {
    suspend fun fetch(scope: OneBotHistoryScope): QqOneBotHistoryResult {
        if (!scope.isValid()) return QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.INVALID_SCOPE)
        val action = when (scope.conversationKind) {
            OneBotConversationKind.PRIVATE -> GET_FRIEND_HISTORY_ACTION
            OneBotConversationKind.GROUP -> GET_GROUP_HISTORY_ACTION
        }
        val params = buildJsonObject {
            when (scope.conversationKind) {
                OneBotConversationKind.PRIVATE -> put("user_id", scope.conversationId)
                OneBotConversationKind.GROUP -> put("group_id", scope.conversationId)
            }
            put("count", MAX_HISTORY_MESSAGES)
        }
        val response = when (val result = sendAction(action, params)) {
            QqOneBotActionResult.NotConnected ->
                return QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.NOT_CONNECTED)
            QqOneBotActionResult.Unknown ->
                return QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.UNKNOWN_RESULT)
            is QqOneBotActionResult.Response -> result.json
        }
        if (!response.isSuccessful()) return QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.REMOTE_REJECTED)
        val messages = response.historyMessages() ?:
            return QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.INVALID_RESPONSE)
        val parsed = mutableListOf<OneBotHistoryRecord>()
        messages.forEach { item ->
            val message = item as? JsonObject ?: return QqOneBotHistoryResult.Failed(
                QqOneBotHistoryFailure.INVALID_RESPONSE,
            )
            when (val result = parser.parseHistoryItem(message, scope)) {
                OneBotHistoryItemParseResult.Ignored -> Unit
                OneBotHistoryItemParseResult.Invalid ->
                    return QqOneBotHistoryResult.Failed(QqOneBotHistoryFailure.INVALID_RESPONSE)
                is OneBotHistoryItemParseResult.Message -> parsed += result.record
            }
        }
        val ordered = parsed.inNaturalOrder()
        val bounded = ordered.takeLast(MAX_HISTORY_MESSAGES)
        val sequenceBoundaryIndex = scope.lastOwnReplyMessageSequence?.let { boundary ->
            if (bounded.any { it.messageSequence != null }) {
                bounded.indexOfLast { record -> record.messageSequence?.let { it <= boundary } == true }
            } else {
                -1
            }
        } ?: -1
        val idBoundaryIndex = scope.lastOwnReplyMessageId?.let { boundaryId ->
            bounded.indexOfLast { record -> record.event.message.messageId == boundaryId }
        } ?: -1
        val explicitBoundaryIndex = maxOf(sequenceBoundaryIndex, idBoundaryIndex)
        val latestOwnMessageIndex = bounded.indexOfLast { record ->
            record.event.senderId == scope.accountId
        }
        val lowerBoundIndex = maxOf(explicitBoundaryIndex, latestOwnMessageIndex)
        val contextMessages = bounded.drop(lowerBoundIndex + 1)
            .filterNot { record -> record.event.senderId == scope.accountId }
        return QqOneBotHistoryResult.Fetched(
            records = contextMessages,
            trimmedThroughOwnReply = lowerBoundIndex >= 0,
        )
    }

    private fun OneBotHistoryScope.isValid(): Boolean {
        if (!QQ_ID_PATTERN.matches(accountId) || !QQ_ID_PATTERN.matches(conversationId)) return false
        if (canonicalConversationId != when (conversationKind) {
                OneBotConversationKind.PRIVATE -> "private:$conversationId"
                OneBotConversationKind.GROUP -> "group:$conversationId"
            }
        ) return false
        if (lastOwnReplyMessageSequence != null && lastOwnReplyMessageSequence < 0) return false
        return when (conversationKind) {
            OneBotConversationKind.PRIVATE ->
                historyVisibility == com.elymbot.core.contract.PlatformHistoryVisibility.PRIVATE
            OneBotConversationKind.GROUP ->
                historyVisibility == com.elymbot.core.contract.PlatformHistoryVisibility.GROUP_PUBLIC
        }
    }

    private fun List<OneBotHistoryRecord>.inNaturalOrder(): List<OneBotHistoryRecord> = when {
        isEmpty() -> this
        all { it.messageSequence != null } -> sortedBy { it.messageSequence }
        else -> this
    }

    private fun JsonObject.isSuccessful(): Boolean {
        val status = (this["status"] as? JsonPrimitive)
            ?.takeIf(JsonPrimitive::isString)
            ?.contentOrNull
        val returnCode = this["retcode"]?.jsonPrimitive?.contentOrNull?.toIntOrNull()
        return status == "ok" && returnCode == 0
    }

    private fun JsonObject.historyMessages(): List<JsonElement>? {
        val data = this["data"] ?: return null
        return when (data) {
            is JsonArray -> data
            is JsonObject -> (data["messages"] as? JsonArray)
                ?: (data["message"] as? JsonArray)
            else -> null
        }
    }

    private companion object {
        const val GET_FRIEND_HISTORY_ACTION = "get_friend_msg_history"
        const val GET_GROUP_HISTORY_ACTION = "get_group_msg_history"
        const val MAX_HISTORY_MESSAGES = 50
    }
}
