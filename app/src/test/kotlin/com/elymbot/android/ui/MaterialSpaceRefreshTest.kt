package com.elymbot.android.ui

import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialRef
import com.elymbot.android.data.MaterialResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterialSpaceRefreshTest {
    private fun entry(id: String, name: String, directory: Boolean = false, root: String = "tree") = MaterialEntry(
        ref = MaterialRef(root, listOf("root", id), observedName = name),
        path = listOf(name),
        name = name,
        mimeType = if (directory) "vnd.android.document/directory" else "text/plain",
        category = MaterialCategory.USER_FILE,
        sessionId = null,
        size = if (directory) null else 10L,
        modifiedEpochMillis = 1L,
    )

    @Test
    fun rootIdentityUsesTreeAndDocumentIds() {
        val root = MaterialRef("tree-a", listOf("root-a"), observedName = "资料")
        assertTrue(sameMaterialRoot(root, root.copy(observedName = "新名称")))
        assertFalse(sameMaterialRoot(root, MaterialRef("tree-b", listOf("root-a"), observedName = "资料")))
        assertFalse(sameMaterialRoot(root, MaterialRef("tree-a", listOf("root-b"), observedName = "资料")))
        assertFalse(sameMaterialRoot(root, null))
    }

    @Test
    fun refreshKeepsUnchangedDirectoriesAndDropsReplacedOrRenamedSubtrees() {
        val unchanged = entry("a", "目录", directory = true)
        val renamed = entry("b", "旧目录", directory = true)
        val replaced = entry("c", "同名", directory = true)
        val old = listOf(unchanged, renamed, replaced, entry("file", "notes.txt"))
        val new = listOf(unchanged, entry("b", "新目录", directory = true), entry("d", "同名", directory = true))
        assertEquals(listOf(renamed.ref, replaced.ref), replacedMaterialDirectories(old, new))
        assertTrue(replacedMaterialDirectories(old, old).isEmpty())
    }

    @Test
    fun providerOrderDoesNotChangeTheSnapshot() {
        val children = listOf(entry("b", "first"), entry("a", "second"))
        assertEquals(stableMaterialChildren(children), stableMaterialChildren(children.reversed()))
    }

    @Test
    fun onlyConfirmedAccessLossInvalidatesDirectoryContents() {
        assertTrue(materialAccessLost(MaterialResult.Unavailable))
        assertTrue(materialAccessLost(MaterialResult.NoDirectory))
        assertTrue(materialAccessLost(MaterialResult.Denied))
        assertFalse(materialAccessLost(MaterialResult.Failed))
        assertFalse(materialAccessLost(MaterialResult.Conflict))
        assertFalse(materialAccessLost(MaterialResult.Uncertain))
        assertFalse(materialAccessLost(MaterialResult.TooLarge))
        assertFalse(materialAccessLost(MaterialResult.Success(emptyList<String>())))
    }

    @Test
    fun newerDirectoryValidationWinsOverDelayedAccessFailure() {
        val directory = listOf("root", "folder")
        val checks = mutableMapOf(directory to 1L)
        val oldFailure = checks.getValue(directory)
        assertTrue(isCurrentMaterialDirectoryCheck(oldFailure, checks[directory]))

        // A newer successful refresh completes while the old failure checks the root grant.
        checks[directory] = 2L
        val recoveredContents = listOf("new.txt")
        assertTrue(isCurrentMaterialDirectoryCheck(2L, checks[directory]))
        val contents = if (isCurrentMaterialDirectoryCheck(oldFailure, checks[directory])) emptyList() else recoveredContents
        assertEquals(recoveredContents, contents)
        checks.remove(directory)
        assertFalse(isCurrentMaterialDirectoryCheck(2L, checks[directory]))
    }

    @Test
    fun recentMetadataNeverMatchesAReplacementOrRename() {
        val original = entry("a", "notes.txt")
        val checkedRef = original.ref.copy(fingerprint = "original-hash", fingerprintLimit = 1024)
        assertEquals(checkedRef, findRecentMaterialEntry(checkedRef, listOf(original))?.ref)
        assertNull(findRecentMaterialEntry(checkedRef, listOf(entry("b", "notes.txt"))))
        assertNull(findRecentMaterialEntry(checkedRef, listOf(entry("a", "other.txt"))))
        assertNull(findRecentMaterialEntry(checkedRef, listOf(entry("a", "notes.txt", root = "other-tree"))))
    }

    @Test
    fun visibleRowsRefreshOnlyTheirLoadedParentsInDisplayOrder() {
        val root = MaterialRef("tree", listOf("root"))
        val first = entry("a", "A", directory = true)
        val second = entry("b", "B", directory = true)
        fun nested(parent: MaterialEntry, id: String) = entry(id, "$id.txt").copy(
            ref = MaterialRef("tree", parent.ref.documentIds + id, observedName = "$id.txt"),
        )
        val a1 = nested(first, "a1")
        val a2 = nested(first, "a2")
        val b1 = nested(second, "b1")
        val children = mapOf(root.documentIds to listOf(first, second),
            first.ref.documentIds to listOf(a1, a2), second.ref.documentIds to listOf(b1))
        val rows = listOf(b1, a1, a2).map { MaterialNode.File(it) }
        assertEquals(listOf(second.ref, first.ref), materialRefreshParentRefs(rows, root, children))
        assertEquals(listOf(second.ref), materialRefreshParentRefs(rows, root, children, limit = 1))
        assertTrue(materialRefreshParentRefs(rows, root.copy(rootKey = "other"), children).isEmpty())
        val unloaded = children.filterKeys { it != first.ref.documentIds && it != second.ref.documentIds }
        assertTrue(materialRefreshParentRefs(rows, root, unloaded).isEmpty())
        val deep = a1.copy(ref = MaterialRef("tree", listOf("root") + (1..64).map { it.toString() }))
        assertTrue(materialRefreshParentRefs(listOf(MaterialNode.File(deep)), root, children).isEmpty())
    }
}
