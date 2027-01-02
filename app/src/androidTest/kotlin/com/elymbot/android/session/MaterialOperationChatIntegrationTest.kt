package com.elymbot.android.session

import androidx.activity.compose.setContent
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.filters.SdkSuppress
import com.elymbot.android.MainActivity
import com.elymbot.android.R
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.ui.ChatPage
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.PersonaCard
import com.elymbot.core.contract.ModelToolCall
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/** Runs the actual chat prompt against the host's pending decisions and SAF mutations. */
@SdkSuppress(minSdkVersion = 29)
class MaterialOperationChatIntegrationTest {
    @get:Rule val compose = createAndroidComposeRule<MainActivity>()

    @Test fun eachOperationCanBeDeclinedAndConfirmedFromChat() {
        val calls = listOf(
            ModelToolCall("modify-no", "MaterialModify", """{"path":"a.txt","content":"new bytes"}"""),
            ModelToolCall("modify-yes", "MaterialModify", """{"path":"a.txt","content":"new bytes"}"""),
            ModelToolCall("move-no", "MaterialMove", """{"path":"a.txt","destination":"folder"}"""),
            ModelToolCall("move-yes", "MaterialMove", """{"path":"a.txt","destination":"folder"}"""),
            ModelToolCall("rename-no", "MaterialMove", """{"path":"folder/a.txt","name":"b.txt"}"""),
            ModelToolCall("rename-yes", "MaterialMove", """{"path":"folder/a.txt","name":"b.txt"}"""),
            ModelToolCall("delete-no", "MaterialDelete", """{"path":"folder/b.txt"}"""),
            ModelToolCall("delete-yes", "MaterialDelete", """{"path":"folder/b.txt"}"""),
        )
        val fixture = MaterialSessionHarness(compose.activity.applicationContext, calls)
        try {
            runBlocking {
                fixture.initialize()
                fixture.selectTree()
                val files = fixture.documents.space.documents
                val root = (files.root() as MaterialResult.Success).value
                assertTrue(files.createDirectory(root.ref, "folder") { true } is MaterialResult.Success)
                val currentRoot = (files.root() as MaterialResult.Success).value
                assertTrue(files.createFile(currentRoot.ref, "a.txt", "text/plain", 100, { true }) {
                    it.write("old bytes".toByteArray())
                } is MaterialResult.Success)
            }
            val persona = PersonaCard(id = MaterialSessionHarness.PERSONA, name = "Material fixture")
            compose.activityRule.scenario.onActivity { activity ->
                val model = ElymBotViewModel(fixture.service)
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        ChatPage(model, persona, "main", persona.name, true, listOf(persona), {}, true, {}, {}, {}, {})
                    }
                }
            }
            runBlocking { fixture.startTurn() }
            val operations = listOf(MaterialOperation.MODIFY, MaterialOperation.MODIFY, MaterialOperation.MOVE,
                MaterialOperation.MOVE, MaterialOperation.RENAME, MaterialOperation.RENAME, MaterialOperation.DELETE, MaterialOperation.DELETE)
            val sources = listOf("/a.txt", "/a.txt", "/a.txt", "/a.txt", "/folder/a.txt", "/folder/a.txt", "/folder/b.txt", "/folder/b.txt")
            val destinations = listOf(null, null, "/folder/a.txt", "/folder/a.txt", "/folder/b.txt", "/folder/b.txt", null, null)
            val paths = listOf("a.txt", "a.txt", "a.txt", "a.txt", "folder/a.txt", "folder/a.txt", "folder/b.txt", "folder/b.txt")
            val contents = listOf("old bytes", "old bytes", "new bytes", "new bytes", "new bytes", "new bytes", "new bytes", "new bytes")
            var previous: String? = null
            for (index in operations.indices) {
                compose.waitUntil(15_000) {
                    fixture.service.fileOperationConfirmations.value.firstOrNull()?.id?.let { it != previous } == true
                }
                val prompt = fixture.service.fileOperationConfirmations.value.first()
                assertEquals(operations[index], prompt.operation)
                assertEquals(sources[index], prompt.sourcePath)
                assertEquals(destinations[index], prompt.destinationPath)
                assertEquals(if (operations[index] == MaterialOperation.MODIFY) "new bytes" else null, prompt.contentPreview)
                runBlocking { assertBytes(fixture, paths[index], contents[index]) }
                val activity = compose.activity
                compose.onNodeWithText(activity.getString(R.string.ms_op_confirm_title)).assertIsDisplayed()
                compose.onNodeWithText(activity.getString(R.string.ms_op_source, sources[index])).assertIsDisplayed()
                destinations[index]?.let { compose.onNodeWithText(activity.getString(R.string.ms_op_destination, it)).assertIsDisplayed() }
                if (operations[index] == MaterialOperation.MODIFY) compose.onNodeWithText("new bytes").assertIsDisplayed()
                val decision = if (index % 2 == 0) R.string.elym_cancel else R.string.ms_op_confirm_action
                previous = prompt.id
                compose.onNodeWithText(activity.getString(decision)).performClick()
            }
            runBlocking {
                assertEquals("COMPLETED", fixture.awaitTurn())
                assertTrue(fixture.documents.space.documents.resolve(listOf("folder", "b.txt")) !is MaterialResult.Success)
                assertTrue(fixture.documents.space.documents.resolve(listOf("a.txt")) !is MaterialResult.Success)
            }
            assertEquals(calls.map { it.callId }.toSet(), fixture.gateway.results.keys)
            calls.forEachIndexed { index, call ->
                val expected = if (index % 2 == 0) "DENIED" else "SUCCESS"
                assertTrue("${call.callId}: ${fixture.gateway.results[call.callId]}",
                    fixture.gateway.results[call.callId]?.contains(expected) == true)
            }
        } finally {
            compose.activityRule.scenario.onActivity { it.setContent {} }
            runBlocking { fixture.close() }
        }
    }

    private suspend fun assertBytes(fixture: MaterialSessionHarness, path: String, expected: String) {
        val result = fixture.documents.space.documents.resolve(path.split('/'))
        val entry = (result as? MaterialResult.Success)?.value ?: throw AssertionError("Missing $path: $result")
        assertEquals(expected, fixture.documents.provider.bytes(entry.ref.documentIds.last()).toString(Charsets.UTF_8))
    }
}
