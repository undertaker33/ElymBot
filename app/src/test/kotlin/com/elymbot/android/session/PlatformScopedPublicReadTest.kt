package com.elymbot.android.session

import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ScheduledTaskGrantOrigin
import com.elymbot.core.contract.ScheduledTaskToolGrant
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlatformScopedPublicReadTest {
    private val installation = ToolInstallationIdentity("platform", "installation")
    private val owner = PlatformOwnerIdentity(installation, "account", "owner")
    private val route = MessageRoute("platform", "private:owner", "account", "owner", installation, PlatformMessageScene.PRIVATE)
    private val grant = ScheduledTaskToolGrant(installation, "read", "account", ScheduledTaskGrantOrigin.APP_MAIN)

    @Test
    fun platformAccountReadsRequireTheSameVerifiedPrivateOwner() {
        fun allowed(source: ToolPermissionSource, candidate: MessageRoute?, binding: PlatformOwnerIdentity? = owner) =
            scopedAccountReadSourceAllowed(source, candidate, installation, "account", binding)
        assertTrue(allowed(ToolPermissionSource.APP_MAIN, null))
        assertTrue(allowed(ToolPermissionSource.APP_PERSONA, null))
        assertTrue(allowed(ToolPermissionSource.PLATFORM_OWNER, route))
        assertFalse(allowed(ToolPermissionSource.PLATFORM_OWNER, route, null))
        assertFalse(allowed(ToolPermissionSource.PLATFORM_OWNER, route.copy(scene = PlatformMessageScene.GROUP)))
        assertFalse(allowed(ToolPermissionSource.PLATFORM_OWNER, route.copy(accountId = "other")))
        assertFalse(allowed(ToolPermissionSource.PLATFORM_OWNER, route.copy(actorId = "other")))
        assertFalse(allowed(ToolPermissionSource.PLATFORM_OWNER, route.copy(installationIdentity = installation.copy(pluginId = "other"))))
        assertFalse(allowed(ToolPermissionSource.PLATFORM_OTHER, route))
    }

    @Test
    fun scheduledReadRequiresOneExactAppGrantWithoutPlatformRoute() {
        fun match(grants: List<ScheduledTaskToolGrant>) = scopedPublicScheduledGrant(grants, "read", installation, "account")
        assertEquals(grant, match(listOf(grant, grant.copy(toolId = "other"))))
        assertNull(match(emptyList()))
        assertNull(match(listOf(grant, grant)))
        assertNull(match(listOf(grant.copy(toolId = "other"))))
        assertNull(match(listOf(grant.copy(accountId = "other"))))
        assertNull(match(listOf(grant.copy(installationIdentity = installation.copy(instanceId = "old")))))
        assertNull(match(listOf(grant.copy(authorizationOrigin = null))))
        assertNull(match(listOf(grant.copy(authorizationOrigin = ScheduledTaskGrantOrigin.BOUND_OWNER_PLATFORM_PRIVATE,
            authorizationRoute = route))))
        assertNull(match(listOf(grant.copy(authorizationRoute = route))))
    }
}
