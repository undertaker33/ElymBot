package com.elymbot.android.session

import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.ToolPermissionStorage
import com.elymbot.android.runtime.pluginpackage.PluginToolAccessState
import com.elymbot.android.runtime.pluginpackage.ToolRuntimeAccess
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.*
import com.elymbot.core.tool.MaterialFileToolKind
import com.elymbot.core.tool.MaterialFileToolSource
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/** Exercises the production runtime, policy, file adapter and one-use confirmation queue offline. */
class MaterialAgentAuthorizationTest {
    @Test fun imageLocatorRechecksOriginalAndPermission() = runBlocking {
        val files = MaterialFileFixture().apply { add("image.png", "image-bytes", mime = "image/png") }
        var allowed = true
        val access = AppMaterialFileAccess(files, { _, _ ->
            (ToolPermissionSource.APP_MAIN to ToolPermissionLevel.ALLOW).takeIf { allowed }
        }, { _, _, _ -> false })
        val context = ToolExecutionContext("main", 1, "attempt", 1, ToolScope.MAIN_SESSION)
        val request = MaterialFileRequest.Read(listOf("image.png"), 0, 4096)
        val locator = access.execute(context, request).data!!.jsonObject.getValue("imageLocator").jsonPrimitive.content
        assertEquals("image-bytes", access.readMaterialImage(context, request, locator)?.bytes?.toString(Charsets.UTF_8))
        allowed = false
        assertNull(access.readMaterialImage(context, request, locator))
        allowed = true
        files.replace("image.png", "replacement")
        assertNull(access.readMaterialImage(context, request, locator))
    }

    @Test fun ordinaryFilesAreBoundedAndManagedAliasesCannotBeRead() = runBlocking {
        val files = MaterialFileFixture()
        files.add("a.txt", "a😀b")
        files.add("bad.txt", "needle")
        files.unreadable += "bad.txt"
        files.add("good.txt", "first\nneedle here")
        files.add("managed", category = com.elymbot.android.data.MaterialCategory.CHAT)
        files.add("other.txt", "private", session = "other-session")
        var allowRead = true
        val access = AppMaterialFileAccess(files, { _, id ->
            (ToolPermissionSource.APP_PERSONA to ToolPermissionLevel.ALLOW).takeIf { allowRead || id != "core.material_read" }
        }, { _, _, _ -> false })
        val context = ToolExecutionContext("persona", 1, "attempt", 1, ToolScope.PERSONA_SESSION)
        val list = access.execute(context, MaterialFileRequest.ListEntries(emptyList(), 0, 200))
        val listText = list.data.toString()
        assertFalse(listText.contains("managed")); assertFalse(listText.contains("other.txt"))
        assertEquals(MaterialFileStatus.UNAVAILABLE, access.execute(context, MaterialFileRequest.Read(listOf("managed"), 0, 4)).status)
        val first = access.execute(context, MaterialFileRequest.Read(listOf("a.txt"), 0, 4)).data!!.jsonObject
        assertEquals("a", first.getValue("text").jsonPrimitive.content)
        assertEquals("1", first.getValue("nextOffset").jsonPrimitive.content)
        val second = access.execute(context, MaterialFileRequest.Read(listOf("a.txt"), 1, 4)).data!!.jsonObject
        assertEquals("😀", second.getValue("text").jsonPrimitive.content)
        val search = access.execute(context, MaterialFileRequest.Search(emptyList(), "needle", true, null))
        assertEquals(MaterialFileStatus.SUCCESS, search.status)
        val result = search.data!!.jsonObject
        assertEquals("1", result.getValue("skipped").jsonPrimitive.content)
        assertEquals("true", result.getValue("truncated").jsonPrimitive.content)
        val hit = result.getValue("entries").jsonArray.single().jsonObject
        assertEquals("2", hit.getValue("line").jsonPrimitive.content)
        allowRead = false
        assertEquals(MaterialFileStatus.DENIED, access.execute(context, MaterialFileRequest.Search(emptyList(), "needle", true, null)).status)
    }

