package com.elymbot.android.plugins.qq

import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformCommandSettingsUpdateResult
import com.elymbot.core.contract.QqPlatformRateLimitSettings
import com.elymbot.core.contract.QqPlatformRateLimitStrategy
import com.elymbot.core.contract.QqPlatformSettings
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsUpdateResult
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsUpdateResult
import java.io.File
import java.nio.file.Files
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class QqPlatformSettingsStoreTest {
    @Test
    fun legacyCommandFlagsMigrateAndSettingsUpdatesPreserveBothSnapshots() = runBlocking {
        val directory = Files.createTempDirectory("qq-settings-migration-test").toFile()
        try {
            File(directory, "qq-settings.json").writeText(
                """{"schemaVersion":1,"revision":7,"settings":{"pluginCommandsAdminOnlyEnabled":true,"replyWhenPermissionDenied":true}}""",
                Charsets.UTF_8,
            )
            val store = QqPlatformSettingsStore(directory)
            assertEquals(7, store.settings.value.revision)
            assertEquals(0, store.commandSettings.value.revision)
            assertEquals(QqAutoLoginSettingsSnapshot(0, enabled = true), store.autoLoginSettings.value)
            assertEquals(true, store.commandSettings.value.settings.pluginCommandsAdminOnlyEnabled)
            assertEquals(true, store.commandSettings.value.settings.replyWhenPermissionDenied)

            val mainResult = store.updateSettings(
                expectedRevision = 7,
                settings = store.settings.value.settings.copy(whitelistEnabled = false),
            )
            assertTrue(mainResult is QqPlatformSettingsUpdateResult.Saved)

            val afterMainUpdate = QqPlatformSettingsStore(directory)
            assertEquals(false, afterMainUpdate.settings.value.settings.whitelistEnabled)
            assertEquals(0, afterMainUpdate.commandSettings.value.revision)
            assertEquals(QqAutoLoginSettingsSnapshot(0, enabled = true), afterMainUpdate.autoLoginSettings.value)
            assertEquals(true, afterMainUpdate.commandSettings.value.settings.pluginCommandsAdminOnlyEnabled)
            assertEquals(true, afterMainUpdate.commandSettings.value.settings.replyWhenPermissionDenied)

            val commandResult = afterMainUpdate.updateCommandSettings(
                expectedRevision = 0,
                settings = QqPlatformCommandSettings(),
            )
            assertTrue(commandResult is QqPlatformCommandSettingsUpdateResult.Saved)

            val reloaded = QqPlatformSettingsStore(directory)
            assertEquals(8, reloaded.settings.value.revision)
            assertEquals(1, reloaded.commandSettings.value.revision)
            assertEquals(QqAutoLoginSettingsSnapshot(0, enabled = true), reloaded.autoLoginSettings.value)
            assertEquals(false, reloaded.settings.value.settings.whitelistEnabled)
            assertEquals(true, reloaded.commandSettings.value.settings.pluginCommandsAdminOnlyEnabled)
            assertEquals(false, reloaded.commandSettings.value.settings.replyWhenPermissionDenied)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun autoLoginUsesIndependentRevisionAndPersistsWithoutChangingOtherSettings() = runBlocking {
        val directory = Files.createTempDirectory("qq-auto-login-settings-test").toFile()
        try {
            val store = QqPlatformSettingsStore(directory)
            val saved = store.updateAutoLogin(enabled = false, expectedRevision = 0)

            assertEquals(
                QqAutoLoginSettingsUpdateResult.Saved(QqAutoLoginSettingsSnapshot(1, enabled = false)),
                saved,
            )
            assertEquals(0, store.settings.value.revision)
            assertEquals(0, store.commandSettings.value.revision)
            assertTrue(
                store.updateSettings(
                    expectedRevision = 0,
                    settings = store.settings.value.settings.copy(whitelistEnabled = false),
                ) is QqPlatformSettingsUpdateResult.Saved,
            )
            assertTrue(
                store.updateCommandSettings(
                    expectedRevision = 0,
                    settings = QqPlatformCommandSettings(pluginCommandsAdminOnlyEnabled = false),
                ) is QqPlatformCommandSettingsUpdateResult.Saved,
            )

            val reloaded = QqPlatformSettingsStore(directory)
            assertEquals(QqAutoLoginSettingsSnapshot(1, enabled = false), reloaded.autoLoginSettings.value)
            assertEquals(1, reloaded.settings.value.revision)
            assertEquals(1, reloaded.commandSettings.value.revision)
            assertEquals(
                QqAutoLoginSettingsUpdateResult.Conflict(QqAutoLoginSettingsSnapshot(1, enabled = false)),
                reloaded.updateAutoLogin(enabled = true, expectedRevision = 0),
            )
            assertEquals(
                QqAutoLoginSettingsUpdateResult.Saved(QqAutoLoginSettingsSnapshot(2, enabled = true)),
                reloaded.updateAutoLogin(enabled = true, expectedRevision = 1),
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun newAndLegacyMissingFieldsUseUpdatedDefaultsWhileExplicitValuesRemainStored() {
        val directory = Files.createTempDirectory("qq-settings-defaults-test").toFile()
        try {
            val fresh = QqPlatformSettingsStore(directory)
            assertEquals(
                QqPlatformSettings(
                    ignoreSelfMessageEnabled = false,
                    adminGroupBypassWhitelistEnabled = true,
                    adminPrivateBypassWhitelistEnabled = true,
                    privateChatRequiresWakeWord = false,
                    replyOnAtOnlyEnabled = true,
                ),
                fresh.settings.value.settings.copy(
                    ignoreAtAllEventEnabled = true,
                    whitelistEnabled = true,
                    allowedUserIds = emptySet(),
                    allowedPrivateUserIds = emptySet(),
                    allowedGroupIds = emptySet(),
                    allowedGroupMembers = emptySet(),
                    adminUserIds = emptySet(),
                    wakeWordsAdminOnlyEnabled = false,
                    wakeWords = emptyList(),
                    triggerWords = emptyList(),
                    keywordDetectionEnabled = false,
                    keywordPatterns = emptyList(),
                    publicGroupHistoryGroupIds = emptySet(),
                    commandAliases = emptyMap(),
                    privateRateLimit = null,
                    groupRateLimit = null,
                ),
            )
            assertEquals(true, fresh.commandSettings.value.settings.pluginCommandsAdminOnlyEnabled)

            File(directory, "qq-settings.json").writeText(
                """{"schemaVersion":1,"revision":9,"settings":{"ignoreSelfMessageEnabled":true,"adminGroupBypassWhitelistEnabled":false,"adminPrivateBypassWhitelistEnabled":false,"privateChatRequiresWakeWord":true,"replyOnAtOnlyEnabled":false},"commandSettings":{"pluginCommandsAdminOnlyEnabled":false}}""",
                Charsets.UTF_8,
            )
            val explicit = QqPlatformSettingsStore(directory)
            assertEquals(QqAutoLoginSettingsSnapshot(0, enabled = true), explicit.autoLoginSettings.value)
            assertEquals(true, explicit.settings.value.settings.ignoreSelfMessageEnabled)
            assertEquals(false, explicit.settings.value.settings.adminGroupBypassWhitelistEnabled)
            assertEquals(false, explicit.settings.value.settings.adminPrivateBypassWhitelistEnabled)
            assertEquals(true, explicit.settings.value.settings.privateChatRequiresWakeWord)
            assertEquals(false, explicit.settings.value.settings.replyOnAtOnlyEnabled)
            assertEquals(false, explicit.commandSettings.value.settings.pluginCommandsAdminOnlyEnabled)
            assertEquals(false, explicit.commandSettings.value.settings.replyWhenPermissionDenied)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun rejectsInvalidRegexAliasesAndRateLimitsWithDistinctReasons() = runBlocking {
        val directory = Files.createTempDirectory("qq-settings-validation-test").toFile()
        try {
            val store = QqPlatformSettingsStore(directory)
            val defaults = store.settings.value.settings

            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_KEYWORD_PATTERN),
                store.updateSettings(0, defaults.copy(keywordPatterns = listOf("["))),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS),
                store.updateSettings(0, defaults.copy(commandAliases = mapOf("two words" to "help"))),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS),
                store.updateSettings(0, defaults.copy(commandAliases = mapOf("op" to "help"))),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS),
                store.updateSettings(0, defaults.copy(commandAliases = mapOf("grant" to "help reset"))),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_COMMAND_ALIAS),
                store.updateSettings(0, defaults.copy(commandAliases = mapOf("grant" to "op", "/grant" to "help"))),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_RATE_LIMIT),
                store.updateSettings(
                    0,
                    defaults.copy(privateRateLimit = rateLimit(windowMillis = 0)),
                ),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_RATE_LIMIT),
                store.updateSettings(
                    0,
                    defaults.copy(privateRateLimit = rateLimit(maxMessages = 0)),
                ),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_RATE_LIMIT),
                store.updateSettings(
                    0,
                    defaults.copy(privateRateLimit = rateLimit(strategy = QqPlatformRateLimitStrategy.STASH, maxStashedMessages = 0)),
                ),
            )
            assertEquals(
                QqPlatformSettingsUpdateResult.Rejected(QqPlatformSettingsRejection.INVALID_RATE_LIMIT),
                store.updateSettings(
                    0,
                    defaults.copy(privateRateLimit = rateLimit(strategy = QqPlatformRateLimitStrategy.STASH, maxStashAgeMillis = 0)),
                ),
            )
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun acceptsLegacyManagementAliasAndDropModeZeroStashCapacity() = runBlocking {
        val directory = Files.createTempDirectory("qq-settings-legacy-alias-test").toFile()
        try {
            val store = QqPlatformSettingsStore(directory)
            val settings = QqPlatformSettings(
                commandAliases = mapOf("grant" to "op", "/hello" to "/help"),
                privateRateLimit = rateLimit(
                    strategy = QqPlatformRateLimitStrategy.DROP,
                    maxStashedMessages = 0,
                ),
            )
            val saved = store.updateSettings(0, settings)

            assertTrue(saved is QqPlatformSettingsUpdateResult.Saved)
            assertEquals("/op 1234", QqCommandAliasNormalizer.normalize("/grant 1234", settings.commandAliases))
            assertEquals("/help", QqCommandAliasNormalizer.normalize("/hello", settings.commandAliases))
            assertEquals(
                "/wl 1234",
                QqCommandAliasNormalizer.normalize("/wl 1234", mapOf("wl" to "help")),
            )
            listOf("op", "deop", "wl", "dwl").forEach { name ->
                assertEquals(
                    "/$name 1234",
                    QqCommandAliasNormalizer.normalize("/$name 1234", mapOf(name to "help")),
                )
            }
            assertEquals(1, QqPlatformSettingsStore(directory).settings.value.revision)
            assertEquals(0, QqPlatformSettingsStore(directory).settings.value.settings.privateRateLimit?.maxStashedMessages)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun preservesQqSpecificJsonNamesAndSettingsRevision() = runBlocking {
        val directory = Files.createTempDirectory("qq-settings-json-compat-test").toFile()
        try {
            val store = QqPlatformSettingsStore(directory)
            val saved = store.updateSettings(
                expectedRevision = 0,
                settings = QqPlatformSettings(
                    ignoreAtAllEventEnabled = false,
                    replyOnAtOnlyEnabled = true,
                ),
            ) as QqPlatformSettingsUpdateResult.Saved
            val json = Json.parseToJsonElement(File(directory, "qq-settings.json").readText(Charsets.UTF_8)).jsonObject
            val settingsJson = json.getValue("settings").jsonObject

            assertEquals(1, saved.snapshot.revision)
            assertEquals(1, json.getValue("revision").jsonPrimitive.int)
            assertEquals(false, settingsJson.getValue("ignoreAtAllEventEnabled").jsonPrimitive.boolean)
            assertEquals(true, settingsJson.getValue("replyOnAtOnlyEnabled").jsonPrimitive.boolean)
            assertEquals(0, json.getValue("autoLoginRevision").jsonPrimitive.int)
            assertEquals(true, json.getValue("autoLoginEnabled").jsonPrimitive.boolean)
            assertEquals(saved.snapshot, QqPlatformSettingsStore(directory).settings.value)
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test
    fun dropsLegacyAliasesThatWouldShadowManagementCommandsWithoutResettingOtherSettings() = runBlocking {
        val directory = Files.createTempDirectory("qq-settings-alias-compat-test").toFile()
        try {
            File(directory, "qq-settings.json").writeText(
                """{"schemaVersion":1,"revision":9,"settings":{"whitelistEnabled":true,"allowedUserIds":["1000"],"commandAliases":{"op":"help","grant":"op"}}}""",
                Charsets.UTF_8,
            )
            val snapshot = QqPlatformSettingsStore(directory).settings.value

            assertEquals(9, snapshot.revision)
            assertTrue(snapshot.settings.whitelistEnabled)
            assertEquals(setOf("1000"), snapshot.settings.allowedUserIds)
            assertEquals(mapOf("grant" to "op"), snapshot.settings.commandAliases)
        } finally {
            directory.deleteRecursively()
        }
    }

    private fun rateLimit(
        windowMillis: Long = 100,
        maxMessages: Int = 1,
        strategy: QqPlatformRateLimitStrategy = QqPlatformRateLimitStrategy.DROP,
        maxStashedMessages: Int = 1,
        maxStashAgeMillis: Long = 1_000,
    ) = QqPlatformRateLimitSettings(
        windowMillis = windowMillis,
        maxMessages = maxMessages,
        strategy = strategy,
        maxStashedMessages = maxStashedMessages,
        maxStashAgeMillis = maxStashAgeMillis,
    )
}
