package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import java.util.UUID
import kotlinx.serialization.json.*

internal data class TelegramResource(val route: MessageRoute, val fileId: String, val mime: String, val name: String?)

internal class TelegramMessages(private val installation: ToolInstallationIdentity) {
    private val resources = LinkedHashMap<String, TelegramResource>()
    private val contexts = LinkedHashMap<String, MessageRoute>()
    private val entries = LinkedHashMap<String, PlatformDirectoryEntry>()
    private var bot: String? = null

    @Synchronized fun reset(account: TelegramAccount?, saved: List<PlatformDirectoryEntry> = emptyList()) {
        resources.clear(); contexts.clear(); entries.clear()
        bot = account?.botId
        if (account != null) {
            saved.forEach(::observe)
            observe(PlatformDirectoryEntry(account.botId, PlatformDirectoryKind.BOT, account.name, username = account.username))
        }
    }

    @Synchronized fun directory() = entries.values.toList()
    @Synchronized fun clearLeases() { resources.clear(); contexts.clear() }
    @Synchronized fun routeFor(messageId: String, route: MessageRoute) = contexts[contextKey(route, messageId)] == route.copy(actorId = null)
    @Synchronized fun resource(ref: MediaResourceReference) = resources[ref.resourceId]?.takeIf { it.route == ref.scope }
    private fun contextKey(route: MessageRoute, id: String) = "${route.conversationId}:${route.threadId}:$id"
    private fun observe(entry: PlatformDirectoryEntry) {
        entries["${entry.kind}:${entry.parentId}:${entry.id}"] = entry
        while (entries.size > 2000) entries.remove(entries.keys.first())
    }
    private fun user(u: JsonObject?, parent: String? = null) {
        val id = u?.string("id")?.takeIf(::telegramId) ?: return
        if (u.string("is_bot") == "true" || id == bot) return
        val name = listOfNotNull(u.string("first_name"), u.string("last_name")).joinToString(" ").trim().take(256).ifBlank { id }
        observe(PlatformDirectoryEntry(id, PlatformDirectoryKind.USER, name, parent, u.string("username")?.take(64)))
    }

