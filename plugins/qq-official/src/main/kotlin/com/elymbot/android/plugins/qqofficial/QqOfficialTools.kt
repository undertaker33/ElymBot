package com.elymbot.android.plugins.qqofficial

import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PlatformDirectoryKind
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Read-only tools are scoped to the host-attested private trigger that started a turn. */
internal class QqOfficialTools(
    private val installation: ToolInstallationIdentity,
    private val directory: QqOfficialDirectory,
    private val account: () -> QqOfficialAccount?,
    private val api: () -> QqOfficialApiClient?,
    private val connected: () -> Boolean,
) {
    val declarations = listOf(
        PluginToolDeclaration(TOOL_USER_INFO, PluginToolAccess.ACCOUNT_READ, requiresAccount = true, requiresTarget = true),
    )
    val sources: List<ToolSource> = declarations.map { Tool(it.toolId) }

    private inner class Tool(private val id: String) : ReadOnlyToolSource {
        override val definition = ToolDefinition(
            id = id,
            // ToolRegistry routes model calls and ToolQuery by definition.name.
            // Keep it equal to the declared stable tool ID.
            name = id,
            description = "读取当前获准 QQ 私聊来源用户的公开资料。",
            parametersJsonSchema = EMPTY_SCHEMA,
            scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
        )

        override fun isReadOnly(call: ModelToolCall): Boolean = call.name == id

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            fun failed(status: String) = ToolExecutionResult(
                call.callId,
                ToolResultStatus.FAILED,
                buildJsonObject { put("status", status) }.toString(),
            )
            fun success(value: JsonObject) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, value.toString())
            if (call.name != id || !hasNoArguments(call.argumentsJson)) return failed("invalid_arguments")
            if (context.installationIdentity != installation) return failed("account_changed")
            val message = context.inputMessage ?: return failed("not_authorized")
            val route = message.origin
            if (route.scene != PlatformMessageScene.PRIVATE) return failed("invalid_target")
            if (!connected()) return failed("not_connected")
            val current = account() ?: return failed("not_connected")
            if (!authorizedRoute(context, route, message.messageId, current)) return failed("not_authorized")
            if (!isKnownPrivate(route)) return failed("invalid_target")
            val currentApi = api() ?: return failed("not_connected")
            return try {
                val value = QqOfficialToolResponses.userInfo(currentApi.userInfo(route.conversationId))
                if (!connected() || account()?.appId != current.appId) return failed("account_changed")
                if (!isKnownPrivate(route)) return failed("invalid_target")
                val effectiveValue = QqOfficialToolResponses.effective(value)
                    ?: return failed("invalid_response")
                success(effectiveValue)
            } catch (e: CancellationException) {
                throw e
            } catch (e: QqOfficialApiFailure) {
                failed(when (e.kind) {
                    QqOfficialApiFailureKind.ACCESS_DENIED, QqOfficialApiFailureKind.AUTHENTICATION -> "permission_denied"
                    QqOfficialApiFailureKind.RATE_LIMITED -> "rate_limited"
                    QqOfficialApiFailureKind.INVALID_TARGET -> "invalid_target"
                    else -> "query_failed"
                })
            } catch (_: Exception) {
                failed("query_failed")
            }
        }
    }

    private fun authorizedRoute(
        context: ToolExecutionContext,
        route: MessageRoute,
        messageId: String?,
        current: QqOfficialAccount,
    ): Boolean {
        val stableInstallation = route.installationIdentity ?: return false
        return stableInstallation.pluginId == installation.pluginId && stableInstallation.instanceId.isNotBlank() &&
            route.channelId == QqOfficialPlatformHandle.PLATFORM_ID && route.accountId == current.appId &&
            route.scene == PlatformMessageScene.PRIVATE && route.conversationId.isNotBlank() &&
            !route.actorId.isNullOrBlank() && !messageId.isNullOrBlank() &&
            context.matchesHostTurnInitiator(route, messageId)
    }

    private fun isKnownPrivate(route: MessageRoute) = directory.snapshot().any {
        it.kind == PlatformDirectoryKind.USER && it.parentId == null && it.id == route.conversationId
    }

    private fun hasNoArguments(value: String): Boolean = try {
        val parsed = Json.parseToJsonElement(value) as? JsonObject
        parsed != null && parsed.isEmpty()
    } catch (_: Exception) {
        false
    }

    private companion object {
        const val TOOL_USER_INFO = "qq_official_user_info"
        const val EMPTY_SCHEMA = "{\"type\":\"object\",\"properties\":{},\"additionalProperties\":false}"
    }
}

/** Sanitizes OpenAPI query responses to the smallest useful documented field set. */
internal object QqOfficialToolResponses {
    private const val MAX_FIELD_CHARS = 512

    fun userInfo(value: JsonObject): JsonObject = buildJsonObject {
        value.stringField("username")?.let { put("username", it) }
        value.booleanField("allow_proactive_msg")?.let { put("allow_proactive_msg", it) }
    }

    fun effective(value: JsonObject): JsonObject? = value.takeIf { it.isNotEmpty() }

    private fun JsonObject.stringField(key: String): String? = (this[key] as? JsonPrimitive)
        ?.takeIf { it.isString }
        ?.content
        ?.takeIf(String::isNotBlank)
        ?.take(MAX_FIELD_CHARS)

    private fun JsonObject.booleanField(key: String): Boolean? = (this[key] as? JsonPrimitive)
        ?.takeUnless { it.isString }
        ?.booleanOrNull

}
