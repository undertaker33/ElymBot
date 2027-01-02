package com.elymbot.android.plugins.telegram

import com.elymbot.core.contract.*
import java.io.File
import java.io.OutputStream
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class TelegramToolsIdentityTest {
    private val runtime = ToolInstallationIdentity("telegram", "runtime")
    private val stable = ToolInstallationIdentity("telegram", "stable")
    private val route = MessageRoute("telegram", "-10042", "12345", "42", stable, PlatformMessageScene.GROUP, threadId = "9")
    private var requests = 0
    private var sent: PlatformOutboundMessage? = null
    private val api = object : TelegramApi {
        override suspend fun call(token: String, method: String, body: JsonObject, file: File?, field: String?): JsonElement {
            requests++
            check(method == "getChat")
            return buildJsonObject { put("id", -10042); put("type", "supergroup") }
        }
        override suspend fun download(token: String, path: String, output: OutputStream, limit: Long): Long = error("unused")
    }
    private val tools = TelegramTools(runtime, { "12345" }, { sent = it; PlatformDeliveryResult.Delivered("7") },
        api, { "unused" }, { resource, output, _ ->
            check(resource.scope == route.copy(installationIdentity = runtime))
            output.write(1)
            PlatformMediaReadResult.Copied("image/png", 1)
        })

    private fun context(
        source: MessageRoute = route,
        registered: ToolInstallationIdentity = runtime,
        initiator: MessageRoute = source,
        segments: List<AgentMessageSegment> = listOf(AgentMessageSegment.Text("hello")),
    ): ToolExecutionContext {
        val raw = ToolExecutionContext("session", 1, "attempt", 1, ToolScope.MAIN_SESSION,
            inputMessage = AgentMessage("11", origin = source, segments = segments), installationIdentity = registered)
        val stamp = ToolExecutionContext::class.java.declaredMethods.single {
            it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
        }
        return stamp.invoke(raw, AgentTurnInitiator(initiator, "11"), false) as ToolExecutionContext
    }

    private suspend fun execute(id: String, context: ToolExecutionContext, args: String = "{}") =
        tools.sources.first { it.definition.id == id }.execute(ModelToolCall("call", id, args), context) {}


    @Test fun registryUsesRuntimeWhileAttestedInboundUsesStableIdentity() = runBlocking {
        assertEquals(ToolResultStatus.SUCCESS, execute("telegram_chat", context()).status)
        val media = MediaResourceReference("resource", "image/png", scope = route)
        assertEquals(ToolResultStatus.SUCCESS, execute("telegram_file",
            context(segments = listOf(AgentMessageSegment.Image(media))), """{"resourceId":"resource"}""").status)
        assertEquals(1, requests)
    }

    @Test fun rejectsWrongInstallationAccountAndCrossSourceWithoutNetwork() = runBlocking {
        val cases = listOf(
            context(registered = runtime.copy(pluginId = "other")),
            context(registered = runtime.copy(instanceId = "other")),
            context(registered = stable),
            context(source = route.copy(installationIdentity = stable.copy(pluginId = "other"))),
            context(source = route.copy(accountId = "other")),
            context(source = route.copy(channelId = "wechat")),
            context(initiator = route.copy(threadId = "10")),
            context(initiator = route.copy(actorId = "43")),
        )
        for (case in cases) assertEquals(ToolResultStatus.FAILED, execute("telegram_chat", case).status)
        assertEquals(0, requests)
    }

    @Test fun authorizedSendRequiresExactRuntimeTarget() = runBlocking {
        fun authorized(target: MessageRoute): ToolExecutionContext {
            val raw = context()
            val stamp = ToolExecutionContext::class.java.declaredMethods.single {
                it.name.startsWith("withAuthorizedPlatformAction") && !java.lang.reflect.Modifier.isStatic(it.modifiers)
            }
            return stamp.invoke(raw, PlatformActionArguments(target, "hello")) as ToolExecutionContext
        }
        assertEquals(ToolResultStatus.FAILED,
            execute("telegram_send", authorized(route)).status)
        assertNull(sent)
        assertEquals(ToolResultStatus.SUCCESS, execute("telegram_send", authorized(route.copy(installationIdentity = runtime))).status)
        assertEquals(route.copy(installationIdentity = runtime), sent?.target)
    }

}
