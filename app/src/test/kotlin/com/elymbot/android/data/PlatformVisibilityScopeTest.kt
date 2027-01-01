package com.elymbot.android.data

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class PlatformVisibilityScopeTest {
    @Test
    fun sharedCommunityHistoryIsLimitedToTheSameAccountInstallationPostAndRoot() {
        val installation = ToolInstallationIdentity("platform", "installed")
        val route = MessageRoute("platform", "conversation", "account", "alice", installation,
            PlatformMessageScene.COMMENT, "content", "thread")
        val scope = platformVisibilityScopeId(installation, route, sharedCommunityThread = true)
        assertEquals(scope, platformVisibilityScopeId(installation, route.copy(actorId = "bob"), sharedCommunityThread = true))
        for (other in listOf(route.copy(threadId = "other"), route.copy(contentId = "another-post"), route.copy(accountId = "other"))) {
            assertNotEquals(scope, platformVisibilityScopeId(installation, other, sharedCommunityThread = true))
        }
        assertNotEquals(scope, platformVisibilityScopeId(installation.copy(instanceId = "other"), route, sharedCommunityThread = true))
    }

    @Test
    fun nonCommunityRoutesKeepExistingActorIsolationAndGroupPolicy() {
        val installation = ToolInstallationIdentity("platform", "installed")
        val route = MessageRoute("platform", "conversation", "account", "alice", installation,
            PlatformMessageScene.COMMENT, "content", "thread")
        assertNotEquals(platformVisibilityScopeId(installation, route),
            platformVisibilityScopeId(installation, route.copy(actorId = "bob")))
        val group = route.copy(scene = PlatformMessageScene.GROUP)
        assertEquals(platformConversationScopeId(installation, group, true), platformConversationScopeId(installation, group.copy(actorId = "bob"), true))
        assertNotEquals(platformConversationScopeId(installation, group, false), platformConversationScopeId(installation, group.copy(actorId = "bob"), false))
    }
}
