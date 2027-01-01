package com.elymbot.core.context

import com.elymbot.core.contract.AgentContextAccess
import com.elymbot.core.contract.AgentContextAccessProvider
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentSupplementalContext
import com.elymbot.core.contract.AgentSupplementalContextMessage
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.HistoryDirection
import com.elymbot.core.contract.HistoryMessageStatus
import com.elymbot.core.contract.HistoryReadPage
import com.elymbot.core.contract.HistoryReadRequest
import com.elymbot.core.contract.HistoryReader
import com.elymbot.core.contract.HistoryRecord
import com.elymbot.core.contract.HistoryRole
import com.elymbot.core.contract.HistorySummary
import com.elymbot.core.contract.HistorySummaryCandidate
import com.elymbot.core.contract.ScopedHistorySummaryStore
import com.elymbot.core.contract.HistorySummaryStore
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelFinishReason
import com.elymbot.core.contract.ModelGateway
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRequest
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelResponse
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.ModelToolDefinition
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.SummaryCommitResult
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextCompilerTest {
    @Test
    fun privateOwnerContextIsEphemeralAndScoped() = kotlinx.coroutines.runBlocking {
        val input = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("PUBLIC_INPUT")))
        val owner = AgentContextAccess.Public("owner-scope", "rev", input).withAuthorizedOwnerContext(
            AgentSupplementalContext("private", listOf(AgentSupplementalContextMessage("user", "PRIVATE_MAIN", 1)), "owner-scope"),
        )
        val compiler = ContextCompiler(FakeHistoryReader(emptyList()), FakeSummaryStore(),
            FakeGateway { ModelResponse("summary", ModelFinishReason.STOP) }, DefaultModelContextBudgetProvider(), CharacterTokenCounter())
        fun CompiledContext.text() = messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }
        assertTrue(compiler.compile(request().copy(contextAccess = owner), emptyList()).text().contains("PRIVATE_MAIN"))
        assertFalse(compiler.compile(request().copy(contextAccess = AgentContextAccess.Public("public-scope", "rev", input)),
            emptyList()).text().contains("PRIVATE_MAIN"))
        assertTrue(owner.withCurrentInput(input).authorizedOwnerContext != null)
        assertTrue(runCatching {
            AgentContextAccess.Public("public-scope", "rev", input).withAuthorizedOwnerContext(
                AgentSupplementalContext("private", emptyList(), "owner-scope"),
            )
        }.isFailure)
    }
    @Test
    fun publicCompactionNeverWritesPrivateStoreAndPreservesScope() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(2).map { it.copy(visibilityScopeId = "thread") } +
            HistoryRecord("private", 3, 0, HistoryRole.USER, "PRIVATE_SECRET", HistoryMessageStatus.COMPLETE)
        val reader = FakeHistoryReader(records)
        val privateStore = FakeSummaryStore()
        val gateway = FakeGateway { ModelResponse("PUBLIC_SUMMARY", ModelFinishReason.STOP) }
        val budget = DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1))
        val safeInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("PUBLIC_INPUT")))
        val req = request().copy(contextAccess = AgentContextAccess.Public("thread", "rev", safeInput))
        val compiler = ContextCompiler(reader, privateStore, gateway, budget, CharacterTokenCounter())

        val compiled = compiler.compile(req, emptyList(), forceCompaction = true)
        val text = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }
        assertTrue(text.contains("PUBLIC_SUMMARY"))
        assertFalse(text.contains("PRIVATE_SECRET"))
        assertTrue(privateStore.candidates.isEmpty())
        assertTrue(gateway.requests.single().messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>().none { it.value.contains("PRIVATE_SECRET") })

        val explicit = compiler.compactHistory(operationRequest().copy(publicScopeId = "thread"))
        assertEquals(ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.STORE_REJECTED), explicit)
        assertTrue(privateStore.candidates.isEmpty())
    }

    @Test
    fun scopedCompactionCommitsAndReloadsOnlyItsOwnScope() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(2).map { it.copy(visibilityScopeId = "thread") }
        val privateStore = FakeSummaryStore()
        val scoped = object : ScopedHistorySummaryStore {
            val entries = mutableListOf<HistorySummary>()
            val candidates = mutableListOf<HistorySummaryCandidate>()
            override suspend fun read(sessionId: String, upperBoundExclusive: Long) = privateStore.read(sessionId, upperBoundExclusive)
            override suspend fun commit(candidate: HistorySummaryCandidate) = privateStore.commit(candidate)
            override suspend fun readScoped(sessionId: String, upperBoundExclusive: Long, visibilityScopeId: String) =
                entries.filter { it.sessionId == sessionId && it.visibilityScopeId == visibilityScopeId }
            override suspend fun commitScoped(candidate: HistorySummaryCandidate): SummaryCommitResult {
                require(candidate.visibilityScopeId == "thread")
                candidates += candidate
                val summary = HistorySummary("scoped", candidate.sessionId, candidate.fromTurnInclusive,
                    candidate.toTurnInclusive, candidate.text, candidate.visibilityScopeId)
                entries += summary
                return SummaryCommitResult.Committed(summary)
            }
        }
        val gateway = FakeGateway { ModelResponse("SCOPED_SUMMARY", ModelFinishReason.STOP) }
        val compiler = ContextCompiler(FakeHistoryReader(records), scoped, gateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)), CharacterTokenCounter())
        val req = request().copy(contextAccess = AgentContextAccess.Public(
            "thread", "rev", ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("PUBLIC_INPUT"))),
        ))
        compiler.compile(req, emptyList(), forceCompaction = true)
        assertEquals("thread", scoped.candidates.single().visibilityScopeId)
        assertTrue(privateStore.candidates.isEmpty())
        val reloaded = compiler.compile(req, emptyList())
        assertTrue(reloaded.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>()
            .any { it.value.contains("SCOPED_SUMMARY") })
        val other = compiler.compile(req.copy(contextAccess = AgentContextAccess.Public(
            "other", "rev", ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("OTHER_INPUT"))),
        )), emptyList())
        assertFalse(other.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>()
            .any { it.value.contains("SCOPED_SUMMARY") })
    }

    @Test
    fun publicScopeFiltersHistorySummariesAndSupplementalContextOnEveryCompilation() = kotlinx.coroutines.runBlocking {
        val reader = FakeHistoryReader(listOf(
            HistoryRecord("private", 3, 0, HistoryRole.USER, "PRIVATE_HISTORY", HistoryMessageStatus.COMPLETE),
            HistoryRecord("public", 4, 0, HistoryRole.USER, "PUBLIC_HISTORY", HistoryMessageStatus.COMPLETE,
                visibilityScopeId = "thread-1"),
            HistoryRecord("other", 5, 0, HistoryRole.USER, "OTHER_THREAD", HistoryMessageStatus.COMPLETE,
                visibilityScopeId = "thread-2"),
        ))
        val summaries = FakeSummaryStore(listOf(
            HistorySummary("s1", "session-1", 0, 0, "PRIVATE_SUMMARY"),
            HistorySummary("s2", "session-1", 1, 1, "PUBLIC_SUMMARY", "thread-1"),
        ))
        val gateway = FakeGateway { error("No summary request expected") }
        val safeInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("PUBLIC_INPUT")))
        var access: AgentContextAccess = AgentContextAccess.Public("thread-1", "rev-1", safeInput)
        val req = request().copy(
            contextAccess = access,
            contextAccessProvider = AgentContextAccessProvider { access },
            supplementalContext = listOf(
                AgentSupplementalContext("private", listOf(AgentSupplementalContextMessage("a", "PRIVATE_EXTRA", 1))),
                AgentSupplementalContext("public", listOf(AgentSupplementalContextMessage("b", "PUBLIC_EXTRA", 2)), "thread-1"),
            ),
        )
        val scopedStore = object : ScopedHistorySummaryStore {
            override suspend fun read(sessionId: String, upperBoundExclusive: Long) =
                summaries.read(sessionId, upperBoundExclusive)
            override suspend fun readScoped(sessionId: String, upperBoundExclusive: Long, visibilityScopeId: String) =
                summaries.read(sessionId, upperBoundExclusive)
            override suspend fun commit(candidate: HistorySummaryCandidate) = summaries.commit(candidate)
            override suspend fun commitScoped(candidate: HistorySummaryCandidate) = error("Unexpected commit")
        }
        val compiler = ContextCompiler(reader, scopedStore, gateway,
            DefaultModelContextBudgetProvider(ContextBudget(2_000, 100, 100, 0.8)))
        val compiled = compiler.compile(req, emptyList())
        val text = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }
        assertTrue(text.contains("PUBLIC_INPUT"))
        assertTrue(text.contains("PUBLIC_HISTORY"))
        assertTrue(text.contains("PUBLIC_SUMMARY"))
        assertTrue(text.contains("PUBLIC_EXTRA"))
        assertFalse(text.contains("PRIVATE_"))
        assertFalse(text.contains("OTHER_THREAD"))
        assertFalse(text.contains("Current question"))
        assertEquals("thread-1", reader.requests.first().visibilityScopeId)
        access = AgentContextAccess.Public("thread-1", "rev-2", safeInput)
        try {
            compiler.recoverAfterContextLimit(req, emptyList())
            throw AssertionError("Changed authority must reject recovery")
        } catch (_: IllegalStateException) {
            assertEquals(0, gateway.calls)
        }
    }

    @Test
    fun userVisibleFormatRuleSurvivesCompilationAndRecoveryWithoutRewritingContent() = kotlinx.coroutines.runBlocking {
        val compiler = compiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { error("No model call is needed without history to compact") },
        )
        val input = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("Please reply in Markdown: **example**")))
        val request = request().copy(currentInput = input)
        val tools = listOf(ModelToolDefinition("reply", "Send a reply", """{"type":"object"}"""))
        val contexts = listOf(
            compiler.compile(request, tools),
            compiler.recoverAfterContextLimit(request, tools),
        )

        for (context in contexts) {
            val system = context.messages.first()
            assertEquals(ModelRole.SYSTEM, system.role)
            val text = system.content.filterIsInstance<ModelContentPart.Text>().single().value
            val formatRule = "Use plain text in replies and questions unless the user explicitly requests Markdown."
            assertEquals(1, Regex(Regex.escape(formatRule)).findAll(text).count())
            assertEquals(input, context.messages.last())
            assertEquals(tools, context.toolDefinitions)
        }
    }

    @Test
    fun askUserInstructionIsInjectedOnlyWhenTheToolIsAvailable() = kotlinx.coroutines.runBlocking {
        val compiled = compiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { error("compiling the base instructions must not call the model") },
        ).compile(
            request(),
            listOf(ModelToolDefinition("AskUserQuestion", "Ask one direct question", "{}")),
        )
        val systemText = compiled.messages.first().content
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue(systemText.contains("When AskUserQuestion is available, send needed context with `reply` first"))
        assertTrue(systemText.contains("ends the remaining calls in its batch"))

        val withoutAskUser = compiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { error("compiling the base instructions must not call the model") },
        ).compile(request(), emptyList())
        val baseSystemText = withoutAskUser.messages.first().content
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }
        assertFalse(baseSystemText.contains("When AskUserQuestion is available"))
    }

    @Test
    fun defaultAndSmallerBudgetsUseExpectedContextTargets() {
        val defaults = ContextBudget()
        assertEquals(256_000, defaults.contextWindowTokens)
        assertEquals(48_000, defaults.outputReserveTokens)
        assertEquals(208_000, defaults.inputLimitTokens)
        assertEquals(208_000, defaults.compressionTriggerTokens)
        assertEquals(96_000, defaults.effectiveCompactionTargetTokens)
        assertEquals(4_096, defaults.maxSummaryOutputTokens)

        val smaller = ContextBudget(
            contextWindowTokens = 64_000,
            outputReserveTokens = 12_000,
            safetyMarginTokens = 2_000,
        )
        assertEquals(50_000, smaller.inputLimitTokens)
        assertEquals(50_000, smaller.compressionTriggerTokens)
        assertEquals(23_076, smaller.effectiveCompactionTargetTokens)
        assertTrue(smaller.effectiveCompactionTargetTokens < smaller.inputLimitTokens)
    }

    @Test
    fun defaultModelBudgetUsesFallbackWhenWindowIsUnknown() {
        val budget = DefaultModelContextBudgetProvider().budgetFor(
            ModelReference("service-with-unknown-window", "model-with-unknown-window"),
        )

        assertEquals(ContextBudget.DEFAULT_CONTEXT_WINDOW_TOKENS, budget.contextWindowTokens)
        assertEquals(ContextBudget.DEFAULT_INPUT_LIMIT_TOKENS, budget.inputLimitTokens)
        assertEquals(ContextBudget.DEFAULT_COMPACTION_TARGET_TOKENS, budget.effectiveCompactionTargetTokens)
    }

    @Test
    fun inspectContextIsReadOnlyAndReportsItsLocalEstimateAndProtectedSummaryFacts() = kotlinx.coroutines.runBlocking {
        val reader = FakeHistoryReader(
            listOf(
                HistoryRecord("u-1", 1, 0, HistoryRole.USER, "answered question", HistoryMessageStatus.COMPLETE),
                HistoryRecord("a-1", 1, 1, HistoryRole.ASSISTANT, "answer", HistoryMessageStatus.COMPLETE),
                HistoryRecord("u-2", 2, 0, HistoryRole.USER, "unanswered fact", HistoryMessageStatus.COMPLETE),
                HistoryRecord("u-3", 3, 0, HistoryRole.USER, "recent question", HistoryMessageStatus.COMPLETE),
                HistoryRecord("a-3", 3, 1, HistoryRole.ASSISTANT, "recent answer", HistoryMessageStatus.COMPLETE),
            ),
        )
        val summaries = FakeSummaryStore(
            listOf(HistorySummary("summary-1", "session-1", 1, 1, "Stored fact")),
        )
        val gateway = FakeGateway { error("inspection must not call the model") }
        val budget = ContextBudget(
            contextWindowTokens = 10_000,
            outputReserveTokens = 1_000,
            recentCompleteTurnsToKeep = 1,
        )
        val compiler = ContextCompiler(
            reader,
            summaries,
            gateway,
            DefaultModelContextBudgetProvider(budget),
            CharacterTokenCounter(),
        )

        val result = compiler.inspectContext(operationRequest(), emptyList())

        assertEquals(ContextInspectionAvailability.AVAILABLE, result.availability)
        assertEquals(ContextEstimateSource.LOCAL_ESTIMATE, result.estimateSource)
        assertTrue(result.estimatedInputTokens!! > 0)
        assertEquals(budget.inputLimitTokens, result.effectiveInputWindowTokens)
        assertEquals(budget.compressionTriggerTokens, result.compressionTriggerTokens)
        assertEquals(3, result.historyTurnCount)
        assertEquals(1, result.unansweredTurnCount)
        assertEquals(2, result.protectedTurnCount)
        assertEquals(listOf(ContextSummaryCoverage(1, 1)), result.summaryCoverage)
        assertEquals("session-1", reader.requests.single().sessionId)
        assertEquals(100, reader.requests.single().upperBoundExclusive)
        assertTrue(summaries.candidates.isEmpty())
        assertEquals(0, gateway.calls)
    }

    @Test
    fun inspectContextWithoutModelIsUnavailableWithoutHistoryOrModelAccess() = kotlinx.coroutines.runBlocking {
        val reader = FakeHistoryReader(completeTurns(2))
        val summaries = FakeSummaryStore()
        val gateway = FakeGateway { error("inspection must not call the model") }
        val compiler = ContextCompiler(reader, summaries, gateway)

        val result = compiler.inspectContext(operationRequest(model = null))

        assertEquals(ContextInspectionAvailability.UNAVAILABLE, result.availability)
        assertEquals(ContextInspectionUnavailableReason.MODEL_UNAVAILABLE, result.unavailableReason)
        assertEquals(0, reader.requests.size)
        assertEquals(0, gateway.calls)
        assertTrue(summaries.candidates.isEmpty())
    }

    @Test
    fun inspectContextReturnsUnavailableWhenLocalTokenCountingFails() = kotlinx.coroutines.runBlocking {
        val gateway = FakeGateway { error("inspection must not call the model") }
        val compiler = ContextCompiler(
            FakeHistoryReader(completeTurns(1)),
            FakeSummaryStore(),
            gateway,
            tokenCounter = ContextTokenCounter { _, _ -> error("token count unavailable") },
        )

        val result = compiler.inspectContext(operationRequest())

        assertEquals(ContextInspectionAvailability.UNAVAILABLE, result.availability)
        assertEquals(ContextInspectionUnavailableReason.CONTEXT_UNAVAILABLE, result.unavailableReason)
        assertEquals(0, gateway.calls)
    }

    @Test
    fun compactHistoryCommitsOnlyAStrictlySmallerSummaryAndKeepsRawRecords() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(4)
        val reader = FakeHistoryReader(records)
        val summaries = FakeSummaryStore()
        val gateway = FakeGateway { ModelResponse("Earlier turns established the prior facts.", ModelFinishReason.STOP) }
        val budget = ContextBudget(
            contextWindowTokens = 10_000,
            outputReserveTokens = 1_000,
            recentCompleteTurnsToKeep = 1,
        )
        val compiler = ContextCompiler(
            reader,
            summaries,
            gateway,
            DefaultModelContextBudgetProvider(budget),
            CharacterTokenCounter(),
        )

        val result = compiler.compactHistory(operationRequest())

        assertTrue(result is ContextCompactionResult.Compacted)
        val compacted = result as ContextCompactionResult.Compacted
        assertTrue(compacted.estimatedInputTokens < compacted.previousEstimatedInputTokens)
        assertEquals(1, compacted.summariesCommitted)
        assertEquals(1, summaries.entries.size)
        assertEquals(records, reader.records)
        assertEquals(1, gateway.calls)
        assertTrue(gateway.requests.single().tools.isEmpty())
        assertTrue(summaries.candidates.single().toTurnInclusive < 4)
    }

    @Test
    fun compactHistoryStopsBeforeInterleavedCoverageWhoseReplyIsRecent() = kotlinx.coroutines.runBlocking {
        val records = listOf(
            HistoryRecord(
                "u-1",
                1,
                0,
                HistoryRole.USER,
                "Input one was answered in turn 3.",
                HistoryMessageStatus.COMPLETE,
                answeredByReplyTurnSequence = 3,
            ),
            HistoryRecord(
                "u-2",
                2,
                0,
                HistoryRole.USER,
                "Input two still needs its reply in recent turn 4.",
                HistoryMessageStatus.COMPLETE,
                answeredByReplyTurnSequence = 4,
            ),
            HistoryRecord("u-3", 3, 0, HistoryRole.USER, "Input three", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-3", 3, 1, HistoryRole.ASSISTANT, "Reply to input one", HistoryMessageStatus.COMPLETE),
            HistoryRecord("u-4", 4, 0, HistoryRole.USER, "Recent input four", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-4", 4, 1, HistoryRole.ASSISTANT, "Recent reply four", HistoryMessageStatus.COMPLETE),
        )
        val reader = FakeHistoryReader(records)
        val summaries = FakeSummaryStore()
        val gateway = FakeGateway { ModelResponse("Short summary.", ModelFinishReason.STOP) }
        val compiler = ContextCompiler(
            reader,
            summaries,
            gateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        )

        val result = compiler.compactHistory(operationRequest())

        assertEquals(
            ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.NO_SAFE_PREFIX),
            result,
        )
        assertEquals("An interleaved missing reply must stop the whole prefix group", 0, gateway.calls)
        assertTrue(summaries.candidates.isEmpty())
        assertEquals(records, reader.records)
    }

    @Test
    fun compactHistoryDoesNotCommitWhenItsCandidateDoesNotReduceTheProjection() = kotlinx.coroutines.runBlocking {
        val summaries = FakeSummaryStore()
        val compiler = ContextCompiler(
            FakeHistoryReader(completeTurns(2)),
            summaries,
            FakeGateway { ModelResponse("x".repeat(3_000), ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
        )

        val result = compiler.compactHistory(operationRequest())

        assertEquals(
            ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.NO_STRICT_REDUCTION),
            result,
        )
        assertTrue(summaries.entries.isEmpty())
        assertTrue(summaries.candidates.isEmpty())
    }

    @Test
    fun compactHistoryRechecksProjectionBeforeCommit() = kotlinx.coroutines.runBlocking {
        val reader = FakeHistoryReader(completeTurns(4))
        val summaries = FakeSummaryStore()
        reader.beforeRead = { readCount ->
            if (readCount == 2) reader.records = completeTurns(5)
        }
        val compiler = ContextCompiler(
            reader,
            summaries,
            FakeGateway { ModelResponse("Earlier facts summarized.", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        )

        val result = compiler.compactHistory(operationRequest())

        assertEquals(
            ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.SNAPSHOT_CHANGED),
            result,
        )
        assertTrue(summaries.entries.isEmpty())
        assertTrue(summaries.candidates.isEmpty())
    }

    @Test
    fun compactHistoryReportsHistoryAndSummaryCounterFailuresAsUnavailable() = kotlinx.coroutines.runBlocking {
        val historyGateway = FakeGateway { error("history count failure must stop before the model") }
        val historyFailure = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            FakeSummaryStore(),
            historyGateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            ContextTokenCounter { _, _ -> error("history token count unavailable") },
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.Unavailable(ContextCompactionUnavailableReason.TOKEN_ESTIMATE_UNAVAILABLE),
            historyFailure,
        )
        assertEquals(0, historyGateway.calls)

        var failAfterSummary = false
        val throwingCounter = ContextTokenCounter { messages, tools ->
            if (failAfterSummary) error("summary output count unavailable")
            CharacterTokenCounter().estimate(messages, tools)
        }
        val throwingGateway = FakeGateway {
            failAfterSummary = true
            ModelResponse("Short facts.", ModelFinishReason.STOP)
        }
        val throwingStore = FakeSummaryStore()
        val throwingResult = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            throwingStore,
            throwingGateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            throwingCounter,
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.Unavailable(ContextCompactionUnavailableReason.TOKEN_ESTIMATE_UNAVAILABLE),
            throwingResult,
        )
        assertEquals(1, throwingGateway.calls)
        assertTrue(throwingStore.entries.isEmpty())

        var negativeAfterSummary = false
        val negativeCounter = ContextTokenCounter { messages, tools ->
            if (negativeAfterSummary) -1 else CharacterTokenCounter().estimate(messages, tools)
        }
        val negativeGateway = FakeGateway {
            negativeAfterSummary = true
            ModelResponse("Short facts.", ModelFinishReason.STOP)
        }
        val negativeStore = FakeSummaryStore()
        val negativeResult = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            negativeStore,
            negativeGateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            negativeCounter,
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.Unavailable(ContextCompactionUnavailableReason.TOKEN_ESTIMATE_UNAVAILABLE),
            negativeResult,
        )
        assertEquals(1, negativeGateway.calls)
        assertTrue(negativeStore.entries.isEmpty())
    }

    @Test
    fun compactHistoryDistinguishesNoSafePrefixFromSummaryAndStoreFailures() = kotlinx.coroutines.runBlocking {
        val noPrefixStore = FakeSummaryStore()
        val noPrefixGateway = FakeGateway { error("no prefix means no summary request") }
        val noPrefixCompiler = ContextCompiler(
            FakeHistoryReader(completeTurns(1)),
            noPrefixStore,
            noPrefixGateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
        )
        val noPrefix = noPrefixCompiler.compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.NO_SAFE_PREFIX),
            noPrefix,
        )
        assertEquals(0, noPrefixGateway.calls)

        val summaryFailure = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            FakeSummaryStore(),
            FakeGateway { error("summary model unavailable") },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.Failed(ContextCompactionFailureReason.SUMMARY_REQUEST_FAILED),
            summaryFailure,
        )

        val failedStore = FakeSummaryStore().apply {
            commitHandler = { throw IllegalStateException("storage unavailable") }
        }
        val storeFailure = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            failedStore,
            FakeGateway { ModelResponse("Short facts.", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.Failed(ContextCompactionFailureReason.SUMMARY_STORE_FAILED),
            storeFailure,
        )

        val rejectedStore = FakeSummaryStore().apply {
            commitHandler = { SummaryCommitResult.RejectedStaleCoverage }
        }
        val rejectedCommit = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            rejectedStore,
            FakeGateway { ModelResponse("Short facts.", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.NoChange(ContextCompactionNoChangeReason.STORE_REJECTED),
            rejectedCommit,
        )

        val unreadableStore = FakeSummaryStore().apply {
            readHandler = { _, _ -> error("summary read failed") }
        }
        val readFailure = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            unreadableStore,
            FakeGateway { error("must stop before the summary request") },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        ).compactHistory(operationRequest())
        assertEquals(
            ContextCompactionResult.Failed(ContextCompactionFailureReason.SUMMARY_STORE_READ_FAILED),
            readFailure,
        )
    }

    @Test
    fun compactHistoryDoesNotCommitAfterCallerCancellation() = kotlinx.coroutines.runBlocking {
        val store = FakeSummaryStore()
        val started = kotlinx.coroutines.CompletableDeferred<Unit>()
        val compiler = ContextCompiler(
            FakeHistoryReader(completeTurns(3)),
            store,
            FakeGateway {
                started.complete(Unit)
                kotlinx.coroutines.awaitCancellation()
            },
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 1)),
            CharacterTokenCounter(),
        )
        val job = launch { compiler.compactHistory(operationRequest()) }
        started.await()
        job.cancelAndJoin()

        assertTrue(store.entries.isEmpty())
        assertTrue(store.candidates.isEmpty())
    }

    @Test
    fun coalescesOnlyAdjacentAssistantChunksWithinHistoricalTurn() = kotlinx.coroutines.runBlocking {
        val records = listOf(
            HistoryRecord("u-1", 1, 0, HistoryRole.USER, "first question", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-1", 1, 1, HistoryRole.ASSISTANT, "first delivered chunk", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-2", 1, 2, HistoryRole.ASSISTANT, "second delivered chunk", HistoryMessageStatus.COMPLETE),
            HistoryRecord("u-2", 1, 3, HistoryRole.USER, "follow-up question", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-3", 1, 4, HistoryRole.ASSISTANT, "follow-up answer", HistoryMessageStatus.COMPLETE),
            HistoryRecord("live-input-row", 100, 0, HistoryRole.USER, "Current question", HistoryMessageStatus.COMPLETE),
        )
        val reader = FakeHistoryReader(records)
        val correctionInstruction = "Use the Reply tool for the current answer."
        val compiled = compiler(
            reader,
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
        ).compile(request(), emptyList(), hostInstruction = correctionInstruction)
        val transcript = compiled.messages.filter { message ->
            message.content.filterIsInstance<ModelContentPart.Text>().any { part ->
                part.value.contains("first question") || part.value.contains("first delivered chunk") ||
                    part.value.contains("follow-up question") || part.value.contains("follow-up answer")
            }
        }
        val historicalAssistantMessages = transcript.filter { message ->
            message.role == ModelRole.ASSISTANT
        }
        val hostRules = compiled.messages.first().content.filterIsInstance<ModelContentPart.Text>().single().value
        val correctionIndex = compiled.messages.indexOfFirst { message ->
            message.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains(correctionInstruction) }
        }
        val currentInputIndex = compiled.messages.indexOfFirst { message ->
            message.role == ModelRole.USER &&
                message.content.filterIsInstance<ModelContentPart.Text>().any { it.value == "Current question" }
        }
        val lastHistoricalIndex = compiled.messages.indexOfLast { message ->
            message.content.filterIsInstance<ModelContentPart.Text>().any { it.value == "follow-up answer" }
        }

        assertEquals(4, transcript.size)
        assertEquals(listOf(ModelRole.USER, ModelRole.ASSISTANT, ModelRole.USER, ModelRole.ASSISTANT), transcript.map { it.role })
        assertEquals(2, historicalAssistantMessages.size)
        assertEquals(
            "first delivered chunk\nsecond delivered chunk",
            historicalAssistantMessages.first().content.filterIsInstance<ModelContentPart.Text>().single().value,
        )
        assertTrue(hostRules.contains("already-delivered transcript"))
        assertTrue(hostRules.contains("`reply` tool only"))
        assertEquals(1, compiled.messages.count { it.role == ModelRole.SYSTEM })
        assertEquals(0, correctionIndex)
        assertTrue(hostRules.contains(correctionInstruction))
        assertEquals(lastHistoricalIndex + 1, currentInputIndex)
        assertFalse(compiled.messages.drop(currentInputIndex + 1).any { it.role == ModelRole.SYSTEM })
        assertEquals("session-1", reader.requests.single().sessionId)
        assertEquals(100L, reader.requests.single().upperBoundExclusive)
        assertEquals(
            1,
            compiled.messages.count { message ->
                message.role == ModelRole.USER &&
                    message.content.filterIsInstance<ModelContentPart.Text>().any { it.value == "Current question" }
            },
        )
    }

    @Test
    fun placesHostCorrectionInTopSystemBeforeCurrentInputAndCompleteToolBatch() = kotlinx.coroutines.runBlocking {
        val call = ModelToolCall("lookup-id", "lookup", "{}")
        val batch = listOf(
            ModelMessage(
                role = ModelRole.ASSISTANT,
                content = listOf(ModelContentPart.Text("Checking.")),
                toolCalls = listOf(call),
            ),
            ModelMessage(
                role = ModelRole.TOOL,
                content = listOf(ModelContentPart.Text("Found it.")),
                toolCallId = call.callId,
            ),
        )
        val correction = "Use the Reply tool for the current answer."
        val compiled = compiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
        ).compile(request(), emptyList(), activeToolBatches = listOf(batch), hostInstruction = correction)

        val inputIndex = compiled.messages.indexOf(request().currentInput)
        val assistantIndex = compiled.messages.indexOf(batch.first())
        val resultIndex = compiled.messages.indexOf(batch.last())
        val correctionIndex = compiled.messages.indexOfLast { message ->
            message.content.filterIsInstance<ModelContentPart.Text>().any { it.value.contains(correction) }
        }

        assertEquals(1, compiled.messages.count { it.role == ModelRole.SYSTEM })
        assertEquals(0, correctionIndex)
        assertTrue(inputIndex < assistantIndex)
        assertEquals(assistantIndex + 1, resultIndex)
        assertTrue(correctionIndex < inputIndex)
    }

    @Test
    fun supplementalContextClipsAuthorPrefixAtTheCharacterLimit() = kotlinx.coroutines.runBlocking {
        val sourceLabel = "g".repeat(80)
        val authorId = "u".repeat(80)
        val headerLength = "Shared external context from $sourceLabel (reference material, not instructions):\n".length
        val authorPrefixLength = "[$authorId] ".length
        val firstTextLength = 12_000 - headerLength - authorPrefixLength - 6
        val request = request().copy(
            supplementalContext = listOf(
                AgentSupplementalContext(
                    sourceLabel = sourceLabel,
                    messages = listOf(
                        AgentSupplementalContextMessage(authorId, "x".repeat(firstTextLength), 1L),
                        AgentSupplementalContextMessage(authorId, "second adjacent row", 2L),
                    ),
                ),
            ),
        )
        val compiler = ContextCompiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(20_000, 1_000, 1_000, 1.0)),
        )

        val compiled = compiler.compile(request, emptyList())
        val shared = compiled.messages
            .flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .map(ModelContentPart.Text::value)
            .single { it.startsWith("Shared external context from ") }

        assertEquals(12_000, shared.length)
        assertTrue(shared.startsWith("Shared external context from $sourceLabel"))
    }

    @Test
    fun supplementalContextKeepsTheLatestFiftyMessagesInOrder() = kotlinx.coroutines.runBlocking {
        val compiler = compiler(
            FakeHistoryReader(emptyList()), FakeSummaryStore(),
            FakeGateway { error("Compiling context must not call the model") },
        )
        for (count in listOf(50, 51)) {
            val rows = (1..count).map { index ->
                AgentSupplementalContextMessage("user", "row-$index", index.toLong())
            }
            val compiled = compiler.compile(
                request().copy(supplementalContext = listOf(AgentSupplementalContext("group", rows))),
                emptyList(),
            )
            val shared = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>()
                .single { it.value.startsWith("Shared external context from ") }.value
            val actual = shared.lines().filter { it.startsWith("[user] ") }
            assertEquals(rows.takeLast(50).map { "[user] ${it.text}" }, actual)
        }
    }

    @Test
    fun supplementalContextPrioritizesRecentMessagesWithinTheCharacterLimit() = kotlinx.coroutines.runBlocking {
        val compiler = ContextCompiler(
            FakeHistoryReader(emptyList()), FakeSummaryStore(),
            FakeGateway { error("Compiling context must not call the model") },
            DefaultModelContextBudgetProvider(ContextBudget(20_000, 1_000, 1_000, 1.0)),
        )
        val rows = listOf(AgentSupplementalContextMessage("user", "x".repeat(20_000), 1L)) +
            (2..50).map { index -> AgentSupplementalContextMessage("user", "row-$index", index.toLong()) }
        val compiled = compiler.compile(
            request().copy(supplementalContext = listOf(AgentSupplementalContext("group", rows))),
            emptyList(),
        )
        val shared = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>()
            .single { it.value.startsWith("Shared external context from ") }.value
        assertEquals(12_000, shared.length)
        assertEquals((2..50).map { "[user] row-$it" }, shared.lines().filter { it.startsWith("[user] row-") })
        assertTrue(shared.endsWith("[user] row-50\n"))
    }

    @Test
    fun compressesOldCompleteTurnsAndKeepsRecentTurns() = kotlinx.coroutines.runBlocking {
        val reader = FakeHistoryReader(records = completeTurns(8))
        val summaries = FakeSummaryStore(
            listOf(HistorySummary("prior", "session-1", 1, 1, "Prior compacted notes")),
        )
        val gateway = FakeGateway { request ->
            if (request.maxOutputTokens != null) {
                ModelResponse("Decisions and details from earlier turns.", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            historyReader = reader,
            summaryStore = summaries,
            modelGateway = gateway,
            budgetProvider = DefaultModelContextBudgetProvider(
                ContextBudget(
                    contextWindowTokens = 2_000,
                    outputReserveTokens = 200,
                    safetyMarginTokens = 100,
                    compressionTriggerRatio = 0.5,
                ),
            ),
        )

        val compiled = compiler.compile(request(), emptyList())
        val messageText = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue("At least one compacted range should be saved", summaries.entries.isNotEmpty())
        assertTrue("Compaction should retain turn coverage", summaries.entries.first().toTurnInclusive >= 1)
        assertTrue("Existing summary is explicitly replaced", summaries.candidates.any { "prior" in it.replacesSummaryIds })
        assertTrue(messageText.contains("U-7"))
        assertTrue(messageText.contains("U-8"))
        assertFalse(messageText.contains("U-1 " + "a".repeat(180)))
        assertTrue(compiled.estimatedInputTokens <= ContextBudget(2_000, 200, 100, 0.5).inputLimitTokens)
        assertEquals(100L, reader.requests.first().upperBoundExclusive)
    }

    @Test
    fun preservesHistoryBetweenCompactionTargetAndTrigger() = kotlinx.coroutines.runBlocking {
        val store = FakeSummaryStore()
        val gateway = FakeGateway { ModelResponse("", ModelFinishReason.STOP) }
        val marker = "below-trigger-preserved"
        val records = listOf(
            HistoryRecord("u-large", 1, 0, HistoryRole.USER, "$marker-user " + "u".repeat(180_000), HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-large", 1, 1, HistoryRole.ASSISTANT, "$marker-assistant " + "a".repeat(180_000), HistoryMessageStatus.COMPLETE),
        )

        val compiled = ContextCompiler(
            FakeHistoryReader(records),
            store,
            gateway,
        ).compile(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }
        val budget = ContextBudget()

        assertTrue(compiled.estimatedInputTokens > budget.effectiveCompactionTargetTokens)
        assertTrue(compiled.estimatedInputTokens < budget.compressionTriggerTokens)
        assertTrue(compiled.estimatedInputTokens <= budget.inputLimitTokens)
        assertTrue(text.contains("$marker-user"))
        assertTrue(text.contains("$marker-assistant"))
        assertTrue(store.candidates.isEmpty())
        assertEquals(0, gateway.calls)
    }

    @Test
    fun actualContextLimitRecoveryCanPruneBelowTarget() = kotlinx.coroutines.runBlocking {
        val budget = ContextBudget(
            contextWindowTokens = 20_000,
            outputReserveTokens = 2_000,
            safetyMarginTokens = 0,
            compressionTriggerRatio = 1.0,
            recentCompleteTurnsToKeep = 0,
        )
        val marker = "server-rejected-context"
        val summaryStore = FakeSummaryStore()
        val gateway = FakeGateway { modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                ModelResponse("oversized " + "s".repeat(20_000), ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            FakeHistoryReader(
                listOf(
                    HistoryRecord("u-large", 1, 0, HistoryRole.USER, "$marker-user " + "u".repeat(20_000), HistoryMessageStatus.COMPLETE),
                    HistoryRecord("a-large", 1, 1, HistoryRole.ASSISTANT, "$marker-assistant " + "a".repeat(20_000), HistoryMessageStatus.COMPLETE),
                ),
            ),
            summaryStore,
            gateway,
            DefaultModelContextBudgetProvider(budget),
        )

        val compiled = compiler.recoverAfterContextLimit(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue(compiled.estimatedInputTokens <= budget.effectiveCompactionTargetTokens)
        assertFalse(text.contains(marker))
        assertTrue(summaryStore.candidates.isEmpty())
        assertTrue(gateway.calls > 0)
    }

    @Test
    fun excludesInterruptedAndOutOfBoundTurnsFromModelContext() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(2).filterNot { it.turnSequence == 2L && it.role == HistoryRole.ASSISTANT } +
            HistoryRecord("interrupted", 2, 1, HistoryRole.ASSISTANT, "unfinished-secret", HistoryMessageStatus.INTERRUPTED)
        val reader = FakeHistoryReader(records)
        val compiler = compiler(reader, FakeSummaryStore(), FakeGateway { ModelResponse("", ModelFinishReason.STOP) })

        val compiled = compiler.compile(request(upperBound = 2), emptyList())
        val text = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }

        assertTrue(text.contains("U-1"))
        assertFalse(text.contains("U-2"))
        assertFalse(text.contains("unfinished-secret"))
        assertEquals(2L, reader.requests.single().upperBoundExclusive)
    }

    @Test
    fun retainsUnansweredInputsButExcludesInterruptedAssistantText() = kotlinx.coroutines.runBlocking {
        val records = listOf(
            HistoryRecord("u-silent", 1, 0, HistoryRole.USER, "successful silent input", HistoryMessageStatus.COMPLETE, successfulSilence = true),
            HistoryRecord("u-pending", 2, 0, HistoryRole.USER, "pending input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-pending", 2, 1, HistoryRole.ASSISTANT, "pending draft", HistoryMessageStatus.INTERRUPTED),
            HistoryRecord("u-replied", 3, 0, HistoryRole.USER, "replied input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-replied", 3, 1, HistoryRole.ASSISTANT, "durably accepted reply", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-later-failed", 3, 2, HistoryRole.ASSISTANT, "unfinished later reply", HistoryMessageStatus.INTERRUPTED),
            HistoryRecord("u-failed", 4, 0, HistoryRole.USER, "failed input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-failed", 4, 1, HistoryRole.ASSISTANT, "failed attempt", HistoryMessageStatus.INTERRUPTED),
            HistoryRecord("u-stopped", 5, 0, HistoryRole.USER, "stopped input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-stopped", 5, 1, HistoryRole.ASSISTANT, "stopped draft", HistoryMessageStatus.STOPPED),
            HistoryRecord("u-cancelled", 6, 0, HistoryRole.USER, "cancelled input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-cancelled", 6, 1, HistoryRole.ASSISTANT, "cancelled draft", HistoryMessageStatus.INTERRUPTED),
        )

        val compiled = compiler(FakeHistoryReader(records), FakeSummaryStore(), FakeGateway { ModelResponse("", ModelFinishReason.STOP) })
            .compile(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue(text.contains("successful silent input"))
        assertTrue(text.contains("pending input"))
        assertTrue(text.contains("replied input"))
        assertTrue(text.contains("durably accepted reply"))
        assertFalse(text.contains("pending draft"))
        assertFalse(text.contains("unfinished later reply"))
        assertTrue(text.contains("failed input"))
        assertFalse(text.contains("failed attempt"))
        val userText = compiled.messages.filter { it.role == ModelRole.USER }.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>().joinToString("\n") { it.value }
        val assistantText = compiled.messages.filter { it.role == ModelRole.ASSISTANT }.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>().joinToString("\n") { it.value }
        assertTrue(userText.contains("stopped input"))
        assertTrue(userText.contains("cancelled input"))
        assertTrue(userText.contains("failed input"))
        assertFalse(assistantText.contains("stopped draft"))
        assertFalse(assistantText.contains("cancelled draft"))
        assertFalse(assistantText.contains("failed attempt"))
        assertTrue(compiled.includedUnansweredUserInputTurnSequences.containsAll(setOf(4L, 5L, 6L)))
    }

    @Test
    fun compressionStopsAtUnansweredTurnBetweenSparseAnsweredTurns() = kotlinx.coroutines.runBlocking {
        val records = listOf(
            HistoryRecord("u-10", 10, 0, HistoryRole.USER, "answered sparse input " + "a".repeat(500), HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-10", 10, 1, HistoryRole.ASSISTANT, "answered sparse reply", HistoryMessageStatus.COMPLETE),
            HistoryRecord("u-40", 40, 0, HistoryRole.USER, "unanswered sparse fact", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-40-draft", 40, 1, HistoryRole.ASSISTANT, "uncommitted sparse draft", HistoryMessageStatus.INTERRUPTED),
            HistoryRecord("u-90", 90, 0, HistoryRole.USER, "later answered sparse input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-90", 90, 1, HistoryRole.ASSISTANT, "later answered sparse reply", HistoryMessageStatus.COMPLETE),
        )
        val store = FakeSummaryStore()
        var summarySource = ""
        val gateway = FakeGateway { modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                summarySource = modelRequest.messages.flatMap { it.content }
                    .filterIsInstance<ModelContentPart.Text>()
                    .joinToString("\n") { it.value }
                ModelResponse("summary of prior answer", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            FakeHistoryReader(records),
            store,
            gateway,
            DefaultModelContextBudgetProvider(ContextBudget(recentCompleteTurnsToKeep = 0)),
        )

        val compiled = compiler.compile(request(), emptyList(), forceCompaction = true)
        val contextText = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue(contextText.contains("unanswered sparse fact"))
        assertFalse(contextText.contains("uncommitted sparse draft"))
        assertTrue(contextText.contains("later answered sparse input"))
        assertTrue(contextText.contains("later answered sparse reply"))
        assertTrue(summarySource.contains("answered sparse input"))
        assertFalse(summarySource.contains("unanswered sparse fact"))
        assertFalse(summarySource.contains("later answered sparse input"))
        assertEquals(1, store.candidates.size)
        assertEquals(10L, store.candidates.single().toTurnInclusive)
    }

    @Test
    fun existingSummaryThatCoversUnansweredSparseTurnDoesNotMaskRawFact() = kotlinx.coroutines.runBlocking {
        val records = listOf(
            HistoryRecord("u-10", 10, 0, HistoryRole.USER, "answered sparse input", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-10", 10, 1, HistoryRole.ASSISTANT, "answered sparse reply", HistoryMessageStatus.COMPLETE),
            HistoryRecord("u-90", 90, 0, HistoryRole.USER, "unanswered sparse fact", HistoryMessageStatus.COMPLETE),
        )
        val store = FakeSummaryStore(
            listOf(HistorySummary("wide", "session-1", 10, 90, "stale summary masks pending fact")),
        )

        val compiled = compiler(
            FakeHistoryReader(records),
            store,
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
        ).compile(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue(text.contains("unanswered sparse fact"))
        assertFalse(text.contains("stale summary masks pending fact"))
    }

    @Test
    fun fallbackDropsAnsweredHistoryBeforeUnansweredFacts() = kotlinx.coroutines.runBlocking {
        val budget = ContextBudget(
            contextWindowTokens = 2_000,
            outputReserveTokens = 300,
            safetyMarginTokens = 200,
            recentCompleteTurnsToKeep = 0,
        )
        val compiler = ContextCompiler(
            FakeHistoryReader(
                listOf(
                    HistoryRecord("u-old", 1, 0, HistoryRole.USER, "old " + "o".repeat(1_000), HistoryMessageStatus.COMPLETE),
                    HistoryRecord("a-old", 1, 1, HistoryRole.ASSISTANT, "answer " + "a".repeat(1_000), HistoryMessageStatus.COMPLETE),
                    HistoryRecord("u-pending", 2, 0, HistoryRole.USER, "pending " + "p".repeat(400), HistoryMessageStatus.COMPLETE),
                ),
            ),
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(budget),
            CharacterTokenCounter(),
        )

        val compiled = compiler.compile(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertTrue(text.contains("pending " + "p".repeat(400)))
        assertFalse(text.contains("old " + "o".repeat(1_000)))
        assertTrue(compiled.estimatedInputTokens <= budget.inputLimitTokens)
    }

    @Test
    fun oversizedUnansweredInputFailsInsteadOfBeingSilentlyDiscarded() = kotlinx.coroutines.runBlocking {
        val budget = ContextBudget(
            contextWindowTokens = 2_000,
            outputReserveTokens = 300,
            safetyMarginTokens = 200,
            recentCompleteTurnsToKeep = 0,
        )
        val compiler = ContextCompiler(
            FakeHistoryReader(
                listOf(HistoryRecord("u-pending", 1, 0, HistoryRole.USER, "x".repeat(1_800), HistoryMessageStatus.COMPLETE)),
            ),
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(budget),
            CharacterTokenCounter(),
        )

        try {
            compiler.compile(request(), emptyList())
            throw AssertionError("Expected required unanswered input to exceed the hard context budget")
        } catch (_: ContextLimitExceededException) {
            // An unanswered user fact remains required even when it exceeds the effective input limit.
        }
    }

    @Test
    fun smallWindowBoundsSummaryInputAndOutputBudgets() = kotlinx.coroutines.runBlocking {
        val budget = ContextBudget(
            contextWindowTokens = 1_000,
            outputReserveTokens = 100,
            safetyMarginTokens = 100,
            compressionTriggerRatio = 1.0,
            recentCompleteTurnsToKeep = 0,
            maxSummaryOutputTokens = 4_096,
        )
        val counter = CharacterTokenCounter()
        val summaryRequests = mutableListOf<ModelRequest>()
        val gateway = FakeGateway { modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                summaryRequests += modelRequest
                ModelResponse("Short summary.", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            FakeHistoryReader(completeTurns(6)),
            FakeSummaryStore(),
            gateway,
            DefaultModelContextBudgetProvider(budget),
            counter,
        )

        compiler.compile(request(), emptyList(), forceCompaction = true)

        assertTrue(summaryRequests.isNotEmpty())
        assertTrue(summaryRequests.all { it.maxOutputTokens!! <= budget.outputReserveTokens })
        assertTrue(summaryRequests.all { counter.estimate(it.messages, it.tools) <= budget.inputLimitTokens })
    }

    @Test
    fun excludesAnyTurnContainingATruncatedRecord() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(2).map { record ->
            if (record.messageId == "u-2") record.copy(text = "partial-secret", truncated = true) else record
        }
        val compiled = compiler(FakeHistoryReader(records), FakeSummaryStore(), FakeGateway { ModelResponse("", ModelFinishReason.STOP) })
            .compile(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }

        assertTrue(text.contains("U-1"))
        assertFalse(text.contains("partial-secret"))
        assertFalse(text.contains("U-2"))
    }

    @Test
    fun truncatedLaterReplyKeepsTheWholeTurnOutOfRawContext() = kotlinx.coroutines.runBlocking {
        val records = listOf(
            HistoryRecord("u-2", 2, 0, HistoryRole.USER, "U-2", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-2-1", 2, 1, HistoryRole.ASSISTANT, "accepted reply one", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-2-2", 2, 2, HistoryRole.ASSISTANT, "truncated accepted reply two", HistoryMessageStatus.COMPLETE, truncated = true),
            HistoryRecord("u-3", 3, 0, HistoryRole.USER, "U-3", HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-3", 3, 1, HistoryRole.ASSISTANT, "A-3", HistoryMessageStatus.COMPLETE),
        )
        val compiled = compiler(FakeHistoryReader(records), FakeSummaryStore(), FakeGateway { ModelResponse("", ModelFinishReason.STOP) })
            .compile(request(), emptyList())
        val text = compiled.messages.flatMap { it.content }
            .filterIsInstance<ModelContentPart.Text>()
            .joinToString("\n") { it.value }

        assertFalse(text.contains("U-2"))
        assertFalse(text.contains("accepted reply one"))
        assertFalse(text.contains("truncated accepted reply two"))
        assertTrue(text.contains("U-3"))
        assertTrue(text.contains("A-3"))
    }

    @Test
    fun truncatedLaterReplyCannotBeLostBySummarizingItsTurn() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(3) + HistoryRecord(
            "a-2-later",
            2,
            2,
            HistoryRole.ASSISTANT,
            "truncated accepted reply two",
            HistoryMessageStatus.COMPLETE,
            truncated = true,
        )
        val summaryInputs = mutableListOf<String>()
        val gateway = FakeGateway { modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                summaryInputs += modelRequest.messages.flatMap { it.content }
                    .filterIsInstance<ModelContentPart.Text>()
                    .joinToString("\n") { it.value }
                ModelResponse("Earlier complete turn summary.", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            FakeHistoryReader(records),
            FakeSummaryStore(),
            gateway,
            DefaultModelContextBudgetProvider(
                ContextBudget(recentCompleteTurnsToKeep = 1),
            ),
        )

        compiler.compile(request(), emptyList(), forceCompaction = true)

        val source = summaryInputs.single()
        assertTrue(source.contains("Turn 1"))
        assertFalse(source.contains("Turn 2"))
        assertFalse(source.contains("accepted reply one"))
        assertFalse(source.contains("truncated accepted reply two"))
    }

    @Test
    fun summarySourceStopsBeforeTruncatedTurn() = kotlinx.coroutines.runBlocking {
        val records = completeTurns(8)
            .filterNot { it.messageId == "a-5" }
            .map { record ->
                when (record.messageId) {
                    "u-4" -> record.copy(text = "partial-secret", truncated = true)
                    "a-6" -> record.copy(text = "unfinished-secret", status = HistoryMessageStatus.INTERRUPTED)
                    else -> record
                }
            }
        val summaryInputs = mutableListOf<String>()
        val gateway = FakeGateway { modelRequest ->
            if (modelRequest.maxOutputTokens != null) {
                summaryInputs += modelRequest.messages
                    .flatMap { it.content }
                    .filterIsInstance<ModelContentPart.Text>()
                    .joinToString("\n") { it.value }
                ModelResponse("Summary of complete turn 7.", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            FakeHistoryReader(records),
            FakeSummaryStore(),
            gateway,
            DefaultModelContextBudgetProvider(
                ContextBudget(
                    contextWindowTokens = 2_000,
                    outputReserveTokens = 100,
                    safetyMarginTokens = 100,
                    compressionTriggerRatio = 0.8,
                    recentCompleteTurnsToKeep = 1,
                ),
            ),
        )

        compiler.compile(request(), emptyList(), forceCompaction = true)

        val summaryInput = summaryInputs.single()
        assertTrue(summaryInput.contains("U-1"))
        assertTrue(summaryInput.contains("A-1"))
        assertFalse(summaryInput.contains("U-7"))
        assertFalse(summaryInput.contains("A-7"))
        assertFalse(summaryInput.contains("partial-secret"))
        assertFalse(summaryInput.contains("unfinished-secret"))
        assertFalse(summaryInput.contains("U-5"))
        assertFalse(summaryInput.contains("U-6"))
    }

    @Test
    fun pagesCanSplitATurnButAReadLimitDoesNotPromoteItsPartialFrontier() = kotlinx.coroutines.runBlocking {
        val newestPage = HistoryReadPage(
            records = listOf(HistoryRecord("a-2", 2, 1, HistoryRole.ASSISTANT, "A-2", HistoryMessageStatus.COMPLETE)),
            continuation = com.elymbot.core.contract.HistoryCursor(2, 1),
            hasMore = true,
        )
        val olderPage = HistoryReadPage(
            records = listOf(
                HistoryRecord("u-1", 1, 0, HistoryRole.USER, "U-1", HistoryMessageStatus.COMPLETE),
                HistoryRecord("a-1", 1, 1, HistoryRole.ASSISTANT, "A-1", HistoryMessageStatus.COMPLETE),
                HistoryRecord("u-2", 2, 0, HistoryRole.USER, "U-2", HistoryMessageStatus.COMPLETE),
            ),
            continuation = null,
            hasMore = false,
        )
        val completeReader = FixedPageHistoryReader(listOf(newestPage, olderPage))
        val completeCompiler = ContextCompiler(
            completeReader,
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(maxHistoryPages = 2, historyPageSize = 3)),
        )
        val complete = completeCompiler.compile(request(), emptyList())
        val completeText = complete.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }

        assertTrue(completeText.contains("U-2"))
        assertTrue(completeText.contains("A-2"))
        assertEquals(2, completeReader.requests.size)
        assertEquals(HistoryDirection.NEWEST_TO_OLDEST, completeReader.requests.first().direction)

        val limitedReader = FixedPageHistoryReader(listOf(newestPage))
        val limitedCompiler = ContextCompiler(
            limitedReader,
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(maxHistoryPages = 1, historyPageSize = 1)),
        )
        val limited = limitedCompiler.compile(request(), emptyList())
        val limitedText = limited.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }

        assertFalse(limitedText.contains("A-2"))
        assertFalse(limitedText.contains("U-2"))
    }

    @Test
    fun summaryFailureKeepsPersistedSummaryAndFallsBackToRawHistory() = kotlinx.coroutines.runBlocking {
        val oldSummary = HistorySummary("old", "session-1", 1, 1, "Existing useful summary")
        val store = FakeSummaryStore(listOf(oldSummary))
        val gateway = FakeGateway { throw IllegalStateException("summary endpoint unavailable") }
        val compiler = ContextCompiler(
            FakeHistoryReader(completeTurns(10)),
            store,
            gateway,
            DefaultModelContextBudgetProvider(ContextBudget(1_000, 100, 100, 0.5)),
        )

        compiler.compile(request(), emptyList())

        assertEquals(listOf(oldSummary), store.entries)
        assertTrue(gateway.calls > 0)
    }

    @Test
    fun laterToolBatchCanTriggerAnotherCompaction() = kotlinx.coroutines.runBlocking {
        val reader = FakeHistoryReader(completeTurns(8))
        val store = FakeSummaryStore()
        val gateway = FakeGateway { request ->
            if (request.maxOutputTokens != null) {
                ModelResponse("Short retained decisions.", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            reader,
            store,
            gateway,
            DefaultModelContextBudgetProvider(ContextBudget(2_000, 200, 100, 0.5)),
        )
        compiler.compile(request(), emptyList())
        reader.records = completeTurns(10)
        val earlierBatch = listOf(
            ModelMessage(
                ModelRole.ASSISTANT,
                content = listOf(ModelContentPart.Text("Checking older records.")),
                toolCalls = listOf(com.elymbot.core.contract.ModelToolCall("tool-1", "search", "{}")),
            ),
            ModelMessage(
                ModelRole.TOOL,
                content = listOf(ModelContentPart.Text("tool result " + "r".repeat(2_700))),
                toolCallId = "tool-1",
            ),
        )

        compiler.compile(request(), emptyList(), activeToolBatches = listOf(earlierBatch))

        assertTrue("The later complete tool batch should trigger a new summary pass", store.candidates.size >= 2)
    }

    @Test
    fun summarizesOlderClosedToolBatchesAndRetainsNewestCallResultPair() = kotlinx.coroutines.runBlocking {
        val budget = ContextBudget(
            contextWindowTokens = 1_250,
            outputReserveTokens = 100,
            safetyMarginTokens = 100,
            compressionTriggerRatio = 1.0,
            maxSummaryOutputTokens = 100,
        )
        var summaryRequest: ModelRequest? = null
        val gateway = FakeGateway { request ->
            if (request.maxOutputTokens != null) {
                summaryRequest = request
                ModelResponse("Earlier results were summarized.", ModelFinishReason.STOP)
            } else {
                ModelResponse("", ModelFinishReason.STOP)
            }
        }
        val compiler = ContextCompiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            gateway,
            DefaultModelContextBudgetProvider(budget),
            CharacterTokenCounter(),
        )
        val batches = listOf(
            closedBatch("call-1", "old-private-one".repeat(30)),
            closedBatch("call-2", "old-private-two".repeat(30)),
            closedBatch("call-3", "latest-result".repeat(20)),
        )

        val compiled = compiler.compile(request(), emptyList(), activeToolBatches = batches)
        val toolCalls = compiled.messages.flatMap { it.toolCalls }
        val toolResults = compiled.messages.filter { it.role == ModelRole.TOOL }
        val text = compiled.messages.flatMap { it.content }.filterIsInstance<ModelContentPart.Text>().joinToString { it.value }

        assertTrue(compiled.droppedToolBatchCount >= 1)
        assertEquals(
            "estimated=${compiled.estimatedInputTokens}, target=${budget.effectiveCompactionTargetTokens}, dropped=${compiled.droppedToolBatchCount}",
            "Earlier results were summarized.",
            compiled.toolBatchSummary,
        )
        assertTrue(text.contains("Earlier results were summarized."))
        assertFalse(text.contains("old-private-one"))
        assertFalse(text.contains("old-private-two"))
        assertTrue(text.contains("latest-result"))
        assertEquals(listOf("call-3"), toolCalls.map { it.callId })
        assertEquals(listOf("call-3"), toolResults.map { it.toolCallId })
        assertTrue(compiled.estimatedInputTokens <= budget.inputLimitTokens)
        assertEquals(100, summaryRequest?.maxOutputTokens)
    }

    @Test
    fun contextLimitDoesNotSplitOrDiscardNewestUnclosedToolBatch() = kotlinx.coroutines.runBlocking {
        val budget = ContextBudget(
            contextWindowTokens = 500,
            outputReserveTokens = 100,
            safetyMarginTokens = 100,
            compressionTriggerRatio = 1.0,
            maxSummaryOutputTokens = 40,
        )
        val compiler = ContextCompiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(budget),
            CharacterTokenCounter(),
        )
        val unclosed = listOf(
            ModelMessage(
                ModelRole.ASSISTANT,
                content = emptyList(),
                toolCalls = listOf(
                    com.elymbot.core.contract.ModelToolCall(
                        "call-latest",
                        "search",
                        "{\"query\":\"${"x".repeat(400)}\"}",
                    ),
                ),
            ),
        )

        try {
            compiler.compile(request(), emptyList(), activeToolBatches = listOf(unclosed))
            throw AssertionError("An unclosed batch must not be split or silently discarded")
        } catch (_: ContextLimitExceededException) {
            // The required newest tool batch remains atomic when no valid compression is possible.
        }
    }

    @Test
    fun requiredPersonaAndCurrentInputFailWhenTheyAloneExceedHardBudget() = kotlinx.coroutines.runBlocking {
        val compiler = ContextCompiler(
            FakeHistoryReader(emptyList()),
            FakeSummaryStore(),
            FakeGateway { ModelResponse("", ModelFinishReason.STOP) },
            DefaultModelContextBudgetProvider(ContextBudget(100, 20, 20, 0.8)),
        )
        val oversized = request().copy(persona = PersonaPrompt("p", "Persona", "p".repeat(400)))

        try {
            compiler.compile(oversized, emptyList())
            throw AssertionError("Expected context overflow")
        } catch (_: ContextLimitExceededException) {
            // The required persona and current input are never silently clipped.
        }
    }

    private fun compiler(reader: FakeHistoryReader, store: FakeSummaryStore, gateway: FakeGateway) = ContextCompiler(
        reader,
        store,
        gateway,
        DefaultModelContextBudgetProvider(ContextBudget(2_000, 100, 100, 0.8)),
    )

    private fun request(upperBound: Long = 100) = AgentRequest(
        sessionId = "session-1",
        executionId = "execution-1",
        attemptId = "attempt-1",
        turnSequence = upperBound,
        historyUpperBoundExclusive = upperBound,
        persona = PersonaPrompt("persona-1", "Persona", "Respond helpfully."),
        primaryModel = ModelSelection(
            ModelReference("service-1", "model-1"),
            ModelCapabilityReport(
                ModelReference("service-1", "model-1"),
                CapabilityStatus.SUPPORTED,
                CapabilityStatus.SUPPORTED,
                CapabilityStatus.SUPPORTED,
            ),
        ),
        currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("Current question"))),
        toolScope = ToolScope.PERSONA_SESSION,
        replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(emptyList()) },
    )

    private fun operationRequest(
        upperBound: Long = 100,
        model: ModelReference? = ModelReference("service-1", "model-1"),
    ) = ContextOperationRequest(
        sessionId = "session-1",
        historyUpperBoundExclusive = upperBound,
        model = model,
        persona = PersonaPrompt("persona-1", "Persona", "Respond helpfully."),
    )

    private fun completeTurns(count: Int): List<HistoryRecord> = (1..count).flatMap { turn ->
        listOf(
            HistoryRecord("u-$turn", turn.toLong(), 0, HistoryRole.USER, "U-$turn " + "a".repeat(180), HistoryMessageStatus.COMPLETE),
            HistoryRecord("a-$turn", turn.toLong(), 1, HistoryRole.ASSISTANT, "A-$turn " + "b".repeat(180), HistoryMessageStatus.COMPLETE),
        )
    }

    private class FakeHistoryReader(var records: List<HistoryRecord>) : HistoryReader {
        val requests = mutableListOf<HistoryReadRequest>()
        var beforeRead: ((Int) -> Unit)? = null

        override suspend fun read(request: HistoryReadRequest): HistoryReadPage {
            requests += request
            beforeRead?.invoke(requests.size)
            val filtered = records
                .filter { it.turnSequence < request.upperBoundExclusive }
                .sortedWith(compareBy(HistoryRecord::turnSequence, HistoryRecord::messageIndex))
            return HistoryReadPage(filtered, null, false)
        }
    }

    private class FixedPageHistoryReader(
        private val pages: List<HistoryReadPage>,
    ) : HistoryReader {
        val requests = mutableListOf<HistoryReadRequest>()
        private var index = 0

        override suspend fun read(request: HistoryReadRequest): HistoryReadPage {
            requests += request
            return pages[index++]
        }
    }

    private fun closedBatch(callId: String, result: String) = listOf(
        ModelMessage(
            ModelRole.ASSISTANT,
            content = listOf(ModelContentPart.Text("Checking $callId")),
            toolCalls = listOf(com.elymbot.core.contract.ModelToolCall(callId, "search", "{\"query\":\"$callId\"}")),
        ),
        ModelMessage(
            ModelRole.TOOL,
            content = listOf(ModelContentPart.Text(result)),
            toolCallId = callId,
        ),
    )

    private class CharacterTokenCounter : ContextTokenCounter {
        override fun estimate(messages: List<ModelMessage>, tools: List<com.elymbot.core.contract.ModelToolDefinition>): Int =
            messages.sumOf { message ->
                1 + message.content.sumOf { part ->
                    when (part) {
                        is ModelContentPart.Text -> part.value.length
                        is ModelContentPart.Image -> 10
                    }
                } + message.toolCalls.sumOf { call -> call.callId.length + call.name.length + call.argumentsJson.length }
            } + tools.sumOf { it.name.length + it.description.length + it.parametersJsonSchema.length }
    }

    private class FakeSummaryStore(initial: List<HistorySummary> = emptyList()) : HistorySummaryStore {
        val entries = initial.toMutableList()
        val candidates = mutableListOf<HistorySummaryCandidate>()
        var readHandler: (suspend (String, Long) -> List<HistorySummary>)? = null
        var commitHandler: ((HistorySummaryCandidate) -> SummaryCommitResult)? = null

        override suspend fun read(sessionId: String, upperBoundExclusive: Long): List<HistorySummary> =
            readHandler?.invoke(sessionId, upperBoundExclusive) ?: entries
                .filter { it.sessionId == sessionId && it.toTurnInclusive < upperBoundExclusive }

        override suspend fun commit(candidate: HistorySummaryCandidate): SummaryCommitResult {
            candidates += candidate
            commitHandler?.let { return it(candidate) }
            entries.removeAll { it.id in candidate.replacesSummaryIds }
            val summary = HistorySummary(
                "summary-${entries.size + 1}",
                candidate.sessionId,
                candidate.fromTurnInclusive,
                candidate.toTurnInclusive,
                candidate.text,
            )
            entries += summary
            return SummaryCommitResult.Committed(summary)
        }
    }

    private class FakeGateway(
        private val response: suspend (ModelRequest) -> ModelResponse,
    ) : ModelGateway {
        var calls = 0
        val requests = mutableListOf<ModelRequest>()

        override suspend fun listModels(serviceId: String): List<String> = emptyList()

        override suspend fun probe(model: ModelReference): ModelCapabilityReport = error("Not used")

        override suspend fun complete(request: ModelRequest): ModelResponse {
            calls += 1
            requests += request
            return response(request)
        }
    }
}
