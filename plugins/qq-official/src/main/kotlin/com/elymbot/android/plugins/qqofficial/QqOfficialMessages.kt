package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.net.URI
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull

internal data class QqOfficialReplyContext(
    val route: MessageRoute,
    val messageId: String,
    val expiresAtMillis: Long,
    val sentCount: Int = 0,
)

internal data class QqOfficialMessageReferenceIndex(
    val route: MessageRoute,
    val messageId: String,
    val referenceIndex: String,
    val expiresAtMillis: Long,
)

internal data class QqOfficialReplyReservation(
    val context: QqOfficialReplyContext,
    val sequence: Int,
)

/** In-memory event contexts enforce the platform reply window and per-message reply limit. */
internal class QqOfficialMessages(
    private val installation: ToolInstallationIdentity,
    private val directory: QqOfficialDirectory,
    private val leases: QqOfficialMediaLeases,
    private val nowMillis: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val contexts = LinkedHashMap<String, QqOfficialReplyContext>()
    private val referenceIndices = LinkedHashMap<String, QqOfficialMessageReferenceIndex>()
    private val messageIdsByReferenceIndex = LinkedHashMap<String, QqOfficialMessageReferenceIndex>()
    private val ambiguousReferenceIndices = LinkedHashMap<String, Long>()
    private var referenceResolutionDisabledUntilMillis = 0L
    private val seen = LinkedHashSet<String>()

    fun reset() = synchronized(lock) {
        contexts.clear()
        referenceIndices.clear()
        messageIdsByReferenceIndex.clear()
        ambiguousReferenceIndices.clear()
        referenceResolutionDisabledUntilMillis = 0L
        seen.clear()
        leases.clear()
    }

    fun rememberOutboundMessage(route: MessageRoute, messageId: String, referenceIndex: String?) = synchronized(lock) {
        val index = referenceIndex?.takeIf(::validReferenceIndex) ?: return@synchronized
        rememberReferenceIndex(route, messageId, index, nowMillis())
    }

    /** Resolve only a platform index previously attached to this installation, account and route. */
    fun referenceIndex(route: MessageRoute, messageId: String): String? = synchronized(lock) {
        val now = nowMillis()
        prune(now)
        val candidate = referenceIndices[contextKey(route, messageId)] ?: return@synchronized null
        candidate.referenceIndex.takeIf {
            candidate.route == route.copy(actorId = null) &&
                contextKey(route, candidate.referenceIndex) !in ambiguousReferenceIndices &&
                candidate.expiresAtMillis >= now
        }
    }

    /** Resolve only an index previously observed for a raw message ID on this route. */
    fun messageIdForReferenceIndex(route: MessageRoute, referenceIndex: String): String? = synchronized(lock) {
        val now = nowMillis()
        prune(now)
        if (!validReferenceIndex(referenceIndex) || route.channelId != QqOfficialPlatformHandle.PLATFORM_ID ||
            route.installationIdentity != installation || route.accountId.isNullOrBlank() ||
            route.scene !in setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP)
        ) return@synchronized null
        messageIdForReferenceIndexLocked(route, referenceIndex, now)
    }

    /** Record identity fields before handing message content to host admission. */
    fun observeSource(eventType: String, data: JsonObject) {
        val author = data.obj("author") ?: return
        val bot = author.boolean("bot")
        if (author["bot"] != null && bot == null) return
        if (bot == true) return
        when (eventType) {
            EVENT_C2C -> author.string("user_openid")?.takeIf(::validOpaqueId)
                ?.let { directory.observePrivateUser(it, author.string("username")) }
            EVENT_GROUP_AT -> {
                val groupId = data.string("group_openid")?.takeIf(::validOpaqueId) ?: return
                directory.observeGroup(groupId)
                author.string("member_openid")?.takeIf(::validOpaqueId)?.let { memberId ->
                    directory.observeGroupMember(groupId, memberId, author.string("member_nickname") ?: author.string("username"))
                }
                (data["mentions"] as? JsonArray).orEmpty().take(MAX_MENTIONS).forEach { rawMention ->
                    val mention = rawMention as? JsonObject ?: return@forEach
                    val memberId = mention.string("member_openid")?.takeIf(::validOpaqueId) ?: return@forEach
                    directory.observeGroupMember(groupId, memberId, mention.string("username"))
                }
            }
        }
    }

    /** Parse the two server-defined user-message events after validating their scoped sender IDs. */
    fun parse(eventType: String, data: JsonObject, account: QqOfficialAccount): PlatformInboundEnvelope? {
        val author = data.obj("author") ?: return null
        val authorBot = author.boolean("bot")
        if (author["bot"] != null && authorBot == null) return null
        if (authorBot == true) return null
        val source = when (eventType) {
            EVENT_C2C -> {
                val userId = author.string("user_openid")?.takeIf(::validOpaqueId) ?: return null
                ParsedSource(PlatformMessageScene.PRIVATE, userId, userId, author.string("username"))
            }
            EVENT_GROUP_AT -> {
                val groupId = data.string("group_openid")?.takeIf(::validOpaqueId) ?: return null
                val memberId = author.string("member_openid")?.takeIf(::validOpaqueId) ?: return null
                ParsedSource(
                    PlatformMessageScene.GROUP,
                    groupId,
                    memberId,
                    author.string("member_nickname") ?: author.string("username"),
                )
            }
            else -> return null
        }
        val messageId = data.string("id")?.takeIf(::validOpaqueId) ?: return null
        val route = MessageRoute(
            channelId = QqOfficialPlatformHandle.PLATFORM_ID,
            conversationId = source.conversationId,
            accountId = account.appId,
            actorId = source.actorId,
            installationIdentity = installation,
            scene = source.scene,
        )
        val dedupKey = "${account.appId}:${eventType}:$messageId"
        synchronized(lock) {
            prune(nowMillis())
            if (!seen.add(dedupKey)) return null
            while (seen.size > MAX_SEEN_MESSAGES) seen.remove(seen.first())
        }
        val messageType = data.long("message_type")?.takeIf { it in 0..MAX_MESSAGE_TYPE.toLong() }?.toInt()
        val messageScene = messageSceneExt(data)
        val segments = mutableListOf<AgentMessageSegment>()
        val referenceIndex = if (messageType == MESSAGE_TYPE_REFERENCE) {
            messageScene["ref_msg_idx"]?.takeIf(::validReferenceIndex)
        } else null

        when (messageType) {
            MESSAGE_TYPE_TEXT, null -> segments += parseContentAndAttachments(data, route)
            MESSAGE_TYPE_ARK -> {
                segments += parseArkCard(data.obj("ark_data"))
                segments += parseContentAndAttachments(data, route)
            }
            MESSAGE_TYPE_PARALLEL, MESSAGE_TYPE_FORWARD -> {
                appendText(data, segments)
                parseForwardElements(data, route, depth = 0)?.let(segments::add)
                    ?: segments.add(AgentMessageSegment.Unknown("qq.msg_elements.missing"))
                segments += parseAttachments(data["attachments"], route)
            }
            MESSAGE_TYPE_REFERENCE -> {
                val quoted = parseForwardElements(data, route, depth = 0)
                if (quoted != null) segments += quoted else segments += AgentMessageSegment.Unknown("qq.reference.content")
                appendText(data, segments)
                segments += parseAttachments(data["attachments"], route)
            }
            MESSAGE_TYPE_NUDGE -> {
                appendText(data, segments)
                segments += AgentMessageSegment.Unknown("qq.message_type.nudge")
            }
            else -> {
                appendText(data, segments)
                segments += parseAttachments(data["attachments"], route)
                segments += AgentMessageSegment.Unknown("qq.message_type.$messageType")
            }
        }
        if (data["message_type"] != null && messageType == null) {
            segments += AgentMessageSegment.Unknown("qq.message_type.invalid")
        } else if (data["message_type"] == null) {
            segments += AgentMessageSegment.Unknown("qq.message_type.missing")
        }
        if (eventType == EVENT_GROUP_AT) {
            // GROUP_AT has already removed the robot's leading @ from content.
            segments.add(0, AgentMessageSegment.Mention(account.appId, account.botName))
            parseGroupMentions(data).forEach(segments::add)
        }
        if (segments.isEmpty()) return null
        val currentTime = nowMillis()
        val receivedAt = parseTimestamp(data.string("timestamp")) ?: currentTime
        val lifetime = PRIVATE_REPLY_WINDOW_MS
        val referencedMessageId = synchronized(lock) {
            prune(currentTime)
            val messageIndex = messageScene["msg_idx"]?.takeIf(::validReferenceIndex)
            if (messageIndex != null) rememberReferenceIndex(route, messageId, messageIndex, currentTime)
            referenceIndex?.let { messageIdForReferenceIndexLocked(route, it, currentTime) }
                ?.takeIf { it != messageId }
        }
        if (messageType == MESSAGE_TYPE_REFERENCE) {
            if (referenceIndex == null) {
                segments += AgentMessageSegment.Unknown("qq.reference.index")
            } else if (referencedMessageId == null) {
                segments += AgentMessageSegment.Unknown("qq.reference.unavailable")
            }
        }
        synchronized(lock) {
            contexts[contextKey(route, messageId)] = QqOfficialReplyContext(
                route = route.copy(actorId = null),
                messageId = messageId,
                expiresAtMillis = minOf(receivedAt + lifetime, currentTime + lifetime),
            )
            while (contexts.size > MAX_CONTEXTS) contexts.remove(contexts.keys.first())
        }
        return PlatformInboundEnvelope(
            message = AgentMessage(
                messageId = messageId,
                createdAtEpochMillis = receivedAt,
                origin = route,
                target = route.copy(actorId = null),
                reference = referencedMessageId?.let { MessageReference(route.copy(actorId = null), it) },
                segments = segments,
            ),
            processing = PlatformInboundProcessing.TRIGGER_AGENT,
            historyVisibility = if (source.scene == PlatformMessageScene.PRIVATE) {
                PlatformHistoryVisibility.PRIVATE
            } else {
                PlatformHistoryVisibility.GROUP_MEMBER
            },
            // These exact server event types identify an external sender. The official C2C and
            // GROUP_AT schemas may omit author.bot, while an explicit bot echo is rejected above.
            authorship = PlatformMessageAuthorship.OTHER,
        )
    }

    private fun parseContentAndAttachments(data: JsonObject, route: MessageRoute): List<AgentMessageSegment> =
        buildList {
            appendText(data, this)
            addAll(parseAttachments(data["attachments"], route))
        }

    private fun appendText(data: JsonObject, target: MutableList<AgentMessageSegment>) {
        data.string("content")?.takeIf { it.length <= MAX_MESSAGE_CHARS && it.isNotBlank() }
            ?.let { target += AgentMessageSegment.Text(it) }
    }

    private fun parseAttachments(raw: JsonElement?, route: MessageRoute): List<AgentMessageSegment> {
        if (raw == null) return emptyList()
        val attachments = raw as? JsonArray ?: return listOf(AgentMessageSegment.Unknown("qq.attachments.invalid"))
        val parsed = attachments.take(MAX_ATTACHMENTS).mapNotNull { item ->
            val attachment = item as? JsonObject ?: return@mapNotNull AgentMessageSegment.Unknown("qq.attachment.invalid")
            val rawType = attachment.string("content_type")?.take(MAX_CONTENT_TYPE_CHARS)
            val filename = attachment.string("filename")?.let(::safeFileName)
            val extensionType = fallbackContentType(filename)
            val declaredType = rawType?.lowercase()
            val isVoice = declaredType == "voice"
            if (rawType == null && extensionType == "application/octet-stream") {
                return@mapNotNull AgentMessageSegment.Unknown("qq.attachment.unknown")
            }
            val resourceType = when {
                isVoice && attachment.string("voice_wav_url") != null -> "audio/wav"
                isVoice && extensionType == "audio/silk" -> "audio/silk"
                isVoice -> "audio/unknown"
                declaredType == "file" -> "application/octet-stream"
                declaredType != null && declaredType in IMAGE_MEDIA_TYPES -> declaredType
                declaredType != null && declaredType == "video/mp4" -> declaredType
                declaredType != null && declaredType in VOICE_MEDIA_TYPES -> declaredType
                rawType == null -> extensionType
                else -> return@mapNotNull AgentMessageSegment.Unknown(unknownAttachmentKind(rawType))
            }
            val rawUrl = (if (isVoice) attachment.string("voice_wav_url") ?: attachment.string("url") else attachment.string("url"))
                ?: return@mapNotNull AgentMessageSegment.Unknown("qq.attachment.url_missing")
            val url = checkedMediaUrl(rawUrl)
                ?: return@mapNotNull AgentMessageSegment.Unknown("qq.attachment.url_unsupported")
            val size = attachment.long("size")
            if (size != null && (size !in 1..MAX_MEDIA_SIZE_BYTES || size > maxInboundBytes(resourceType))) {
                return@mapNotNull AgentMessageSegment.Unknown("qq.attachment.size_limit")
            }
            val ref = leases.create(route, url, resourceType, filename, size)
                ?: return@mapNotNull AgentMessageSegment.Unknown("qq.attachment.capacity")
            when {
                resourceType.startsWith("image/") -> AgentMessageSegment.Image(ref)
                resourceType.startsWith("audio/") -> AgentMessageSegment.Audio(ref)
                resourceType.startsWith("video/") -> AgentMessageSegment.Video(ref)
                else -> AgentMessageSegment.File(ref)
            }
        }
        return if (attachments.size > MAX_ATTACHMENTS) parsed + AgentMessageSegment.Unknown("qq.attachments.truncated") else parsed
    }

    private fun maxInboundBytes(mediaType: String): Long = when {
        mediaType.startsWith("image/") -> MAX_INBOUND_IMAGE_BYTES
        mediaType.startsWith("video/") || mediaType.startsWith("audio/") -> MAX_INBOUND_AV_BYTES
        else -> MAX_INBOUND_FILE_BYTES
    }

    private fun parseGroupMentions(data: JsonObject): List<AgentMessageSegment> {
        val rawMentions = data["mentions"] ?: return emptyList()
        val mentions = rawMentions as? JsonArray ?: return listOf(AgentMessageSegment.Unknown("qq.mentions.invalid"))
        val parsed = mentions.take(MAX_MENTIONS).map { raw ->
            val mention = raw as? JsonObject ?: return@map AgentMessageSegment.Unknown("qq.mention.invalid")
            val memberId = mention.string("member_openid")?.takeIf(::validOpaqueId)
                ?: return@map AgentMessageSegment.Unknown("qq.mention.id_missing")
            AgentMessageSegment.Mention(memberId, mention.string("username")?.take(MAX_DISPLAY_NAME_CHARS))
        }
        return if (mentions.size > MAX_MENTIONS) parsed + AgentMessageSegment.Unknown("qq.mentions.truncated") else parsed
    }

    private fun parseArkCard(ark: JsonObject?): AgentMessageSegment {
        val kind = ark?.string("ark_type")?.lowercase()?.take(MAX_ARK_KIND_CHARS)
            ?: return AgentMessageSegment.Unknown("qq.ark.unknown")
        val fields = ark.obj("fields")
        if (kind !in KNOWN_CARD_TYPES) return AgentMessageSegment.Unknown("qq.ark.${safeKind(kind)}")
        val title = fields?.string("title")?.take(MAX_CARD_FIELD_CHARS)
            ?: ark.string("ark_name")?.take(MAX_CARD_FIELD_CHARS)
            ?: kind
        val description = listOfNotNull(
            kind,
            fields?.string("desc")?.take(MAX_CARD_FIELD_CHARS),
        ).joinToString(" · ").take(MAX_CARD_FIELD_CHARS)
        val url = fields?.string("jump_url")?.take(MAX_CARD_URL_CHARS)?.let(::safeCardUrl)
        return AgentMessageSegment.Card(title = title, url = url, description = description)
    }

    private fun parseForwardElements(data: JsonObject, route: MessageRoute, depth: Int): AgentMessageSegment? {
        val elements = data["msg_elements"] as? JsonArray ?: return null
        if (depth >= MAX_NESTED_DEPTH) return AgentMessageSegment.Unknown("qq.msg_elements.depth_limit")
        val messages = elements.take(MAX_NESTED_ELEMENTS).map { raw ->
            val element = raw as? JsonObject
            val elementId = element?.string("msg_idx")?.takeIf(::validReferenceIndex)
            val segments = element?.let { parseElementSegments(it, route, depth) }
                ?.takeIf { it.isNotEmpty() }
                ?: listOf(AgentMessageSegment.Unknown("qq.msg_element.invalid"))
            AgentMessage(
                messageId = elementId,
                origin = route.copy(actorId = null),
                target = route.copy(actorId = null),
                segments = segments,
            )
        }
        val bounded = if (elements.size > MAX_NESTED_ELEMENTS) {
            messages + AgentMessage(
                origin = route.copy(actorId = null),
                target = route.copy(actorId = null),
                segments = listOf(AgentMessageSegment.Unknown("qq.msg_elements.truncated")),
            )
        } else messages
        return bounded.takeIf { it.isNotEmpty() }?.let { AgentMessageSegment.Forward(it) }
    }

    private fun parseElementSegments(element: JsonObject, route: MessageRoute, depth: Int): List<AgentMessageSegment> {
        if (depth >= MAX_NESTED_DEPTH) return listOf(AgentMessageSegment.Unknown("qq.msg_element.depth_limit"))
        val segments = mutableListOf<AgentMessageSegment>()
        val type = element.long("message_type")?.takeIf { it in 0..MAX_MESSAGE_TYPE.toLong() }?.toInt()
        when (type) {
            MESSAGE_TYPE_TEXT, null -> segments += parseContentAndAttachments(element, route)
            MESSAGE_TYPE_ARK -> {
                segments += parseArkCard(element.obj("ark_data"))
                segments += parseContentAndAttachments(element, route)
            }
            MESSAGE_TYPE_PARALLEL, MESSAGE_TYPE_FORWARD, MESSAGE_TYPE_REFERENCE -> {
                appendText(element, segments)
                val nested = parseForwardElements(element, route, depth + 1)
                if (nested != null) segments += nested else segments += AgentMessageSegment.Unknown("qq.msg_element.nested_missing")
                segments += parseAttachments(element["attachments"], route)
            }
            MESSAGE_TYPE_NUDGE -> {
                appendText(element, segments)
                segments += AgentMessageSegment.Unknown("qq.msg_element.nudge")
            }
            else -> {
                appendText(element, segments)
                segments += parseAttachments(element["attachments"], route)
                segments += AgentMessageSegment.Unknown("qq.msg_element.type_$type")
            }
        }
        if (element["message_type"] != null && type == null) segments += AgentMessageSegment.Unknown("qq.msg_element.type_invalid")
        return segments
    }

    private fun messageSceneExt(data: JsonObject): Map<String, String> {
        val ext = data.obj("message_scene")?.get("ext") as? JsonArray ?: return emptyMap()
        return buildMap {
            ext.take(MAX_SCENE_EXT_ITEMS).forEach { item ->
                val value = (item as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return@forEach
                val separator = value.indexOf('=')
                if (separator <= 0) return@forEach
                val key = value.substring(0, separator)
                if (key == "msg_idx" || key == "ref_msg_idx") put(key, value.substring(separator + 1))
            }
        }
    }

    private fun rememberReferenceIndex(route: MessageRoute, messageId: String, index: String, now: Long) {
        if (route.channelId != QqOfficialPlatformHandle.PLATFORM_ID || route.installationIdentity != installation ||
            route.accountId.isNullOrBlank() ||
            route.scene !in setOf(PlatformMessageScene.PRIVATE, PlatformMessageScene.GROUP) ||
            !validOpaqueId(messageId) || !validReferenceIndex(index)
        ) return
        prune(now)
        val normalizedRoute = route.copy(actorId = null)
        val messageKey = contextKey(route, messageId)
        val referenceKey = contextKey(route, index)
        val expiresAtMillis = now + REFERENCE_INDEX_TTL_MS
        val existingMessage = referenceIndices[messageKey]
        val existingIndex = messageIdsByReferenceIndex[referenceKey]
        if (now <= referenceResolutionDisabledUntilMillis) {
            // A valid observation during saturation extends fail-closed coverage through its own TTL.
            disableReferenceResolutionUntil(expiresAtMillis)
            if (existingMessage != null && existingMessage.referenceIndex != index) {
                markReferenceIndexAmbiguous(
                    route,
                    existingMessage.referenceIndex,
                    maxOf(existingMessage.expiresAtMillis, expiresAtMillis),
                )
                markReferenceIndexAmbiguous(route, index, expiresAtMillis)
                referenceIndices.remove(messageKey)
            } else if (existingIndex != null && existingIndex.messageId != messageId) {
                markReferenceIndexAmbiguous(route, index, maxOf(existingIndex.expiresAtMillis, expiresAtMillis))
                referenceIndices.remove(messageKey)
            }
            return
        }
        if (referenceKey in ambiguousReferenceIndices) return
        if (existingMessage != null && existingMessage.referenceIndex != index) {
            markReferenceIndexAmbiguous(route, existingMessage.referenceIndex, maxOf(existingMessage.expiresAtMillis, expiresAtMillis))
            markReferenceIndexAmbiguous(route, index, expiresAtMillis)
            referenceIndices.remove(messageKey)
            return
        }
        if (existingIndex != null && existingIndex.messageId != messageId) {
            markReferenceIndexAmbiguous(route, index, maxOf(existingIndex.expiresAtMillis, expiresAtMillis))
            referenceIndices.remove(messageKey)
            return
        }
        val candidate = QqOfficialMessageReferenceIndex(
            route = normalizedRoute,
            messageId = messageId,
            referenceIndex = index,
            expiresAtMillis = expiresAtMillis,
        )
        referenceIndices[messageKey] = candidate
        messageIdsByReferenceIndex[referenceKey] = candidate
        trimReferenceIndices()
    }

    private fun messageIdForReferenceIndexLocked(route: MessageRoute, referenceIndex: String, now: Long): String? {
        if (!validReferenceIndex(referenceIndex)) return null
        if (now <= referenceResolutionDisabledUntilMillis) return null
        val key = contextKey(route, referenceIndex)
        if (key in ambiguousReferenceIndices) return null
        val candidate = messageIdsByReferenceIndex[key] ?: return null
        return candidate.messageId.takeIf { candidate.route == route.copy(actorId = null) && candidate.expiresAtMillis >= now }
    }

    private fun markReferenceIndexAmbiguous(route: MessageRoute, index: String, expiresAtMillis: Long) {
        val key = contextKey(route, index)
        ambiguousReferenceIndices[key] = maxOf(ambiguousReferenceIndices[key] ?: 0L, expiresAtMillis)
        val removed = messageIdsByReferenceIndex.remove(key)
        if (removed != null) {
            val messageKey = contextKey(removed.route, removed.messageId)
            if (referenceIndices[messageKey]?.referenceIndex == index) referenceIndices.remove(messageKey)
        }
        trimReferenceIndices()
    }

    private fun trimReferenceIndices() {
        while (referenceIndices.size > MAX_REFERENCE_INDICES) {
            val removed = referenceIndices.remove(referenceIndices.keys.first()) ?: continue
            disableReferenceResolutionUntil(removed.expiresAtMillis)
            val key = contextKey(removed.route, removed.referenceIndex)
            if (messageIdsByReferenceIndex[key]?.messageId == removed.messageId) messageIdsByReferenceIndex.remove(key)
        }
        while (messageIdsByReferenceIndex.size > MAX_REFERENCE_INDICES) {
            val removed = messageIdsByReferenceIndex.remove(messageIdsByReferenceIndex.keys.first()) ?: continue
            disableReferenceResolutionUntil(removed.expiresAtMillis)
            val key = contextKey(removed.route, removed.messageId)
            if (referenceIndices[key]?.referenceIndex == removed.referenceIndex) referenceIndices.remove(key)
        }
        while (ambiguousReferenceIndices.size > MAX_REFERENCE_INDICES) {
            val expiry = ambiguousReferenceIndices.remove(ambiguousReferenceIndices.keys.first()) ?: continue
            disableReferenceResolutionUntil(expiry)
        }
    }

    private fun disableReferenceResolutionUntil(expiresAtMillis: Long) {
        referenceResolutionDisabledUntilMillis = maxOf(referenceResolutionDisabledUntilMillis, expiresAtMillis)
    }

    private fun safeCardUrl(value: String): String? = try {
        val uri = URI(value)
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port !in setOf(-1, 443) || uri.rawFragment != null
        ) null else uri.toASCIIString()
    } catch (_: Exception) {
        null
    }

    private fun unknownAttachmentKind(value: String): String {
        val normalized = value.lowercase().take(MAX_CONTENT_TYPE_CHARS)
        val safe = normalized.all { it in 'a'..'z' || it in '0'..'9' || it in setOf('/', '-', '+', '.') }
        return if (safe) "qq.attachment.$normalized" else "qq.attachment.unknown"
    }

    private fun safeKind(value: String): String = value.take(MAX_ARK_KIND_CHARS).filter { it in 'a'..'z' || it in '0'..'9' || it == '_' }
        .ifBlank { "unknown" }

    fun reserveReply(route: MessageRoute, messageId: String): QqOfficialReplyReservation? = synchronized(lock) {
        prune(nowMillis())
        val key = contextKey(route, messageId)
        val current = contexts[key] ?: return@synchronized null
        if (!canReply(current, route, nowMillis())) return@synchronized null
        val updated = current.copy(sentCount = current.sentCount + 1)
        contexts[key] = updated
        QqOfficialReplyReservation(updated, updated.sentCount)
    }

    fun canReply(route: MessageRoute, messageId: String): Boolean = synchronized(lock) {
        prune(nowMillis())
        contexts[contextKey(route, messageId)]?.let { canReply(it, route, nowMillis()) } == true
    }

    fun releaseMedia(envelope: PlatformInboundEnvelope) {
        fun release(segments: List<AgentMessageSegment>) {
            segments.forEach { segment ->
                when (segment) {
                    is AgentMessageSegment.Image -> leases.remove(segment.resource)
                    is AgentMessageSegment.Audio -> leases.remove(segment.resource)
                    is AgentMessageSegment.Video -> leases.remove(segment.resource)
                    is AgentMessageSegment.File -> leases.remove(segment.resource)
                    is AgentMessageSegment.Forward -> segment.messages.forEach { release(it.segments) }
                    else -> Unit
                }
            }
        }
        release(envelope.message.segments)
    }

    private fun prune(now: Long) {
        contexts.entries.removeAll { it.value.expiresAtMillis < now }
        referenceIndices.entries.removeAll { it.value.expiresAtMillis < now }
        messageIdsByReferenceIndex.entries.removeAll { it.value.expiresAtMillis < now }
        ambiguousReferenceIndices.entries.removeAll { it.value < now }
        if (now > referenceResolutionDisabledUntilMillis) referenceResolutionDisabledUntilMillis = 0L
        if (seen.size > MAX_SEEN_MESSAGES) seen.clear()
    }

    private fun canReply(context: QqOfficialReplyContext, route: MessageRoute, now: Long): Boolean {
        val limit = if (context.route.scene == PlatformMessageScene.PRIVATE) {
            PRIVATE_MAX_REPLIES_PER_MESSAGE
        } else {
            GROUP_MAX_REPLIES_PER_MESSAGE
        }
        return context.route == route.copy(actorId = null) && now <= context.expiresAtMillis && context.sentCount < limit
    }

    private fun contextKey(route: MessageRoute, id: String) =
        "${route.accountId}:${route.scene}:${route.conversationId}:$id"

    private fun checkedMediaUrl(value: String): String? = try {
        val uri = URI(value)
        if (!uri.scheme.equals("https", true) || uri.host.isNullOrBlank() || uri.rawUserInfo != null ||
            uri.port !in setOf(-1, 443) || uri.rawFragment != null || value.length > MAX_MEDIA_URL_CHARS
        ) null else uri.toASCIIString()
    } catch (_: Exception) {
        null
    }

    private data class ParsedSource(
        val scene: PlatformMessageScene,
        val conversationId: String,
        val actorId: String,
        val name: String?,
    )

    companion object {
        const val EVENT_C2C = "C2C_MESSAGE_CREATE"
        const val EVENT_GROUP_AT = "GROUP_AT_MESSAGE_CREATE"
        const val PRIVATE_REPLY_WINDOW_MS = 60 * 60 * 1_000L
        const val GROUP_REPLY_WINDOW_MS = PRIVATE_REPLY_WINDOW_MS
        const val PRIVATE_MAX_REPLIES_PER_MESSAGE = 4
        const val GROUP_MAX_REPLIES_PER_MESSAGE = 5
        private const val MAX_CONTEXTS = 2_048
        private const val MAX_SEEN_MESSAGES = 4_096
        private const val MAX_REFERENCE_INDICES = 4_096
        private const val MAX_MESSAGE_CHARS = 16_384
        private const val MAX_ATTACHMENTS = 16
        private const val MAX_MENTIONS = 32
        private const val MAX_NESTED_ELEMENTS = 16
        private const val MAX_NESTED_DEPTH = 3
        private const val MAX_MESSAGE_TYPE = 1_000
        private const val MAX_CONTENT_TYPE_CHARS = 128
        private const val MAX_ARK_KIND_CHARS = 64
        private const val MAX_CARD_FIELD_CHARS = 512
        private const val MAX_CARD_URL_CHARS = 2_048
        private const val MAX_SCENE_EXT_ITEMS = 32
        private const val MAX_MEDIA_SIZE_BYTES = 100L * 1024 * 1024
        private const val MAX_INBOUND_IMAGE_BYTES = 12L * 1024 * 1024
        private const val MAX_INBOUND_AV_BYTES = 100L * 1024 * 1024
        private const val MAX_INBOUND_FILE_BYTES = 32L * 1024 * 1024
        private const val MAX_DISPLAY_NAME_CHARS = 128
        private const val REFERENCE_INDEX_TTL_MS = 60 * 60 * 1_000L
        private const val MESSAGE_TYPE_TEXT = 0
        private const val MESSAGE_TYPE_ARK = 3
        private const val MESSAGE_TYPE_PARALLEL = 101
        private const val MESSAGE_TYPE_FORWARD = 102
        private const val MESSAGE_TYPE_REFERENCE = 103
        private const val MESSAGE_TYPE_NUDGE = 104
        val KNOWN_CARD_TYPES = setOf("tuwen", "feed", "miniapp", "map", "contact_card", "video_share", "music_together", "picture")
        private val IMAGE_MEDIA_TYPES = setOf("image/png", "image/jpeg", "image/gif", "image/webp", "image/bmp")
        private val VOICE_MEDIA_TYPES = setOf("audio/silk", "audio/mpeg", "audio/mp3", "audio/wav", "audio/x-wav", "audio/ogg")
        private const val MAX_MEDIA_URL_CHARS = 8_192
    }
}