    @Test
    fun decisionsAreSequentialAndDeniedCallsHaveNoEffects() = runBlocking {
        val fixture = AgentFixture(listOf(
            ModelToolCall("modify", "MaterialModify", """{"path":"a.txt","content":"replacement"}"""),
            ModelToolCall("move", "MaterialMove", """{"path":"b.txt","destination":"folder"}"""),
            ModelToolCall("delete", "MaterialDelete", """{"path":"c.txt"}"""),
        ))
        val running = async { fixture.agent.run(fixture.request).toList() }
        try {
            val first = fixture.nextPrompt()
            assertEquals(MaterialOperation.MODIFY, first.operation)
            assertEquals("/a.txt", first.sourcePath)
            assertEquals("replacement", first.contentPreview)
            assertTrue(fixture.files.effects.isEmpty())
            assertTrue(fixture.queue.complete(first.id, false))
            assertFalse(fixture.queue.complete(first.id, true))
            val second = fixture.nextPrompt()
            assertEquals(MaterialOperation.MOVE, second.operation)
            assertEquals("/folder/b.txt", second.destinationPath)
            assertTrue(fixture.queue.complete(second.id, true))
            val third = fixture.nextPrompt()
            assertEquals(MaterialOperation.DELETE, third.operation)
            assertTrue(fixture.queue.complete(third.id, false))
            val events = withTimeout(10_000) { running.await() }
            assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
            assertEquals(listOf("move:b.txt"), fixture.files.effects)
            assertEquals("old a", fixture.files.text("a.txt"))
            assertEquals("old c", fixture.files.text("c.txt"))
            assertEquals(fixture.folder, fixture.files.parent("b.txt"))
            assertEquals(listOf("modify", "move", "delete"), fixture.closedCallIds)
            assertTrue(fixture.closedResults.getValue("modify").contains("DENIED"))
            assertTrue(fixture.closedResults.getValue("move").contains("SUCCESS"))
            assertTrue(fixture.closedResults.getValue("delete").contains("DENIED"))
        } finally { running.cancelAndJoin() }
    }

