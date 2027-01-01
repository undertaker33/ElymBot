package com.elymbot.android.data

import com.elymbot.core.contract.*
import kotlinx.serialization.json.*

/** App persistence format for normalized messages. Array order is significant. */
internal object AgentMessageJson {
    fun encode(message: AgentMessage): JsonObject = buildJsonObject {
        put("id", message.messageId?.let(::JsonPrimitive) ?: JsonNull)
        put("created", message.createdAtEpochMillis?.let(::JsonPrimitive) ?: JsonNull)
        put("origin", route(message.origin))
        put("target", message.target?.let(::route) ?: JsonNull)
        put("reference", message.reference?.let { reference ->
            buildJsonObject {
                put("route", route(reference.route))
                put("id", reference.messageId)
                put("root", reference.rootMessageId?.let(::JsonPrimitive) ?: JsonNull)
                put("parent", reference.parentMessageId?.let(::JsonPrimitive) ?: JsonNull)
            }
        } ?: JsonNull)
        message.communityContext?.let { context ->
            put("community", buildJsonObject {
                put("author", context.postAuthorId)
                put("body", context.postBody)
                put("root", context.rootCommentId?.let(::JsonPrimitive) ?: JsonNull)
            })
        }
        put("segments", buildJsonArray { message.segments.forEach { add(encodeSegment(it)) } })
    }

    fun decode(value: JsonObject): AgentMessage = AgentMessage(
        messageId = value.stringOrNull("id"),
        createdAtEpochMillis = value["created"]?.jsonPrimitive?.longOrNull,
        origin = readRoute(value.getValue("origin").jsonObject),
        target = value.objectOrNull("target")?.let(::readRoute),
        reference = value.objectOrNull("reference")?.let {
            MessageReference(readRoute(it.getValue("route").jsonObject), it.string("id"), it.stringOrNull("root"), it.stringOrNull("parent"))
        },
        segments = value.getValue("segments").jsonArray.map { decodeSegment(it.jsonObject) },
    ).let { message ->
        value.objectOrNull("community")?.let { context ->
            message.withCommunityContext(CommunityMessageContext(
                context.string("author"), context.string("body"), context.stringOrNull("root"),
            ))
        } ?: message
    }

    fun encodeSegment(segment: AgentMessageSegment): JsonObject = buildJsonObject {
        fun type(name: String) = put("type", name)
        when (segment) {
            is AgentMessageSegment.Text -> { type("text"); put("value", segment.value) }
            is AgentMessageSegment.Image -> { type("image"); put("resource", resource(segment.resource)) }
            is AgentMessageSegment.Audio -> { type("audio"); put("resource", resource(segment.resource)) }
            is AgentMessageSegment.Video -> { type("video"); put("resource", resource(segment.resource)) }
            is AgentMessageSegment.File -> { type("file"); put("resource", resource(segment.resource)) }
            is AgentMessageSegment.Mention -> {
                type("mention"); put("account", segment.accountId)
                put("name", segment.displayName?.let(::JsonPrimitive) ?: JsonNull)
                if (segment.all) put("all", true)
            }
            is AgentMessageSegment.Emoji -> {
                type("emoji"); put("code", segment.code)
                put("name", segment.displayName?.let(::JsonPrimitive) ?: JsonNull)
            }
            is AgentMessageSegment.Link -> {
                type("link"); put("url", segment.url)
                put("title", segment.title?.let(::JsonPrimitive) ?: JsonNull)
            }
            is AgentMessageSegment.Card -> {
                type("card"); put("title", segment.title)
                put("url", segment.url?.let(::JsonPrimitive) ?: JsonNull)
                put("description", segment.description?.let(::JsonPrimitive) ?: JsonNull)
                put("resource", segment.resource?.let(::resource) ?: JsonNull)
            }
            is AgentMessageSegment.Location -> {
                type("location"); put("latitude", segment.latitude); put("longitude", segment.longitude)
                put("label", segment.label?.let(::JsonPrimitive) ?: JsonNull)
            }
            is AgentMessageSegment.Forward -> {
                type("forward"); put("messages", buildJsonArray { segment.messages.forEach { add(encode(it)) } })
            }
            is AgentMessageSegment.Unknown -> { type("unknown"); put("kind", segment.kind) }
        }
    }

