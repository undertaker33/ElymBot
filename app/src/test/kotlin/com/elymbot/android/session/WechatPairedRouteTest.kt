package com.elymbot.android.session

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WechatPairedRouteTest {
    @Test
    fun onlyTheAuthenticatedPeerCanUseThePrivateRoute() {
        val identity = ToolInstallationIdentity("wechat", "install")
        val owner = PlatformOwnerIdentity(identity, "bot", "peer")
        val route = MessageRoute("wechat", "peer", "bot", "peer", identity, PlatformMessageScene.PRIVATE)
        assertTrue(isWechatPairedRoute(route, "bot", "peer", owner))
        assertFalse(isWechatPairedRoute(route, "bot", null, owner))
        assertFalse(isWechatPairedRoute(route, "bot", "other", owner))
        assertFalse(isWechatPairedRoute(route.copy(accountId = "other"), "bot", "peer", owner))
        assertFalse(isWechatPairedRoute(route.copy(actorId = "other"), "bot", "peer", owner))
        assertFalse(isWechatPairedRoute(route.copy(conversationId = "other"), "bot", "peer", owner))
        assertFalse(isWechatPairedRoute(route.copy(scene = PlatformMessageScene.GROUP), "bot", "peer", owner))
        assertFalse(isWechatPairedRoute(route.copy(installationIdentity = identity.copy(instanceId = "replacement")), "bot", "peer", owner))
        assertFalse(isWechatPairedRoute(route, "bot", "peer", null))
    }
}
