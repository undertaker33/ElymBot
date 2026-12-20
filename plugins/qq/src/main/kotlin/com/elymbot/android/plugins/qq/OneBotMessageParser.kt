package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformMessageAuthorship
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

internal const val QQ_PLATFORM_ID = "qq"

private fun AgentMessageSegment.withMediaScope(route: MessageRoute): AgentMessageSegment = when (this) {
    is AgentMessageSegment.Image -> copy(resource = resource.copy(scope = route))
    is AgentMessageSegment.Audio -> copy(resource = resource.copy(scope = route))
    is AgentMessageSegment.Video -> copy(resource = resource.copy(scope = route))
    is AgentMessageSegment.File -> copy(resource = resource.copy(scope = route))
    else -> this
}

internal enum class OneBotConversationKind {
    PRIVATE,
    GROUP,
}

internal enum class OneBotPayloadError {
    MALFORMED,
    MISSING_ACCOUNT,
    MISSING_SENDER,
    MISSING_GROUP,
    MISSING_MESSAGE_ID,
}

internal sealed interface OneBotPayloadParseResult {
    data class Message(val event: OneBotInboundEvent) : OneBotPayloadParseResult

    data object Ignored : OneBotPayloadParseResult

    data class Invalid(val error: OneBotPayloadError) : OneBotPayloadParseResult
}

/** Raw media locations remain private to the QQ adapter and are never copied into Core metadata. */
internal data class OneBotMediaSource(
    val resourceId: String,
    val segmentType: String,
    val fileToken: String?,
    val downloadUrl: String?,
    val displayName: String?,
)

internal data class OneBotInboundEvent(
    val message: AgentMessage,
    val accountId: String,
    val senderId: String,
    val senderName: String?,
    val groupId: String?,
    val groupName: String?,
    val conversationKind: OneBotConversationKind,
    val mentionsSelf: Boolean,
    val mentionsAll: Boolean,
    val text: String,
    val mediaSources: List<OneBotMediaSource>,
) {
    val eventKey: String
        get() = "$QQ_PLATFORM_ID:$accountId:${message.messageId.orEmpty()}"

    fun toEnvelope(
        processing: PlatformInboundProcessing,
        historyVisibility: PlatformHistoryVisibility,
    ): PlatformInboundEnvelope {
        val contextOnly = processing == PlatformInboundProcessing.CONTEXT_ONLY
        val origin = if (contextOnly && historyVisibility == PlatformHistoryVisibility.GROUP_PUBLIC) {
            groupHistoryRoute()
        } else {
            message.origin
        }
        return PlatformInboundEnvelope(
            message = message.copy(
                origin = origin,
                target = if (contextOnly) null else message.target,
            ),
            processing = processing,
            historyVisibility = historyVisibility,
            authorship = if (senderId == accountId) PlatformMessageAuthorship.SELF_UNCERTAIN
                else PlatformMessageAuthorship.OTHER,
        )
    }

    fun withText(value: String): OneBotInboundEvent {
        val textReplaced = message.segments.mapNotNull { segment ->
            when (segment) {
                is AgentMessageSegment.Text -> null
                else -> segment
            }
        }
        return copy(
            message = message.copy(segments = listOf(AgentMessageSegment.Text(value)) + textReplaced),
            text = value,
        )
    }

    private fun groupHistoryRoute(): MessageRoute = MessageRoute(
        channelId = QQ_PLATFORM_ID,
        conversationId = "group:${groupId.orEmpty()}",
        accountId = accountId,
        actorId = senderId,
        scene = PlatformMessageScene.GROUP,
    )
}

/** Exact private route or explicitly public group route granted by the active host. */
internal data class OneBotHistoryScope(
    val accountId: String,
    val conversationKind: OneBotConversationKind,
    /** Private peer ID or public group ID, depending on [conversationKind]. */
    val conversationId: String,
    /** Host-authenticated conversation route preserved verbatim by the adapter. */
    val canonicalConversationId: String = when (conversationKind) {
        OneBotConversationKind.PRIVATE -> "private:$conversationId"
        OneBotConversationKind.GROUP -> "group:$conversationId"
    },
    val historyVisibility: PlatformHistoryVisibility,
    val lastOwnReplyMessageId: String? = null,
    val lastOwnReplyMessageSequence: Long? = null,
)

