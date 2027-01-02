package com.elymbot.android.session

import com.elymbot.android.data.*
import com.elymbot.android.runtime.pluginpackage.*
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Real registry and App policy with an in-memory installation and confirmation boundary. */
class PlatformActionPolicyChainTest {
    private val identity = ToolInstallationIdentity("fixture", "runtime")
    private val declaration = PluginToolDeclaration("fixture.send", PluginToolAccess.PLATFORM_ACTION,
        requiresAccount = true, requiresTarget = true)
    private val definition = ToolDefinition("fixture.send", "send", "Send to a target",
        """{"type":"object","properties":{"target":{"type":"object","properties":{"channelId":{"type":"string"},"accountId":{"type":"string"},"conversationId":{"type":"string"},"scene":{"type":"string"},"actorId":{"type":"string"}},"required":["channelId","accountId","conversationId","scene","actorId"],"additionalProperties":false},"text":{"type":"string"}},"required":["target","text"],"additionalProperties":false}""",
        setOf(ToolScope.MAIN_SESSION))

    private class Storage : ToolPermissionStorage {
        private val values = mutableMapOf<String, String>()
        override fun read() = values.toMap()
        override fun write(key: String, value: String): Boolean { values[key] = value; return true }
    }

    private inner class Runtime : ToolRuntimeAccess {
        var scope = ToolPermissionAccountScope("fixture", "installed", "account")
        var active = true
        var currentIdentity = identity
        var currentDefinition = definition
        var currentDeclaration = declaration
        var configured = true
        override fun pluginToolDiscoverySnapshot() = listOf(PluginToolRuntimeSnapshot(currentDefinition, currentIdentity, PluginToolAvailability.AVAILABLE))
        override fun toolAccessState(identity: ToolInstallationIdentity) =
            if (active && identity == currentIdentity) PluginToolAccessState.ACTIVE else PluginToolAccessState.REPLACED
        override fun activeToolDeclaration(identity: ToolInstallationIdentity, toolId: String) =
            currentDeclaration.takeIf { toolAccessState(identity) == PluginToolAccessState.ACTIVE && toolId == it.toolId }
        override fun isToolConfigured(identity: ToolInstallationIdentity, toolId: String) = configured && activeToolDeclaration(identity, toolId) != null
        override fun isPlatformInstallation(identity: ToolInstallationIdentity) = toolAccessState(identity) == PluginToolAccessState.ACTIVE
        override fun activePlatformPermissionScope(identity: ToolInstallationIdentity) =
            scope.takeIf { toolAccessState(identity) == PluginToolAccessState.ACTIVE }
    }

    @Test
    fun updatedDeclarationIsRediscoveredWithCurrentPermissionAndConfiguration() = runBlocking {
        val runtime = Runtime()
        val permissions = AppToolPermissionStore(Storage())
        runtime.currentDeclaration = declaration.copy(access = PluginToolAccess.PUBLIC_READ, requiresAccount = false, requiresTarget = false)
        val policy = AppToolAccessPolicy(runtime, permissions, originVisible = { _, _ -> true },
            platformToolVisible = { _, _ -> true })
        val route = MessageRoute("app", "main", actorId = "local-user")
        val raw = ToolAccessContext(ToolScope.MAIN_SESSION, sessionId = "main",
            inputMessage = AgentMessage("input", origin = route, segments = listOf(AgentMessageSegment.Text("test"))))
        // Core stamps this field when constructing a real request.
        val stamp = ToolAccessContext::class.java.declaredMethods.single {
            it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
        }
        val context = stamp.invoke(raw, AgentTurnInitiator(route, "input")
            .withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.APP_MAIN), false) as ToolAccessContext
        val first = policy.discoverPluginTools(context).single()
        assertEquals(PluginToolAvailability.AVAILABLE, first.availability)
        assertEquals(identity, first.installationIdentity)

