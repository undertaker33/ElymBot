package com.elymbot.core.tool

import com.elymbot.core.contract.*
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.*
import org.junit.Test

class HistoryMaterialToolTest {
    private val context = ToolExecutionContext("main", 10, "attempt", 10, ToolScope.MAIN_SESSION, "execution")
    private val reader = object : AuthorizedHistoryMaterialReader {
        override suspend fun read(request: HistoryReadRequest) = HistoryReadPage(emptyList(), null, false)
        override suspend fun listHistorySessions(context: ToolExecutionContext) = listOf(HistoryMaterialSession("other", "Title"))
        override suspend fun readHistoryMaterial(context: ToolExecutionContext, request: HistoryReadRequest): HistoryMaterialPage? {
            if (request.sessionId != "other") return null
            val records = listOf(HistoryRecord("m1", 4, 0, HistoryRole.USER, "not a match", HistoryMessageStatus.COMPLETE))
            return HistoryMaterialPage(HistoryReadPage(records, HistoryCursor(4, 0), true), 20,
                mapOf("m1" to listOf(HistoryAttachmentInfo("a1", "text/plain", 5))), mapOf("m1" to 12))
        }
        override suspend fun listHistoryAttachments(context: ToolExecutionContext, sessionId: String, messageId: String, offset: Int, limit: Int) =
            HistoryAttachmentPage(listOf(HistoryAttachmentInfo("a1", "text/plain", 5)), 1)
        override suspend fun readHistoryAttachment(context: ToolExecutionContext, key: HistoryAttachmentKey): ModelContentPart? = when (key.attachmentId) {
            "text" -> ModelContentPart.Text(HISTORY_ATTACHMENT_IMAGE_AVAILABLE)
            "image" -> ModelContentPart.Image(byteArrayOf(1), "image/png")
            "long" -> ModelContentPart.Text("文".repeat(5_000))
            else -> null
        }
    }

    private suspend fun call(arguments: String): ToolExecutionResult = HistoryReadToolSource(reader)
        .execute(ModelToolCall("call", "HistoryRead", arguments), context) {}

    @Test fun queryReportsScannedRangeAndContinuationEvenWhenNoRecordMatches() = runBlocking {
        val result = Json.parseToJsonElement(call("""{"sessionId":"other","query":"needle"}""").content).jsonObject
        assertEquals(0, result.getValue("records").jsonArray.size)
        assertEquals("4", result.getValue("scannedFromTurn").jsonPrimitive.content)
        assertEquals("true", result.getValue("hasMore").jsonPrimitive.content)
        assertEquals("4", result.getValue("continuation").jsonObject.getValue("turnSequence").jsonPrimitive.content)
        assertEquals(ToolResultStatus.REJECTED, call("""{"sessionId":"forbidden"}""").status)
    }

    @Test fun attachmentsHaveBoundedMetadataAndTextCannotBecomeAnImageMarker() = runBlocking {
        val result = Json.parseToJsonElement(call("""{"sessionId":"other"}""").content).jsonObject
        val record = result.getValue("records").jsonArray.single().jsonObject
        assertEquals("12", record.getValue("attachmentCount").jsonPrimitive.content)
        assertEquals("1", record.getValue("nextAttachmentOffset").jsonPrimitive.content)
        val text = call("""{"sessionId":"other","messageId":"m1","attachmentId":"text","attachmentLimit":3}""")
        assertNotEquals(HISTORY_ATTACHMENT_IMAGE_AVAILABLE, text.content)
        val page = Json.parseToJsonElement(text.content).jsonObject
        assertEquals("3", page.getValue("nextOffset").jsonPrimitive.content)
        assertEquals(HISTORY_ATTACHMENT_IMAGE_AVAILABLE, call("""{"sessionId":"other","messageId":"m1","attachmentId":"image"}""").content)
        val list = Json.parseToJsonElement(call("""{"sessionId":"other","messageId":"m1","attachmentOffset":1,"attachmentLimit":2}""").content).jsonObject
        assertEquals("1", list.getValue("nextOffset").jsonPrimitive.content)
        val defaultPage = Json.parseToJsonElement(call("""{"sessionId":"other","messageId":"m1","attachmentId":"long"}""").content).jsonObject
        assertEquals("1024", defaultPage.getValue("nextOffset").jsonPrimitive.content)
        assertTrue(defaultPage.toString().toByteArray().size < 8 * 1024)
    }

    @Test fun materialPathsAndOperationsAreStrictlyParsed() {
        for (path in listOf("../secret", "/absolute", "a\\\\b", "a//b", ".")) {
            assertNull(MaterialFileToolSource.parse(MaterialFileToolKind.READ, """{"path":"$path"}"""))
        }
        assertNull(MaterialFileToolSource.parse(MaterialFileToolKind.MOVE, """{"path":"a","destination":"b","name":"c"}"""))
        assertNull(MaterialFileToolSource.parse(MaterialFileToolKind.CREATE, """{"name":"a","directory":true,"content":"x"}"""))
        assertEquals(MaterialFileRequest.Read(listOf("a.txt"), 12, 64),
            MaterialFileToolSource.parse(MaterialFileToolKind.READ, """{"path":"a.txt","offset":12,"limit":64}"""))
        assertEquals(MaterialFileRequest.Read(listOf("a.txt"), 0, 2_048),
            MaterialFileToolSource.parse(MaterialFileToolKind.READ, """{"path":"a.txt"}"""))
        assertEquals(MaterialFileRequest.Read(listOf("a.txt"), 2_048, 65_536),
            MaterialFileToolSource.parse(MaterialFileToolKind.READ, """{"path":"a.txt","offset":2048,"limit":65536}"""))
    }
}
