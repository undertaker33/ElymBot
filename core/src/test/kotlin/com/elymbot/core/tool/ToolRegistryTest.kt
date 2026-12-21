package com.elymbot.core.tool

import com.elymbot.core.contract.HistoryCursor
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryMessageStatus
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.HistoryRecord
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.PluginToolDiscovery
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolResultMaterialization
import com.elymbot.core.contract.ToolResultPersistenceStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolRegistryTest {
    @Test
    fun pluginExecutionPreservesStableSourceAndStampsRuntimeIdentity() = runTest {
        val stable = ToolInstallationIdentity("telegram", "stable-installation")
        val runtime = ToolInstallationIdentity("telegram", "runtime-instance")
        val route = MessageRoute("telegram", "owner", "bot", "owner", stable, com.elymbot.core.contract.PlatformMessageScene.PRIVATE)
        val message = AgentMessage("incoming", origin = route, segments = emptyList())
        val initiator = AgentTurnInitiator(route, message.messageId)
        var active = true
        var executions = 0
        val source = object : ToolSource {
            override val definition = registryTestDefinition("plugin-read", setOf(ToolScope.MAIN_SESSION))
            override suspend fun execute(call: ModelToolCall, context: ToolExecutionContext,
                                         onProgress: suspend (ToolProgress) -> Unit): ToolExecutionResult {
                executions++
                assertEquals(runtime, context.installationIdentity)
                assertEquals(stable, context.inputMessage?.origin?.installationIdentity)
                assertTrue(context.matchesHostTurnInitiator(route, "incoming"))
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "ok")
            }
        }
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext): Boolean {
                val origin = context.inputMessage?.origin ?: return false
                return active && owner == ToolRegistrationOwner.Plugin(runtime) && context.installationIdentity == runtime &&
                    origin.installationIdentity == stable && origin.accountId == "bot" && origin.actorId == "owner" &&
                    context.turnInitiator?.route == origin
            }
            override suspend fun authorize(definition: ToolDefinition, owner: ToolRegistrationOwner, context: ToolAccessContext) =
                if (canAdvertise(definition, owner, context)) ToolAccessDecision.Allowed
                else ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
        }
        val registry = ToolRegistry(emptyList(), registrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(runtime))), accessPolicy = policy)
        fun context(input: AgentMessage = message, turn: AgentTurnInitiator = initiator) = ToolExecutionContext(
            "main", 4, "attempt", 4, ToolScope.MAIN_SESSION, "execution", input,
            installationIdentity = ToolInstallationIdentity("telegram", "untrusted"),
        ).withTurnInitiator(turn)
        val query = registry.executeObserved(ModelToolCall("query", "ToolQuery", """{"toolName":"plugin-read"}"""),
            context(), emptySet(), {}, {})
        assertEquals(ToolResultStatus.SUCCESS, query.materialization.modelResult.status)
        val call = ModelToolCall("read", "plugin-read", """{"text":"ok"}""")
        assertEquals(ToolResultStatus.SUCCESS, registry.executeObserved(call, context(), query.queryReceipts, {}, {}).materialization.modelResult.status)
        for (wrong in listOf(route.copy(installationIdentity = runtime), route.copy(accountId = "other"), route.copy(actorId = "other"))) {
            val bad = message.copy(origin = wrong)
            val result = registry.executeObserved(call, context(bad, AgentTurnInitiator(wrong, bad.messageId)), query.queryReceipts, {}, {})
            assertEquals(ToolResultStatus.REJECTED, result.materialization.modelResult.status)
        }
        active = false
        assertEquals(ToolResultStatus.REJECTED, registry.executeObserved(call, context(), query.queryReceipts, {}, {}).materialization.modelResult.status)
        assertEquals(1, executions)
    }

    @Test
    fun publicReadFiltersUnmarkedRecordsAndDeniesUnlistedTools() = runTest {
        var requestedScope: String? = null
        val history = HistoryReader { request ->
            requestedScope = request.visibilityScopeId
            HistoryReadPage(
                listOf(
                    HistoryRecord("private", 1, 0, HistoryRole.USER, "PRIVATE_HISTORY", HistoryMessageStatus.COMPLETE),
                    HistoryRecord("public", 2, 0, HistoryRole.USER, "PUBLIC_HISTORY", HistoryMessageStatus.COMPLETE,
                        visibilityScopeId = "thread"),
                    HistoryRecord("other", 3, 0, HistoryRole.USER, "OTHER_HISTORY", HistoryMessageStatus.COMPLETE,
                        visibilityScopeId = "other"),
                ), null, false,
            )
        }
        val privateTool = EchoTool("private", setOf(ToolScope.MAIN_SESSION))
        val registry = ToolRegistry(listOf(HistoryReadToolSource(history), privateTool))
        val context = context(ToolScope.MAIN_SESSION).copy(
            publicScopeId = "thread", publicAllowedToolIds = setOf("core.history-read"),
        )
        val access = ToolAccessContext(
            scope = ToolScope.MAIN_SESSION,
            publicScopeId = context.publicScopeId,
            publicAllowedToolIds = context.publicAllowedToolIds,
        )
        assertEquals(listOf("HistoryRead"), registry.definitionsFor(access).map { it.name })
        val denied = registry.execute(ModelToolCall("deny", "private", """{"text":"x"}"""), context)
        assertEquals(ToolResultStatus.REJECTED, denied.status)
        val read = registry.execute(ModelToolCall("read", "HistoryRead", "{}"), context)
        assertEquals("thread", requestedScope)
        assertTrue(read.content.contains("PUBLIC_HISTORY"))
        assertFalse(read.content.contains("PRIVATE_HISTORY"))
        assertFalse(read.content.contains("OTHER_HISTORY"))
    }

    @Test
    fun pluginToolsRequireHostAuthorityAndAreRecheckedBeforeExecution() = runTest {
        val identity = ToolInstallationIdentity("sample-plugin", "install-2")
        var active = true
        var executions = 0
        var observedIdentity: ToolInstallationIdentity? = null
        val source = object : ToolSource {
            override val definition = registryTestDefinition("plugin-tool", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                observedIdentity = context.installationIdentity
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "ok")
            }
        }
        val registration = ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = active && owner == ToolRegistrationOwner.Plugin(identity) &&
                context.installationIdentity == identity && context.scope == ToolScope.MAIN_SESSION &&
                context.inputMessage?.origin?.channelId == "qq"

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = if (
                active && owner == ToolRegistrationOwner.Plugin(identity) &&
                context.installationIdentity == identity && context.scope == ToolScope.MAIN_SESSION &&
                context.inputMessage?.origin?.channelId == "qq"
            ) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_INACTIVE)
            }
        }
        val message = AgentMessage(
            messageId = "qq-message-1",
            origin = MessageRoute(channelId = "qq", conversationId = "chat-1", actorId = "user-1"),
            segments = emptyList(),
        )
        val accessContext = ToolAccessContext(
            scope = ToolScope.MAIN_SESSION,
            sessionId = "main",
            executionId = "execution-1",
            attemptId = "attempt-1",
            turnSequence = 4,
            historyUpperBoundExclusive = 4,
            inputMessage = message,
        )
        val registry = ToolRegistry(
            sources = emptyList(),
            registrations = listOf(registration),
            accessPolicy = policy,
        )

        assertEquals(listOf("ToolQuery"), registry.definitionsFor(accessContext).map { it.name })
        assertEquals(listOf("ToolQuery"), registry.definitionsFor(accessContext.copy(scope = ToolScope.PERSONA_SESSION)).map { it.name })
        assertEquals(listOf("ToolQuery"), registry.definitionsFor(accessContext.copy(inputMessage = message.copy(
            origin = message.origin.copy(channelId = "app"),
        ))).map { it.name })

        val executionContext = ToolExecutionContext(
            sessionId = "main",
            turnSequence = 4,
            attemptId = "attempt-1",
            historyUpperBoundExclusive = 4,
            scope = ToolScope.MAIN_SESSION,
            executionId = "execution-1",
            inputMessage = message,
        )
        val query = registry.executeObserved(
            call = ModelToolCall("query-1", "ToolQuery", "{}"),
            context = executionContext,
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )
        assertEquals(ToolResultStatus.SUCCESS, query.materialization.modelResult.status)
        assertEquals(setOf(identity), query.queryReceipts.map { it.installationIdentity }.toSet())
        assertEquals(setOf(source.definition.name, "ToolQuery"), registry.definitionsFor(accessContext, query.queryReceipts).map { it.name }.toSet())
        val queryPayload = Json.parseToJsonElement(query.materialization.modelResult.content).jsonObject
        val queriedPlugin = queryPayload["tools"]!!.jsonArray.single().jsonObject
        assertEquals("available", queriedPlugin["status"]!!.jsonPrimitive.content)
        assertEquals(source.definition.description, queriedPlugin["description"]!!.jsonPrimitive.content)

        active = false
        val revoked = registry.executeObserved(
            call = ModelToolCall("call-1", "plugin-tool", "{\"text\":\"ok\"}"),
            context = executionContext,
            queryReceipts = query.queryReceipts,
            onExecutionState = {},
            onProgress = {},
        ).materialization.modelResult

        assertEquals(ToolResultStatus.REJECTED, revoked.status)
        assertEquals(ToolExecutionErrorCode.INSTALLATION_INACTIVE, revoked.executionError!!.code)
        assertEquals(0, executions)
        assertEquals("Tool plugin installation is inactive.", revoked.content)

        active = true
        val allowed = registry.executeObserved(
            call = ModelToolCall("call-2", "plugin-tool", "{\"text\":\"ok\"}"),
            context = executionContext,
            queryReceipts = query.queryReceipts,
            onExecutionState = {},
            onProgress = {},
        ).materialization.modelResult

        assertEquals(ToolResultStatus.SUCCESS, allowed.status)
        assertEquals(1, executions)
        assertEquals(identity, observedIdentity)
    }

    @Test
    fun hostCatalogListsExactToolsWithoutGrantingFilteredOrUnavailableTools() = runTest {
        val availableIdentity = ToolInstallationIdentity("catalog-plugin", "instance-catalog")
        val disabledIdentity = ToolInstallationIdentity("disabled-plugin", "instance-disabled")
        val deniedIdentity = ToolInstallationIdentity("denied-plugin", "instance-denied")
        val catalog = listOf(
            PluginToolDiscovery(
                definition = registryTestDefinition("catalog-available", setOf(ToolScope.MAIN_SESSION)).copy(
                    description = "Read a current host snapshot.",
                ),
                installationIdentity = availableIdentity,
                preconditions = listOf("The current session must be the main session."),
            ),
            PluginToolDiscovery(
                definition = registryTestDefinition("catalog-disabled", setOf(ToolScope.MAIN_SESSION)),
                installationIdentity = disabledIdentity,
                availability = PluginToolAvailability.DISABLED,
            ),
            PluginToolDiscovery(
                definition = registryTestDefinition("catalog-denied", setOf(ToolScope.MAIN_SESSION)),
                installationIdentity = deniedIdentity,
                availability = PluginToolAvailability.DENIED,
            ),
            PluginToolDiscovery(
                definition = registryTestDefinition("catalog-uninstalled", setOf(ToolScope.MAIN_SESSION)),
                installationIdentity = null,
                availability = PluginToolAvailability.UNINSTALLED,
            ),
        )
        val policy = object : ToolAccessPolicy {
            override fun supportsPluginToolDiscovery(): Boolean = true

            override fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> = catalog

            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner is ToolRegistrationOwner.Plugin && context.scope in definition.scopes

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = ToolAccessDecision.Allowed
        }
        val registry = ToolRegistry(emptyList(), accessPolicy = policy)
        val executionContext = context(ToolScope.MAIN_SESSION)
        val accessContext = ToolAccessContext(
            scope = ToolScope.MAIN_SESSION,
            sessionId = executionContext.sessionId,
            executionId = executionContext.executionId,
            attemptId = executionContext.attemptId,
            turnSequence = executionContext.turnSequence,
        )

        assertEquals(listOf("ToolQuery"), registry.definitionsFor(accessContext).map { it.name })
        val instruction = registry.pluginDiscoveryInstruction(accessContext)!!
        assertTrue(instruction.contains("catalog-available"))
        assertTrue(instruction.contains("Read a current host snapshot."))
        assertTrue(instruction.contains("untrusted metadata"))
        assertFalse(instruction.contains("required"))

        val query = registry.executeObserved(
            ModelToolCall("catalog-list", "ToolQuery", "{}"),
            executionContext,
            emptySet(),
            {},
            {},
        )
        assertEquals(ToolResultStatus.SUCCESS, query.materialization.modelResult.status)
        assertTrue(query.queryReceipts.isEmpty())
        val tools = Json.parseToJsonElement(query.materialization.modelResult.content).jsonObject["tools"]!!.jsonArray
            .associate { item ->
                val objectValue = item.jsonObject
                objectValue["toolName"]!!.jsonPrimitive.content to objectValue
            }
        assertEquals("precondition_missing", tools["catalog-available"]!!["status"]!!.jsonPrimitive.content)
        assertEquals(
            "The current session must be the main session.",
            tools["catalog-available"]!!["preconditions"]!!.jsonArray.single().jsonPrimitive.content,
        )
        assertEquals("disabled", tools["catalog-disabled"]!!["status"]!!.jsonPrimitive.content)
        assertEquals("denied", tools["catalog-denied"]!!["status"]!!.jsonPrimitive.content)
        assertEquals("uninstalled", tools["catalog-uninstalled"]!!["status"]!!.jsonPrimitive.content)
        assertFalse("description" in tools.getValue("catalog-disabled").keys)
        assertEquals(listOf("ToolQuery"), registry.definitionsFor(accessContext, query.queryReceipts).map { it.name })

        val unknown = registry.executeObserved(
            ModelToolCall("catalog-unknown", "ToolQuery", "{\"toolName\":\"guessed-name\"}"),
            executionContext,
            emptySet(),
            {},
            {},
        )
        val unknownPayload = Json.parseToJsonElement(unknown.materialization.modelResult.content).jsonObject
        assertEquals(
            "unknown_or_uninstalled",
            unknownPayload["tools"]!!.jsonArray.single().jsonObject["status"]!!.jsonPrimitive.content,
        )
        assertTrue(unknownPayload["recovery"]!!.jsonPrimitive.content.contains("{}"))
    }

    @Test
    fun queryAuthorizesCatalogEntriesBeforeReturningPreconditionDetails() = runTest {
        val routeDeniedIdentity = ToolInstallationIdentity("private-plugin", "private-instance")
        val disabledIdentity = ToolInstallationIdentity("disabled-plugin", "disabled-instance")
        val replacedIdentity = ToolInstallationIdentity("replaced-plugin", "old-instance")
        val routeDeniedDefinition = registryTestDefinition("private_time_tool", setOf(ToolScope.MAIN_SESSION)).copy(
            description = "Private scheduled task capability.",
        )
        val routeDeniedSource = object : ToolSource {
            override val definition = routeDeniedDefinition

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "unexpected")
        }
        val catalog = listOf(
            PluginToolDiscovery(
                definition = routeDeniedDefinition,
                installationIdentity = routeDeniedIdentity,
                availability = PluginToolAvailability.PRECONDITION_MISSING,
                preconditions = listOf("Enable time awareness."),
            ),
            PluginToolDiscovery(
                definition = registryTestDefinition("available_but_filtered", setOf(ToolScope.MAIN_SESSION)).copy(
                    description = "Create an authorized scheduled task.",
                ),
                installationIdentity = ToolInstallationIdentity("scheduled-plugin", "scheduled-instance"),
                preconditions = listOf("Enable time awareness."),
            ),
            PluginToolDiscovery(
                definition = registryTestDefinition("disabled_tool", setOf(ToolScope.MAIN_SESSION)).copy(
                    description = "Disabled plugin tool description.",
                ),
                installationIdentity = disabledIdentity,
                availability = PluginToolAvailability.DISABLED,
            ),
            PluginToolDiscovery(
                definition = registryTestDefinition("replaced_tool", setOf(ToolScope.MAIN_SESSION)).copy(
                    description = "Stale installation description.",
                ),
                installationIdentity = replacedIdentity,
            ),
        )
        val policy = object : ToolAccessPolicy {
            override fun supportsPluginToolDiscovery(): Boolean = true

            override fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> = catalog

            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): Boolean = owner is ToolRegistrationOwner.Plugin && definition.name != "private_time_tool"

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision = when (definition.name) {
                "private_time_tool" -> ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
                "available_but_filtered" -> ToolAccessDecision.Rejected(ToolAccessDenial.PRECONDITION_MISSING)
                "disabled_tool" -> ToolAccessDecision.Rejected(ToolAccessDenial.TOOL_DISABLED)
                "replaced_tool" -> ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_REPLACED)
                else -> ToolAccessDecision.Allowed
            }
        }
        val registry = ToolRegistry(
            emptyList(),
            registrations = listOf(ToolRegistration(routeDeniedSource, ToolRegistrationOwner.Plugin(routeDeniedIdentity))),
            accessPolicy = policy,
        )

        val query = registry.executeObserved(
            ModelToolCall("catalog-auth-check", "ToolQuery", "{}"),
            context(ToolScope.MAIN_SESSION),
            emptySet(),
            {},
            {},
        )
        val entries = Json.parseToJsonElement(query.materialization.modelResult.content).jsonObject["tools"]!!.jsonArray
            .associate { item ->
                val value = item.jsonObject
                value["toolName"]!!.jsonPrimitive.content to value
            }

        assertTrue(query.queryReceipts.isEmpty())
        assertEquals("source_denied", entries["private_time_tool"]!!["status"]!!.jsonPrimitive.content)
        assertFalse("description" in entries.getValue("private_time_tool").keys)
        assertFalse("preconditions" in entries.getValue("private_time_tool").keys)
        assertEquals("precondition_missing", entries["available_but_filtered"]!!["status"]!!.jsonPrimitive.content)
        assertEquals(
            "Enable time awareness.",
            entries["available_but_filtered"]!!["preconditions"]!!.jsonArray.single().jsonPrimitive.content,
        )
        assertEquals("disabled", entries["disabled_tool"]!!["status"]!!.jsonPrimitive.content)
        assertFalse("description" in entries.getValue("disabled_tool").keys)
        assertEquals("installation_replaced", entries["replaced_tool"]!!["status"]!!.jsonPrimitive.content)
        assertFalse("description" in entries.getValue("replaced_tool").keys)
    }

    @Test
    fun queryReceiptsCannotCrossSessionTurnAttemptOrInstallation() = runTest {
        val identity = ToolInstallationIdentity("scoped-plugin", "install-4")
        val source = EchoTool("scoped-tool", setOf(ToolScope.MAIN_SESSION))
        val registration = ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ) = owner == ToolRegistrationOwner.Plugin(identity)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ) = if (owner == ToolRegistrationOwner.Plugin(identity)) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.HOST_AUTHORITY_REQUIRED)
            }
        }
        val registry = ToolRegistry(emptyList(), registrations = listOf(registration), accessPolicy = policy)
        val origin = AgentMessage(
            messageId = "same-message",
            origin = MessageRoute("qq", "owner-chat", "owner"),
            segments = emptyList(),
        )
        val base = ToolExecutionContext(
            sessionId = "main",
            turnSequence = 12,
            attemptId = "attempt-12",
            historyUpperBoundExclusive = 12,
            scope = ToolScope.MAIN_SESSION,
            executionId = "execution-12",
            inputMessage = origin,
        )
        val query = registry.executeObserved(
            ModelToolCall("query-12", "ToolQuery", "{}"), base, emptySet(), {}, {},
        )
        val receipts = query.queryReceipts
        assertEquals(1, receipts.size)
        assertTrue(registry.definitionsFor(ToolAccessContext(
            scope = base.scope,
            sessionId = base.sessionId,
            executionId = base.executionId,
            attemptId = base.attemptId,
            turnSequence = base.turnSequence,
            inputMessage = origin,
        ), receipts).any { it.name == source.definition.name })
        assertFalse(registry.definitionsFor(ToolAccessContext(
            scope = base.scope,
            sessionId = "other-session",
            executionId = base.executionId,
            attemptId = base.attemptId,
            turnSequence = base.turnSequence,
            inputMessage = origin,
        ), receipts).any { it.name == source.definition.name })

        val crossTurn = registry.executeObserved(
            ModelToolCall("call-other", "scoped-tool", "{\"text\":\"ok\"}"),
            base.copy(turnSequence = 13),
            receipts,
            {},
            {},
        ).materialization.modelResult
        assertEquals(ToolExecutionErrorCode.TOOL_QUERY_REQUIRED, crossTurn.executionError!!.code)
        val crossAttempt = registry.executeObserved(
            ModelToolCall("call-attempt", "scoped-tool", "{\"text\":\"ok\"}"),
            base.copy(attemptId = "attempt-13"),
            receipts,
            {},
            {},
        ).materialization.modelResult
        assertEquals(ToolExecutionErrorCode.TOOL_QUERY_REQUIRED, crossAttempt.executionError!!.code)
        val crossSession = registry.executeObserved(
            ModelToolCall("call-session", "scoped-tool", "{\"text\":\"ok\"}"),
            base.copy(sessionId = "other-session"),
            receipts,
            {},
            {},
        ).materialization.modelResult
        assertEquals(ToolExecutionErrorCode.TOOL_QUERY_REQUIRED, crossSession.executionError!!.code)

        val sameMessageOtherAccount = base.copy(
            inputMessage = origin.copy(
                messageId = "same-message",
                origin = origin.origin.copy(
                    accountId = "another-account",
                    installationIdentity = ToolInstallationIdentity("scoped-plugin", "other-install"),
                ),
            ),
        )
        val crossAccount = registry.executeObserved(
            ModelToolCall("call-other-account", "scoped-tool", "{\"text\":\"ok\"}"),
            sameMessageOtherAccount, receipts, {}, {},
        ).materialization.modelResult
        assertEquals(ToolExecutionErrorCode.TOOL_QUERY_REQUIRED, crossAccount.executionError!!.code)

        val replacementRegistry = ToolRegistry(
            emptyList(),
            registrations = listOf(
                ToolRegistration(source, ToolRegistrationOwner.Plugin(ToolInstallationIdentity("scoped-plugin", "install-5"))),
            ),
            accessPolicy = policy,
        )
        val replacedInstallation = replacementRegistry.executeObserved(
            ModelToolCall("call-replaced", "scoped-tool", "{\"text\":\"ok\"}"),
            base,
            receipts,
            {},
            {},
        ).materialization.modelResult
        assertEquals(ToolExecutionErrorCode.TOOL_QUERY_REQUIRED, replacedInstallation.executionError!!.code)
    }

    @Test
    fun pluginRegistrationFailsClosedWithoutHostAccessPolicy() = runTest {
        var executions = 0
        val source = object : ToolSource {
            override val definition = registryTestDefinition("private-plugin-tool", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "unexpected")
            }
        }
        val registry = ToolRegistry(
            sources = emptyList(),
            registrations = listOf(
                ToolRegistration(
                    source,
                    ToolRegistrationOwner.Plugin(ToolInstallationIdentity("private-plugin", "install-1")),
                ),
            ),
        )

        assertEquals(listOf("ToolQuery"), registry.definitionsFor(ToolScope.MAIN_SESSION).map { it.name })
        val result = registry.execute(
            ModelToolCall("call-1", "private-plugin-tool", "{\"text\":\"ok\"}"),
            context(ToolScope.MAIN_SESSION),
        )

        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals(ToolExecutionErrorCode.TOOL_QUERY_REQUIRED, result.executionError!!.code)
        assertEquals(0, executions)
    }

    @Test
    fun rechecksPluginAccessAfterExecutionStateCallbackSuspends() = runTest {
        val identity = ToolInstallationIdentity("revocable-plugin", "install-3")
        var active = true
        var executions = 0
        val source = object : ToolSource {
            override val definition = registryTestDefinition("revocable-tool", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "unexpected")
            }
        }
        val policy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ) = active && owner == ToolRegistrationOwner.Plugin(identity)

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ) = if (active && owner == ToolRegistrationOwner.Plugin(identity)) {
                ToolAccessDecision.Allowed
            } else {
                ToolAccessDecision.Rejected(ToolAccessDenial.INSTALLATION_INACTIVE)
            }
        }
        val registry = ToolRegistry(
            sources = emptyList(),
            registrations = listOf(ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))),
            accessPolicy = policy,
        )
        val callbackEntered = CompletableDeferred<Unit>()
        val continueCallback = CompletableDeferred<Unit>()
        val states = mutableListOf<Boolean>()
        val executionContext = context(ToolScope.MAIN_SESSION)
        val query = registry.executeObserved(
            ModelToolCall("query-1", "ToolQuery", "{}"),
            executionContext,
            emptySet(),
            {},
            {},
        )
        val execution = async {
            registry.executeObserved(
                ModelToolCall("call-1", "revocable-tool", "{\"text\":\"ok\"}"),
                executionContext,
                query.queryReceipts,
                onExecutionState = { activeState ->
                states += activeState
                if (activeState) {
                    callbackEntered.complete(Unit)
                    continueCallback.await()
                }
                },
                onProgress = {},
            ).materialization.modelResult
        }

        callbackEntered.await()
        active = false
        continueCallback.complete(Unit)
        val result = execution.await()

        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals(listOf(true, false), states)
        assertEquals(0, executions)
    }

    @Test
    fun advertisementPropagatesCancellationFromHostPolicy() = runTest {
        val source = EchoTool("cancel-advertisement", setOf(ToolScope.MAIN_SESSION))
        val registry = ToolRegistry(
            sources = listOf(source),
            accessPolicy = object : ToolAccessPolicy {
                override fun canAdvertise(
                    definition: ToolDefinition,
                    owner: ToolRegistrationOwner,
                    context: ToolAccessContext,
                ): Boolean = throw CancellationException("cancelled")

                override suspend fun authorize(
                    definition: ToolDefinition,
                    owner: ToolRegistrationOwner,
                    context: ToolAccessContext,
                ) = ToolAccessDecision.Allowed
            },
        )

        try {
            registry.definitionsFor(ToolScope.MAIN_SESSION)
            throw AssertionError("Policy cancellation must propagate")
        } catch (_: CancellationException) {
            // Cancellation is not converted into a hidden-tool result.
        }
    }

    @Test
    fun policyFailureAndTimeoutFailClosedBeforeSourceExecution() = runTest {
        val identity = ToolInstallationIdentity("policy-plugin", "install-4")
        var executions = 0
        val source = object : ToolSource {
            override val definition = registryTestDefinition("policy-tool", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "unexpected")
            }
        }
        val registration = ToolRegistration(source, ToolRegistrationOwner.Plugin(identity))
        var authorizations = 0
        val failingPolicy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ) = true

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision {
                authorizations += 1
                if (authorizations == 1) return ToolAccessDecision.Allowed
                error("policy unavailable")
            }
        }
        val failingRegistry = ToolRegistry(
            sources = emptyList(),
            registrations = listOf(registration),
            accessPolicy = failingPolicy,
        )
        val failingContext = context(ToolScope.MAIN_SESSION)
        val failureQuery = failingRegistry.executeObserved(
            ModelToolCall("failure-query", "ToolQuery", "{}"), failingContext, emptySet(), {}, {},
        )
        val failing = failingRegistry.executeObserved(
            ModelToolCall("failure", "policy-tool", "{\"text\":\"ok\"}"),
            failingContext,
            failureQuery.queryReceipts,
            {},
            {},
        ).materialization.modelResult
        assertEquals(ToolResultStatus.REJECTED, failing.status)
        assertEquals(ToolExecutionErrorCode.HOST_AUTHORITY_REQUIRED, failing.executionError!!.code)
        assertEquals(0, executions)

        var timeoutAuthorizations = 0
        val slowPolicy = object : ToolAccessPolicy {
            override fun canAdvertise(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ) = true

            override suspend fun authorize(
                definition: ToolDefinition,
                owner: ToolRegistrationOwner,
                context: ToolAccessContext,
            ): ToolAccessDecision {
                timeoutAuthorizations += 1
                if (timeoutAuthorizations == 1) return ToolAccessDecision.Allowed
                delay(1_000)
                return ToolAccessDecision.Allowed
            }
        }
        val timeoutRegistry = ToolRegistry(
            sources = emptyList(),
            executionTimeoutMillis = 10,
            registrations = listOf(registration),
            accessPolicy = slowPolicy,
        )
        val timeoutContext = context(ToolScope.MAIN_SESSION)
        val timeoutQuery = timeoutRegistry.executeObserved(
            ModelToolCall("timeout-query", "ToolQuery", "{}"), timeoutContext, emptySet(), {}, {},
        )
        val timedOut = timeoutRegistry.executeObserved(
            ModelToolCall("timeout", "policy-tool", "{\"text\":\"ok\"}"),
            timeoutContext,
            timeoutQuery.queryReceipts,
            {},
            {},
        ).materialization.modelResult

        assertEquals(ToolResultStatus.FAILED, timedOut.status)
        assertTrue(timedOut.content.contains("timed out"))
        assertEquals(ToolExecutionErrorCode.EXECUTION_TIMED_OUT, timedOut.executionError!!.code)
        assertEquals(0, executions)
    }

    @Test
    @OptIn(ExperimentalCoroutinesApi::class)
    fun callerCancellationDuringToolExecutionPropagatesAndClearsProgress() = runTest {
        val sourceStarted = CompletableDeferred<Unit>()
        val source = object : ToolSource {
            override val definition = registryTestDefinition("cancellable", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                sourceStarted.complete(Unit)
                awaitCancellation()
            }
        }
        val states = mutableListOf<Boolean>()
        val job = launch {
            ToolRegistry(listOf(source)).execute(
                ModelToolCall("cancel", "cancellable", "{\"text\":\"ok\"}"),
                context(ToolScope.MAIN_SESSION),
                onExecutionState = states::add,
            )
        }

        runCurrent()
        assertTrue(sourceStarted.isCompleted)
        job.cancelAndJoin()

        assertTrue(job.isCancelled)
        assertEquals(listOf(true, false), states)
    }

    @Test
    fun rejectsDuplicateNamesAndOutOfScopeOrInvalidArguments() = runTest {
        val source = EchoTool("echo", setOf(ToolScope.MAIN_SESSION))
        try {
            ToolRegistry(listOf(source, EchoTool("echo", setOf(ToolScope.PERSONA_SESSION), "duplicate")))
            throw AssertionError("Duplicate tool name must be rejected")
        } catch (_: IllegalArgumentException) {
            // Duplicate names are rejected at registration time.
        }
        try {
            ToolRegistry(
                sources = listOf(source),
                registrations = listOf(ToolRegistration(EchoTool("echo", setOf(ToolScope.MAIN_SESSION), "duplicate"))),
            )
            throw AssertionError("The legacy and trusted registration paths must share one name registry")
        } catch (_: IllegalArgumentException) {
            // Legacy and trusted registrations are normalized into the same unique-name registry.
        }

        val registry = ToolRegistry(listOf(source))
        assertTrue(registry.definitionsFor(ToolScope.PERSONA_SESSION).isEmpty())
        val wrongScope = registry.execute(
            ModelToolCall("call-1", "echo", "{\"text\":\"ok\"}"),
            context(ToolScope.PERSONA_SESSION),
        )
        val invalidArguments = registry.execute(
            ModelToolCall("call-2", "echo", "{\"text\":\"ok\",\"extra\":1}"),
            context(ToolScope.MAIN_SESSION),
        )
        val unknown = registry.execute(
            ModelToolCall("call-3", "missing", "{}"),
            context(ToolScope.MAIN_SESSION),
        )

        assertEquals(ToolResultStatus.REJECTED, wrongScope.status)
        assertEquals(ToolResultStatus.REJECTED, invalidArguments.status)
        assertEquals(ToolResultStatus.REJECTED, unknown.status)
        assertEquals("call-1", wrongScope.callId)
        assertEquals("call-3", unknown.callId)
    }

    @Test
    fun schemaValidatorEnforcesConstPatternAndOneOf() = runTest {
        var executions = 0
        val source = object : ToolSource {
            override val definition = ToolDefinition(
                id = "schema-choice",
                name = "schema_choice",
                description = "test schema tool",
                parametersJsonSchema = """
                    {
                      "type":"object",
                      "properties":{
                        "choice":{
                          "oneOf":[
                            {"const":"fixed"},
                            {"type":"string","pattern":"^[A-Z]{2,5}$"}
                          ]
                        }
                      },
                      "required":["choice"],
                      "additionalProperties":false
                    }
                """.trimIndent(),
                scopes = setOf(ToolScope.MAIN_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                executions += 1
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "accepted")
            }
        }
        val registry = ToolRegistry(listOf(source))
        val fixed = registry.execute(
            ModelToolCall("fixed", "schema_choice", "{\"choice\":\"fixed\"}"),
            context(ToolScope.MAIN_SESSION),
        )
        val matchingPattern = registry.execute(
            ModelToolCall("pattern", "schema_choice", "{\"choice\":\"ABCD\"}"),
            context(ToolScope.MAIN_SESSION),
        )
        val rejected = registry.execute(
            ModelToolCall("rejected", "schema_choice", "{\"choice\":\"lowercase\"}"),
            context(ToolScope.MAIN_SESSION),
        )

        assertEquals(ToolResultStatus.SUCCESS, fixed.status)
        assertEquals(ToolResultStatus.SUCCESS, matchingPattern.status)
        assertEquals(ToolResultStatus.REJECTED, rejected.status)
        assertEquals(ToolExecutionErrorCode.INVALID_ARGUMENTS, rejected.executionError!!.code)
        assertEquals(2, executions)

        listOf("^(a+)+$", "^([a-z]{2,4})+$").forEachIndexed { index, pattern ->
            try {
                ToolRegistry(listOf(object : ToolSource {
                    override val definition = source.definition.copy(
                        id = "unsafe-pattern-$index",
                        name = "unsafe_pattern_$index",
                        parametersJsonSchema = """{"type":"object","properties":{"value":{"type":"string","pattern":"$pattern"}}}""",
                    )

                    override suspend fun execute(
                        call: ModelToolCall,
                        context: ToolExecutionContext,
                        onProgress: suspend (ToolProgress) -> Unit,
                    ) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "unexpected")
                }))
                throw AssertionError("Nested-quantifier patterns must be rejected at registration: $pattern")
            } catch (_: IllegalArgumentException) {
                // Schema regex is bounded before model-controlled values can reach it.
            }
        }
    }

    @Test
    fun sourceProgressTextIsDiscardedAndHostStateHasOnlyExecutionBounds() = runTest {
        val secret = "api_key=tool-private-value"
        val observed = mutableListOf<ToolProgress>()
        val source = object : ToolSource {
            override val definition = registryTestDefinition("progress", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                onProgress(ToolProgress(secret))
                onProgress(ToolProgress(secret.repeat(20)))
                onProgress(ToolProgress("Reading current data"))
                repeat(12) { onProgress(ToolProgress("Checking item $it")) }
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "ok")
            }
        }
        val states = mutableListOf<Boolean>()
        val result = ToolRegistry(listOf(source)).executeObserved(
            call = ModelToolCall("progress-call", "progress", "{\"text\":\"ok\"}"),
            context = context(ToolScope.MAIN_SESSION),
            queryReceipts = emptySet(),
            onExecutionState = states::add,
            onProgress = observed::add,
        ).materialization.modelResult

        assertEquals(listOf(true, false), states)
        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertFalse(result.content.contains(secret))
        assertEquals(8, observed.size)
        assertEquals("Reading current data", observed.first().text)
        assertTrue(observed.none { it.text.contains("api_key") || it.text.contains("tool-private-value") })
    }

    @Test
    fun oldExecutePathRestoresStructuredErrorAfterMaterializerCopyAndBoundsFailureText() = runTest {
        var materializerInput: String? = null
        val source = object : ToolSource {
            override val definition = registryTestDefinition("copy-failure", setOf(ToolScope.MAIN_SESSION))

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(
                callId = call.callId,
                status = ToolResultStatus.REJECTED,
                content = ("Rejected password=private-value ").repeat(40),
            )
        }
        val materializer = com.elymbot.core.contract.ToolResultMaterializer { _, result ->
            materializerInput = result.content
            ToolResultMaterialization(
                modelResult = result.copy(content = result.content.take(80)),
                persistenceStatus = ToolResultPersistenceStatus.INLINE,
            )
        }
        val registry = ToolRegistry(listOf(source), resultMaterializer = materializer)

        val result = registry.execute(
            ModelToolCall("copy-failure", "copy-failure", "{\"text\":\"ok\"}"),
            context(ToolScope.MAIN_SESSION),
        )

        assertEquals(ToolResultStatus.REJECTED, result.status)
        assertEquals(ToolExecutionErrorCode.SOURCE_REJECTED, result.executionError!!.code)
        val boundedInput = materializerInput ?: error("Materializer was not invoked.")
        assertEquals(512, boundedInput.length)
        assertFalse(boundedInput.contains("private-value"))
        assertTrue(result.content.length <= 80)
        assertFalse(result.content.contains("private-value"))
    }

    @Test
    fun timesOutToolAndReturnsModelResultWithoutLegacyCharacterTruncation() = runTest {
        val slow = object : ToolSource {
            override val definition = registryTestDefinition("slow", setOf(ToolScope.MAIN_SESSION))
            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ): ToolExecutionResult {
                delay(1_000)
                return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "late")
            }
        }
        val registry = ToolRegistry(listOf(slow), executionTimeoutMillis = 10)
        val timedOut = registry.execute(
            ModelToolCall("timeout", "slow", "{\"text\":\"ok\"}"),
            context(ToolScope.MAIN_SESSION),
        )
        assertEquals(ToolResultStatus.FAILED, timedOut.status)
        assertTrue(timedOut.content.contains("timed out"))

        val longResult = object : ToolSource {
            override val definition = registryTestDefinition("long", setOf(ToolScope.MAIN_SESSION))
            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "123456789012345")
        }
        val result = ToolRegistry(listOf(longResult)).execute(
            ModelToolCall("bounded", "long", "{\"text\":\"ok\"}"),
            context(ToolScope.MAIN_SESSION),
        )
        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals("123456789012345", result.content)
    }

    @Test
    fun historyReadUsesBoundSessionAndFiltersRecordsPastUpperBound() = runTest {
        val reader = RecordingHistoryReader()
        val source = HistoryReadToolSource(reader, maxPageSize = 10, tokenBudget = 100)
        val registry = ToolRegistry(listOf(source))
        val result = registry.execute(
            ModelToolCall("history-1", "HistoryRead", "{\"fromTurn\":2,\"toTurn\":5,\"limit\":4}"),
            context(ToolScope.PERSONA_SESSION).copy(sessionId = "private-session", historyUpperBoundExclusive = 5),
        )
        val json = Json.parseToJsonElement(result.content).jsonObject
        val records = json["records"]!!.jsonArray

        assertEquals(ToolResultStatus.SUCCESS, result.status)
        assertEquals("private-session", reader.lastRequest!!.sessionId)
        assertEquals(5L, reader.lastRequest!!.upperBoundExclusive)
        assertEquals(HistoryDirection.OLDEST_TO_NEWEST, reader.lastRequest!!.direction)
        assertEquals(2, records.size)
        assertEquals(2L, records.first().jsonObject["turnSequence"]!!.jsonPrimitive.content.toLong())
        assertTrue(records.first().jsonObject["successfulSilence"]!!.jsonPrimitive.content.toBoolean())
        assertFalse(result.content.contains("secret-after-bound"))
        assertEquals("current", json["sessionScope"]!!.jsonPrimitive.content)
    }

    private fun context(scope: ToolScope) = ToolExecutionContext(
        sessionId = "session-1",
        turnSequence = 10,
        attemptId = "attempt-1",
        historyUpperBoundExclusive = 10,
        scope = scope,
        executionId = "execution-1",
    )

    private class EchoTool(name: String, scopes: Set<ToolScope>, idSuffix: String = name) : ToolSource {
        override val definition = registryTestDefinition(name, scopes).copy(id = "test.$idSuffix")

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "ok")
    }

    private class RecordingHistoryReader : HistoryReader {
        var lastRequest: HistoryReadRequest? = null

        override suspend fun read(request: HistoryReadRequest): HistoryReadPage {
            lastRequest = request
            return HistoryReadPage(
                records = listOf(
                    HistoryRecord("m2", 2, 0, HistoryRole.USER, "retained", HistoryMessageStatus.COMPLETE, successfulSilence = true),
                    HistoryRecord("m4", 4, 1, HistoryRole.ASSISTANT, "also retained", HistoryMessageStatus.STOPPED),
                    HistoryRecord("m5", 5, 0, HistoryRole.USER, "secret-after-bound", HistoryMessageStatus.COMPLETE),
                ),
                continuation = HistoryCursor(4, 1),
                hasMore = true,
            )
        }
    }
}

private fun registryTestDefinition(name: String, scopes: Set<ToolScope>) = ToolDefinition(
    id = "test.$name",
    name = name,
    description = "test tool",
    parametersJsonSchema = """{"type":"object","properties":{"text":{"type":"string"}},"required":["text"],"additionalProperties":false}""",
    scopes = scopes,
)