        runtime.currentIdentity = identity.copy(instanceId = "updated")
        runtime.currentDefinition = definition.copy(description = "Updated action")
        runtime.currentDeclaration = declaration.copy(configurationKeys = setOf("required"))
        assertEquals(false, policy.canAdvertise(definition, ToolRegistrationOwner.Plugin(identity), context))
        assertEquals(PluginToolAvailability.DENIED, policy.discoverPluginTools(context).single().availability)
        permissions.set(ToolPermissionKey(definition.id, ToolPermissionSource.APP_MAIN, runtime.scope),
            ToolPermissionLevel.ALLOW, PluginToolAccess.PLATFORM_ACTION)
        runtime.configured = false
        val missing = policy.discoverPluginTools(context).single()
        assertEquals(PluginToolAvailability.PRECONDITION_MISSING, missing.availability)
        assertEquals(runtime.currentIdentity, missing.installationIdentity)
        assertEquals("Updated action", missing.definition.description)
        runtime.configured = true
        assertEquals(PluginToolAvailability.AVAILABLE, policy.discoverPluginTools(context).single().availability)
        assertEquals(false, policy.canAdvertise(definition, ToolRegistrationOwner.Plugin(identity), context))
        assertEquals(true, policy.canAdvertise(runtime.currentDefinition, ToolRegistrationOwner.Plugin(runtime.currentIdentity), context))
    }

    @Test
    fun accountSwitchBlocksEverySourceAndKeepsItsOriginalChoices() = runBlocking {
        val runtime = Runtime()
        val permissions = AppToolPermissionStore(Storage())
        val policy = AppToolAccessPolicy(runtime, permissions, originVisible = { _, _ -> true },
            authorizeOrigin = { _, _ -> true }, platformToolVisible = { _, _ -> true },
            platformToolAccess = { _, _ -> true })
        val tool = definition.copy(scopes = ToolScope.entries.toSet())
        val owner = ToolRegistrationOwner.Plugin(identity)
        val stamp = ToolAccessContext::class.java.declaredMethods.single {
            it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
        }
        fun context(source: ToolPermissionSource): ToolAccessContext {
            val route = when (source) {
                ToolPermissionSource.APP_MAIN -> MessageRoute("app", "main", actorId = "local-user")
                ToolPermissionSource.PLATFORM_OWNER -> MessageRoute("fixture", "private:owner", "account", "owner",
                    identity, PlatformMessageScene.PRIVATE)
                ToolPermissionSource.PLATFORM_OTHER -> MessageRoute("fixture", "group", "account", "other",
                    identity, PlatformMessageScene.GROUP)
                ToolPermissionSource.SCHEDULED -> MessageRoute("scheduled-task", "run", actorId = "scheduler")
                else -> error("Unexpected source")
            }
            val origin = when (source) {
                ToolPermissionSource.APP_MAIN -> ScheduledTaskManagementOrigin.APP_MAIN
                ToolPermissionSource.PLATFORM_OWNER -> ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE
                else -> null
            }
            val initiator = AgentTurnInitiator(route, "input").withHostScheduledTaskManagementOrigin(origin)
            val input = AgentMessage("input", origin = route, segments = listOf(AgentMessageSegment.Text("test")))
            val raw = ToolAccessContext(ToolScope.MAIN_SESSION, sessionId = "main", inputMessage = input)
            return stamp.invoke(raw, initiator, source == ToolPermissionSource.SCHEDULED) as ToolAccessContext
        }
        val sources = listOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER,
            ToolPermissionSource.PLATFORM_OTHER, ToolPermissionSource.SCHEDULED)
        for (source in sources.filter { it != ToolPermissionSource.SCHEDULED }) {
            val platform = "fixture".takeIf { source == ToolPermissionSource.PLATFORM_OWNER || source == ToolPermissionSource.PLATFORM_OTHER }
            permissions.set(ToolPermissionKey(tool.id, source, runtime.scope, platform), ToolPermissionLevel.ALLOW, declaration.access)
        }
        for (source in sources) {
            val context = context(source)
            assertEquals(source, toolPermissionSource(context))
            assertEquals(true, policy.canAdvertise(tool, owner, context))
            assertEquals(ToolAccessDecision.Allowed, policy.authorize(tool, owner, context))
        }
        permissions.setPlatformToolEnabled(runtime.scope, tool.id, false)
        for (source in sources) {
            val context = context(source)
            assertEquals(false, policy.canAdvertise(tool, owner, context))
            assertTrue(policy.authorize(tool, owner, context) is ToolAccessDecision.Rejected)
        }
        permissions.set(ToolPermissionKey(tool.id, ToolPermissionSource.PLATFORM_OTHER, runtime.scope, "fixture"),
            ToolPermissionLevel.DENY, declaration.access)
        permissions.setPlatformToolEnabled(runtime.scope, tool.id, true)
        assertEquals(true, policy.canAdvertise(tool, owner, context(ToolPermissionSource.APP_MAIN)))
        assertEquals(true, policy.canAdvertise(tool, owner, context(ToolPermissionSource.PLATFORM_OWNER)))
        assertEquals(false, policy.canAdvertise(tool, owner, context(ToolPermissionSource.PLATFORM_OTHER)))
    }

    @Test
    fun confirmationRechecksGrantAccountInstallationAndTargetBeforeCallingSource() = runBlocking {
        for (change in listOf("none", "revoke", "switch-off", "account", "installation", "target")) {
            val runtime = Runtime()
            val permissions = AppToolPermissionStore(Storage())
            val key = ToolPermissionKey(definition.id, ToolPermissionSource.APP_MAIN, runtime.scope)
            permissions.set(key, ToolPermissionLevel.ALLOW, declaration.access)
            val entered = CompletableDeferred<Unit>()
            val release = CompletableDeferred<Unit>()
            var expectedTarget = "conversation"
            var effects = 0
            var confirmations = 0
            val policy = AppToolAccessPolicy(runtime, permissions,
                originVisible = { _, _ -> true }, authorizeOrigin = { _, _ -> true },
                platformToolVisible = { _, _ -> true }, platformToolAccess = { _, _ -> true },
                authorizePlatformAction = { context, _ ->
                    confirmations++
                    entered.complete(Unit)
                    release.await()
                    context.platformAction?.target?.conversationId == expectedTarget &&
                        context.platformAction?.target?.accountId == runtime.scope.accountId && runtime.active
                })
            val source = object : ToolSource {
                override val definition = this@PlatformActionPolicyChainTest.definition
                override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext,
                    onProgress: suspend (ToolProgress) -> Unit): ToolExecutionResult {
                    check(context.authorizedPlatformAction?.target?.conversationId == "conversation")
                    effects++
                    return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "sent")
                }
            }
            var calls = 0
            val gateway = object : ModelGateway {
                override suspend fun listModels(serviceId: String) = listOf("test")
                override suspend fun probe(model: ModelReference) = ModelCapabilityReport(model,
                    CapabilityStatus.SUPPORTED, CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)
                override suspend fun complete(request: ModelRequest): ModelResponse = when (calls++) {
                    0 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("query", "ToolQuery", """{"toolName":"send"}""")))
                    1 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("send", "send",
                        """{"target":{"channelId":"fixture","accountId":"account","conversationId":"conversation","scene":"PRIVATE","actorId":"person"},"text":"test"}""")))
                    2 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("reply", "reply", """{"messages":[{"text":"done"}]}""")))
                    else -> ModelResponse("", ModelFinishReason.STOP)
                }
            }
            val history = HistoryReader { HistoryReadPage(emptyList(), null, false) }
            val summaries = object : HistorySummaryStore {
                override suspend fun read(sessionId: String, upperBoundExclusive: Long) = emptyList<HistorySummary>()
                override suspend fun commit(candidate: HistorySummaryCandidate) = SummaryCommitResult.RejectedStaleCoverage
            }
            val agent = ReActAgentRuntime(gateway, ContextCompiler(history, summaries, gateway), history)
            val route = MessageRoute("app", "main", actorId = "local-user")
            val input = AgentMessage("input", origin = route, segments = listOf(AgentMessageSegment.Text("test")))
            val request = AgentRequest(
                sessionId = "main", executionId = "execution", attemptId = "attempt", turnSequence = 1,
                historyUpperBoundExclusive = 1, persona = PersonaPrompt("p", "P", "Help."),
                primaryModel = ModelSelection(ModelReference("test", "test"),
                    ModelCapabilityReport(ModelReference("test", "test"), CapabilityStatus.SUPPORTED,
                        CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)),
                currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("test"))),
                toolScope = ToolScope.MAIN_SESSION, inputMessage = input,
                toolRegistrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
                toolAccessPolicy = policy, replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("reply")) },
                turnInitiator = AgentTurnInitiator(route, "input").withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.APP_MAIN),
            )
            val running = async { agent.run(request).toList() }
            withTimeout(10_000) { entered.await() }
            when (change) {
                "revoke" -> permissions.set(key, ToolPermissionLevel.DENY, declaration.access)
                "switch-off" -> permissions.setPlatformToolEnabled(runtime.scope, definition.id, false)
                "account" -> runtime.scope = runtime.scope.copy(accountId = "other")
                "installation" -> runtime.active = false
                "target" -> expectedTarget = "other"
            }
            release.complete(Unit)
            withTimeout(10_000) { running.await() }
            assertEquals(change, if (change == "none") 1 else 0, effects)
            assertEquals(change, 1, confirmations)
        }
    }
}
