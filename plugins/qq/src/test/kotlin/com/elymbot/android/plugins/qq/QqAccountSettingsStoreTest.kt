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
    fun preparingCandidateDoesNotWriteAndActivationInvalidatesOldRevisions() = runBlocking {
        val directory = Files.createTempDirectory("qq-prepare-policy").toFile()
        try {
            val active = QqAccountSettingsStore(directory, null)
            assertTrue(directory.listFiles().orEmpty().isEmpty())
            active.activate(checkNotNull(active.prepareAccount("1000")))
            val oldRevision = active.settings.value.revision
            val revisionFile = directory.resolve("qq-policy-revision")
            val oldBytes = revisionFile.readBytes().toList()
            val before = directory.list().orEmpty().toSet()
            val candidate = QqAccountSettingsStore(directory, null)
            assertEquals(before, directory.list().orEmpty().toSet())
            assertEquals(oldBytes, revisionFile.readBytes().toList())
            candidate.activate(checkNotNull(candidate.prepareAccount("1000")))
            assertTrue(candidate.settings.value.revision > oldRevision)
            assertTrue(candidate.updateSettings(oldRevision, QqPlatformSettings()) is QqPlatformSettingsUpdateResult.Conflict)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun migratesOnlyTrustedAccountAndKeepsRevisionsIsolated() = runBlocking {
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
            val reopened = QqAccountSettingsStore(directory, "1000")
            reopened.activate(checkNotNull(reopened.prepareAccount("1000")))
            assertEquals(policy, reopened.settings.value.settings)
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

}
