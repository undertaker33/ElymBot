package com.elymbot.android.data

import kotlinx.coroutines.runBlocking
import com.elymbot.core.contract.PluginToolAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppToolPermissionStoreTest {
    @Test
    fun filePermissionsCannotExpandTheSourceBoundary() {
        for (tool in listOf("core.read_file", "core.glob", "core.grep")) {
            for (source in ToolPermissionSource.entries) {
                val key = ToolPermissionKey(tool, source)
                val mainAccess = source in setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER)
                val expected = if (mainAccess) ToolPermissionLevel.ALLOW else ToolPermissionLevel.SESSION_ONLY
                assertEquals(expected, AppToolPermissionMatrix.effective(key, emptyMap()))
                assertEquals(mainAccess, ToolPermissionLevel.ALLOW in AppToolPermissionMatrix.levels(key))
                if (!mainAccess) {
                    assertEquals(
                        ToolPermissionLevel.DENY,
                        AppToolPermissionMatrix.effective(key, mapOf(key to ToolPermissionLevel.ALLOW)),
                    )
                }
            }
        }
    }

    @Test
    fun toolMatrixMatchesTheHostCapabilities() {
        for (source in ToolPermissionSource.entries) {
            for (tool in listOf("core.tool_result_read", "core.history-read", "elymbot.current-time")) {
                assertEquals(
                    listOf(ToolPermissionLevel.ALLOW, ToolPermissionLevel.DENY),
                    AppToolPermissionMatrix.levels(ToolPermissionKey(tool, source)),
                )
            }
            val canManageTasks = source in setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.PLATFORM_OWNER)
            assertEquals(
                canManageTasks,
                AppToolPermissionMatrix.levels(ToolPermissionKey("elymbot.scheduled-tasks", source)).isNotEmpty(),
            )
            assertEquals(
                source != ToolPermissionSource.SCHEDULED,
                AppToolPermissionMatrix.levels(ToolPermissionKey("core.ask_user_question", source)).isNotEmpty(),
            )
            assertTrue(AppToolPermissionMatrix.levels(ToolPermissionKey("unknown", source)).isEmpty())
        }
    }

    @Test
    fun restrictionsSurviveReloadAndFailedWritesDoNotChangeTheSnapshot() = runBlocking {
        val storage = MemoryStorage()
        val key = ToolPermissionKey("core.read_file", ToolPermissionSource.APP_MAIN)
        val store = AppToolPermissionStore(storage)
        store.set(key, ToolPermissionLevel.SESSION_ONLY)
        assertEquals(ToolPermissionLevel.SESSION_ONLY, AppToolPermissionStore(storage).effective(key))
        storage.fail = true
        assertTrue(runCatching { store.set(key, ToolPermissionLevel.DENY) }.isFailure)
        assertEquals(ToolPermissionLevel.SESSION_ONLY, store.effective(key))
        assertFalse(runCatching {
            store.set(ToolPermissionKey("core.read_file", ToolPermissionSource.PLATFORM_OTHER), ToolPermissionLevel.ALLOW)
        }.isSuccess)
    }

    @Test
    fun invalidStoredValuesFailClosed() {
        val storage = MemoryStorage().apply {
            values["APP_MAIN/core.read_file"] = "invalid"
            values["PLATFORM_OTHER/core.glob"] = "ALLOW"
        }
        val store = AppToolPermissionStore(storage)
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.read_file", ToolPermissionSource.APP_MAIN)))
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.glob", ToolPermissionSource.PLATFORM_OTHER)))
    }

    @Test
    fun oldAppRestrictionsNeverTransferGrantsOrPluginSettings() {
        val storage = MemoryStorage().apply {
            values["QQ_OWNER/core.read_file"] = "DENY"
            values["QQ_OTHER/core.history-read"] = "DENY"
            values["QQ_OWNER/core.glob"] = "ALLOW"
            values["QQ_OWNER/platform.private"] = "DENY"
        }
        val store = AppToolPermissionStore(storage)
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.read_file", ToolPermissionSource.PLATFORM_OWNER)))
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.history-read", ToolPermissionSource.PLATFORM_OTHER)))
        assertFalse(store.permissions.value.containsKey(ToolPermissionKey("core.glob", ToolPermissionSource.PLATFORM_OWNER)))
        assertFalse(store.permissions.value.containsKey(ToolPermissionKey("platform.private", ToolPermissionSource.PLATFORM_OWNER)))
    }

    @Test
    fun privateGrantsAreBoundToInstallationAndAccountAndRevocable() = runBlocking {
        val storage = MemoryStorage()
        val store = AppToolPermissionStore(storage)
        val scope = ToolPermissionAccountScope("platform", "installation", "account")
        val key = ToolPermissionKey("platform.read", ToolPermissionSource.APP_MAIN, scope)
        val access = PluginToolAccess.ACCOUNT_READ
        assertEquals(ToolPermissionLevel.DENY, store.effective(key, access))
        store.set(key, ToolPermissionLevel.ALLOW, access)
        assertEquals(ToolPermissionLevel.ALLOW, AppToolPermissionStore(storage).effective(key, access))
        assertEquals(ToolPermissionLevel.DENY, store.effective(key.copy(accountScope = scope.copy(accountId = "other")), access))
        assertEquals(ToolPermissionLevel.DENY, store.effective(key.copy(accountScope = scope.copy(installationId = "other")), access))
        assertEquals(ToolPermissionLevel.DENY, store.effective(key.copy(source = ToolPermissionSource.PLATFORM_OTHER), access))
        store.revokePlatformScope(scope)
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionStore(storage).effective(key, access))
    }

    private class MemoryStorage : ToolPermissionStorage {
        val values = mutableMapOf<String, String>()
        var fail = false
        override fun read(): Map<String, String> = values.toMap()
        override fun write(key: String, value: String): Boolean {
            if (fail) return false
            values[key] = value
            return true
        }
    }
}