private fun validReferenceIndex(value: String): Boolean {
    if (value.isBlank() || value.length > 512) return false
    return value.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' || it == '_' || it == '-' || it == '+' || it == '/' || it == '=' || it == '.' }
}

internal data class QqOfficialMediaLease(
    val reference: MediaResourceReference,
    val url: String,
)

internal class QqOfficialMediaLeases {
    private val lock = Any()
    private val leases = LinkedHashMap<String, QqOfficialMediaLease>()

    fun create(
        route: MessageRoute,
        url: String,
        contentType: String,
        name: String?,
        size: Long?,
    ): MediaResourceReference? = synchronized(lock) {
        if (leases.size >= MAX_LEASES) return@synchronized null
        val id = UUID.randomUUID().toString()
        val reference = MediaResourceReference(id, contentType, name, size, route)
        leases[id] = QqOfficialMediaLease(reference, url)
        reference
    }

    fun find(reference: MediaResourceReference): QqOfficialMediaLease? = synchronized(lock) {
        leases[reference.resourceId]?.takeIf { it.reference == reference }
    }

    fun remove(reference: MediaResourceReference) = synchronized(lock) {
        if (leases[reference.resourceId]?.reference == reference) leases.remove(reference.resourceId)
    }

    fun clear() = synchronized(lock) { leases.clear() }

