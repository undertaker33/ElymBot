package com.elymbot.android.plugins.qq

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqAccountDirectoryStoreTest {
    @Test
    fun migratesVerifiedSelectionAndNeverRestoresRemovedRecords() {
        val directory = Files.createTempDirectory("qq-account-directory").toFile()
        try {
            QqSavedLoginAccount(directory).save("1000")
            val store = QqAccountDirectoryStore(directory)
            val original = store.state.value.accounts.single()
            assertEquals("1000", store.selectedAccount())
            assertTrue(store.verified("2000"))
            assertEquals(setOf("1000", "2000"), store.state.value.accounts.map { it.accountId }.toSet())
            assertTrue(store.select(null, manualRequired = true))
            assertTrue(store.remove(original.recordId))
            val restored = QqAccountDirectoryStore(directory)
            assertNull(restored.selectedAccount())
            assertTrue(restored.requiresManual())
            assertEquals(listOf("2000"), restored.state.value.accounts.map { it.accountId })
            assertNull(QqSavedLoginAccount(directory).read())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun malformedDirectoryIsPreservedAndCannotBeOverwritten() {
        val directory = Files.createTempDirectory("qq-invalid-directory").toFile()
        try {
            val file = directory.resolve("qq-account-directory.json").apply { writeText("invalid") }
            QqSavedLoginAccount(directory).save("1000")
            val store = QqAccountDirectoryStore(directory)
            assertTrue(store.requiresManual())
            assertNull(store.selectedAccount())
            assertFalse(store.verified("2000"))
            assertEquals("invalid", file.readText())
        } finally {
            directory.deleteRecursively()
        }
    }
}
