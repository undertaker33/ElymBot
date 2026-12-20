package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.*
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

internal class WechatQuote(val messageId: String, val itemId: String?)
internal class WechatResource(val origin: MessageRoute, val messageId: String, val source: WechatMediaSource)

/** Only the verified private peer can create a media lease or a message reference. */
internal class WechatMessages(private val installation: ToolInstallationIdentity) {
    private val media = LinkedHashMap<String, WechatResource>()
    private val quotes = LinkedHashMap<String, WechatQuote>()

    fun route(account: WechatAccount, actor: String? = null) = MessageRoute(
        channelId = "wechat", conversationId = account.peerId, accountId = account.botId,
        actorId = actor, installationIdentity = installation, scene = PlatformMessageScene.PRIVATE,
    )

    @Synchronized
    fun parse(account: WechatAccount, message: JsonObject, contextOnly: Boolean): PlatformInboundEnvelope? {
        if (message.string("message_type") != "1" || message.string("from_user_id") != account.peerId ||
            !message.string("group_id").isNullOrEmpty() ||
            message.string("to_user_id")?.takeIf { it.isNotEmpty() }?.let { it != account.botId } == true
        ) return null
        val id = message.string("message_id")?.takeIf(::validId) ?: return null
        val items = message["item_list"] as? JsonArray ?: return null
        if (items.isEmpty()) return null
        val route = route(account)
        val origin = route.copy(actorId = account.peerId)
        val segments = mutableListOf<AgentMessageSegment>()
        val details = mutableMapOf<Int, PlatformSegmentDetails>()
        var reference: MessageReference? = null
        var quote: WechatQuote? = null

        fun append(item: JsonObject, inline: Boolean) {
            val type = item.string("type")
            val voice = item.obj("voice_item")
            val transcript = voice?.string("text")?.takeIf { it.isNotBlank() && it.length <= 65536 }
            val duration = voice?.string("playtime")?.toLongOrNull()?.takeIf { it >= 0 }
            val kind = when (type) {
                "2" -> WechatMediaKind.IMAGE
                "3" -> WechatMediaKind.VOICE
                "4" -> if (audioMime(item.obj("file_item")?.string("file_name")) != null) WechatMediaKind.AUDIO else WechatMediaKind.FILE
                "5" -> WechatMediaKind.VIDEO
                else -> null
            }
            val index = segments.size
            if (type == "1") {
                val text = item.obj("text_item")?.string("text")?.takeIf { it.isNotBlank() && it.length <= 65536 }
                segments += if (text != null) AgentMessageSegment.Text(text) else AgentMessageSegment.Unknown("text_unavailable")
            } else if (kind != null) {
                val source = parseMediaSource(item, kind)
                if (source == null) {
                    segments += if (kind == WechatMediaKind.VOICE && transcript != null)
                        AgentMessageSegment.Text(transcript) else AgentMessageSegment.Unknown("media_unavailable")
                } else {
                    val resourceId = UUID.randomUUID().toString()
                    media[resourceId] = WechatResource(origin, id, source)
                    trim(media, 512)
                    val resource = MediaResourceReference(resourceId, source.mime, source.name, source.size, origin)
                    segments += when (kind) {
                        WechatMediaKind.IMAGE -> AgentMessageSegment.Image(resource)
                        WechatMediaKind.VOICE, WechatMediaKind.AUDIO -> AgentMessageSegment.Audio(resource)
                        WechatMediaKind.VIDEO -> AgentMessageSegment.Video(resource)
                        WechatMediaKind.FILE -> AgentMessageSegment.File(resource)
                    }
                }
            } else segments += AgentMessageSegment.Unknown("unsupported")
            if (inline || kind == WechatMediaKind.VOICE) {
                details[index] = PlatformSegmentDetails(inline, kind == WechatMediaKind.VOICE, transcript, duration)
            }
        }

        fun room(): Boolean {
            if (segments.size < 32) return true
            segments[31] = AgentMessageSegment.Unknown("segment_limit")
            details.remove(31)
            return false
        }

        for (element in items) {
            if (!room()) break
            val item = element as? JsonObject
            if (item == null) {
                segments += AgentMessageSegment.Unknown("invalid")
                continue
            }
            val ref = item.obj("ref_msg")
            if (ref != null) {
                val nestedItem = ref.obj("message_item")
                val nested = nestedItem?.string("msg_id")?.takeIf(::validId)
                val server = ref.string("svr_id")?.takeIf(::validId)
                val match = if (server != null) quotes[server] else nested?.let { quotes[it] }
                val resolved = when {
                    match != null && (nested == null || nested == match.messageId || nested == match.itemId) -> match.messageId
                    match == null && (server == null || nested == null || server == nested) -> server ?: nested
                    else -> null
                }
                if (resolved != null && reference == null) reference = MessageReference(route, resolved)
                else if (resolved != null) segments += AgentMessageSegment.Unknown("additional_reference")
                else if (resolved == null && server == null && nested == null && nestedItem != null) append(nestedItem, true)
                else if (resolved == null) segments += AgentMessageSegment.Unknown("reference_unavailable")
            }
            if (!room()) break
            val before = segments.size
            append(item, false)
            if (quote == null && segments.size > before && item.string("type") in setOf("1", "2", "3", "4", "5")) {
                quote = WechatQuote(id, item.string("msg_id")?.takeIf(::validId))
            }
        }
        if (segments.isEmpty()) return null
        quote?.let { quotes[id] = it; trim(quotes, 512) }
        val timestamp = message.string("create_time_ms")?.toLongOrNull()?.takeIf { it > 0 }
        return PlatformInboundEnvelope(
            AgentMessage(id, timestamp, origin, route, reference, segments),
            if (contextOnly) PlatformInboundProcessing.CONTEXT_ONLY else PlatformInboundProcessing.TRIGGER_AGENT,
            PlatformHistoryVisibility.PRIVATE, PlatformMessageAuthorship.OTHER,
        ).withSegmentDetails(details)
    }

    @Synchronized
    fun resource(reference: MediaResourceReference): WechatResource? =
        media[reference.resourceId]?.takeIf { reference.scope == it.origin }

    @Synchronized
    fun clear() { media.clear(); quotes.clear() }

    private fun <V> trim(map: LinkedHashMap<String, V>, max: Int) {
        while (map.size > max) map.remove(map.keys.first())
    }
}
