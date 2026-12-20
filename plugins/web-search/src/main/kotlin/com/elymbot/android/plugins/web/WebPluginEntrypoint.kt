package com.elymbot.android.plugins.web

import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PluginConfigurationHandle
import com.elymbot.core.contract.PluginEntrypoint
import com.elymbot.core.contract.PluginHostContext
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.PluginUsageError
import com.elymbot.core.contract.PluginUsageProvider
import com.elymbot.core.contract.PluginUsageResult
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class WebPluginEntrypoint : PluginEntrypoint {
    override fun prepare(context: PluginHostContext): PluginConfigurationHandle {
        val policy = PublicNetworkPolicy()
        val transport = PublicHttpTransport(policy)
        val configuration = WebConfiguration(context.dataDirectory)
        return WebPluginHandle(configuration, policy, WebReader(policy, transport), TavilyService(TavilyHttpTransport()))
    }
}

internal class WebPluginHandle(
    private val config: WebConfiguration,
    private val policy: PublicNetworkPolicy,
    private val reader: WebReader,
    private val service: TavilyService,
    private val readKey: () -> String? = config::readKey,
) : PluginConfigurationHandle, PluginUsageProvider {
    override val toolSources: List<ToolSource> = listOf("web_fetch", "web_search", "web_extract").map { WebTool(it) }
    override val toolDeclarations = listOf("web_fetch", "web_search", "web_extract").map {
        PluginToolDeclaration(it, PluginToolAccess.PUBLIC_READ, configurationKeys = if (it == "web_fetch") emptySet() else setOf(TAVILY_KEY))
    }

    override suspend fun configuration() = config.fields()
    override suspend fun updateConfiguration(key: String, value: String) = config.update(key, value)
    override suspend fun queryUsage(): PluginUsageResult {
        val key = withContext(Dispatchers.IO) { readKey() }
            ?: return PluginUsageResult.Failure(PluginUsageError.MISSING_KEY)
        return service.usage(key)
    }
    override fun close() = Unit

    private inner class WebTool(private val id: String) : ReadOnlyToolSource {
        private val argument = if (id == "web_search") "query" else "url"
        override val definition = ToolDefinition(
            id = id,
            name = id,
            description = when (id) {
                "web_fetch" -> "Read a specified public webpage on the device. Returns source, status and extracted text."
                "web_search" -> "Search public web sources by keywords using Tavily. Results are summaries."
                else -> "Extract full text from a specified public URL using Tavily."
            },
            parametersJsonSchema = """{"type":"object","properties":{"$argument":{"type":"string","minLength":1,"maxLength":""" +
                (if (argument == "url") 2048 else 1000) +
                """}},"required":["$argument"],"additionalProperties":false}""",
            scopes = setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
        )

        override fun isReadOnly(call: ModelToolCall) = true

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            fun result(status: ToolResultStatus, content: JsonObject) = ToolExecutionResult(call.callId, status, content.toString())
            fun failure(reason: String) = result(ToolResultStatus.FAILED, buildJsonObject { put("status", reason) })
            val args = try { Json.parseToJsonElement(call.argumentsJson) as? JsonObject } catch (_: Exception) { null }
            val value = (args?.get(argument) as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.trim()
            if (args == null || args.keys != setOf(argument) || value.isNullOrBlank() ||
                value.length > (if (argument == "url") 2048 else 1000)
            ) return failure("invalid_arguments")
            return try {
                when (id) {
                    "web_fetch" -> {
                        val page = reader.read(value)
                        result(ToolResultStatus.SUCCESS, buildJsonObject {
                            put("status", page.status)
                            put("source", page.url)
                            put("title", page.title)
                            put("content_type", if (page.status == "full_text") "full_text" else if (page.text.isNotBlank()) "partial_text" else "none")
                            put("locator", "text lines starting at 1")
                            put("text", page.text)
                        })
                    }
                    else -> {
                        val key = withContext(Dispatchers.IO) { readKey() } ?: return failure("missing_key")
                        if (value.contains(key)) return failure("restricted_input")
                        val content = if (id == "web_search") {
                            if (Regex("(?i)https?://").containsMatchIn(value)) return failure("restricted_input")
                            service.search(value, key)
                        } else {
                            val target = reader.cloudTarget(value)
                            service.extract(target, key)
                        }
                        result(ToolResultStatus.SUCCESS, content)
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: WebFailure) {
                failure(error.reason)
            } catch (_: SocketTimeoutException) {
                failure("timeout")
            } catch (_: InterruptedIOException) {
                failure("timeout")
            } catch (_: UnknownHostException) {
                failure("dns_failed")
            } catch (_: Exception) {
                failure("network_error")
            }
        }
    }
}