    fun decodeSegment(value: JsonObject): AgentMessageSegment {
        fun media(): MediaResourceReference = readResource(value.objectOrNull("resource") ?: value)
        return when (val type = value.string("type")) {
            "text" -> AgentMessageSegment.Text(value.string("value"))
            "image" -> AgentMessageSegment.Image(media())
            "audio" -> AgentMessageSegment.Audio(media())
            "video" -> AgentMessageSegment.Video(media())
            "file" -> AgentMessageSegment.File(media())
            "mention" -> AgentMessageSegment.Mention(value.string("account"), value.stringOrNull("name"),
                (value["all"] as? JsonPrimitive)?.booleanOrNull ?: false)
            "emoji" -> AgentMessageSegment.Emoji(value.string("code"), value.stringOrNull("name"))
            "link" -> AgentMessageSegment.Link(value.string("url"), value.stringOrNull("title"))
            "card" -> AgentMessageSegment.Card(value.string("title"), value.stringOrNull("url"),
                value.stringOrNull("description"), value.objectOrNull("resource")?.let(::readResource))
            "location" -> AgentMessageSegment.Location(value.getValue("latitude").jsonPrimitive.double,
                value.getValue("longitude").jsonPrimitive.double, value.stringOrNull("label"))
            "forward" -> AgentMessageSegment.Forward(value.getValue("messages").jsonArray.map { decode(it.jsonObject) })
            "unknown" -> AgentMessageSegment.Unknown(value.string("kind"))
            else -> AgentMessageSegment.Unknown(type)
        }
    }

    /** Text for model inputs when a segment has no locally projected image. */
    fun describe(segment: AgentMessageSegment): String = when (segment) {
        is AgentMessageSegment.Text -> segment.value
        is AgentMessageSegment.Image -> "[Image]"
        is AgentMessageSegment.Audio -> "[Audio]"
        is AgentMessageSegment.Video -> "[Video]"
        is AgentMessageSegment.File -> "[File${segment.resource.displayName?.let { ": $it" }.orEmpty()}]"
        is AgentMessageSegment.Mention -> if (segment.all) "[Mention all]" else
            "[Mention ${segment.accountId}${segment.displayName?.let { " ($it)" }.orEmpty()}]"
        is AgentMessageSegment.Emoji -> "[Emoji ${segment.code}${segment.displayName?.let { " ($it)" }.orEmpty()}]"
        is AgentMessageSegment.Link -> "[Link ${segment.url}${segment.title?.let { " $it" }.orEmpty()}]"
        is AgentMessageSegment.Card -> "[Card ${segment.title} ${segment.url.orEmpty()} ${segment.description.orEmpty()}]"
        is AgentMessageSegment.Location -> "[Location ${segment.latitude}, ${segment.longitude} ${segment.label.orEmpty()}]"
        is AgentMessageSegment.Forward -> segment.messages.joinToString("\n", "[Forward]\n", "\n[/Forward]") { message ->
            message.segments.joinToString("") { describe(it) }
        }
        is AgentMessageSegment.Unknown -> "[Unsupported content ${segment.kind}]"
    }

    fun route(value: MessageRoute): JsonObject = buildJsonObject {
        put("channel", value.channelId); put("conversation", value.conversationId)
        put("account", value.accountId?.let(::JsonPrimitive) ?: JsonNull)
        put("actor", value.actorId?.let(::JsonPrimitive) ?: JsonNull)
        put("installation", value.installationIdentity?.let {
            buildJsonObject { put("plugin", it.pluginId); put("instance", it.instanceId) }
        } ?: JsonNull)
        put("scene", value.scene.name)
        put("content", value.contentId?.let(::JsonPrimitive) ?: JsonNull)
        put("thread", value.threadId?.let(::JsonPrimitive) ?: JsonNull)
    }

    fun readRoute(value: JsonObject): MessageRoute = MessageRoute(
        channelId = value.string("channel"), conversationId = value.string("conversation"),
        accountId = value.stringOrNull("account"), actorId = value.stringOrNull("actor"),
        installationIdentity = value.objectOrNull("installation")?.let {
            ToolInstallationIdentity(it.string("plugin"), it.string("instance"))
        },
        scene = value.stringOrNull("scene")?.let { runCatching { PlatformMessageScene.valueOf(it) }.getOrNull() }
            ?: PlatformMessageScene.UNSPECIFIED,
        contentId = value.stringOrNull("content"), threadId = value.stringOrNull("thread"),
    )

    private fun resource(value: MediaResourceReference): JsonObject = buildJsonObject {
        put("id", value.resourceId); put("media", value.mediaType)
        put("name", value.displayName?.let(::JsonPrimitive) ?: JsonNull)
        put("size", value.sizeBytes?.let(::JsonPrimitive) ?: JsonNull)
        put("scope", value.scope?.let(::route) ?: JsonNull)
    }

    private fun readResource(value: JsonObject): MediaResourceReference = MediaResourceReference(
        value.string("id"), value.string("media"), value.stringOrNull("name"),
        value["size"]?.jsonPrimitive?.longOrNull, value.objectOrNull("scope")?.let(::readRoute),
    )

    private fun JsonObject.string(key: String): String = getValue(key).jsonPrimitive.content
    private fun JsonObject.stringOrNull(key: String): String? = this[key]?.jsonPrimitive?.contentOrNull
    private fun JsonObject.objectOrNull(key: String): JsonObject? = this[key] as? JsonObject
}
