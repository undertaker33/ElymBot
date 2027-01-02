package com.elymbot.android.data

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlatformVisibilityScopeTest {
    @Test
    fun communityActorsAndInstallationsAreIsolatedWhileSharedGroupsCanShare() {
        val installation = ToolInstallationIdentity("platform", "installed")
        val route = MessageRoute("platform", "conversation", "account", "alice", installation,
            PlatformMessageScene.COMMENT, "content", "thread")
        val scope = platformVisibilityScopeId(installation, route)
        assertNotEquals(scope, platformVisibilityScopeId(installation, route.copy(actorId = "bob")))
        assertNotEquals(scope, platformVisibilityScopeId(installation.copy(instanceId = "other"), route))
        assertNotEquals(scope, platformVisibilityScopeId(installation, route.copy(threadId = "other")))
        val group = route.copy(scene = PlatformMessageScene.GROUP)
        assertEquals(platformConversationScopeId(installation, group, true), platformConversationScopeId(installation, group.copy(actorId = "bob"), true))
        assertNotEquals(platformConversationScopeId(installation, group, false), platformConversationScopeId(installation, group.copy(actorId = "bob"), false))
    }
}
