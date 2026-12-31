package com.elymbot.android.data

import com.elymbot.core.contract.PluginToolAccess
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AppToolPublicAccountPermissionTest {
    private val account = ToolPermissionAccountScope("fixture", "installation", "first")
    private val main = ToolPermissionKey("fixture.public", ToolPermissionSource.APP_MAIN, account)

    private class Storage : ToolPermissionStorage {
        private val values = mutableMapOf<String, String>()
        override fun read() = values.toMap()
        override fun write(key: String, value: String): Boolean {
            values[key] = value
            return true
        }
    }

    @Test
    fun accountPublicReadRequiresAnExplicitGrantPerSourceAndAccount() = runBlocking {
        val storage = Storage()
        val store = AppToolPermissionStore(storage)
        val access = PluginToolAccess.PUBLIC_READ
        val legacy = main.copy(accountScope = null)
        store.set(legacy, ToolPermissionLevel.ALLOW, access)
        assertEquals(ToolPermissionLevel.DENY, store.effective(main, access, true))

        store.set(main, ToolPermissionLevel.ALLOW, access, true)
        assertEquals(ToolPermissionLevel.ALLOW, store.effective(main, access, true))
        val persona = main.copy(source = ToolPermissionSource.APP_PERSONA)
        val second = main.copy(accountScope = account.copy(accountId = "second"))
        assertEquals(ToolPermissionLevel.DENY, store.effective(persona, access, true))
        assertEquals(ToolPermissionLevel.DENY, store.effective(second, access, true))
        store.set(persona, ToolPermissionLevel.ALLOW, access, true)
        store.set(main, ToolPermissionLevel.DENY, access, true)
        val restored = AppToolPermissionStore(storage)
        assertEquals(ToolPermissionLevel.DENY, restored.effective(main, access, true))
        assertEquals(ToolPermissionLevel.ALLOW, restored.effective(persona, access, true))
        assertEquals(ToolPermissionLevel.DENY, restored.effective(second, access, true))
    }

    @Test
    fun publicAccountSourcesAreBoundedAndOtherModesKeepTheirDefaults() {
        val access = PluginToolAccess.PUBLIC_READ
        val owner = main.copy(source = ToolPermissionSource.PLATFORM_OWNER, platformId = "fixture")
        val other = owner.copy(source = ToolPermissionSource.PLATFORM_OTHER)
        val scheduled = main.copy(source = ToolPermissionSource.SCHEDULED)
        val matrix = AppToolPermissionMatrix
        assertEquals(listOf(ToolPermissionLevel.DENY, ToolPermissionLevel.ALLOW), matrix.levels(main, access, true))
        assertEquals(matrix.levels(main, access, true), matrix.levels(owner, access, true))
        assertTrue(matrix.levels(other, access, true).isEmpty())
        assertTrue(matrix.levels(scheduled, access, true).isEmpty())
        assertTrue(matrix.levels(owner.copy(platformId = "other"), access, true).isEmpty())
        assertTrue(matrix.levels(main.copy(accountScope = null), access, true).isEmpty())
        assertEquals(ToolPermissionLevel.DENY, matrix.effective(main, emptyMap(), access, true))
        assertEquals(ToolPermissionLevel.ALLOW, matrix.effective(main.copy(accountScope = null), emptyMap(), access))
        assertEquals(ToolPermissionLevel.DENY, matrix.effective(main, emptyMap(), PluginToolAccess.ACCOUNT_READ))
        assertTrue(matrix.levels(main.copy(source = ToolPermissionSource.APP_PERSONA), PluginToolAccess.ACCOUNT_READ).isEmpty())
        assertTrue(matrix.levels(other, PluginToolAccess.PLATFORM_ACTION).contains(ToolPermissionLevel.ALLOW))
        assertTrue(matrix.levels(scheduled, PluginToolAccess.TASK_MANAGEMENT).isEmpty())
        assertTrue(requiresAccountPermission(access, true))
        assertTrue(requiresAccountPermission(PluginToolAccess.ACCOUNT_READ, false))
        assertTrue(requiresAccountPermission(PluginToolAccess.PLATFORM_ACTION, false))
        assertFalse(requiresAccountPermission(access, false))
        assertFalse(requiresAccountPermission(PluginToolAccess.TASK_MANAGEMENT, true))
    }

    @Test
    fun accountPermissionWritesRequireTheDisplayedCurrentTarget() {
        val snapshot = ToolPermissionSourceSnapshot("fixture", "installation", "first", null, 5L)
        assertTrue(isCurrentAccountPermissionRequest(main, snapshot, snapshot))
        assertTrue(isCurrentAccountPermissionRequest(main.copy(source = ToolPermissionSource.APP_PERSONA), snapshot, snapshot))
        assertFalse(isCurrentAccountPermissionRequest(main, snapshot, null))
        assertFalse(isCurrentAccountPermissionRequest(main, snapshot, snapshot.copy(revision = 6L)))
        assertFalse(isCurrentAccountPermissionRequest(main, snapshot, snapshot.copy(accountId = "second")))
        assertFalse(isCurrentAccountPermissionRequest(main.copy(accountScope = account.copy(installationId = "other")), snapshot, snapshot))
        assertFalse(isCurrentAccountPermissionRequest(main.copy(source = ToolPermissionSource.PLATFORM_OWNER), snapshot, snapshot))
        assertFalse(isCurrentAccountPermissionRequest(main.copy(platformId = "fixture"), snapshot, snapshot))
    }
}
