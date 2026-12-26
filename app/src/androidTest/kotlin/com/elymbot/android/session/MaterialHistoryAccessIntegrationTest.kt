package com.elymbot.android.session

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.elymbot.android.data.AppToolPermissionMatrix
import com.elymbot.android.data.MaterialArchiveKey
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.PlatformAssetImportResult
import com.elymbot.android.data.SessionHistoryAttachment
import com.elymbot.android.data.SessionHistoryMessage
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.core.agent.ReActAgentRuntime
import com.elymbot.core.context.ContextCompiler
import com.elymbot.core.contract.AgentEvent
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentRequest
import com.elymbot.core.contract.AgentTerminalStatus
import com.elymbot.core.contract.CapabilityStatus
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ModelCapabilityReport
import com.elymbot.core.contract.ModelContentPart
import com.elymbot.core.contract.ModelMessage
import com.elymbot.core.contract.ModelReference
import com.elymbot.core.contract.ModelRole
import com.elymbot.core.contract.ModelSelection
import com.elymbot.core.contract.ModelToolCall
import com.elymbot.core.contract.PersonaPrompt
import com.elymbot.core.contract.PlatformMediaReadResult
import com.elymbot.core.contract.ReplySubmissionResult
import com.elymbot.core.contract.ReplySubmitter
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class MaterialHistoryAccessIntegrationTest {
    @Test fun mainCanReadExactCrossSessionAttachmentsButDedicatedCannotCross() = runBlocking {
        val fixture = MaterialSessionHarness(ApplicationProvider.getApplicationContext())
        try {
            fixture.initialize(); fixture.selectTree()
            val session = MaterialConversationSeed.create(fixture)
            val first = MaterialConversationSeed.FIRST_MESSAGE
            val second = MaterialConversationSeed.SECOND_MESSAGE
            val firstId = MaterialConversationSeed.FIRST_ATTACHMENT
            val secondId = MaterialConversationSeed.SECOND_ATTACHMENT
            val archive = fixture.repository.materialArchive
            val firstAttachment = requireNotNull(fixture.history.message(session, first)).attachments.single()
            val secondAttachment = requireNotNull(fixture.history.message(session, second)).attachments.single()
            val multi = "fixture-multiple-attachments"
            check(fixture.history.appendMessage(SessionHistoryMessage(multi, session, MaterialConversationSeed.COUNT + 1L, 0,
                "USER", "HISTORY", "multiple attachments", 1_700_000_000_300L,
                attachments = listOf(firstAttachment.copy(id = "multi-first"), secondAttachment.copy(id = "multi-second")))))
            val conversation = requireNotNull(fixture.database.conversationDao().get(session))
            fixture.database.conversationDao().update(conversation.copy(nextTurnSequence = MaterialConversationSeed.COUNT + 2L))
            val firstKey = MaterialArchiveKey(session, MaterialCategory.ATTACHMENT, firstId, first)
            val secondKey = MaterialArchiveKey(session, MaterialCategory.ATTACHMENT, secondId, second)
            assertTrue(archive.inspect(firstKey) is MaterialResult.Success)
            assertTrue(archive.inspect(secondKey) is MaterialResult.Success)
            assertTrue(archive.inspect(firstKey.copy(messageId = second)) !is MaterialResult.Success)
            val around = (archive.page(session, MaterialCategory.CHAT, anchorMessageId = first, limit = 3) as MaterialResult.Success).value
            val tail = (archive.page(session, MaterialCategory.CHAT, limit = 50) as MaterialResult.Success).value
            assertTrue(around.anchorFound && around.hasAfter)
            assertTrue(around.lines.any { it.item.key.messageId == first && it.jsonl.contains(first) })
            assertTrue(tail.hasBefore)
            assertTrue(archive.page(session, MaterialCategory.CHAT, cursor = tail.before) is MaterialResult.Success)

            fixture.gateway.prepare(listOf(
                ModelToolCall("sessions", "HistoryRead", """{"listSessions":true}"""),
                ModelToolCall("history", "HistoryRead", """{"sessionId":"$session","fromTurn":3,"toTurn":3}"""),
                attachmentCall("first", session, first, firstId),
                attachmentCall("second", session, second, secondId),
                ModelToolCall("multi-list", "HistoryRead", """{"sessionId":"$session","messageId":"$multi"}"""),
                attachmentCall("multi-first", session, multi, "multi-first"),
                attachmentCall("multi-second", session, multi, "multi-second"),
                attachmentCall("wrong", session, second, firstId),
                attachmentCall("wrong-multi", session, multi, firstId),
            ))
            fixture.startTurn()
            assertEquals("COMPLETED", fixture.awaitTurn())
            val mainResults = fixture.gateway.results
            assertTrue(mainResults.getValue("sessions").contains(session))
            assertTrue(mainResults.getValue("history").contains(first))
            assertTrue(mainResults.getValue("first").contains(MaterialConversationSeed.FIRST_TEXT))
            assertTrue(mainResults.getValue("second").contains(MaterialConversationSeed.SECOND_TEXT))
            val listed = Json.parseToJsonElement(mainResults.getValue("multi-list")).jsonObject.getValue("attachments").jsonArray
                .map { it.jsonObject.getValue("attachmentId").jsonPrimitive.content }
            assertEquals(listOf("multi-first", "multi-second"), listed)
            assertTrue(mainResults.getValue("multi-first").contains(MaterialConversationSeed.FIRST_TEXT))
            assertTrue(mainResults.getValue("multi-second").contains(MaterialConversationSeed.SECOND_TEXT))
            assertTrue(mainResults.getValue("wrong").contains("unauthorized"))
            assertTrue(mainResults.getValue("wrong-multi").contains("The historical attachment is unavailable or unauthorized."))

            fixture.gateway.prepare(listOf(
                attachmentCall("own", session, first, firstId),
                ModelToolCall("cross", "HistoryRead", """{"sessionId":"main"}"""),
                ModelToolCall("cross-attachment", "HistoryRead", """{"sessionId":"main","messageId":"fixture-main-message"}"""),
            ))
            fixture.startTurn(session)
            assertEquals("COMPLETED", fixture.awaitTurn(session))
            val dedicatedResults = fixture.gateway.results
            assertTrue(dedicatedResults.getValue("own").contains(MaterialConversationSeed.FIRST_TEXT))
            assertTrue(dedicatedResults.getValue("cross").contains("unauthorized"))
            assertTrue(dedicatedResults.getValue("cross-attachment").contains("unauthorized"))
        } finally { fixture.close() }
    }

    @Test fun publicAndScheduledSourcesCannotAcquireOrdinaryFilePermissions() {
        val fileTools = listOf("core.material_list", "core.material_search", "core.material_read", "core.material_create",
            "core.material_modify", "core.material_move", "core.material_delete")
        for (tool in fileTools) {
            assertFalse(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, ToolPermissionSource.PLATFORM_OTHER, "public", tool))
            assertFalse(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, ToolPermissionSource.PLATFORM_OTHER, null, tool))
            assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(
                ToolPermissionKey(tool, ToolPermissionSource.SCHEDULED), emptyMap()))
        }
        assertTrue(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, ToolPermissionSource.PLATFORM_OTHER, "public", "core.history-read"))
        assertFalse(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, ToolPermissionSource.PLATFORM_OTHER, null, "core.history-read"))
        assertEquals(ToolPermissionLevel.ALLOW, AppToolPermissionMatrix.effective(
            ToolPermissionKey("core.history-read", ToolPermissionSource.SCHEDULED), emptyMap()))
    }

    @Test fun scheduledTurnReadsOnlyCurrentHistoryWithoutAttachments() = runBlocking {
        val fixture = MaterialSessionHarness(ApplicationProvider.getApplicationContext())
        try {
            fixture.initialize()
            val other = fixture.service.newSession(MaterialSessionHarness.PERSONA)
            suspend fun seed(session: String, message: String, text: String): String {
                val bytes = "$text attachment".toByteArray(Charsets.UTF_8)
                val imported = fixture.assets.importPlatformMedia(session, "fixture.txt", 1024, "text/plain") { output ->
                    output.write(bytes)
                    PlatformMediaReadResult.Copied("text/plain", bytes.size.toLong())
                } as PlatformAssetImportResult.Stored
                val attachment = "$message-attachment"
                try {
                    check(fixture.history.appendMessage(SessionHistoryMessage(message, session, 1, 0, "USER", "HISTORY", text, 1,
                        attachments = listOf(SessionHistoryAttachment(attachment, imported.asset.relativePath, "text/plain", bytes.size.toLong())))))
                } finally { imported.asset.referenceLease?.close() }
                return attachment
            }
            val ownAttachment = seed("main", "scheduled-own", "scheduled local history")
            val otherAttachment = seed(other, "scheduled-other", "private other history")
            val conversations = fixture.database.conversationDao()
            val main = requireNotNull(conversations.getMain())
            conversations.update(main.copy(nextTurnSequence = 2))
            val dedicated = requireNotNull(conversations.get(other))
            conversations.update(dedicated.copy(nextTurnSequence = 2))
            fixture.gateway.prepare(listOf(
                ModelToolCall("list", "HistoryRead", """{"listSessions":true}"""),
                ModelToolCall("own", "HistoryRead", """{"sessionId":"main","fromTurn":1,"toTurn":1}"""),
                ModelToolCall("cross", "HistoryRead", """{"sessionId":"$other","fromTurn":1,"toTurn":1}"""),
                attachmentCall("own-attachment", "main", "scheduled-own", ownAttachment),
                attachmentCall("cross-attachment", other, "scheduled-other", otherAttachment),
            ))
            // The fixture supplies the host's already-authorized scheduled context. The policy,
            // source classification, history reader and tool execution remain production code.
            val route = MessageRoute("scheduled-task", "fixture-run", actorId = "scheduler")
            val input = AgentMessage("scheduled-input", origin = route, segments = listOf(AgentMessageSegment.Text("Read history")))
            val policy = AppToolAccessPolicy(PluginRuntimeManager(fixture.context), fixture.permissions,
                originVisible = { context, source -> context.sessionId == "main" && context.inputMessage?.origin == route &&
                    context.isScheduledTurn && source == ToolPermissionSource.SCHEDULED },
                authorizeOrigin = { context, source -> context.sessionId == "main" && context.inputMessage?.origin == route &&
                    context.isScheduledTurn && toolPermissionSource(context) == source && source == ToolPermissionSource.SCHEDULED })
            val reader = AppHistoryMaterialReader(AppAuthorizedHistoryReader(fixture.history) { null }, fixture.history,
                fixture.repository.materialArchive, fixture.database, { context ->
                    toolPermissionSource(context)?.takeIf { source ->
                        context.sessionId == "main" && context.inputMessage?.origin == route && context.isScheduledTurn &&
                            fixture.permissions.effective(ToolPermissionKey("core.history-read", source)) == ToolPermissionLevel.ALLOW
                    }
                }, MaterialDocumentProjection(fixture.context.cacheDir))
            val model = ModelReference("fixture-model", "test")
            val request = AgentRequest("main", "scheduled-execution", "scheduled-attempt", 2, 2,
                PersonaPrompt(MaterialSessionHarness.PERSONA, "Material fixture", ""),
                ModelSelection(model, ModelCapabilityReport(model, CapabilityStatus.SUPPORTED, CapabilityStatus.UNSUPPORTED, CapabilityStatus.SUPPORTED)),
                currentInput = ModelMessage(ModelRole.USER, listOf(ModelContentPart.Text("Read history"))),
                toolScope = ToolScope.MAIN_SESSION, inputMessage = input, isScheduledTurn = true,
                toolAccessPolicy = policy, replySubmitter = ReplySubmitter { ReplySubmissionResult.Accepted(listOf("reply")) })
            val runtime = ReActAgentRuntime(fixture.gateway, ContextCompiler(reader, fixture.history, fixture.gateway), reader)
            val events = runtime.run(request).toList()
            assertEquals(AgentTerminalStatus.COMPLETED, (events.last() as AgentEvent.Finished).status)
            assertTrue("HistoryRead must be advertised", "HistoryRead" in fixture.gateway.advertised)
            val results = fixture.gateway.results
            assertTrue(Json.parseToJsonElement(results.getValue("list")).jsonObject.getValue("sessions").jsonArray.isEmpty())
            val own = Json.parseToJsonElement(results.getValue("own")).jsonObject.getValue("records").jsonArray.single().jsonObject
            assertEquals("scheduled local history", own.getValue("text").jsonPrimitive.content)
            assertEquals("0", own.getValue("attachmentCount").jsonPrimitive.content)
            assertTrue(own.getValue("attachments").jsonArray.isEmpty())
            assertTrue(results.getValue("cross").contains("The history is unavailable or unauthorized."))
            for (id in listOf("own-attachment", "cross-attachment")) {
                assertTrue(results.getValue(id).contains("The historical attachment is unavailable or unauthorized."))
            }
            fixture.gateway.prepare(listOf(
                ModelToolCall("main-cross", "HistoryRead", """{"sessionId":"$other","fromTurn":1,"toTurn":1}"""),
                attachmentCall("main-own-attachment", "main", "scheduled-own", ownAttachment),
                attachmentCall("main-cross-attachment", other, "scheduled-other", otherAttachment),
            ))
            fixture.startTurn()
            assertEquals("COMPLETED", fixture.awaitTurn())
            val mainResults = fixture.gateway.results
            assertTrue(mainResults.getValue("main-cross").contains("private other history"))
            assertTrue(mainResults.getValue("main-own-attachment").contains("scheduled local history attachment"))
            assertTrue(mainResults.getValue("main-cross-attachment").contains("private other history attachment"))
        } finally { fixture.close() }
    }

    private fun attachmentCall(id: String, session: String, message: String, attachment: String) =
        ModelToolCall(id, "HistoryRead", """{"sessionId":"$session","messageId":"$message","attachmentId":"$attachment"}""")
}
