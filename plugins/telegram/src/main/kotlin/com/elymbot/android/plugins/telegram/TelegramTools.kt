package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import java.io.ByteArrayOutputStream
import java.io.OutputStream
import java.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.*

internal class TelegramTools(
    private val installation: ToolInstallationIdentity,
    private val account: () -> String?,
    private val send: suspend (PlatformOutboundMessage) -> PlatformDeliveryResult,
    private val api: TelegramApi,
    private val token: () -> String?,
    private val copyMedia: suspend (MediaResourceReference, OutputStream, Long) -> PlatformMediaReadResult,
) {
    val declarations = listOf(
        PluginToolDeclaration("telegram_chat", PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
        PluginToolDeclaration("telegram_member", PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
        PluginToolDeclaration("telegram_file", PluginToolAccess.ACCOUNT_READ, requiresAccount = true),
        PluginToolDeclaration("telegram_send", PluginToolAccess.PLATFORM_ACTION, requiresAccount = true, requiresTarget = true),
    )
    val sources: List<ToolSource> = declarations.map { Tool(it.toolId) }

    private inner class Tool(private val id: String) : ToolSource {
        override val definition = ToolDefinition(id, id, when (id) {
            "telegram_chat" -> "Read information about the current Telegram chat."
            "telegram_member" -> "Read a member of the current Telegram group. Bot permissions apply."
            "telegram_file" -> "Read a file from the current Telegram message by resource ID. Returns base64."
            else -> "Send text to an explicitly authorized Telegram target."
        }, when (id) {
            "telegram_member" -> schema("userId", 17)
            "telegram_file" -> schema("resourceId", 256)
            "telegram_send" -> """{"type":"object","properties":{"target":{"type":"object","properties":{"channelId":{"type":"string"},"accountId":{"type":"string"},"conversationId":{"type":"string"},"scene":{"type":"string","enum":["PRIVATE","GROUP"]},"actorId":{"type":"string"},"threadId":{"type":"string"}},"required":["channelId","accountId","conversationId","scene"],"additionalProperties":false},"text":{"type":"string","minLength":1,"maxLength":4096}},"required":["target","text"],"additionalProperties":false}"""
            else -> """{"type":"object","properties":{},"additionalProperties":false}"""
        }, setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION))

        override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext, onProgress: suspend (ToolProgress) -> Unit): ToolExecutionResult {
            fun failed(reason: String) = ToolExecutionResult(call.callId, ToolResultStatus.FAILED, buildJsonObject { put("status", reason) }.toString())
            fun success(value: JsonObject) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, value.toString())
            val bot = account() ?: return failed("not_connected")
            val credential = token() ?: return failed("not_connected")
            // Registry execution is bound to the same live instance that prepared this handle.
            if (context.installationIdentity != installation) return failed("account_changed")
            if (id == "telegram_send") {
                val action = context.authorizedPlatformAction ?: return failed("not_authorized")
                val route = action.target
                if (route.installationIdentity != installation || route.accountId != bot || route.channelId != "telegram")
                    return failed("invalid_target")
                return when (val result = send(PlatformOutboundMessage(route, listOf(AgentMessageSegment.Text(action.text))))) {
                    is PlatformDeliveryResult.Delivered -> success(buildJsonObject { put("status", "delivered"); result.remoteMessageId?.let { put("messageId", it) } })
                    is PlatformDeliveryResult.Failed -> failed(result.reason.name.lowercase())
                    is PlatformDeliveryResult.Unknown -> failed("outcome_unknown_verify_before_retry")
                }
            }
            val message = context.inputMessage ?: return failed("not_authorized")
            val route = message.origin
            if (route.channelId != "telegram" || route.accountId != bot ||
                route.installationIdentity?.pluginId != installation.pluginId ||
                !context.matchesHostTurnInitiator(route, message.messageId)) return failed("not_authorized")
            val args = try { Json.parseToJsonElement(call.argumentsJson) as? JsonObject } catch (_: Exception) { null }
                ?: return failed("invalid_arguments")
            return try {
                when (id) {
                    "telegram_chat" -> {
                        if (args.isNotEmpty()) return failed("invalid_arguments")
                        val chat = api.call(credential, "getChat", buildJsonObject { put("chat_id", route.conversationId) }) as? JsonObject
                            ?: return failed("invalid_response")
                        if (account() != bot || chat.string("id") != route.conversationId) return failed("account_changed")
                        success(buildJsonObject {
                            listOf("id", "type", "title", "username", "first_name", "last_name").forEach { key -> chat.string(key)?.let { put(key, it) } }
                        })
                    }
                    "telegram_member" -> {
                        val user = args.string("userId")?.takeIf(::telegramId) ?: return failed("invalid_arguments")
                        if (args.keys != setOf("userId") || route.scene != PlatformMessageScene.GROUP) return failed("invalid_arguments")
                        val member = api.call(credential, "getChatMember", buildJsonObject { put("chat_id", route.conversationId); put("user_id", user) }) as? JsonObject
                            ?: return failed("invalid_response")
                        if (account() != bot || member.obj("user")?.string("id") != user) return failed("account_changed")
                        success(buildJsonObject { put("userId", user); member.string("status")?.let { put("status", it) } })
                    }
                    "telegram_file" -> {
                        val resourceId = args.string("resourceId") ?: return failed("invalid_arguments")
                        if (args.keys != setOf("resourceId")) return failed("invalid_arguments")
                        val resource = message.segments.mapNotNull { segment -> when (segment) {
                            is AgentMessageSegment.Image -> segment.resource
                            is AgentMessageSegment.Audio -> segment.resource
                            is AgentMessageSegment.Video -> segment.resource
                            is AgentMessageSegment.File -> segment.resource
                            else -> null
                        } }.firstOrNull { it.resourceId == resourceId } ?: return failed("not_authorized")
                        if (resource.scope != route) return failed("not_authorized")
                        val bytes = ByteArrayOutputStream()
                        val copied = copyMedia(resource.copy(scope = route.copy(installationIdentity = installation)), bytes, 65536)
                        if (copied !is PlatformMediaReadResult.Copied || account() != bot) return failed("file_unavailable")
                        success(buildJsonObject { put("mediaType", copied.contentType); put("base64", Base64.getEncoder().encodeToString(bytes.toByteArray())) })
                    }
                    else -> failed("unsupported")
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { failed("query_failed") }
        }
    }

    private fun schema(key: String, max: Int) =
        """{"type":"object","properties":{"$key":{"type":"string","minLength":1,"maxLength":$max}},"required":["$key"],"additionalProperties":false}"""
}
