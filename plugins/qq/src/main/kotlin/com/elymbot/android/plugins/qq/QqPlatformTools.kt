package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MediaResourceReference
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformDeliveryResult
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PlatformOutboundMessage
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.net.URI
import java.util.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put

/** Account-scoped QQ tools. The host authorizes reads and stamps each outgoing action. */
internal class QqPlatformTools(
    private val accountId: () -> String?,
    private val send: suspend (PlatformOutboundMessage) -> PlatformDeliveryResult,
    private val action: suspend (String, JsonObject) -> QqOneBotActionResult,
    private val installation: ToolInstallationIdentity,
    private val copyMedia: suspend (MediaResourceReference, OutputStream, Long) -> PlatformMediaReadResult,
) {
    val declarations = listOf(
        PluginToolDeclaration(FRIENDS, PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
        PluginToolDeclaration(MEMBERS, PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
        PluginToolDeclaration(SEND, PluginToolAccess.PLATFORM_ACTION, requiresAccount = true, requiresTarget = true),
        PluginToolDeclaration(SHARE, PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
        PluginToolDeclaration(MEDIA, PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
    )

    val sources: List<ToolSource> = declarations.map { declaration ->
        if (declaration.toolId == SEND) SendTool() else ReadTool(declaration.toolId)
    }

    private fun validContext(context: ToolExecutionContext, account: String): Boolean =
        context.installationIdentity == installation && accountId() == account

    private fun directoryAllowed(context: ToolExecutionContext): Boolean {
        val message = context.inputMessage ?: return false
        if (!context.matchesHostTurnInitiator(message.origin, message.messageId)) return false
        return context.scheduledTaskManagementOrigin in setOf(
            ScheduledTaskManagementOrigin.APP_MAIN,
            ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE,
            ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE,
        )
    }

    private fun currentMessage(context: ToolExecutionContext, account: String) =
        context.inputMessage?.takeIf {
            it.origin.channelId == QQ_PLATFORM_ID && it.origin.accountId == account &&
                it.origin.installationIdentity?.pluginId == installation.pluginId &&
                context.matchesHostTurnInitiator(it.origin, it.messageId)
        }

    private inner class ReadTool(private val id: String) : ReadOnlyToolSource {
        override val definition = ToolDefinition(
            id = id,
            name = id,
            description = when (id) {
                FRIENDS -> "List friends of the currently logged-in QQ account."
                MEMBERS -> "List members of a QQ group accessible to the current account."
                SHARE -> "Read QQ share cards and links in the current input message."
                else -> "Read a resource from the current QQ input message by its resource ID. Binary content is base64."
            },
            parametersJsonSchema = when (id) {
                MEMBERS -> stringSchema("groupId", 20)
                MEDIA -> stringSchema("resourceId", 256)
                else -> """{"type":"object","properties":{},"additionalProperties":false}"""
            },
            scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
        )

        override fun isReadOnly(call: ModelToolCall) = true

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            val account = accountId() ?: return call.failure("not_connected")
            if (!validContext(context, account)) return call.failure("account_changed")
            val args = parseArguments(call.argumentsJson) ?: return call.failure("invalid_arguments")
            return when (id) {
                FRIENDS, MEMBERS -> {
                    if (!directoryAllowed(context)) return call.failure("not_authorized")
                    val group = if (id == MEMBERS) {
                        args.string("groupId")?.takeIf(QQ_ID_PATTERN::matches)
                            ?: return call.failure("invalid_arguments")
                    } else null
                    if (args.keys != (if (group == null) emptySet() else setOf("groupId"))) {
                        return call.failure("invalid_arguments")
                    }
                    if (!validContext(context, account)) return call.failure("account_changed")
                    val response = action(
                        if (group == null) "get_friend_list" else "get_group_member_list",
                        buildJsonObject { if (group != null) put("group_id", group) },
                    )
                    if (!validContext(context, account)) return call.failure("account_changed")
                    val root = (response as? QqOneBotActionResult.Response)?.json
                        ?: return call.failure("query_unavailable")
                    if (root.string("status") != "ok" || root.string("retcode") != "0") {
                        return call.failure("query_rejected")
                    }
                    val entries = root["data"] as? JsonArray ?: return call.failure("invalid_response")
                    call.success(buildJsonObject {
                        put("total", entries.size)
                        put("entries", buildJsonArray {
                            entries.take(200).forEach { item ->
                                val entry = item as? JsonObject ?: return@forEach
                                val userId = entry.string("user_id")?.takeIf(QQ_ID_PATTERN::matches) ?: return@forEach
                                add(buildJsonObject {
                                    put("id", userId)
                                    (entry.string("remark")?.takeIf(String::isNotBlank)
                                        ?: entry.string("card")?.takeIf(String::isNotBlank)
                                        ?: entry.string("nickname"))?.let { put("name", it.take(128)) }
                                })
                            }
                        })
                    })
                }
                SHARE -> {
                    if (args.isNotEmpty()) return call.failure("invalid_arguments")
                    val message = currentMessage(context, account) ?: return call.failure("not_authorized")
                    call.success(buildJsonObject {
                        put("shares", buildJsonArray {
                            message.segments.forEach { segment ->
                                when (segment) {
                                    is AgentMessageSegment.Card -> add(buildJsonObject {
                                        put("title", segment.title)
                                        segment.description?.let { put("description", it) }
                                        segment.url?.let(::safeShareUrl)?.let { put("url", it) }
                                    })
                                    is AgentMessageSegment.Link -> safeShareUrl(segment.url)?.let { url ->
                                        add(buildJsonObject {
                                            put("url", url)
                                            segment.title?.let { put("title", it) }
                                        })
                                    }
                                    else -> Unit
                                }
                            }
                        })
                    })
                }
                MEDIA -> {
                    val resourceId = args.string("resourceId")
                    if (args.keys != setOf("resourceId") || resourceId == null) return call.failure("invalid_arguments")
                    val message = currentMessage(context, account) ?: return call.failure("not_authorized")
                    val reference = message.segments.mapNotNull {
                        when (it) {
                            is AgentMessageSegment.Image -> it.resource
                            is AgentMessageSegment.Audio -> it.resource
                            is AgentMessageSegment.Video -> it.resource
                            is AgentMessageSegment.File -> it.resource
                            is AgentMessageSegment.Card -> it.resource
                            else -> null
                        }
                    }.singleOrNull { it.resourceId == resourceId }
                        ?: return call.failure("resource_not_authorized")
                    if (!resourceId.startsWith("$QQ_PLATFORM_ID:$account:")) return call.failure("resource_not_authorized")
                    val output = ByteArrayOutputStream()
                    val result = copyMedia(reference.copy(scope = message.origin), output, MAX_TOOL_MEDIA_BYTES)
                    if (!validContext(context, account)) return call.failure("account_changed")
                    when (result) {
                        is PlatformMediaReadResult.Copied -> {
                            if (output.size() > MAX_TOOL_MEDIA_BYTES) return call.failure("resource_too_large")
                            call.success(buildJsonObject {
                                put("contentType", result.contentType)
                                put("sizeBytes", output.size())
                                put("base64", Base64.getEncoder().encodeToString(output.toByteArray()))
                            })
                        }
                        PlatformMediaReadResult.NotFound -> call.failure("resource_unavailable")
                        PlatformMediaReadResult.TooLarge -> call.failure("resource_too_large")
                        PlatformMediaReadResult.Unsupported -> call.failure("resource_unsupported")
                        PlatformMediaReadResult.Failed -> call.failure("resource_failed")
                    }
                }
                else -> call.failure("unknown_tool")
            }
        }
    }

    private inner class SendTool : ToolSource {
        override val definition = ToolDefinition(
            id = SEND,
            name = SEND,
            description = "Send text to an explicitly authorized QQ target. Supply the target route and text.",
            parametersJsonSchema = """{"type":"object","properties":{"target":{"type":"object","properties":{"channelId":{"type":"string"},"accountId":{"type":"string"},"conversationId":{"type":"string"},"scene":{"type":"string","enum":["PRIVATE","GROUP"]},"actorId":{"type":"string"},"contentId":{"type":"string"},"threadId":{"type":"string"}},"required":["channelId","accountId","conversationId","scene"],"additionalProperties":false},"text":{"type":"string","minLength":1,"maxLength":16384}},"required":["target","text"],"additionalProperties":false}""",
            scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
        )

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            val approved = context.authorizedPlatformAction ?: return call.failure("not_authorized")
            val account = accountId() ?: return call.failure("not_connected")
            val target = approved.target
            if (!validContext(context, account) || target.installationIdentity != installation ||
                target.channelId != QQ_PLATFORM_ID || target.accountId != account
            ) return call.failure("account_or_installation_changed")
            val prefix = when (target.scene) {
                PlatformMessageScene.PRIVATE -> "private:"
                PlatformMessageScene.GROUP -> "group:"
                else -> return call.failure("unsupported_target")
            }
            if (!target.conversationId.startsWith(prefix) ||
                !QQ_ID_PATTERN.matches(target.conversationId.removePrefix(prefix)) ||
                (target.scene == PlatformMessageScene.PRIVATE && target.actorId != target.conversationId.removePrefix(prefix)) ||
                (target.scene == PlatformMessageScene.GROUP && target.actorId != null) ||
                target.contentId != null || target.threadId != null
            ) return call.failure("invalid_target")
            return when (val result = send(PlatformOutboundMessage(target, listOf(AgentMessageSegment.Text(approved.text))))) {
                is PlatformDeliveryResult.Delivered -> call.success(buildJsonObject {
                    put("status", "delivered")
                    result.remoteMessageId?.let { put("messageId", it) }
                })
                is PlatformDeliveryResult.Failed -> call.failure(result.reason.name.lowercase())
                is PlatformDeliveryResult.Unknown -> call.failure("outcome_unknown_verify_before_retry")
            }
        }
    }

    private companion object {
        const val FRIENDS = "qq_friends"
        const val MEMBERS = "qq_group_members"
        const val SEND = "qq_send"
        const val SHARE = "qq_share"
        const val MEDIA = "qq_resource_read"
        const val MAX_TOOL_MEDIA_BYTES = 64 * 1024L
    }
}

private fun stringSchema(key: String, limit: Int) =
    """{"type":"object","properties":{"$key":{"type":"string","minLength":1,"maxLength":$limit}},"required":["$key"],"additionalProperties":false}"""

private fun parseArguments(raw: String): JsonObject? =
    runCatching { Json.parseToJsonElement(raw) as? JsonObject }.getOrNull()

private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull

private fun ModelToolCall.failure(reason: String) =
    ToolExecutionResult(callId, ToolResultStatus.FAILED, buildJsonObject { put("status", reason) }.toString())

private fun ModelToolCall.success(content: JsonObject) =
    ToolExecutionResult(callId, ToolResultStatus.SUCCESS, content.toString())

/** Extract only displayable share fields from OneBot JSON cards. No URLs are fetched. */
internal fun parseQqShareCard(raw: String): AgentMessageSegment? {
    if (raw.length > 65_536) return null
    val root = parseArguments(raw) ?: return null
    val meta = root["meta"] as? JsonObject
    val detail = sequenceOf("detail_1", "news", "detail", "music")
        .mapNotNull { meta?.get(it) as? JsonObject }.firstOrNull()
    val url = sequenceOf(detail?.string("qqdocurl"), detail?.string("jumpUrl"), detail?.string("url"), root.string("url"))
        .filterNotNull().mapNotNull(::safeShareUrl).firstOrNull()
    val title = (detail?.string("title") ?: root.string("prompt") ?: root.string("title"))
        ?.takeIf(String::isNotBlank)?.take(256)
    val description = (detail?.string("desc") ?: root.string("desc"))?.take(1024)
    if (url == null && title == null) return null
    return AgentMessageSegment.Card(title ?: "QQ", url, description)
}

private fun safeShareUrl(raw: String): String? {
    if (raw.length > 2048) return null
    val uri = runCatching { URI(raw) }.getOrNull() ?: return null
    if (uri.scheme?.lowercase() !in setOf("http", "https") || uri.host.isNullOrBlank() || uri.rawUserInfo != null) return null
    // Share links can carry session material. Keep only known content identifiers.
    val query = uri.rawQuery?.split('&')?.filter {
        it.substringBefore('=').lowercase() in setOf("bvid", "aid", "cid", "id", "p")
    }?.joinToString("&")?.takeIf(String::isNotBlank)
    return runCatching { URI(uri.scheme, null, uri.host, uri.port, uri.path, query, null).toASCIIString() }.getOrNull()
}