internal enum class OneBotInboundSource {
    LIVE,
    BACKFILL,
}

internal data class OneBotHistoryRecord(
    val event: OneBotInboundEvent,
    val messageSequence: Long?,
    val canonicalConversationId: String,
    val source: OneBotInboundSource = OneBotInboundSource.BACKFILL,
)

internal sealed interface OneBotHistoryItemParseResult {
    data class Message(val record: OneBotHistoryRecord) : OneBotHistoryItemParseResult

    data object Ignored : OneBotHistoryItemParseResult

    data object Invalid : OneBotHistoryItemParseResult
}

/** Converts OneBot message events into Core-owned message and route types. */
internal class OneBotMessageParser(
    private val json: Json = Json,
) {
    fun parse(payload: String): OneBotPayloadParseResult {
        val root = runCatching { json.parseToJsonElement(payload) as? JsonObject }.getOrNull()
            ?: return OneBotPayloadParseResult.Invalid(OneBotPayloadError.MALFORMED)
        val sent = root.scalar("post_type") == "message_sent"
        if (root.scalar("post_type") != "message" && !sent) return OneBotPayloadParseResult.Ignored

        val conversationKind = when (root.scalar("message_type")) {
            "private" -> OneBotConversationKind.PRIVATE
            "group" -> OneBotConversationKind.GROUP
            else -> return OneBotPayloadParseResult.Ignored
        }
        val accountId = root.scalar("self_id")?.takeIf(String::isNotBlank)
            ?: return OneBotPayloadParseResult.Invalid(OneBotPayloadError.MISSING_ACCOUNT)
        val senderId = root.scalar("user_id")?.takeIf(String::isNotBlank)
            ?: return OneBotPayloadParseResult.Invalid(OneBotPayloadError.MISSING_SENDER)
        if (sent && senderId != accountId) return OneBotPayloadParseResult.Ignored
        val privatePeer = if (conversationKind == OneBotConversationKind.PRIVATE && senderId == accountId) {
            root.scalar("target_id")?.takeIf { QQ_ID_PATTERN.matches(it) && it != accountId }
                ?: return OneBotPayloadParseResult.Ignored
        } else senderId
        val sender = root["sender"] as? JsonObject
        val senderName = if (conversationKind == OneBotConversationKind.GROUP) {
            sender?.displayName("card", "nickname")
        } else {
            sender?.displayName("nickname", "card")
        }
        val groupId = if (conversationKind == OneBotConversationKind.GROUP) {
            root.scalar("group_id")?.takeIf(String::isNotBlank)
                ?: return OneBotPayloadParseResult.Invalid(OneBotPayloadError.MISSING_GROUP)
        } else {
            null
        }
        val groupName = if (conversationKind == OneBotConversationKind.GROUP) {
            root.displayName("group_name")
        } else {
            null
        }
        val messageId = root.scalar("message_id")?.takeIf(String::isNotBlank)
            ?: return OneBotPayloadParseResult.Invalid(OneBotPayloadError.MISSING_MESSAGE_ID)

        val parsedSegments = parseSegments(
            message = root["message"],
            fallbackRawMessage = root.scalar("raw_message").orEmpty(),
            accountId = accountId,
            messageId = messageId,
        )
        val targetRoute = MessageRoute(
            channelId = QQ_PLATFORM_ID,
            conversationId = if (groupId == null) "private:$privatePeer" else "group:$groupId",
            accountId = accountId,
            actorId = if (groupId == null) privatePeer else null,
            scene = if (groupId == null) PlatformMessageScene.PRIVATE else PlatformMessageScene.GROUP,
        )
        val originRoute = MessageRoute(
            channelId = QQ_PLATFORM_ID,
            conversationId = if (groupId == null) {
                "private:$privatePeer"
            } else {
                "group:$groupId"
            },
            accountId = accountId,
            actorId = senderId,
            scene = if (groupId == null) PlatformMessageScene.PRIVATE else PlatformMessageScene.GROUP,
        )
        val timestampMillis = root.scalar("time")?.toLongOrNull()?.let { seconds ->
            seconds.takeIf { it >= 0 }?.times(1_000L)
        }
        val reference = parsedSegments.replyMessageId?.let { replyMessageId ->
            MessageReference(route = targetRoute, messageId = replyMessageId)
        }
        val message = AgentMessage(
            messageId = messageId,
            createdAtEpochMillis = timestampMillis,
            origin = originRoute,
            target = targetRoute,
            reference = reference,
            segments = parsedSegments.segments.map { it.withMediaScope(originRoute) },
        )
        return OneBotPayloadParseResult.Message(
            OneBotInboundEvent(
                message = message,
                accountId = accountId,
                senderId = senderId,
                senderName = senderName,
                groupId = groupId,
                groupName = groupName,
                conversationKind = conversationKind,
                mentionsSelf = parsedSegments.mentionedUserIds.contains(accountId),
                mentionsAll = parsedSegments.mentionedAll,
                text = parsedSegments.text,
                mediaSources = parsedSegments.mediaSources,
            ),
        )
    }

    /** Converts one item returned by a friend/group history action into the same event identity as live input. */
    fun parseHistoryItem(
        message: JsonObject,
        scope: OneBotHistoryScope,
    ): OneBotHistoryItemParseResult {
        val postType = message.scalar("post_type")
        val sent = postType == "message_sent"
        if (postType != null && postType != "message" && !sent) return OneBotHistoryItemParseResult.Ignored
        val messageType = message.scalar("message_type")
        if (!sent && messageType != null && messageType !in setOf("private", "group")) {
            return OneBotHistoryItemParseResult.Ignored
        }
        val expectedType = when (scope.conversationKind) {
            OneBotConversationKind.PRIVATE -> "private"
            OneBotConversationKind.GROUP -> "group"
        }
        if ((sent || messageType != null) && messageType != expectedType) return OneBotHistoryItemParseResult.Invalid
        // NapCat omits the private peer on sent history. The scoped action supplies it.
        if (sent) {
            if (message.scalar("self_id") != scope.accountId ||
                message.scalar("user_id") != scope.accountId ||
                (message["sender"] as? JsonObject)?.scalar("user_id") != scope.accountId ||
                ("sender_id" in message && message.scalar("sender_id") != scope.accountId) ||
                ("target_id" in message && message.scalar("target_id") != scope.conversationId) ||
                (scope.conversationKind == OneBotConversationKind.GROUP && message.scalar("group_id") != scope.conversationId)
            ) return OneBotHistoryItemParseResult.Invalid
        }
        return parseHistoryMessage(message, scope)
            ?.let(OneBotHistoryItemParseResult::Message)
            ?: OneBotHistoryItemParseResult.Invalid
    }

    fun parseHistoryMessage(
        message: JsonObject,
        scope: OneBotHistoryScope,
    ): OneBotHistoryRecord? {
        if (!QQ_ID_PATTERN.matches(scope.accountId) || !QQ_ID_PATTERN.matches(scope.conversationId)) return null
        val expectedVisibility = when (scope.conversationKind) {
            OneBotConversationKind.PRIVATE -> PlatformHistoryVisibility.PRIVATE
            OneBotConversationKind.GROUP -> PlatformHistoryVisibility.GROUP_PUBLIC
        }
        val expectedConversationId = when (scope.conversationKind) {
            OneBotConversationKind.PRIVATE -> "private:${scope.conversationId}"
            OneBotConversationKind.GROUP -> "group:${scope.conversationId}"
        }
        if (scope.historyVisibility != expectedVisibility ||
            scope.canonicalConversationId != expectedConversationId
        ) return null

        if (listOf("self_id", "account_id").any { key ->
                message.scalar(key)?.let { it != scope.accountId } == true
            }
        ) return null
        val explicitPrivatePeerIds = listOf("peer_id", "peer_uin", "friend_id")
        if (scope.conversationKind == OneBotConversationKind.PRIVATE &&
            explicitPrivatePeerIds.any { key ->
                message.scalar(key)?.let { it != scope.conversationId } == true
            }
        ) return null
        val responseGroupId = message.scalar("group_id")
        if (scope.conversationKind == OneBotConversationKind.GROUP &&
            responseGroupId?.let { it != scope.conversationId } == true
        ) return null
        if (scope.conversationKind == OneBotConversationKind.PRIVATE && responseGroupId != null) return null

        val messageId = message.scalar("message_id")?.takeIf(String::isNotBlank) ?: return null
        val sender = message["sender"] as? JsonObject
        val senderIdFromSender = sender?.scalar("user_id")?.takeIf(String::isNotBlank)
        val senderIdFromMessage = message.scalar("user_id")?.takeIf(String::isNotBlank)
        if (senderIdFromSender != null && senderIdFromMessage != null &&
            senderIdFromSender != senderIdFromMessage
        ) return null
        val senderId = senderIdFromSender
            ?: senderIdFromMessage
            ?: message.scalar("user_id")?.takeIf(String::isNotBlank)
            ?: message.scalar("sender_id")?.takeIf(String::isNotBlank)
            ?: return null
        if (!QQ_ID_PATTERN.matches(senderId)) return null
        if (scope.conversationKind == OneBotConversationKind.PRIVATE &&
            senderId != scope.accountId && senderId != scope.conversationId
        ) return null

        val groupId = scope.conversationId.takeIf { scope.conversationKind == OneBotConversationKind.GROUP }
        val peerId = scope.conversationId.takeIf { scope.conversationKind == OneBotConversationKind.PRIVATE }
        val parsedSegments = parseSegments(
            message = message["message"],
            fallbackRawMessage = message.scalar("raw_message").orEmpty(),
            accountId = scope.accountId,
            messageId = messageId,
        )
        val targetRoute = MessageRoute(
            channelId = QQ_PLATFORM_ID,
            conversationId = if (groupId == null) "private:${peerId.orEmpty()}" else "group:$groupId",
            accountId = scope.accountId,
            actorId = if (groupId == null) peerId else null,
            scene = if (groupId == null) PlatformMessageScene.PRIVATE else PlatformMessageScene.GROUP,
        )
        val originRoute = if (groupId == null) {
            MessageRoute(
                channelId = QQ_PLATFORM_ID,
                conversationId = "private:${peerId.orEmpty()}",
                accountId = scope.accountId,
                actorId = senderId,
                scene = PlatformMessageScene.PRIVATE,
            )
        } else {
            MessageRoute(
                channelId = QQ_PLATFORM_ID,
                conversationId = "group:$groupId",
                accountId = scope.accountId,
                actorId = senderId,
                scene = PlatformMessageScene.GROUP,
            )
        }
        val timestampMillis = message.scalar("time")?.toLongOrNull()?.let { seconds ->
            seconds.takeIf { it >= 0 }?.times(1_000L)
        }
        val messageSequence = (message.scalar("real_seq") ?: message.scalar("message_seq"))
            ?.toLongOrNull()
            ?.takeIf { it >= 0 }
        val reference = parsedSegments.replyMessageId?.let { replyMessageId ->
            MessageReference(route = targetRoute, messageId = replyMessageId)
        }
        return OneBotHistoryRecord(
            event = OneBotInboundEvent(
                message = AgentMessage(
                    messageId = messageId,
                    createdAtEpochMillis = timestampMillis,
                    origin = originRoute,
                    target = targetRoute,
                    reference = reference,
                    segments = parsedSegments.segments.map { it.withMediaScope(originRoute) },
                ),
                accountId = scope.accountId,
                senderId = senderId,
                senderName = if (groupId == null) {
                    sender?.displayName("nickname", "card")
                } else {
                    sender?.displayName("card", "nickname")
                },
                groupId = groupId,
                groupName = message.displayName("group_name"),
                conversationKind = scope.conversationKind,
                mentionsSelf = parsedSegments.mentionedUserIds.contains(scope.accountId),
                mentionsAll = parsedSegments.mentionedAll,
                text = parsedSegments.text,
                mediaSources = parsedSegments.mediaSources,
            ),
            messageSequence = messageSequence,
            canonicalConversationId = scope.canonicalConversationId,
        )
    }

    private fun parseSegments(
        message: JsonElement?,
        fallbackRawMessage: String,
        accountId: String,
        messageId: String,
    ): ParsedSegments {
        val output = mutableListOf<AgentMessageSegment>()
        val mediaSources = mutableListOf<OneBotMediaSource>()
        val mentionedUserIds = mutableSetOf<String>()
        val text = StringBuilder()
        var mentionedAll = false
        var replyMessageId: String? = null

        fun consume(type: String, data: JsonObject?, index: Int) {
            when (type) {
                "text" -> {
                    val value = data?.scalar("text").orEmpty()
                    if (value.isNotEmpty()) {
                        text.append(value)
                        output += AgentMessageSegment.Text(value)
                    }
                }
                "at" -> {
                    val target = data?.scalar("qq").orEmpty()
                    if (target.equals("all", ignoreCase = true)) {
                        mentionedAll = true
                        output += AgentMessageSegment.Mention(accountId = "", all = true)
                    } else if (QQ_ID_PATTERN.matches(target)) {
                        mentionedUserIds += target
                        output += AgentMessageSegment.Mention(target)
                    } else output += AgentMessageSegment.Unknown("at")
                }
                "reply" -> replyMessageId = data?.scalar("id")?.takeIf(String::isNotBlank)
                "image", "record", "audio", "voice", "video", "file" -> {
                    val parsed = mediaSegment(type, data, accountId, messageId, index)
                    if (parsed != null) {
                        output += parsed.segment
                        mediaSources += parsed.source
                    }
                }
                "json" -> output += data?.scalar("data")?.let(::parseQqShareCard)
                    ?: AgentMessageSegment.Unknown("json")
                "face" -> output += data?.scalar("id")?.takeIf(String::isNotBlank)
                    ?.let { AgentMessageSegment.Emoji(it) } ?: AgentMessageSegment.Unknown("face")
                else -> output += AgentMessageSegment.Unknown(type.takeIf { it.matches(Regex("[a-zA-Z0-9_]{1,40}")) } ?: "unknown")
            }
        }

        val array = message as? JsonArray
        if (array != null) {
            array.forEachIndexed { index, element ->
                val segment = element as? JsonObject
                if (segment == null) {
                    output += AgentMessageSegment.Unknown("unknown")
                    return@forEachIndexed
                }
                consume(segment.scalar("type").orEmpty(), segment["data"] as? JsonObject, index)
            }
        } else {
            val raw = (message as? JsonPrimitive)?.takeIf { it.isString }?.content
                ?.takeIf(String::isNotBlank) ?: fallbackRawMessage
            var cursor = 0
            var index = 0
            for (match in CQ_SEGMENT_REGEX.findAll(raw)) {
                val plain = raw.substring(cursor, match.range.first).replace("&#91;", "[").replace("&#93;", "]").replace("&amp;", "&")
                if (plain.isNotEmpty()) consume("text", JsonObject(mapOf("text" to JsonPrimitive(plain))), index++)
                val data = parseCqData(match.groupValues.getOrElse(2) { "" }).mapValues {
                    JsonPrimitive(it.value.replace("&#44;", ",").replace("&#91;", "[").replace("&#93;", "]").replace("&amp;", "&"))
                }
                consume(match.groupValues[1].lowercase(), JsonObject(data), index++)
                cursor = match.range.last + 1
            }
            val trailing = raw.substring(cursor).replace("&#91;", "[").replace("&#93;", "]").replace("&amp;", "&")
            if (trailing.isNotEmpty()) consume("text", JsonObject(mapOf("text" to JsonPrimitive(trailing))), index)
        }
        return ParsedSegments(text.toString().trim(), output, mediaSources, mentionedUserIds, mentionedAll, replyMessageId)
    }

    private fun mediaSegment(
        segmentType: String,
        data: JsonObject?,
        accountId: String,
        messageId: String,
        segmentIndex: Int,
    ): ParsedMedia? {
        val normalizedType = when (segmentType) {
            "image" -> "image"
            "record", "audio", "voice" -> "audio"
            "video" -> "video"
            "file" -> "file"
            else -> return null
        }
        val resourceId = "$QQ_PLATFORM_ID:$accountId:$messageId:$segmentIndex"
        val displayName = data?.scalar("name")?.takeIf {
            it.isNotBlank() && it.length <= 128 && it.none { char -> char == '/' || char == '\\' || char == ':' || char.isISOControl() }
        }
        val sizeBytes = data?.scalar("size")?.toLongOrNull()?.takeIf { it >= 0 }
        val reference = MediaResourceReference(
            resourceId = resourceId,
            mediaType = when (normalizedType) {
                "image" -> "image/*"
                "audio" -> "audio/*"
                "video" -> "video/*"
                else -> "application/octet-stream"
            },
            displayName = displayName,
            sizeBytes = sizeBytes,
        )
        val source = OneBotMediaSource(
            resourceId = resourceId,
            segmentType = normalizedType,
            fileToken = data?.scalar("file")?.takeIf(String::isNotBlank),
            downloadUrl = data?.scalar("url")?.takeIf(String::isNotBlank),
            displayName = displayName,
        )
        val segment = when (normalizedType) {
            "image" -> AgentMessageSegment.Image(reference)
            "audio" -> AgentMessageSegment.Audio(reference)
            "video" -> AgentMessageSegment.Video(reference)
            else -> AgentMessageSegment.File(reference)
        }
        return ParsedMedia(segment, source)
    }

    private fun appendText(builder: StringBuilder, value: String) {
        if (value.isNotEmpty()) builder.append(value)
    }

    private fun parseCqData(value: String): Map<String, String> = value
        .split(',')
        .mapNotNull { part ->
            val separator = part.indexOf('=')
            if (separator <= 0) return@mapNotNull null
            part.substring(0, separator) to part.substring(separator + 1)
        }
        .toMap()

    private fun JsonObject.scalar(key: String): String? = this[key].scalar()

    private fun JsonElement?.scalar(): String? = when (this) {
        null, JsonNull -> null
        is JsonPrimitive -> content
        else -> null
    }

    private data class ParsedSegments(
        val text: String,
        val segments: List<AgentMessageSegment>,
        val mediaSources: List<OneBotMediaSource>,
        val mentionedUserIds: Set<String>,
        val mentionedAll: Boolean,
        val replyMessageId: String?,
    )

    private data class ParsedMedia(
        val segment: AgentMessageSegment,
        val source: OneBotMediaSource,
    )

    private companion object {
        val CQ_SEGMENT_REGEX = Regex("\\[CQ:([a-zA-Z0-9_]+)(?:,([^\\]]*))?]", RegexOption.IGNORE_CASE)
    }
}

private fun JsonObject.scalar(key: String): String? = this[key].scalar()

private fun JsonObject.displayName(vararg keys: String): String? = keys.firstNotNullOfOrNull { key ->
    (this[key] as? JsonPrimitive)
        ?.takeIf(JsonPrimitive::isString)
        ?.content
        ?.trim()
        ?.takeIf(String::isNotEmpty)
}

private fun JsonElement?.scalar(): String? = when (this) {
    null, JsonNull -> null
    is JsonPrimitive -> content
    else -> null
}
