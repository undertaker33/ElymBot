package com.elymbot.android.session

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.MaterialOperation
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.ui.PlatformUiActionResult
import com.elymbot.core.contract.ModelToolCall
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
@SdkSuppress(minSdkVersion = 29)
class MaterialOperationInvalidationTest {
    @Test fun confirmedOperationsRecheckObjectPermissionAndCurrentTree() = runBlocking {
        val fixture = MaterialSessionHarness(ApplicationProvider.getApplicationContext(), listOf(
            ModelToolCall("change", "MaterialModify", """{"path":"a.txt","content":"forbidden"}"""),
            ModelToolCall("revoke", "MaterialMove", """{"path":"b.txt","destination":"folder"}"""),
            ModelToolCall("tree", "MaterialDelete", """{"path":"c.txt"}"""),
        ))
        try {
            fixture.initialize(); fixture.selectTree()
            val ids = seed(fixture)
            fixture.startTurn()
            val changed = prompt(fixture)
            assertEquals(MaterialOperation.MODIFY, changed.operation)
            fixture.documents.provider.replace(ids.getValue("a.txt"), "external bytes".toByteArray())
            assertEquals(PlatformUiActionResult.Completed, fixture.service.confirmFileOperation(changed.id, true))

            val revoked = prompt(fixture, changed.id)
            assertEquals(MaterialOperation.MOVE, revoked.operation)
            assertEquals("external bytes", bytes(fixture, ids.getValue("a.txt")))
            val key = ToolPermissionKey("core.material_move", ToolPermissionSource.APP_MAIN)
            fixture.service.setToolPermission(key, ToolPermissionLevel.DENY)
            assertEquals(ToolPermissionLevel.DENY, AppToolPermissionStore(fixture.context).effective(key))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.confirmFileOperation(revoked.id, true))

            val switched = prompt(fixture, revoked.id)
            assertEquals(MaterialOperation.DELETE, switched.operation)
            assertEquals("old b.txt", bytes(fixture, ids.getValue("b.txt")))
            val flags = android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION or android.content.Intent.FLAG_GRANT_WRITE_URI_PERMISSION
            assertTrue(fixture.service.setMediaSpace(fixture.documents.otherTree, flags))
            assertEquals(PlatformUiActionResult.Completed, fixture.service.confirmFileOperation(switched.id, true))
            assertEquals("COMPLETED", fixture.awaitTurn())
            assertTrue(fixture.service.setMediaSpace(fixture.documents.tree, flags))
            assertEquals("external bytes", bytes(fixture, ids.getValue("a.txt")))
            assertEquals("old b.txt", bytes(fixture, ids.getValue("b.txt")))
            assertEquals("old c.txt", bytes(fixture, ids.getValue("c.txt")))
            assertTrue(fixture.documents.space.documents.resolve(listOf("folder", "b.txt")) !is MaterialResult.Success)
            assertTrue(fixture.service.fileOperationConfirmations.value.isEmpty())
            assertTrue(fixture.gateway.results.getValue("change").contains("CONFLICT"))
            assertTrue(fixture.gateway.results.getValue("revoke").contains("DENIED"))
            assertTrue(fixture.gateway.results.getValue("tree").contains("CONFLICT") ||
                fixture.gateway.results.getValue("tree").contains("DENIED"))
        } finally { fixture.close() }
    }

    @Test fun stoppingTurnCancelsPromptAndRejectsStaleDecision() = runBlocking {
        val fixture = MaterialSessionHarness(ApplicationProvider.getApplicationContext(), listOf(
            ModelToolCall("delete", "MaterialDelete", """{"path":"c.txt"}"""),
        ))
        try {
            fixture.initialize(); fixture.selectTree()
            val ids = seed(fixture)
            fixture.startTurn()
            val pending = prompt(fixture)
            fixture.service.stop("main")
            withTimeout(10_000) { fixture.service.fileOperationConfirmations.first { it.isEmpty() } }
            assertTrue(fixture.service.confirmFileOperation(pending.id, true) is PlatformUiActionResult.Rejected)
            assertEquals("old c.txt", bytes(fixture, ids.getValue("c.txt")))
            assertFalse(fixture.documents.space.documents.resolve(listOf("c.txt")) !is MaterialResult.Success)
        } finally { fixture.close() }
    }

    private suspend fun seed(fixture: MaterialSessionHarness): Map<String, String> {
        val files = fixture.documents.space.documents
        val root = (files.root() as MaterialResult.Success).value
        check(files.createDirectory(root.ref, "folder") { true } is MaterialResult.Success)
        return listOf("a.txt", "b.txt", "c.txt").associateWith { name ->
            val parent = (files.root() as MaterialResult.Success).value
            val created = files.createFile(parent.ref, name, "text/plain", 100, { true }) {
                it.write("old $name".toByteArray())
            }
            (created as MaterialResult.Success).value.ref.documentIds.last()
        }
    }

    private fun bytes(fixture: MaterialSessionHarness, id: String): String =
        fixture.documents.provider.bytes(id).toString(Charsets.UTF_8)

    private suspend fun prompt(fixture: MaterialSessionHarness, previous: String? = null) = withTimeout(15_000) {
        fixture.service.fileOperationConfirmations.first { list -> list.firstOrNull()?.id?.let { it != previous } == true }.first()
    }
}
