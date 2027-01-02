package com.elymbot.android.data

import kotlinx.coroutines.runBlocking
import com.elymbot.core.contract.PluginToolAccess
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppToolPermissionStoreTest {
    @Test
    fun observingCurrentAccountDoesNotRevokeItsOwnerGrantForOldDeniedScopes() = runBlocking {
        val storage = MemoryStorage()
        val store = AppToolPermissionStore(storage)
        val current = ToolPermissionAccountScope("telegram", "current-install", "current-account")
        val old = current.copy(installationId = "old-install", accountId = "old-account")
        val other = ToolPermissionAccountScope("wechat", "other-install", "other-account")
        fun key(tool: String, scope: ToolPermissionAccountScope) =
            ToolPermissionKey(tool, ToolPermissionSource.PLATFORM_OWNER, scope, platformId = "telegram")
        val denied = key("telegram_chat", old)
        val oldGrant = key("telegram_member", old)
        val currentGrant = key("telegram_chat", current)
        val currentMember = key("telegram_member", current)
        val otherGrant = key("wechat_chat", other)
        val sharedOwnerGrant = ToolPermissionKey("core.material_read", ToolPermissionSource.PLATFORM_OWNER, platformId = "telegram")
        val access = PluginToolAccess.ACCOUNT_READ
        store.set(denied, ToolPermissionLevel.DENY, access)
        for (grant in listOf(oldGrant, currentGrant, currentMember, otherGrant)) {
            store.set(grant, ToolPermissionLevel.ALLOW, access)
        }
        store.set(sharedOwnerGrant, ToolPermissionLevel.ALLOW)

        store.revokeObsoletePlatformScopes(current)

        val restored = AppToolPermissionStore(storage)
        assertEquals(ToolPermissionLevel.DENY, restored.effective(denied, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(oldGrant, access))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(currentGrant, access))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(currentMember, access))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(otherGrant, access))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(sharedOwnerGrant))
        restored.revokePlatformOwner(current)
        assertEquals(ToolPermissionLevel.DENY, restored.effective(currentGrant, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(currentMember, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(sharedOwnerGrant))
    }

    @Test
    fun platformWritesRequireTheRenderedAuthorityForSensitiveAndPublicTools() {
        for (platform in listOf("qq", "wechat")) {
            val source = ToolPermissionSourceSnapshot(platform, "install", "account", "owner", 4)
            val scope = ToolPermissionAccountScope("tool-plugin", "tool-install", "tool-account")
            for (key in listOf(
                ToolPermissionKey("core.material_read", ToolPermissionSource.PLATFORM_OWNER, platformId = platform),
                ToolPermissionKey("platform.send", ToolPermissionSource.PLATFORM_OWNER, scope, platform),
            )) {
                assertTrue(isCurrentPlatformPermissionRequest(key, source, source))
                assertFalse(isCurrentPlatformPermissionRequest(key, source, null))
                assertFalse(isCurrentPlatformPermissionRequest(key, source, source.copy(accountId = "replacement")))
                assertFalse(isCurrentPlatformPermissionRequest(key, source, source.copy(ownerActorId = "replacement")))
                assertFalse(isCurrentPlatformPermissionRequest(key, source, source.copy(installationId = "replacement")))
                assertFalse(isCurrentPlatformPermissionRequest(key, source, source.copy(revision = 5)))
                assertFalse(isCurrentPlatformPermissionRequest(key.copy(platformId = "other"), source, source))
            }
            val unbound = source.copy(ownerActorId = null)
            assertFalse(isCurrentPlatformPermissionRequest(
                ToolPermissionKey("core.material_read", ToolPermissionSource.PLATFORM_OWNER, platformId = platform), unbound, unbound,
            ))
            assertTrue(isCurrentPlatformPermissionRequest(
                ToolPermissionKey("elymbot.current-time", ToolPermissionSource.PLATFORM_OTHER, platformId = platform), unbound, unbound,
            ))
        }
    }

    @Test
    fun emergencyDenialRemainsDeniedInMemoryWhenStorageFails() = runBlocking {
        val storage = MemoryStorage()
        val store = AppToolPermissionStore(storage)
        val key = ToolPermissionKey("core.material_read", ToolPermissionSource.PLATFORM_OWNER, platformId = "qq")
        store.set(key, ToolPermissionLevel.ALLOW)
        storage.fail = true
        assertTrue(runCatching { store.deny(key) }.isFailure)
        assertEquals(ToolPermissionLevel.DENY, store.effective(key))
    }

    @Test
    fun platformSourcesRemainIndependentAndLegacyRestrictionsDoNotExpand() = runBlocking {
        val storage = MemoryStorage().apply {
            values["QQ_OWNER/core.history-read"] = "DENY"
            values["QQ_OWNER/core.material_read"] = "ALLOW"
            values["QQ_OTHER/core.history-read"] = "DENY"
        }
        val store = AppToolPermissionStore(storage)
        val owner = ToolPermissionKey("core.history-read", ToolPermissionSource.PLATFORM_OWNER, platformId = "wechat")
        assertEquals(ToolPermissionLevel.DENY, store.effective(owner))
        assertEquals(ToolPermissionLevel.DENY, store.effective(owner.copy(platformId = "qq")))
        val glob = owner.copy(toolId = "core.material_read")
        assertEquals(ToolPermissionLevel.ALLOW, store.effective(glob.copy(platformId = "qq")))
        assertFalse(store.permissions.value.containsKey(glob))
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey(
            "core.history-read", ToolPermissionSource.PLATFORM_OTHER, platformId = "wechat",
        )))
        store.set(owner, ToolPermissionLevel.DENY)
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionStore(storage).effective(owner))
        assertEquals(ToolPermissionLevel.DENY, store.effective(owner.copy(platformId = "qq")))
        store.revokePlatformOwner(ToolPermissionAccountScope("wechat", "install", "account"))
        assertEquals(ToolPermissionLevel.ALLOW, store.effective(glob.copy(platformId = "qq")))
    }

    @Test
    fun filePermissionsCannotExpandTheSourceBoundary() {
        val owners = setOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.APP_PERSONA, ToolPermissionSource.PLATFORM_OWNER)
        val read = listOf("core.material_list", "core.material_search", "core.material_read", "core.material_create")
        val write = listOf("core.material_modify", "core.material_move", "core.material_delete")
        for (tool in read + write) {
            for (source in ToolPermissionSource.entries) {
                val key = ToolPermissionKey(tool, source)
                val mainAccess = source in owners
                val expected = if (!mainAccess) ToolPermissionLevel.DENY else if (tool in write) ToolPermissionLevel.ASK else ToolPermissionLevel.ALLOW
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
        val key = ToolPermissionKey("core.material_modify", ToolPermissionSource.APP_MAIN)
        val store = AppToolPermissionStore(storage)
        store.set(key, ToolPermissionLevel.ALLOW)
        assertEquals(ToolPermissionLevel.ALLOW, AppToolPermissionStore(storage).effective(key))
        storage.fail = true
        assertTrue(runCatching { store.set(key, ToolPermissionLevel.DENY) }.isFailure)
        assertEquals(ToolPermissionLevel.ALLOW, store.effective(key))
        assertFalse(runCatching {
            store.set(ToolPermissionKey("core.material_read", ToolPermissionSource.PLATFORM_OTHER), ToolPermissionLevel.ALLOW)
        }.isSuccess)
    }

    @Test
    fun invalidStoredValuesFailClosed() {
        val storage = MemoryStorage().apply {
            values["APP_MAIN/core.material_read"] = "invalid"
            values["PLATFORM_OTHER/core.material_search"] = "ALLOW"
        }
        val store = AppToolPermissionStore(storage)
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.material_read", ToolPermissionSource.APP_MAIN)))
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.material_search", ToolPermissionSource.PLATFORM_OTHER)))
    }

    @Test
    fun oldAppRestrictionsNeverTransferGrantsOrPluginSettings() {
        val storage = MemoryStorage().apply {
            values["QQ_OWNER/core.material_read"] = "DENY"
            values["QQ_OTHER/core.history-read"] = "DENY"
            values["QQ_OWNER/core.material_search"] = "ALLOW"
            values["QQ_OWNER/platform.private"] = "DENY"
        }
        val store = AppToolPermissionStore(storage)
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.material_read", ToolPermissionSource.PLATFORM_OWNER)))
        assertEquals(ToolPermissionLevel.DENY, store.effective(ToolPermissionKey("core.history-read", ToolPermissionSource.PLATFORM_OTHER)))
        assertFalse(store.permissions.value.containsKey(ToolPermissionKey("core.material_search", ToolPermissionSource.PLATFORM_OWNER)))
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

    @Test
    fun accountSwitchIsIndependentOfSourceGrantsAndOwnerRevocation() = runBlocking {
        val storage = MemoryStorage()
        val store = AppToolPermissionStore(storage)
        val scope = ToolPermissionAccountScope("qq", "install", "account")
        val access = PluginToolAccess.PLATFORM_ACTION
        val app = ToolPermissionKey("qq_send", ToolPermissionSource.APP_MAIN, scope)
        val owner = app.copy(source = ToolPermissionSource.PLATFORM_OWNER)
        val other = app.copy(source = ToolPermissionSource.PLATFORM_OTHER)
        assertTrue(store.platformToolEnabled(scope, "qq_send"))
        store.set(app, ToolPermissionLevel.ALLOW, access)
        store.set(owner, ToolPermissionLevel.ALLOW, access)
        store.set(other, ToolPermissionLevel.DENY, access)
        store.setPlatformToolEnabled(scope, "qq_send", false)
        assertFalse(store.platformToolEnabled(scope, "qq_send"))
        assertTrue(store.platformToolEnabled(scope, "qq_friends"))
        assertTrue(store.platformToolEnabled(scope.copy(accountId = "other"), "qq_send"))
        assertTrue(store.platformToolEnabled(scope.copy(installationId = "other"), "qq_send"))
        assertTrue(store.platformToolEnabled(scope.copy(pluginId = "other"), "qq_send"))
        assertEquals(ToolPermissionLevel.ALLOW, store.effective(app, access))
        assertEquals(ToolPermissionLevel.ALLOW, store.effective(owner, access))

        store.revokePlatformOwner(scope)
        val restored = AppToolPermissionStore(storage)
        assertFalse(restored.platformToolEnabled(scope, "qq_send"))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(app, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(owner, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(other, access))
        restored.setPlatformToolEnabled(scope, "qq_send", true)
        assertTrue(restored.platformToolEnabled(scope, "qq_send"))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(app, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(owner, access))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(other, access))
    }

    @Test
    fun failedAccountSwitchWriteDoesNotChangeThePublishedState() = runBlocking {
        val storage = MemoryStorage().apply { fail = true }
        val store = AppToolPermissionStore(storage)
        val scope = ToolPermissionAccountScope("qq", "install", "account")
        assertTrue(runCatching { store.setPlatformToolEnabled(scope, "qq_send", false) }.isFailure)
        assertTrue(store.platformToolEnabled(scope, "qq_send"))
        assertTrue(store.platformTools.value.isEmpty())
        assertTrue(AppToolPermissionStore(storage).platformToolEnabled(scope, "qq_send"))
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
