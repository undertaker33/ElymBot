package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsUpdateResult
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QqAccountSettingsStoreTest {
    @Test
    fun migratesOnlyTrustedAccountAndKeepsRevisionsAndDeletionIsolated() = runBlocking {
        val directory = Files.createTempDirectory("qq-account-policy").toFile()
        try {
            val legacy = QqPlatformSettingsStore(directory)
            val policy = QqPlatformSettings(
                allowedPrivateUserIds = setOf("3000"), adminUserIds = setOf("3000"),
                publicGroupHistoryGroupIds = setOf("4000"), wakeWords = listOf("wake"),
                commandAliases = mapOf("test" to "help"),
            )
            assertTrue(legacy.updateSettings(0, policy) is QqPlatformSettingsUpdateResult.Saved)
            val commands = QqPlatformCommandSettings(pluginCommandsAdminOnlyEnabled = true)
            assertTrue(legacy.updateCommandSettings(0, commands) is QqPlatformCommandSettingsUpdateResult.Saved)
            legacy.updateAutoLogin(false, legacy.autoLoginSettings.value.revision)

            val store = QqAccountSettingsStore(directory, "1000")
            store.activate(checkNotNull(store.prepareAccount("1000")))
            val original = store.settings.value
            val originalCommands = store.commandSettings.value
            assertEquals(policy, original.settings)
            assertEquals(commands, originalCommands.settings)
            assertFalse(store.autoLoginSettings.value.enabled)
            store.deactivate()
            assertTrue(store.updateSettings(store.settings.value.revision, policy) is QqPlatformSettingsUpdateResult.Rejected)
            store.activate(checkNotNull(store.prepareAccount("2000")))
            assertEquals(QqPlatformSettings(), store.settings.value.settings)
            assertTrue(store.settings.value.revision > original.revision)
            assertTrue(store.commandSettings.value.revision > originalCommands.revision)
            assertTrue(store.updateSettings(original.revision, policy) is QqPlatformSettingsUpdateResult.Conflict)
            assertTrue(store.updateCommandSettings(originalCommands.revision, commands) is QqPlatformCommandSettingsUpdateResult.Conflict)
            val other = QqPlatformSettings(allowedGroupIds = setOf("5000"))
            assertTrue(store.updateSettings(store.settings.value.revision, other) is QqPlatformSettingsUpdateResult.Saved)
            store.deactivate()
            store.activate(checkNotNull(store.prepareAccount("1000")))
            assertEquals(policy, store.settings.value.settings)
            store.deactivate()
            assertTrue(store.stageRemoval("1000"))
            assertNull(store.prepareAccount("1000"))
            assertTrue(store.finishRemoval("1000", committed = true))
            val reopened = QqAccountSettingsStore(directory, "1000")
            reopened.activate(checkNotNull(reopened.prepareAccount("1000")))
            assertEquals(QqPlatformSettings(), reopened.settings.value.settings)
            reopened.deactivate()
            reopened.activate(checkNotNull(reopened.prepareAccount("2000")))
            assertEquals(other, reopened.settings.value.settings)
            assertFalse(reopened.autoLoginSettings.value.enabled)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun unknownLegacyOwnerNeverReceivesAnotherAccountsPolicy() = runBlocking {
        val directory = Files.createTempDirectory("qq-unassigned-policy").toFile()
        try {
            val legacy = QqPlatformSettingsStore(directory)
            legacy.updateSettings(0, QqPlatformSettings(adminUserIds = setOf("3000")))
            val store = QqAccountSettingsStore(directory, null)
            store.activate(checkNotNull(store.prepareAccount("1000")))
            assertEquals(emptySet<String>(), store.settings.value.settings.adminUserIds)
            store.deactivate()
            val reopened = QqAccountSettingsStore(directory, "1000")
            reopened.activate(checkNotNull(reopened.prepareAccount("1000")))
            assertEquals(emptySet<String>(), reopened.settings.value.settings.adminUserIds)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun interruptedRemovalRollsBackOrCompletesFromTheLoginDirectory() = runBlocking {
        val directory = Files.createTempDirectory("qq-policy-removal").toFile()
        try {
            val store = QqAccountSettingsStore(directory, null)
            store.activate(checkNotNull(store.prepareAccount("1000")))
            val policy = QqPlatformSettings(adminUserIds = setOf("3000"))
            assertTrue(store.updateSettings(store.settings.value.revision, policy) is QqPlatformSettingsUpdateResult.Saved)
            store.deactivate()
            assertTrue(store.stageRemoval("1000"))
            val rolledBack = QqAccountSettingsStore(directory, null, setOf("1000"))
            rolledBack.activate(checkNotNull(rolledBack.prepareAccount("1000")))
            assertEquals(policy, rolledBack.settings.value.settings)
            rolledBack.deactivate()
            assertTrue(rolledBack.stageRemoval("1000"))
            val committed = QqAccountSettingsStore(directory, null, emptySet())
            committed.activate(checkNotNull(committed.prepareAccount("1000")))
            assertEquals(QqPlatformSettings(), committed.settings.value.settings)
        } finally {
            directory.deleteRecursively()
        }
    }
}