    @Test
    fun approvalRechecksPermissionOriginDocumentAndRoot() = runBlocking {
        for (change in listOf("none", "permission", "origin", "document", "root", "commit-permission", "commit-origin")) {
            val fixture = AgentFixture(listOf(ModelToolCall("modify", "MaterialModify", """{"path":"a.txt","content":"replacement"}""")))
            if (change == "commit-permission") fixture.files.beforeCommit = {
                fixture.permissions.set(ToolPermissionKey("core.material_modify", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.DENY)
            }
            if (change == "commit-origin") fixture.files.beforeCommit = { fixture.live = false }
            val running = async { fixture.agent.run(fixture.request).toList() }
            try {
                val prompt = fixture.nextPrompt()
                when (change) {
                    "permission" -> fixture.permissions.set(ToolPermissionKey("core.material_modify", ToolPermissionSource.APP_MAIN), ToolPermissionLevel.DENY)
                    "origin" -> fixture.live = false
                    "document" -> fixture.files.replace("a.txt", "external replacement")
                    "root" -> fixture.files.generation = "replacement-root"
                }
                assertTrue(fixture.queue.complete(prompt.id, true))
                withTimeout(10_000) { running.await() }
                assertEquals(change, if (change == "none") listOf("modify:a.txt") else emptyList<String>(), fixture.files.effects)
                assertTrue(fixture.queue.confirmations.value.isEmpty())
            } finally { running.cancelAndJoin() }
        }
    }

    @Test
    fun cancellationAndTimeoutRemovePendingDecisions() = runBlocking {
        val fixture = AgentFixture(listOf(ModelToolCall("delete", "MaterialDelete", """{"path":"c.txt"}""")))
        val running = async { fixture.agent.run(fixture.request).toList() }
        val prompt = fixture.nextPrompt()
        running.cancelAndJoin()
        assertTrue(fixture.queue.confirmations.value.isEmpty())
        assertFalse(fixture.queue.complete(prompt.id, true))
        assertTrue(fixture.files.effects.isEmpty())

        val queue = FileOperationApprovalQueue(timeoutMillis = 20)
        val root = (fixture.files.root() as com.elymbot.android.data.MaterialResult.Success).value
        val action = com.elymbot.android.data.MaterialAction(MaterialOperation.DELETE, root)
        assertFalse(queue.request("main", action, null))
        assertTrue(queue.confirmations.value.isEmpty())
    }

    private class AgentFixture(private val calls: List<ModelToolCall>) {
        val files = MaterialFileFixture()
        val folder = files.add("folder", directory = true)
        val permissions = AppToolPermissionStore(object : ToolPermissionStorage {
            private val values = mutableMapOf<String, String>()
            override fun read() = values.toMap()
            override fun write(key: String, value: String): Boolean { values[key] = value; return true }
        })
        val queue = FileOperationApprovalQueue()
        var live = true
        val closedCallIds = mutableListOf<String>()
        val closedResults = mutableMapOf<String, String>()
        private val noPlugins = object : ToolRuntimeAccess {
            override fun pluginToolDiscoverySnapshot() = emptyList<com.elymbot.android.runtime.pluginpackage.PluginToolRuntimeSnapshot>()
            override fun toolAccessState(identity: ToolInstallationIdentity) = PluginToolAccessState.UNAVAILABLE
            override fun activeToolDeclaration(identity: ToolInstallationIdentity, toolId: String): PluginToolDeclaration? = null
            override fun isToolConfigured(identity: ToolInstallationIdentity, toolId: String) = false
            override fun isPlatformInstallation(identity: ToolInstallationIdentity) = false
            override fun activePlatformPermissionScope(identity: ToolInstallationIdentity) = null
        }
        private val access = AppMaterialFileAccess(files, { context, id ->
            val source = toolPermissionSource(context)
            if (!live || source == null) null else {
                val level = permissions.effective(ToolPermissionKey(id, source))
                (source to level).takeIf { level == ToolPermissionLevel.ALLOW || level == ToolPermissionLevel.ASK }
            }
        }, { context, action, content -> queue.request(context.sessionId, action, content) })
        private val policy = AppToolAccessPolicy(noPlugins, permissions, originVisible = { _, _ -> live },
            authorizeOrigin = { _, _ -> live })
        private val gateway = object : ModelGateway {
            private var step = 0
            override suspend fun listModels(serviceId: String) = listOf("test")
            override suspend fun probe(model: ModelReference) = ModelCapabilityReport(model, CapabilityStatus.SUPPORTED,
                CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)
            override suspend fun complete(request: ModelRequest): ModelResponse = when (step++) {
                0 -> ModelResponse("", ModelFinishReason.TOOL_CALLS, calls)
                1 -> {
                    request.messages.filter { it.role == ModelRole.TOOL && it.toolCallId in calls.map { call -> call.callId } }.forEach {
                        val id = requireNotNull(it.toolCallId)
                        closedCallIds += id
                        closedResults[id] = (it.content.single() as ModelContentPart.Text).value
                    }
                    ModelResponse("", ModelFinishReason.TOOL_CALLS, listOf(ModelToolCall("reply", "reply", """{"messages":[{"text":"done"}]}""")))
                }
                else -> ModelResponse("", ModelFinishReason.STOP)
            }
        }
        private val history = HistoryReader { HistoryReadPage(emptyList(), null, false) }
        private val summaries = object : HistorySummaryStore {
            override suspend fun read(sessionId: String, upperBoundExclusive: Long) = emptyList<HistorySummary>()
            override suspend fun commit(candidate: HistorySummaryCandidate) = SummaryCommitResult.RejectedStaleCoverage
        }
        val agent = ReActAgentRuntime(gateway, ContextCompiler(history, summaries, gateway), history)
        private val route = MessageRoute("app", "main", actorId = "local-user")
        val request = AgentRequest(sessionId = "main", executionId = "execution", attemptId = "attempt", turnSequence = 1,
            historyUpperBoundExclusive = 1, persona = PersonaPrompt("p", "P", "Help."),
            primaryModel = ModelSelection(ModelReference("test", "test"), ModelCapabilityReport(ModelReference("test", "test"),
                CapabilityStatus.SUPPORTED, CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)),
            currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("test"))), toolScope = ToolScope.MAIN_SESSION,
            inputMessage = AgentMessage("input", origin = route, segments = listOf(AgentMessageSegment.Text("test"))),
            toolRegistrations = MaterialFileToolKind.entries.map { ToolRegistration(MaterialFileToolSource(it, access)) },
            toolAccessPolicy = policy, replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("reply")) },
            turnInitiator = AgentTurnInitiator(route, "input").withHostScheduledTaskManagementOrigin(ScheduledTaskManagementOrigin.APP_MAIN))

        init { files.add("a.txt", "old a"); files.add("b.txt", "old b"); files.add("c.txt", "old c") }

        suspend fun nextPrompt() = withTimeout(10_000) { queue.confirmations.first { it.isNotEmpty() }.first() }
    }
}