    private companion object { const val MAX_LEASES = 256 }
}

private fun JsonObject.obj(key: String): JsonObject? = this[key] as? JsonObject
private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
private fun JsonObject.boolean(key: String): Boolean? = (this[key] as? JsonPrimitive)
    ?.takeUnless { it.isString }
    ?.booleanOrNull
private fun JsonObject.long(key: String): Long? {
    val value = this[key] as? JsonPrimitive ?: return null
    if (value.isString) return value.content.toLongOrNull()
    return value.longOrNull
}

private fun fallbackContentType(filename: String?): String = when (filename?.substringAfterLast('.', "")?.lowercase()) {
    "jpg", "jpeg" -> "image/jpeg"
    "png" -> "image/png"
    "mp4" -> "video/mp4"
    "silk" -> "audio/silk"
    "ogg" -> "audio/ogg"
    else -> "application/octet-stream"
}

private fun safeFileName(value: String): String? = value.trim().take(256).takeIf {
    it.isNotEmpty() && it.none { character -> character.isISOControl() || character == '/' || character == '\\' }
}

private fun parseTimestamp(value: String?): Long? = value?.let {
    runCatching { Instant.parse(it).toEpochMilli() }.getOrNull()
        ?: runCatching { OffsetDateTime.parse(it).toInstant().toEpochMilli() }.getOrNull()
}
