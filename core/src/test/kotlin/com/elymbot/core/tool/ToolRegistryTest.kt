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
            messageId = "origin-1",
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
        ), receipts).any { it.name == source.definition.name })
        assertFalse(registry.definitionsFor(ToolAccessContext(
            scope = base.scope,
            sessionId = "other-session",
            executionId = base.executionId,
            attemptId = base.attemptId,
            turnSequence = base.turnSequence,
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