    /** Only platform-authenticated chat, sender and entity fields determine the route. */
    @Synchronized fun parse(account: TelegramAccount, update: JsonObject): PlatformInboundEnvelope? {
        val membership = update.obj("my_chat_member") ?: update.obj("chat_member")
        if (membership != null) {
            val chat = membership.obj("chat")
            val id = chat?.string("id")?.takeIf(::telegramId) ?: return null
            when (chat.string("type")) {
                "group", "supergroup" -> observe(PlatformDirectoryEntry(id, PlatformDirectoryKind.GROUP, chat.string("title")?.take(256) ?: id))
                "channel" -> observe(PlatformDirectoryEntry(id, PlatformDirectoryKind.CHANNEL, chat.string("title")?.take(256) ?: id))
            }
            user(membership.obj("from"), id)
            return null
        }
        val channelPost = update.obj("channel_post")
        val message = update.obj("message") ?: channelPost ?: return null
        val chat = message.obj("chat") ?: return null
        val chatId = chat.string("id")?.takeIf(::telegramId) ?: return null
        val scene = when (chat.string("type")) {
            "private" -> PlatformMessageScene.PRIVATE
            "group", "supergroup" -> PlatformMessageScene.GROUP
            "channel" -> if (channelPost != null) PlatformMessageScene.CHANNEL else return null
            else -> return null
        }
        val sender = message.obj("from")
        // Anonymous administrators and channel senders cannot establish a human identity.
        val actor = sender?.string("id")?.takeIf(::telegramId)
        if (scene != PlatformMessageScene.CHANNEL && (actor == null || sender?.string("is_bot") == "true" || message.obj("sender_chat") != null)) return null
        if (scene == PlatformMessageScene.PRIVATE && actor != chatId) return null
        if (scene == PlatformMessageScene.PRIVATE) user(sender)
        if (scene == PlatformMessageScene.GROUP || scene == PlatformMessageScene.CHANNEL) {
            observe(PlatformDirectoryEntry(chatId, if (scene == PlatformMessageScene.GROUP) PlatformDirectoryKind.GROUP else PlatformDirectoryKind.CHANNEL,
                chat.string("title")?.take(256) ?: chatId, username = chat.string("username")?.take(64)))
            if (scene == PlatformMessageScene.GROUP) user(sender, chatId)
        }
        val thread = message.string("message_thread_id")?.takeIf(::telegramId)
        val topic = message.obj("forum_topic_created")?.string("name") ?: message.obj("forum_topic_edited")?.string("name")
        if (thread != null) observe(PlatformDirectoryEntry(thread, PlatformDirectoryKind.TOPIC, topic?.take(256) ?: "Topic $thread", chatId))
        val id = message.string("message_id")?.takeIf(::telegramId) ?: return null
        val route = MessageRoute("telegram", chatId, account.botId, installationIdentity = installation, scene = scene, threadId = thread)
        val segments = mutableListOf<AgentMessageSegment>()
        val details = mutableMapOf<Int, PlatformSegmentDetails>()
        val text = message.string("text") ?: message.string("caption")
        val entities = (message["entities"] ?: message["caption_entities"]) as? JsonArray
        if (!text.isNullOrBlank() && text.length <= 65536) {
            segments += AgentMessageSegment.Text(text)
            entities?.take(100)?.forEach { e ->
                val entity = e as? JsonObject ?: return@forEach
                val offset = entity.string("offset")?.toIntOrNull() ?: return@forEach
                val length = entity.string("length")?.toIntOrNull() ?: return@forEach
                if (offset < 0 || length <= 0 || offset > text.length - length) return@forEach
                val value = text.substring(offset, offset + length)
                val mentioned = when (entity.string("type")) {
                    "mention" -> account.botId.takeIf { value.equals("@${account.username}", true) }
                    "text_mention" -> entity.obj("user")?.string("id")?.takeIf(::telegramId)
                    "bot_command" -> account.botId.takeIf { value.substringAfter('@', "").equals(account.username, true) }
                    else -> null
                }
                if (mentioned != null) segments += AgentMessageSegment.Mention(mentioned)
            }
        }
        fun media(obj: JsonObject?, kind: String, fallback: String) {
            val fileId = obj?.string("file_id")?.takeIf { it.length in 1..1024 && it.all { c -> c.isLetterOrDigit() || c == '_' || c == '-' } } ?: return
            val mime = obj.string("mime_type")?.takeIf { it.length <= 128 } ?: fallback
            val name = obj.string("file_name")?.take(256)
            val size = obj.string("file_size")?.toLongOrNull()?.takeIf { it >= 0 }
            val key = UUID.randomUUID().toString()
            val scope = route.copy(actorId = actor)
            resources[key] = TelegramResource(scope, fileId, mime, name)
            while (resources.size > 512) resources.remove(resources.keys.first())
            val ref = MediaResourceReference(key, mime, name, size, scope)
            val index = segments.size
            segments += when (kind) {
                "image" -> AgentMessageSegment.Image(ref)
                "audio", "voice" -> AgentMessageSegment.Audio(ref)
                "video" -> AgentMessageSegment.Video(ref)
                else -> AgentMessageSegment.File(ref)
            }
            if (kind == "voice") details[index] = PlatformSegmentDetails(voice = true,
                durationMillis = obj.string("duration")?.toLongOrNull()?.takeIf { it in 0..86400 }?.times(1000))
        }
        val photo = (message["photo"] as? JsonArray)?.mapNotNull { it as? JsonObject }
            ?.maxByOrNull { (it.string("width")?.toLongOrNull() ?: 0) * (it.string("height")?.toLongOrNull() ?: 0) }
        media(photo, "image", "image/jpeg")
        media(message.obj("voice"), "voice", "audio/ogg")
        media(message.obj("audio"), "audio", "audio/mpeg")
        media(message.obj("video"), "video", "video/mp4")
        media(message.obj("document"), "file", "application/octet-stream")
        if (segments.isEmpty()) return null
        val reply = message.obj("reply_to_message")
        val replyId = reply?.string("message_id")?.takeIf(::telegramId)
        val replyChat = reply?.obj("chat")?.string("id")
        val reference = if (replyId != null && (replyChat == null || replyChat == chatId))
            MessageReference(route, replyId) else null
        contexts[contextKey(route, id)] = route
        while (contexts.size > 1024) contexts.remove(contexts.keys.first())
        return PlatformInboundEnvelope(
            AgentMessage(id, message.string("date")?.toLongOrNull()?.takeIf { it > 0 }?.times(1000),
                route.copy(actorId = actor), route, reference, segments),
            if (scene == PlatformMessageScene.CHANNEL) PlatformInboundProcessing.CONTEXT_ONLY else PlatformInboundProcessing.TRIGGER_AGENT,
            when (scene) {
                PlatformMessageScene.PRIVATE -> PlatformHistoryVisibility.PRIVATE
                else -> PlatformHistoryVisibility.GROUP_PUBLIC
            }, PlatformMessageAuthorship.OTHER,
        ).withSegmentDetails(details)
    }
}
