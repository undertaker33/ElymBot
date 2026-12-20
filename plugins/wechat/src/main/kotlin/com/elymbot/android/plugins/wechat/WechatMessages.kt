package com.elymbot.android.plugins.wechat

import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.MessageReference
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformHistoryVisibility
import com.elymbot.core.contract.PlatformInboundEnvelope
import com.elymbot.core.contract.PlatformInboundProcessing
import com.elymbot.core.contract.PlatformMessageAuthorship
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.util.UUID
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

internal class WechatQuote(val messageId: String, val itemId: String?, val type: String)

/** Only a verified account's private peer can create routes, references, or media leases. */
internal class WechatMessages(private val installation: ToolInstallationIdentity) {
    private val images = LinkedHashMap<String, Pair<MessageRoute, WechatImageSource>>()
    private val quotes = LinkedHashMap<String, WechatQuote>()

    fun route(account: WechatAccount, actor: String? = null) = MessageRoute(
        channelId = "wechat",
        conversationId = account.peerId,
        accountId = account.botId,
        actorId = actor,
        installationIdentity = installation,
        scene = PlatformMessageScene.PRIVATE,
    )

    @Synchronized
    fun parse(account: WechatAccount, message: JsonObject, contextOnly: Boolean): PlatformInboundEnvelope? {
        if (message.string("message_type") != "1" || message.string("from_user_id") != account.peerId ||
            !message.string("group_id").isNullOrEmpty() ||
            message.string("to_user_id")?.takeIf { it.isNotEmpty() }?.let { it != account.botId } == true
        ) return null
        val id = message.string("message_id")?.takeIf(::validId) ?: return null
        val items = (message["item_list"] as? JsonArray)?.mapNotNull { it as? JsonObject } ?: return null
        if (items.isEmpty() || items.size > 64) return null
        val route = route(account)
        val origin = route.copy(actorId = account.peerId)
        val segments = mutableListOf<AgentMessageSegment>()
        var quote: WechatQuote? = null
        var reference: MessageReference? = null
        for (item in items) {
            val type = item.string("type")
            val itemId = item.string("msg_id")?.takeIf(::validId)
            val ref = item.obj("ref_msg")
            if (ref != null) {
                val nestedItem = ref.obj("message_item")
                val nested = nestedItem?.string("msg_id")?.takeIf(::validId)
                val server = ref.string("svr_id")?.takeIf(::validId)
                val match = if (server != null) quotes[server] else nested?.let { quotes[it] }
                if (match != null && (nested == null || nested == match.messageId || nested == match.itemId)) {
                    reference = MessageReference(route, match.messageId)
                } else if (match == null && (server == null || nested == null || server == nested) &&
                    (server != null || nested != null)
                ) {
                    // The host may still have this exact ID in its route-scoped history after a restart.
                    reference = MessageReference(route, requireNotNull(server ?: nested))
                } else {
                    val inlineText = nestedItem?.takeIf { it.string("type") == "1" }
                        ?.obj("text_item")?.string("text")?.takeIf { it.length <= 65536 && it.isNotBlank() }
                    val inlineImage = nestedItem?.takeIf { it.string("type") == "2" }?.let(::parseImageSource)
                    when {
                        server == null && nested == null && inlineText != null ->
                            segments += AgentMessageSegment.Text("[引用内容]\n$inlineText")
                        server == null && nested == null && inlineImage != null -> {
                            val resourceId = UUID.randomUUID().toString()
                            images[resourceId] = origin to inlineImage
                            trim(images, 512)
                            segments += AgentMessageSegment.Text("[引用图片]")
                            segments += AgentMessageSegment.Image(MediaResourceReference(resourceId, "image/unknown", scope = origin))
                        }
                        else -> segments += AgentMessageSegment.Unknown("reference_unavailable")
                    }
                }
            }
            when (type) {
                "1" -> {
                    val text = item.obj("text_item")?.string("text")?.takeIf { it.length <= 65536 } ?: continue
                    if (text.isNotBlank()) segments += AgentMessageSegment.Text(text)
                    if (quote == null) quote = WechatQuote(id, itemId, type)
                }
                "2" -> {
                    val source = parseImageSource(item)
                    if (source == null) {
                        segments += AgentMessageSegment.Unknown("image_unavailable")
                    } else {
                        val resourceId = UUID.randomUUID().toString()
                        images[resourceId] = origin to source
                        trim(images, 512)
                        segments += AgentMessageSegment.Image(MediaResourceReference(resourceId, "image/unknown", scope = origin))
                        if (quote == null) quote = WechatQuote(id, itemId, type)
                    }
                }
                else -> segments += AgentMessageSegment.Unknown("unsupported")
            }
        }
        if (segments.isEmpty()) return null
        quote?.let { quotes[id] = it; trim(quotes, 512) }
        val timestamp = message.string("create_time_ms")?.toLongOrNull()?.takeIf { it > 0 }
        return PlatformInboundEnvelope(
            AgentMessage(id, timestamp, origin, route, reference, segments),
            if (contextOnly) PlatformInboundProcessing.CONTEXT_ONLY else PlatformInboundProcessing.TRIGGER_AGENT,
            PlatformHistoryVisibility.PRIVATE,
            PlatformMessageAuthorship.OTHER,
        )
    }

    @Synchronized
    fun image(reference: MediaResourceReference): WechatImageSource? {
        val (route, source) = images[reference.resourceId] ?: return null
        return source.takeIf { reference.scope == route }
    }

    @Synchronized
    fun imageQuote(reference: MessageReference, account: WechatAccount): JsonObject? {
        if (reference.route.copy(actorId = null) != route(account)) return null
        val quote = quotes[reference.messageId]?.takeIf { it.type == "2" && it.itemId != null } ?: return null
        return buildJsonObject {
            put("svr_id", quote.messageId)
            put("title", "[图片]")
            put("message_item", buildJsonObject {
                put("type", 2)
                put("msg_id", requireNotNull(quote.itemId))
            })
        }
    }

    @Synchronized
    fun clear() {
        images.clear()
        quotes.clear()
    }

    private fun <V> trim(map: LinkedHashMap<String, V>, max: Int) {
        while (map.size > max) map.remove(map.keys.first())
    }
}
