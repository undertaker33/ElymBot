package com.elymbot.android.session

import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.core.contract.ModelToolCall
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class MaterialOrdinaryFileIntegrationTest {
    @Test fun ordinaryToolsUseSelectedTreeAndEveryNewMutationNeedsApproval() = runBlocking {
        val fixture = MaterialSessionHarness(ApplicationProvider.getApplicationContext())
        try {
            fixture.initialize(); fixture.selectTree()
            val files = fixture.documents.space.documents
            val root = (files.root() as MaterialResult.Success).value
            check(files.createDirectory(root.ref, "folder") { true } is MaterialResult.Success)
            val currentRoot = (files.root() as MaterialResult.Success).value
            check(files.createFile(currentRoot.ref, "source.txt", "text/plain", 100, { true }) {
                it.write("needle original".toByteArray())
            } is MaterialResult.Success)
            files.managedDirectory(fixture.documents.tree, MaterialCategory.CHAT, "main")
            val managed = (files.list((files.root() as MaterialResult.Success).value.ref) as MaterialResult.Success)
                .value.first { it.category == MaterialCategory.CHAT }
            fixture.gateway.prepare(listOf(
                ModelToolCall("list", "MaterialList", """{}"""),
                ModelToolCall("search", "MaterialSearch", """{"query":"needle","contents":true}"""),
                ModelToolCall("read", "MaterialRead", """{"path":"source.txt"}"""),
                ModelToolCall("create", "MaterialCreate", """{"path":"folder","name":"new.txt","directory":false,"content":"created"}"""),
                ModelToolCall("duplicate", "MaterialCreate", """{"path":"folder","name":"new.txt","directory":false,"content":"overwrite"}"""),
                ModelToolCall("managed", "MaterialList", """{"path":"${managed.name}"}"""),
                ModelToolCall("first", "MaterialModify", """{"path":"folder/new.txt","content":"first"}"""),
                ModelToolCall("second", "MaterialModify", """{"path":"folder/new.txt","content":"second"}"""),
            ))
            fixture.startTurn()
            val first = withTimeout(15_000) { fixture.service.fileOperationConfirmations.first { it.isNotEmpty() }.first() }
            assertEquals(MaterialOperation.MODIFY, first.operation)
            assertEquals("/folder/new.txt", first.sourcePath)
            assertEquals(PlatformUiActionResult.Completed, fixture.service.confirmFileOperation(first.id, true))
            val second = withTimeout(15_000) {
                fixture.service.fileOperationConfirmations.first { list -> list.firstOrNull()?.id?.let { it != first.id } == true }.first()
            }
            assertEquals(MaterialOperation.MODIFY, second.operation)
            val original = (files.resolve(listOf("folder", "new.txt")) as MaterialResult.Success).value
            assertEquals("first", fixture.documents.provider.bytes(original.ref.documentIds.last()).toString(Charsets.UTF_8))
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            check(fixture.service.setMediaSpace(fixture.documents.otherTree, flags))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.confirmFileOperation(second.id, true))
            assertEquals("COMPLETED", fixture.awaitTurn())
            assertTrue(files.resolve(listOf("folder", "new.txt")) !is MaterialResult.Success)
            assertEquals("first", fixture.documents.provider.bytes(original.ref.documentIds.last()).toString(Charsets.UTF_8))
            val results = fixture.gateway.results
            assertTrue(results.getValue("list").contains("source.txt"))
            assertTrue(!results.getValue("list").contains(managed.name))
            assertTrue(results.getValue("search").contains("needle"))
            assertTrue(results.getValue("read").contains("needle original"))
            assertTrue(results.getValue("create").contains("SUCCESS"))
            assertTrue(results.getValue("duplicate").contains("CONFLICT"))
            assertEquals("UNAVAILABLE", Json.parseToJsonElement(results.getValue("managed")).jsonObject.getValue("status").jsonPrimitive.content)
            assertTrue(results.getValue("second").contains("CONFLICT") || results.getValue("second").contains("DENIED"))
            check(fixture.service.setMediaSpace(fixture.documents.tree, flags))
            val restored = (files.resolve(listOf("folder", "new.txt")) as MaterialResult.Success).value
            assertEquals("first", fixture.documents.provider.bytes(restored.ref.documentIds.last()).toString(Charsets.UTF_8))
        } finally { fixture.close() }
    }

    @Test fun resetRemovesHistoricalAttachmentAuthority() = runBlocking {
        val fixture = MaterialSessionHarness(ApplicationProvider.getApplicationContext())
        try {
            fixture.initialize(); fixture.selectTree()
            val session = MaterialConversationSeed.create(fixture)
            fixture.service.send(session, "/reset", null)
            val page = (fixture.repository.materialArchive.page(session, MaterialCategory.CHAT,
                anchorMessageId = MaterialConversationSeed.FIRST_MESSAGE) as MaterialResult.Success).value
            assertTrue(!page.anchorFound)
            fixture.gateway.prepare(listOf(ModelToolCall("old", "HistoryRead",
                """{"sessionId":"$session","messageId":"${MaterialConversationSeed.FIRST_MESSAGE}","attachmentId":"${MaterialConversationSeed.FIRST_ATTACHMENT}"}""")))
            fixture.startTurn()
            assertEquals("COMPLETED", fixture.awaitTurn())
            assertTrue(fixture.gateway.results.getValue("old").contains("unauthorized"))
        } finally { fixture.close() }
    }
}
