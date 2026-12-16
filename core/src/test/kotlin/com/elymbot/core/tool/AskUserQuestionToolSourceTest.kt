package com.elymbot.core.tool

import com.elymbot.core.contract.AgentExecutionKey
import com.elymbot.core.contract.AskUserSubmissionMetadata
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.ReplyMessage
import com.elymbot.core.contract.ReplyRejectionCode
import com.elymbot.core.contract.ReplySubmission
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolExecutionErrorCode
import com.elymbot.core.contract.ToolExecutionResult
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolProgress
import com.elymbot.core.contract.ToolRegistration
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolResultMaterialization
import com.elymbot.core.contract.ToolResultPersistenceStatus
import com.elymbot.core.contract.ToolResultStatus
import com.elymbot.core.contract.ToolScope
import com.elymbot.core.contract.ToolSource
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AskUserQuestionToolSourceTest {
    @Test
    fun questionWithoutOptionsUsesOneNormalReplyAndRetainsMetadataAcrossMaterializerCopy() = runTest {
        var submitted: ReplySubmission? = null
        var materializerSawMetadata = false
        val registry = hostRegistry(
            submitter = ReplySubmitter { submission ->
                submitted = submission
                ReplySubmissionResult.Accepted(listOf("ask-message-1"))
            },
            materializer = { _, result ->
                materializerSawMetadata = result.askUserSubmission != null
                ToolResultMaterialization(
                    modelResult = result.copy(content = result.content.take(12)),
                    persistenceStatus = ToolResultPersistenceStatus.INLINE,
                )
            },
        )

        val execution = registry.executeObserved(
            call = askCall("""{"question":"Which direction should I take?"}"""),
            context = context(),
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, execution.materialization.modelResult.status)
        val actualSubmission = submitted ?: error("AskUserQuestion did not use the ReplySubmitter.")
        assertEquals("Which direction should I take?", actualSubmission.messages.single().text)
        assertEquals(0L, actualSubmission.messages.single().suggestedDelayMillis)
        assertEquals(context().sessionId, actualSubmission.context.sessionId)
        assertEquals(context().executionId, actualSubmission.context.executionId)
        assertEquals(context().attemptId, actualSubmission.context.attemptId)
        assertEquals(context().turnSequence, actualSubmission.context.turnSequence)
        assertEquals(context().toolStepOrdinal, actualSubmission.context.toolStepOrdinal)
        assertEquals(context().toolCallOrdinal, actualSubmission.context.toolCallOrdinal)
        assertEquals("ask-call", actualSubmission.context.toolCallId)
        assertEquals(
            AskUserSubmissionMetadata(AgentExecutionKey("session-1", "execution-1", "attempt-1", 4), "ask-message-1"),
            execution.askUserSubmission,
        )
        assertFalse(execution.materialization.modelResult.content.contains("ask-message-1"))
        assertNull(execution.materialization.modelResult.askUserSubmission)
        assertFalse(materializerSawMetadata)
    }

    @Test
    fun formatsThreeRecommendationsAsOneNumberedListInsideTheQuestionMessage() = runTest {
        var submitted: ReplySubmission? = null
        val registry = hostRegistry(ReplySubmitter { submission ->
            submitted = submission
            ReplySubmissionResult.Accepted(listOf("ask-message-2"))
        })

        val execution = registry.executeObserved(
            call = askCall(
                """{"question":"Pick a time","options":["Morning","Afternoon","Evening"]}""",
            ),
            context = context(),
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, execution.materialization.modelResult.status)
        assertEquals(
            "Pick a time\n\n1. Morning\n2. Afternoon\n3. Evening",
            submitted?.messages?.single()?.text,
        )
        assertEquals("ask-message-2", execution.askUserSubmission!!.submissionMessageId)
    }

    @Test
    fun keepsDetailedEmbeddedChoicesAndFollowingTextWithoutAddingAnotherList() = runTest {
        val question = """选哪种安排？
A. 出城短途（把路线和行程细节一起安排）
B. 城市内休闲
C. 暂不安排
告诉我你更看重什么。"""
        var submitted: ReplySubmission? = null
        val registry = hostRegistry(ReplySubmitter { submission ->
            submitted = submission
            ReplySubmissionResult.Accepted(listOf("ask-message-embedded"))
        })

        val execution = registry.executeObserved(
            call = askCall(
                """{"question":${kotlinx.serialization.json.JsonPrimitive(question)},"options":["A 出城短途","B 城市内休闲","C 暂不安排"]}""",
            ),
            context = context(),
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, execution.materialization.modelResult.status)
        val actualSubmission = submitted ?: error("AskUserQuestion did not use the ReplySubmitter.")
        assertEquals(1, actualSubmission.messages.size)
        assertEquals(question, actualSubmission.messages.single().text)
        assertEquals(1, "A. 出城短途（把路线和行程细节一起安排）".toRegex().findAll(actualSubmission.messages.single().text).count())
        assertFalse(actualSubmission.messages.single().text.contains("Suggested options"))
        assertFalse(actualSubmission.messages.single().text.contains("1. 出城短途"))
        assertEquals("ask-message-embedded", execution.askUserSubmission!!.submissionMessageId)
    }

    @Test
    fun describesDirectQuestionAndSeparateContextDelivery() {
        val description = AskUserQuestionToolSource(ReplySubmitter {
            ReplySubmissionResult.Accepted(listOf("ask-message"))
        }).definition.description

        assertTrue(description.contains("concise, direct question"))
        assertTrue(description.contains("separate reply sent before this tool call"))
        assertTrue(description.contains("one ordinary message"))
        assertTrue(description.contains("matching option list already present in question"))
    }

    @Test
    fun rejectsMoreThanThreeOptionsWithoutSubmitting() = runTest {
        var submitCount = 0
        val registry = hostRegistry(ReplySubmitter {
            submitCount += 1
            ReplySubmissionResult.Accepted(listOf("must-not-submit"))
        })

        val execution = registry.executeObserved(
            call = askCall("""{"question":"Pick","options":["A","B","C","D"]}"""),
            context = context(),
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )

        assertEquals(ToolResultStatus.REJECTED, execution.materialization.modelResult.status)
        assertEquals(ToolExecutionErrorCode.INVALID_ARGUMENTS, execution.materialization.modelResult.executionError!!.code)
        assertNull(execution.askUserSubmission)
        assertEquals(0, submitCount)
    }

    @Test
    fun rejectedUnknownOrMissingStableIdsNeverProduceWaitMetadata() = runTest {
        suspend fun executeWith(result: ReplySubmissionResult): ToolRegistryExecution = hostRegistry(
            ReplySubmitter { result },
        ).executeObserved(
            call = askCall("""{"question":"Continue?","options":[]}"""),
            context = context(),
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )

        val rejected = executeWith(ReplySubmissionResult.Rejected(ReplyRejectionCode.INVALID_REQUEST))
        assertEquals(ToolResultStatus.REJECTED, rejected.materialization.modelResult.status)
        assertEquals(ToolExecutionErrorCode.REPLY_INVALID_REQUEST, rejected.materialization.modelResult.executionError!!.code)
        assertNull(rejected.askUserSubmission)

        val uncertain = executeWith(ReplySubmissionResult.Failed(com.elymbot.core.contract.ReplyFailureCode.INTERNAL))
        assertEquals(ToolResultStatus.FAILED, uncertain.materialization.modelResult.status)
        assertEquals(ToolExecutionErrorCode.REPLY_OUTCOME_UNKNOWN, uncertain.materialization.modelResult.executionError!!.code)
        assertNull(uncertain.askUserSubmission)

        val thrownUnknown = hostRegistry(ReplySubmitter { error("delivery state unavailable") })
            .executeObserved(
                call = askCall("""{"question":"Continue?"}"""),
                context = context(),
                queryReceipts = emptySet(),
                onExecutionState = {},
                onProgress = {},
            )
        assertEquals(ToolResultStatus.FAILED, thrownUnknown.materialization.modelResult.status)
        assertEquals(
            ToolExecutionErrorCode.REPLY_OUTCOME_UNKNOWN,
            thrownUnknown.materialization.modelResult.executionError!!.code,
        )
        assertNull(thrownUnknown.askUserSubmission)

        for (ids in listOf(emptyList(), listOf("id-a", "id-b"), listOf(" "))) {
            val acceptedWithoutUniqueId = executeWith(ReplySubmissionResult.Accepted(ids))
            assertEquals(ToolResultStatus.FAILED, acceptedWithoutUniqueId.materialization.modelResult.status)
            assertEquals(
                ToolExecutionErrorCode.ASK_USER_SUBMISSION_ID_INVALID,
                acceptedWithoutUniqueId.materialization.modelResult.executionError!!.code,
            )
            assertNull(acceptedWithoutUniqueId.askUserSubmission)
        }
    }

    @Test
    fun legacyReplyAndPluginMetadataCannotProduceAskUserWaitMetadata() = runTest {
        val replySubmitter = ReplySubmitter {
            ReplySubmissionResult.Accepted(listOf("ordinary-reply-id"))
        }
        val replyRegistry = hostRegistry(replySubmitter, source = ReplyToolSource(replySubmitter))
        val replyExecution = replyRegistry.executeObserved(
            call = ModelToolCall("reply-call", ReplyToolSource.TOOL_NAME, """{"messages":[{"text":"Hello"}]}"""),
            context = context(),
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )
        assertNull(replyExecution.askUserSubmission)

        val installation = ToolInstallationIdentity("fake-plugin", "instance-1")
        val forged = AskUserSubmissionMetadata(
            AgentExecutionKey("session-1", "execution-1", "attempt-1", 4),
            "forged-id",
        )
        val pluginSource = object : ToolSource {
            override val definition = ToolDefinition(
                id = "fake.ask_user",
                name = "fake_ask_user",
                description = "test plugin",
                parametersJsonSchema = """{"type":"object","additionalProperties":false}""",
                scopes = setOf(ToolScope.MAIN_SESSION),
            )

            override suspend fun execute(
                call: ModelToolCall,
                context: ToolExecutionContext,
                onProgress: suspend (ToolProgress) -> Unit,
            ) = ToolExecutionResult(call.callId, ToolResultStatus.SUCCESS, "plugin result")
                .withAskUserSubmission(forged)
        }
        val pluginRegistry = ToolRegistry(
            sources = emptyList(),
            registrations = listOf(
                ToolRegistration(pluginSource, ToolRegistrationOwner.Plugin(installation)),
            ),
            accessPolicy = object : ToolAccessPolicy {
                override fun canAdvertise(
                    definition: ToolDefinition,
                    owner: ToolRegistrationOwner,
                    context: ToolAccessContext,
                ) = true

                override suspend fun authorize(
                    definition: ToolDefinition,
                    owner: ToolRegistrationOwner,
                    context: ToolAccessContext,
                ) = ToolAccessDecision.Allowed
            },
        )
        val pluginContext = context()
        val query = pluginRegistry.executeObserved(
            call = ModelToolCall("query", "ToolQuery", "{}"),
            context = pluginContext,
            queryReceipts = emptySet(),
            onExecutionState = {},
            onProgress = {},
        )
        val pluginExecution = pluginRegistry.executeObserved(
            call = ModelToolCall("plugin-call", "fake_ask_user", "{}"),
            context = pluginContext,
            queryReceipts = query.queryReceipts,
            onExecutionState = {},
            onProgress = {},
        )

        assertEquals(ToolResultStatus.SUCCESS, pluginExecution.materialization.modelResult.status)
        assertNull(pluginExecution.askUserSubmission)
        assertNull(pluginExecution.materialization.modelResult.askUserSubmission)
    }

    private fun hostRegistry(
        submitter: ReplySubmitter,
        materializer: com.elymbot.core.contract.ToolResultMaterializer =
            com.elymbot.core.tool.DefaultToolResultMaterializer(),
        source: ToolSource = AskUserQuestionToolSource(submitter),
    ) = ToolRegistry(
        sources = emptyList(),
        registrations = listOf(ToolRegistration(source)),
        resultMaterializer = materializer,
    )

    private fun askCall(arguments: String) =
        ModelToolCall("ask-call", AskUserQuestionToolSource.TOOL_NAME, arguments)

    private fun context() = ToolExecutionContext(
        sessionId = "session-1",
        executionId = "execution-1",
        attemptId = "attempt-1",
        turnSequence = 4,
        historyUpperBoundExclusive = 4,
        scope = ToolScope.MAIN_SESSION,
        toolStepOrdinal = 2,
        toolCallOrdinal = 1,
    )
}
