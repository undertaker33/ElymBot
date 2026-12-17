package com.elymbot.android.session

import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ToolPermissionSourceTest {
    @Test
    fun sourceRequiresHostAttestationAndScheduledFlag() {
        val app = MessageRoute("app", "main", actorId = "local-user")
        val qq = MessageRoute("platform", "private:123", "account", "123", ToolInstallationIdentity("platform", "runtime"), PlatformMessageScene.PRIVATE)
        val scheduled = MessageRoute("scheduled-task", "run", actorId = "scheduler")
        fun classify(route: MessageRoute, initiator: AgentTurnInitiator?, origin: ScheduledTaskManagementOrigin?, flag: Boolean) =
            classifyToolPermissionSource(ToolScope.MAIN_SESSION, "main", route, initiator, origin, flag)

        assertEquals(ToolPermissionSource.APP_MAIN, classify(app, AgentTurnInitiator(app, "m"), ScheduledTaskManagementOrigin.APP_MAIN, false))
        assertEquals(ToolPermissionSource.PLATFORM_OWNER, classify(qq, AgentTurnInitiator(qq, "m"), ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE, false))
        assertNull(classify(qq, AgentTurnInitiator(qq, "m"), null, false))
        assertNull(classify(app, AgentTurnInitiator(qq, "m"), ScheduledTaskManagementOrigin.APP_MAIN, false))
        assertNull(classify(scheduled, null, null, false))
        assertEquals(ToolPermissionSource.SCHEDULED, classify(scheduled, null, null, true))
        assertNull(classify(app, null, null, true))
    }

    @Test
    fun personaRoutesNeverAcquireMainWorkspaceAuthority() {
        val app = MessageRoute("app", "persona-session", actorId = "local-user")
        val qq = MessageRoute("platform", "group:42", "account", "123", ToolInstallationIdentity("platform", "runtime"), PlatformMessageScene.GROUP)
        assertEquals(ToolPermissionSource.APP_PERSONA, classifyToolPermissionSource(
            ToolScope.PERSONA_SESSION, "persona-session", app, AgentTurnInitiator(app, "m"), null, false,
        ))
        assertEquals(ToolPermissionSource.PLATFORM_OTHER, classifyToolPermissionSource(
            ToolScope.PERSONA_SESSION, "persona-session", qq, AgentTurnInitiator(qq, "m"), null, false,
        ))
        assertNull(classifyToolPermissionSource(ToolScope.PERSONA_SESSION, "persona-session", qq, null, null, false))
    }
}
