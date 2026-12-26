package com.elymbot.android.ui

import androidx.compose.runtime.saveable.SaverScope
import com.elymbot.android.data.MaterialArchiveItem
import com.elymbot.android.data.MaterialArchiveKey
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialRef
import com.elymbot.android.data.MaterialSession
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterialSpaceLogicTest {
    private val saverScope = SaverScope { true }

    @Test
    fun classifyMaterialTypeMatchesCategoriesAndMediaMimeTypes() {
        assertEquals(MaterialTypeFilter.IMAGE, classifyMaterialType("image/jpeg", "photo.jpg", MaterialCategory.ATTACHMENT))
        assertEquals(MaterialTypeFilter.AUDIO, classifyMaterialType("audio/mp4", "wind.m4a", MaterialCategory.ATTACHMENT))
        assertEquals(MaterialTypeFilter.VIDEO, classifyMaterialType("video/mp4", "clip.mp4", MaterialCategory.USER_FILE))
        assertEquals(MaterialTypeFilter.DOCUMENT, classifyMaterialType("application/pdf", "guide.pdf", MaterialCategory.ATTACHMENT))
        assertEquals(MaterialTypeFilter.DOCUMENT, classifyMaterialType("text/markdown", "plan.md", MaterialCategory.WORKSPACE))
        assertEquals(MaterialTypeFilter.CHAT, classifyMaterialType("application/x-ndjson", "chat.jsonl", MaterialCategory.CHAT))
        assertEquals(MaterialTypeFilter.SUMMARY, classifyMaterialType("application/json", "sum.json", MaterialCategory.SUMMARY))
        assertEquals(MaterialTypeFilter.CHECKPOINT, classifyMaterialType("application/json", "cp.json", MaterialCategory.CHECKPOINT))
        assertEquals(MaterialTypeFilter.TOOL_RESULT, classifyMaterialType("application/json", "tool.json", MaterialCategory.TOOL_RESULT))
    }

    @Test
    fun validateMaterialNameRejectsInvalidAndDuplicateNames() {
        val siblings = listOf("notes.md", "Work")
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName("   ", siblings))
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName(".", siblings))
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName("..", siblings))
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName("a/b.txt", siblings))
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName("a\\b.txt", siblings))
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName("bad\nname.txt", siblings))
        assertEquals(MaterialNameValidation.INVALID, validateMaterialName("a".repeat(121), siblings))
        assertEquals(MaterialNameValidation.DUPLICATE, validateMaterialName("notes.md", siblings))
        assertEquals(MaterialNameValidation.VALID, validateMaterialName("notes.md", siblings, currentName = "notes.md"))
        assertEquals(MaterialNameValidation.VALID, validateMaterialName("new-note.md", siblings))
    }

    @Test
    fun parseSessionChatJsonlAndResolveDistinctMultiAttachmentAnchors() {
        val jsonl = listOf(
            """{"sessionId":"main","messageId":"m1","turnSequence":1,"messageIndex":0,"role":"USER","text":"First photo","createdAtEpochMillis":1000,"attachments":[{"id":"att-1","mimeType":"image/jpeg","size":1024}]}""",
            """{"sessionId":"main","messageId":"m2","turnSequence":1,"messageIndex":1,"role":"ASSISTANT","text":"Looks nice","createdAtEpochMillis":2000,"attachments":[]}""",
            """{"sessionId":"main","messageId":"m3","turnSequence":2,"messageIndex":0,"role":"USER","text":"Two files","createdAtEpochMillis":3000,"attachments":[{"id":"att-2a","mimeType":"application/pdf","size":2048},{"id":"att-2b","mimeType":"audio/mp4","size":512}]}""",
            "malformed-line-ignored",
        ).joinToString("\n")

        val records = parseSessionChatJsonl(jsonl)
        assertEquals(3, records.size)
        assertEquals(listOf("m1", "m2", "m3"), records.map { it.messageId })

        val anchor1 = resolveMaterialChatAnchor(records, anchorMessageId = "m1", anchorRecordId = "att-1")
        assertTrue(anchor1.requested)
        assertTrue(anchor1.anchorFound)
        assertEquals(0, anchor1.messageIndex)
        assertEquals("att-1", anchor1.matchedAttachmentId)

        val anchor2a = resolveMaterialChatAnchor(records, anchorMessageId = "m3", anchorRecordId = "att-2a")
        assertTrue(anchor2a.anchorFound)
        assertEquals(2, anchor2a.messageIndex)
        assertEquals("att-2a", anchor2a.matchedAttachmentId)

        val anchor2b = resolveMaterialChatAnchor(records, anchorMessageId = "m3", anchorRecordId = "att-2b")
        assertTrue(anchor2b.anchorFound)
        assertEquals(2, anchor2b.messageIndex)
        assertEquals("att-2b", anchor2b.matchedAttachmentId)

        // Missing messageId must NEVER fall back to the tail message.
        val missingMsg = resolveMaterialChatAnchor(records, anchorMessageId = "m999", anchorRecordId = "att-x")
        assertTrue(missingMsg.requested)
        assertFalse(missingMsg.anchorFound)
        assertNull(missingMsg.messageIndex)

        // Mismatched attachment recordId on an existing message with attachments reports anchorFound = false.
        val wrongAttachment = resolveMaterialChatAnchor(records, anchorMessageId = "m1", anchorRecordId = "att-2a")
        assertTrue(wrongAttachment.requested)
        assertFalse(wrongAttachment.anchorFound)
        assertNull(wrongAttachment.messageIndex)

        // No anchor requested leaves requested = false.
        val unanchored = resolveMaterialChatAnchor(records, anchorMessageId = null, anchorRecordId = null)
        assertFalse(unanchored.requested)
        assertFalse(unanchored.anchorFound)
        assertNull(unanchored.messageIndex)
    }

    @Test
    fun sortAndFilterMaterialNodesWorkConsistentlyAcrossSources() {
        val fileA = MaterialNode.File(
            MaterialEntry(
                ref = MaterialRef("r1", listOf("root", "d1")),
                path = listOf("beta.md"),
                name = "beta.md",
                mimeType = "text/markdown",
                category = MaterialCategory.USER_FILE,
                sessionId = null,
                size = 100,
                modifiedEpochMillis = 2000L,
            ),
        )
        val fileB = MaterialNode.ArchiveRecord(
            item = MaterialArchiveItem(
                key = MaterialArchiveKey("main", MaterialCategory.ATTACHMENT, "att-1", "m1"),
                label = "alpha.jpg",
                mimeType = "image/jpeg",
                modifiedEpochMillis = 5000L,
                size = 2048L,
            ),
            sessionTitle = "Trip Plan",
            sessionKind = "MAIN",
        )
        val chatNode = MaterialNode.SessionTranscript(
            session = MaterialSession("main", "Trip Plan", "MAIN", 9000L),
            messageCount = 4,
            latestModifiedEpochMillis = 9000L,
        )
        val nodes = listOf(fileA, fileB, chatNode)

        val byName = sortMaterialNodes(nodes, MaterialSortOrder.NAME, Locale.ROOT)
        assertEquals(listOf("alpha.jpg", "beta.md", "Trip Plan"), byName.map { it.displayName })

        val byModified = sortMaterialNodes(nodes, MaterialSortOrder.MODIFIED, Locale.ROOT)
        assertEquals(listOf("Trip Plan", "alpha.jpg", "beta.md"), byModified.map { it.displayName })

        val filtered = filterMaterialNodes(nodes, "trip")
        assertEquals(2, filtered.size)
        assertTrue(filtered.any { it.stableKey == fileB.stableKey })
        assertTrue(filtered.any { it.stableKey == chatNode.stableKey })
    }

    @Test
    fun parseArchiveRecordJsonFormats() {
        val summary = parseSummaryJson("""{"sessionId":"main","summaryId":"s1","fromTurnInclusive":1,"toTurnInclusive":4,"text":"Summary body"}""")
        assertEquals(1L, summary?.fromTurnInclusive)
        assertEquals(4L, summary?.toTurnInclusive)
        assertEquals("Summary body", summary?.text)

        val checkpoint = parseCheckpointJson("""{"sessionId":"main","checkpointId":"cp1","displayNumber":3,"boundaryTurnSequence":8,"createdAtEpochMillis":5000}""")
        assertEquals(3, checkpoint?.displayNumber)
        assertEquals(8L, checkpoint?.boundaryTurnSequence)

        val tool = parseToolResultJson("""{"sessionId":"main","id":"t1","toolName":"web_search","state":"SUCCEEDED","argumentsSummary":"q=test","resultSummary":"2 hits","result":"full body","resultAvailable":true}""")
        assertEquals("web_search", tool?.toolName)
        assertEquals("full body", tool?.resultText)
        assertTrue(tool?.resultAvailable == true)
    }

    @Test
    fun destinationNavigationAndSaverPreserveMaterialSpaceAndAnchoredChatRoute() {
        val settings = Destination(Page.Settings)
        val materialSpace = Destination(Page.MaterialSpace)
        val anchoredMainChat = Destination(
            page = Page.Chat,
            mainId = "main-1",
            backPages = listOf(Page.MaterialSpace),
            anchorMessageId = "msg-42",
            anchorRecordId = "att-7",
        )
        val anchoredDedicatedChat = Destination(
            page = Page.Chat,
            ownerId = "persona-1",
            sessionId = "session-9",
            backPages = listOf(Page.MaterialSpace),
            anchorMessageId = "msg-88",
            anchorRecordId = "att-9",
        )

        assertEquals(1, materialSpace.depth)
        assertEquals(2, anchoredMainChat.depth)
        assertEquals(2, anchoredDedicatedChat.depth)
        assertEquals(settings, materialSpace.back())
        assertEquals(materialSpace, anchoredMainChat.back())
        assertEquals(materialSpace, anchoredDedicatedChat.back())
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(settings, materialSpace))
        assertEquals(NavTransitionKind.Forward, resolveNavTransitionKind(materialSpace, anchoredMainChat))
        assertEquals(NavTransitionKind.Back, resolveNavTransitionKind(anchoredMainChat, anchoredMainChat.back(), returning = true))

        for (dest in listOf(materialSpace, anchoredMainChat, anchoredDedicatedChat)) {
            val saved = with(Destination.Saver) { saverScope.save(dest) }
            val restored = Destination.Saver.restore(checkNotNull(saved))
            assertEquals(dest, restored)
        }
    }
}
