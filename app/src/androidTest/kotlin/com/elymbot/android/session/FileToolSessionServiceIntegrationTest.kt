package com.elymbot.android.session

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.elymbot.android.data.AppMainWorkspaceAccess
import com.elymbot.android.data.AppReadOnlyTextFileRootResolver
import com.elymbot.android.data.ElymBotDataRepository
import com.elymbot.android.data.ElymBotDatabase
import com.elymbot.android.data.JsonlSessionHistoryStore
import com.elymbot.android.data.ModelAssignmentEntity
import com.elymbot.android.data.ModelServiceEntity
import com.elymbot.android.data.PersonaEntity
import com.elymbot.android.data.PlatformInboundInboxEntity
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.PlatformTurnRouteEntity
import com.elymbot.android.data.RoomModelServiceConnectionProvider
import com.elymbot.android.data.ToolResultFileStore
import com.elymbot.android.data.TurnEntity
import com.elymbot.android.data.readOnlyTextFileToolRegistrations
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.command.DefaultSlashCommandParser
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequestException
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReadOnlyToolSource
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList

@RunWith(AndroidJUnit4::class)
class FileToolSessionServiceIntegrationTest {
    @Test
    fun workspaceRechecksRealRoomBindingsAndOriginalTurn() = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testRoot = File(context.cacheDir, "workspace-access-${UUID.randomUUID()}")
        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        try {
            database.personaDao().insert(
                PersonaEntity(
                    id = "test-persona", name = "Test", description = "", tagsValue = "",
                    prompt = "", favorite = false, coverPath = null, atlasTile = 0,
                    coverX = 0.5f, coverY = 0.5f, avatarX = 0.5f, avatarY = 0.5f, sortOrder = 0,
                ),
            )
            val repository = ElymBotDataRepository(
                context, database, historyStore = JsonlSessionHistoryStore(File(testRoot, "history")),
            )
            repository.initialize()
            val main = requireNotNull(database.conversationDao().getMain())
            val turn = TurnEntity(
                sessionId = main.id, sequence = 1, executionId = "execution", attemptId = "attempt",
                status = "RUNNING", startedAt = 1, finishedAt = null, personaId = main.personaId,
                personaName = "Test", personaPrompt = "", primaryServiceId = null, primaryModelId = null,
                visionServiceId = null, visionModelId = null, failureKind = null, retryable = false,
            )
            database.turnDao().insert(turn)
            var activeAccount = "account"
            var allowedActor = "owner"
            val access = AppMainWorkspaceAccess(database) { context ->
                val message = context.inputMessage ?: return@AppMainWorkspaceAccess false
                val route = message.origin
                val routes = database.platformRouteDao()
                val owner = routes.getOwnerBinding("qq", "install", "account")
                val inbound = routes.getTriggeredInboundForTurn("main", 1)
                route.installationIdentity == ToolInstallationIdentity("qq", "install") &&
                    route.accountId == activeAccount && route.actorId == allowedActor &&
                    owner?.ownerBound == true && owner.installationInstanceId == "install" &&
                    inbound != null && inbound.messageId == message.messageId && inbound.status == "RUNNING"
            }
            val appRoute = MessageRoute("app", "main", actorId = "local-user")
            val qqRoute = MessageRoute("qq", "private:owner", "account", "owner", ToolInstallationIdentity("qq", "install"))
            fun execution(route: MessageRoute, originalRoute: MessageRoute, originalId: String): ToolExecutionContext {
                val raw = ToolExecutionContext(
                    sessionId = "main", turnSequence = 1, attemptId = "attempt",
                    historyUpperBoundExclusive = 2, scope = ToolScope.MAIN_SESSION, executionId = "execution",
                    inputMessage = AgentMessage(messageId = if (route.channelId == "app") "local-message" else "external-message", origin = route, segments = emptyList()),
                )
                // Test-only bridge to Core's host stamping method. Production stamps inside ReActAgentRuntime.
                val stamp = ToolExecutionContext::class.java.declaredMethods.single {
                    it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                        it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
                }
                return stamp.invoke(raw, AgentTurnInitiator(originalRoute, originalId), false) as ToolExecutionContext
            }
            assertTrue(access.allows(execution(appRoute, appRoute, "local-message")))
            val scheduled = MessageRoute("scheduled", "run", actorId = "scheduler")
            assertFalse(access.allows(execution(appRoute, scheduled, "local-message")))
            assertFalse(access.allows(execution(scheduled, scheduled, "local-message")))
            val qq = execution(qqRoute, qqRoute, "external-message")
            val routes = database.platformRouteDao()
            val owner = PlatformOwnerBindingEntity(
                "qq", "install", "qq", "account", "private:owner", "owner",
                updatedAtEpochMillis = 1,
            )
            routes.upsertOwnerBinding(owner)
            routes.insertTurnRoute(
                PlatformTurnRouteEntity(
                    "main", 1, "qq", "install", "qq", "account", "private:owner", "owner",
                    "qq", "private:owner", "account", "owner", null,
                ),
            )
            routes.insertInbound(
                PlatformInboundInboxEntity(
                    id = "inbox", pluginId = "qq", installationInstanceId = "install",
                    channelId = "qq", accountId = "account", conversationId = "private:owner",
                    actorId = "owner", messageId = "external-message", sessionId = "main",
                    processing = "TRIGGER_AGENT", historyVisibility = "PRIVATE", policyRevision = 1,
                    status = "RUNNING", text = "", targetChannelId = null, targetConversationId = null,
                    targetAccountId = null, targetActorId = null, referenceMessageId = null,
                    turnSequence = 1, receivedAtEpochMillis = 1, updatedAtEpochMillis = 1,
                ),
            )
            assertTrue(access.allows(qq))
            assertFalse(access.allows(execution(qqRoute.copy(actorId = "other"), qqRoute, "external-message")))
            assertFalse(access.allows(execution(qqRoute, qqRoute, "other-message")))
            activeAccount = "another-account"
            assertFalse(access.allows(qq))
            activeAccount = "account"
            allowedActor = "other"
            assertFalse(access.allows(qq))
            allowedActor = "owner"
            routes.upsertOwnerBinding(owner.copy(ownerBound = false))
            assertFalse(access.allows(qq))
            routes.upsertOwnerBinding(owner.copy(installationInstanceId = "replacement"))
            assertFalse(access.allows(qq))
            routes.upsertOwnerBinding(owner)
            database.turnDao().update(turn.copy(status = "COMPLETED"))
            assertFalse(access.allows(qq))
            assertFalse(access.allows(execution(appRoute, appRoute, "local-message")))
            database.conversationDao().insert(main.copy(id = "dedicated", kind = "DEDICATED", mainKey = null))
            assertFalse(access.allows(qq.copy(sessionId = "dedicated", scope = ToolScope.PERSONA_SESSION)))
        } finally {
            database.close()
            testRoot.deleteRecursively()
        }
    }

    @Test
    fun mainSessionReadsWorkspaceAndReadsOversizedToolResultByReference() = runFileToolTurn(retryFirst = false)

    @Test
    fun appMainRetryRetainsWorkspaceAccess() = runFileToolTurn(retryFirst = true)

    private fun runFileToolTurn(retryFirst: Boolean) = kotlinx.coroutines.runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val testRoot = File(context.cacheDir, "session-file-tools-${UUID.randomUUID()}")
        val workspace = File(testRoot, "workspace")
        check(workspace.mkdirs())
        val marker = "A2_WORKSPACE_${UUID.randomUUID()}"
        File(workspace, "marker.txt").writeText("$marker\n")
        val largeResult = "A2_LARGE_RESULT_$marker\n" + "x".repeat(12_000) + "\nA2_LARGE_END"

        val database = Room.inMemoryDatabaseBuilder(context, ElymBotDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        val historyDirectory = File(testRoot, "history")
        val historyStore = JsonlSessionHistoryStore(historyDirectory)
        val repository = ElymBotDataRepository(context, database, historyStore = historyStore)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var service: ElymBotSessionService? = null

        try {
            val personaId = "file-tools-persona-${UUID.randomUUID()}"
            val serviceId = "file-tools-service-${UUID.randomUUID()}"
            database.personaDao().insert(
                PersonaEntity(
                    id = personaId,
                    name = "File tools test persona",
                    description = "",
                    tagsValue = "",
                    prompt = "Read the supplied synthetic test inputs.",
                    favorite = false,
                    coverPath = null,
                    atlasTile = 0,
                    coverX = 0.5f,
                    coverY = 0.5f,
                    avatarX = 0.5f,
                    avatarY = 0.5f,
                    sortOrder = 0,
                ),
            )
            repository.initialize()
            database.modelConfigurationDao().upsertService(
                ModelServiceEntity(
                    id = serviceId,
                    provider = "test",
                    name = "File tools integration fixture",
                    baseUrl = "https://file-tools.invalid/v1",
                    modelId = "file-tools-model",
                    catalogValue = "[]",
                ),
            )
            database.modelConfigurationDao().upsertAssignment(
                ModelAssignmentEntity("Text", serviceId, "file-tools-model"),
            )

            val gateway = ScriptedFileToolsModelGateway(marker, largeResult)
            val modelGateway = if (retryFirst) {
                object : ModelGateway by gateway {
                    private var failed = false
                    override suspend fun complete(request: ModelRequest): ModelResponse {
                        if (!failed) {
                            failed = true
                            throw ModelRequestException.Network("Synthetic first-attempt failure")
                        }
                        return gateway.complete(request)
                    }
                }
            } else {
                gateway
            }
            val sessionExists: suspend (String) -> Boolean = { sessionId ->
                database.conversationDao().get(sessionId) != null
            }
            val resultStore = ToolResultFileStore(testRoot, sessionExists)
            val workspaceAccess = AppMainWorkspaceAccess(database) { false }
            val resolver = AppReadOnlyTextFileRootResolver(
                filesDirectory = testRoot,
                sessionExists = sessionExists,
                isWorkspaceAuthorized = workspaceAccess::allows,
            )
            val fileTools = readOnlyTextFileToolRegistrations(resolver)
            val largeResultTool = SyntheticLargeResultTool(largeResult, workspaceAccess)
            val contextCompiler = ContextCompiler(historyStore, historyStore, modelGateway)
            val runtime = ReActAgentRuntime(
                modelGateway = modelGateway,
                contextCompiler = contextCompiler,
                historyReader = historyStore,
            )
            val configuredService = ElymBotSessionService(
                context = context,
                repository = repository,
                historyStore = historyStore,
                connectionProvider = RoomModelServiceConnectionProvider(repository),
                modelGateway = modelGateway,
                agentRuntime = runtime,
                commandParser = DefaultSlashCommandParser(),
                toolRegistrations = { fileTools + ToolRegistration(largeResultTool) },
                toolResultFileStore = resultStore,
                scope = scope,
                contextCompiler = contextCompiler,
            )
            service = configuredService

            val turnSequence = requireNotNull(database.conversationDao().getMain()).nextTurnSequence
            withTimeout(15_000) {
                configuredService.send("main", "Read the workspace marker and inspect the long result", null)
            }
            if (retryFirst) {
                val failed = withTimeout(15_000) {
                    database.turnDao().observeForSession("main").first { turns ->
                        turns.any { it.sequence == turnSequence && it.status != "RUNNING" }
                    }.first { it.sequence == turnSequence }
                }
                assertTrue("The first attempt must be retryable.", failed.retryable)
                withTimeout(15_000) { configuredService.retry("main") }
            }
            val terminalTurn = withTimeout(15_000) {
                database.turnDao().observeForSession("main").first { turns ->
                    turns.any { it.sequence == turnSequence && it.status != "RUNNING" }
                }.first { it.sequence == turnSequence }
            }

            assertEquals("Gateway failure: ${gateway.scriptFailure}", "COMPLETED", terminalTurn.status)
            assertEquals("Gateway failure: ${gateway.scriptFailure}", 4, gateway.requests.size)
            assertTrue(gateway.firstRequestToolNames.containsAll(setOf("ReadFile", "ToolResultRead", "SyntheticLargeResult")))
            assertTrue(requireNotNull(gateway.workspaceReadResult).contains(marker))
            assertNotNull(gateway.externalizedResultReference)
            assertTrue(
                requireNotNull(gateway.externalizedResultSizeBytes) >
                    ScriptedFileToolsModelGateway.INLINE_LIMIT_BYTES,
            )
            assertEquals(largeResult.take(ScriptedFileToolsModelGateway.READ_PAGE_BYTES), gateway.readPageContent)

            val transcript = withTimeout(5_000) {
                configuredService.conversation("main").first { conversation ->
                    conversation.messages.any { it.text == ScriptedFileToolsModelGateway.FINAL_REPLY }
                }
            }
            assertTrue(transcript.messages.any { it.text == ScriptedFileToolsModelGateway.FINAL_REPLY })
        } finally {
            service?.let { runCatching { it.stop("main") } }
            scope.cancel()
            database.close()
            testRoot.deleteRecursively()
        }
    }

    private class SyntheticLargeResultTool(
        private val result: String,
        private val workspaceAccess: AppMainWorkspaceAccess,
    ) : ReadOnlyToolSource {
        override val definition = ToolDefinition(
            id = "test.synthetic_large_result",
            name = "SyntheticLargeResult",
            description = "Returns the deterministic oversized result used by this test.",
            parametersJsonSchema = """{"type":"object","properties":{},"additionalProperties":false}""",
            scopes = setOf(ToolScope.MAIN_SESSION),
        )

        override fun isReadOnly(call: ModelToolCall): Boolean = true

        override suspend fun execute(
            call: ModelToolCall,
            context: ToolExecutionContext,
            onProgress: suspend (ToolProgress) -> Unit,
        ): ToolExecutionResult {
            check(workspaceAccess.allows(context)) { "The original App turn must retain workspace access." }
            check(!workspaceAccess.allows(context.copy())) { "A copied context must not retain host authority." }
            check(!workspaceAccess.allows(context.copy(scope = ToolScope.PERSONA_SESSION)))
            return ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, result)
        }
    }

    private class ScriptedFileToolsModelGateway(
        private val workspaceMarker: String,
        private val largeResult: String,
    ) : ModelGateway {
        val requests = CopyOnWriteArrayList<ModelRequest>()

        @Volatile
        var scriptFailure: String? = null
            private set

        @Volatile
        var firstRequestToolNames: Set<String> = emptySet()
            private set

        @Volatile
        var workspaceReadResult: String? = null
            private set

        @Volatile
        var externalizedResultReference: String? = null
            private set

        @Volatile
        var externalizedResultSizeBytes: Long? = null
            private set

        @Volatile
        var readPageContent: String? = null
            private set

        override suspend fun listModels(serviceId: String): List<String> = listOf(MODEL_ID)

        override suspend fun probe(model: ModelReference): ModelCapabilityReport = ModelCapabilityReport(
            model = model,
            availability = CapabilityStatus.SUPPORTED,
            vision = CapabilityStatus.UNSUPPORTED,
            structuredToolCalls = CapabilityStatus.SUPPORTED,
        )

        override suspend fun complete(request: ModelRequest): ModelResponse {
            requests += request
            return try {
                when (requests.size) {
                    1 -> {
                        firstRequestToolNames = request.tools.mapTo(mutableSetOf()) { it.name }
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall(
                                    "read-workspace-call",
                                    "ReadFile",
                                    """{"root":"workspace","path":"marker.txt"}""",
                                ),
                                ModelToolCall("large-result-call", "SyntheticLargeResult", "{}"),
                            ),
                        )
                    }

                    2 -> {
                        workspaceReadResult = toolResult(request, "read-workspace-call")
                        requireScript(workspaceReadResult?.contains(workspaceMarker) == true) {
                            "The formal session turn did not read the authorized main workspace file."
                        }
                        val externalized = Json.parseToJsonElement(
                            requireToolResult(request, "large-result-call"),
                        ).jsonObject
                        val ref = externalized["result_ref"]?.jsonPrimitive?.content
                            ?: scriptError("The oversized tool result had no reference.")
                        externalizedResultReference = ref
                        externalizedResultSizeBytes = externalized["size_bytes"]?.jsonPrimitive?.longOrNull
                        requireScript(requireNotNull(externalizedResultSizeBytes) > INLINE_LIMIT_BYTES) {
                            "The synthetic result was not externalized above the inline threshold."
                        }
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall(
                                    "read-large-page-call",
                                    "ToolResultRead",
                                    """{"ref":"$ref","offset":0,"limit":$READ_PAGE_BYTES}""",
                                ),
                            ),
                        )
                    }

                    3 -> {
                        val page = Json.parseToJsonElement(
                            requireToolResult(request, "read-large-page-call"),
                        ).jsonObject
                        requireScript(page["ref"]?.jsonPrimitive?.content == externalizedResultReference) {
                            "ToolResultRead returned a different result reference."
                        }
                        requireScript(page["total_bytes"]?.jsonPrimitive?.longOrNull == largeResult.length.toLong()) {
                            "ToolResultRead returned an unexpected total byte count."
                        }
                        readPageContent = page["content"]?.jsonPrimitive?.content
                        requireScript(readPageContent == largeResult.take(READ_PAGE_BYTES)) {
                            "ToolResultRead did not return the expected first page."
                        }
                        ModelResponse(
                            text = "",
                            finishReason = ModelFinishReason.TOOL_CALLS,
                            toolCalls = listOf(
                                ModelToolCall(
                                    "reply-call",
                                    "reply",
                                    """{"messages":[{"text":"$FINAL_REPLY"}]}""",
                                ),
                            ),
                        )
                    }

                    4 -> {
                        requireScript(!requireToolResult(request, "reply-call").isNullOrBlank()) {
                            "The reply call was not closed with a tool result."
                        }
                        ModelResponse("", ModelFinishReason.STOP)
                    }

                    else -> scriptError("Unexpected model request ${requests.size}.")
                }
            } catch (failure: Exception) {
                if (scriptFailure == null) scriptFailure = failure.message ?: failure::class.simpleName
                throw failure
            }
        }

        private fun requireToolResult(request: ModelRequest, callId: String): String =
            toolResult(request, callId) ?: scriptError("Missing tool result for $callId.")

        private fun toolResult(request: ModelRequest, callId: String): String? = request.messages
            .lastOrNull { it.role == ModelRole.TOOL && it.toolCallId == callId }
            ?.content
            ?.filterIsInstance<ModelContentPart.Text>()
            ?.singleOrNull()
            ?.value

        private inline fun requireScript(condition: Boolean, message: () -> String) {
            if (!condition) scriptError(message())
        }

        private fun scriptError(message: String): Nothing = throw IllegalStateException(message)

        companion object {
            const val MODEL_ID = "file-tools-model"
            const val READ_PAGE_BYTES = 2_048
            const val INLINE_LIMIT_BYTES = 8_192L
            const val FINAL_REPLY = "The workspace marker and oversized result page were read."
        }
    }
}
