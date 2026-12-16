package com.elymbot.android.plugins.qq

import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqSavedLoginAccountTest {
    @Test
    fun legacySelectionIsReadOnlyAndCannotReturnAfterLogout() {
        val directory = Files.createTempDirectory("qq-legacy-selection").toFile()
        val selected = "00000000-0000-0000-0000-000000000001"
        val other = "00000000-0000-0000-0000-000000000002"
        try {
            val legacy = directory.resolve("qq-account-directory.json")
            val contents = """{"manual":false,"selected":"$selected","accounts":[{"recordId":"$other","accountId":"2000"},{"recordId":"$selected","accountId":"1000"}]}"""
            legacy.writeText(contents)
            val saved = QqSavedLoginAccount(directory)
            assertEquals("1000", saved.read())
            assertFalse(saved.requiresManual())
            saved.clear()
            assertNull(QqSavedLoginAccount(directory).read())
            assertTrue(QqSavedLoginAccount(directory).requiresManual())
            assertEquals(contents, legacy.readText())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun legacyWithoutConfirmedSelectionRequiresManualLogin() {
        val directory = Files.createTempDirectory("qq-legacy-unselected").toFile()
        try {
            directory.resolve("qq-account-directory.json").writeText(
                """{"manual":true,"selected":null,"accounts":[]}""",
            )
            val saved = QqSavedLoginAccount(directory)
            assertNull(saved.read())
            assertTrue(saved.requiresManual())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun verifiedSelectionPersistsAndLogoutDoesNotRestoreIt() {
        val directory = Files.createTempDirectory("qq-single-selection").toFile()
        try {
            val saved = QqSavedLoginAccount(directory)
            assertNull(saved.read())
            assertFalse(saved.requiresManual())
            saved.save("1000")
            assertEquals("1000", QqSavedLoginAccount(directory).read())
            saved.clear()
            assertNull(QqSavedLoginAccount(directory).read())
            assertTrue(QqSavedLoginAccount(directory).requiresManual())
            saved.save("2000")
            assertEquals("2000", QqSavedLoginAccount(directory).read())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun invalidSelectionRequiresManualLogin() {
        val directory = Files.createTempDirectory("qq-invalid-selection").toFile()
        try {
            directory.resolve("selected-login-account").writeText("invalid")
            val saved = QqSavedLoginAccount(directory)
            assertNull(saved.read())
            assertTrue(saved.requiresManual())
        } finally {
            directory.deleteRecursively()
        }
    }
}
