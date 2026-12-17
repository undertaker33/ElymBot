package com.elymbot.android.session

import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolScope
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledTaskRoutePolicyTest {
    private val qq = MessageRoute("platform", "private:123", "account", "123", ToolInstallationIdentity("platform", "runtime"), PlatformMessageScene.PRIVATE)
    private val initiator = AgentTurnInitiator(qq, "message")

    @Test
    fun ownerPrivateRouteRequiresOriginalTurnAttestation() {
        val origin = ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE
        assertTrue(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", qq, initiator, origin))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", qq, initiator, null))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", qq, null, origin))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", qq, initiator.copy(messageId = null), origin))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", qq.copy(actorId = "456"), initiator, origin))
        assertFalse(scheduledTaskRouteAllows(ToolScope.PERSONA_SESSION, "main", qq, initiator, origin))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "other", qq, initiator, origin))
    }

    @Test
    fun ownerAttestationCannotAuthorizeOtherRouteShapes() {
        val origin = ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE
        for (route in listOf(
            qq.copy(accountId = null),
            qq.copy(actorId = null),
            qq.copy(installationIdentity = null),
            qq.copy(scene = PlatformMessageScene.GROUP),
            qq.copy(scene = PlatformMessageScene.COMMENT),
        )) {
            assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", route, AgentTurnInitiator(route, "message"), origin))
        }
    }

    @Test
    fun appMainStillRequiresAppRouteAndAttestation() {
        val app = MessageRoute("app", "main", actorId = "local-user")
        assertTrue(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", app, AgentTurnInitiator(app, "message"), ScheduledTaskManagementOrigin.APP_MAIN))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", app, null, null))
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", qq, initiator, ScheduledTaskManagementOrigin.APP_MAIN))
    }
}
