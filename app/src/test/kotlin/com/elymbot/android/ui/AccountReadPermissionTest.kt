package com.elymbot.android.ui

import com.elymbot.android.data.*
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.ToolScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AccountReadPermissionTest {
    private val scope = ToolPermissionAccountScope("example", "installation", "first")
    private val snapshot = ToolPermissionSourceSnapshot("example", "installation", "first", null, 1)
    private val item = ToolPermissionCatalogItem(
        "example.read", "Read", setOf(ToolScope.MAIN_SESSION, ToolScope.PERSONA_SESSION),
        PluginToolAvailability.AVAILABLE, PluginToolAccess.PUBLIC_READ, scope, requiresAccount = true,
    )

    @Test
    fun publicReadsNeverInheritAnotherAccountSourceOrUnscopedGrant() {
        val main = item.permissionKey(ToolPermissionSource.APP_MAIN)
        val persona = item.permissionKey(ToolPermissionSource.APP_PERSONA)
        assertEquals(ToolPermissionKey(item.toolId, ToolPermissionSource.APP_MAIN, scope), main)
        assertEquals(ToolPermissionKey(item.toolId, ToolPermissionSource.APP_PERSONA, scope), persona)
        val granted = mapOf(main to ToolPermissionLevel.ALLOW, persona.copy(accountScope = null) to ToolPermissionLevel.ALLOW)
        fun effective(key: ToolPermissionKey) =
            AppToolPermissionMatrix.effective(key, granted, item.access, item.requiresAccount)
        assertEquals(ToolPermissionLevel.ALLOW, effective(main))
        assertEquals(ToolPermissionLevel.DENY, effective(persona))
        assertEquals(ToolPermissionLevel.DENY, effective(main.copy(accountScope = scope.copy(accountId = "next"))))
        assertTrue(AppToolPermissionMatrix.levels(persona, PluginToolAccess.TASK_MANAGEMENT).isEmpty())
        assertTrue(AppToolPermissionMatrix.levels(persona, PluginToolAccess.ACCOUNT_READ).isEmpty())
        assertNull(item.copy(requiresAccount = false).permissionKey(ToolPermissionSource.APP_PERSONA).accountScope)
    }

    @Test
    fun snapshotMustMatchInstallationPlatformAndAccountWithoutAnOwner() {
        for (source in listOf(ToolPermissionSource.APP_MAIN, ToolPermissionSource.APP_PERSONA)) {
            val key = item.permissionKey(source)
            fun resolve(value: ToolPermissionSourceSnapshot) = key.currentAccountSnapshot(mapOf(scope.pluginId to value))
            assertEquals(snapshot, resolve(snapshot))
            assertNull(key.currentAccountSnapshot(emptyMap()))
            assertNull(resolve(snapshot.copy(installationId = "new")))
            assertNull(resolve(snapshot.copy(accountId = "other")))
            assertNull(resolve(snapshot.copy(platformId = "different")))
            assertTrue(!isCurrentAccountPermissionRequest(key, snapshot, resolve(snapshot.copy(revision = 2))))
        }
    }
}
