package com.elymbot.android.session

import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.AppToolPermissionMatrix
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PlatformAccountType
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ToolPermissionSourceTest {
    @Test
    fun actionAuthorityRequiresExplicitSharedDelegationAndKeepsBotTargetsScoped() {
        val shared = PlatformAccountType.SHARED
        val bot = PlatformAccountType.BOT
        val owner = ToolPermissionSource.PLATFORM_OWNER
        val other = ToolPermissionSource.PLATFORM_OTHER
        assertEquals(PlatformActionAuthority.CONFIRM, platformActionAuthority(ToolPermissionSource.APP_MAIN, shared, false))
        assertEquals(PlatformActionAuthority.CONFIRM, platformActionAuthority(owner, shared, true))
        assertEquals(PlatformActionAuthority.DENIED, platformActionAuthority(other, shared, true))
        assertEquals(PlatformActionAuthority.DENIED, platformActionAuthority(other, shared, false))
        assertEquals(PlatformActionAuthority.ALLOWED, platformActionAuthority(owner, bot, true))
        assertEquals(PlatformActionAuthority.ALLOWED, platformActionAuthority(other, bot, true))
        assertEquals(PlatformActionAuthority.DENIED, platformActionAuthority(other, bot, false))
        assertEquals(PlatformActionAuthority.CONFIRM, platformActionAuthority(owner, bot, false))
        assertEquals(PlatformActionAuthority.DENIED, platformActionAuthority(ToolPermissionSource.APP_PERSONA, bot, true))
        // Scheduled authority applies only after the host has verified the persisted task grant and exact target.
        assertEquals(PlatformActionAuthority.ALLOWED, platformActionAuthority(ToolPermissionSource.SCHEDULED, shared, false))
    }

    @Test
    fun sameToolGrantsDoNotCrossSourcesOrAccounts() {
        val account = ToolPermissionAccountScope("platform", "install", "account")
        val app = ToolPermissionKey("platform.send", ToolPermissionSource.APP_MAIN, account)
        val owner = app.copy(source = ToolPermissionSource.PLATFORM_OWNER)
        val other = app.copy(source = ToolPermissionSource.PLATFORM_OTHER)
        val grants = mapOf(app to ToolPermissionLevel.ALLOW)
        val access = PluginToolAccess.PLATFORM_ACTION
        assertEquals(ToolPermissionLevel.ALLOW, AppToolPermissionMatrix.effective(app, grants, access))
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(owner, grants, access))
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(other, grants, access))
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(
            app.copy(accountScope = account.copy(accountId = "replacement")), grants, access,
        ))
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(
            app.copy(accountScope = account.copy(installationId = "replacement")), grants, access,
        ))
        // A Bot's other-source action needs its own explicit grant. The live host
        // still checks account type, current target and delegation before execution.
        val botGrant = grants + (other to ToolPermissionLevel.ALLOW)
        assertEquals(ToolPermissionLevel.ALLOW, AppToolPermissionMatrix.effective(other, botGrant, access))
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(owner, botGrant, access))
        assertEquals(ToolPermissionLevel.DENY, AppToolPermissionMatrix.effective(
            other, botGrant, PluginToolAccess.ACCOUNT_READ,
        ))
    }

    @Test
    fun publicMaterialCannotReadWorkspaceOrOldResultsEvenWithAnAllowlist() {
        val source = ToolPermissionSource.PLATFORM_OTHER
        for (tool in listOf("core.material_list", "core.material_search", "core.material_read", "core.material_create",
            "core.material_modify", "core.material_move", "core.material_delete", "core.tool_result_read")) {
            assertFalse(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, source, "public-thread", tool))
            assertFalse(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, source, null, tool))
            assertFalse(allowsToolMaterialAccess(ToolScope.PERSONA_SESSION, source, "public-thread", tool))
            assertTrue(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, ToolPermissionSource.APP_MAIN, null, tool))
        }
        assertTrue(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, source, "public-thread", "core.history-read"))
        assertFalse(allowsToolMaterialAccess(ToolScope.MAIN_SESSION, source, null, "core.history-read"))
    }

    @Test
    fun changedTargetOrNonPrivateOwnerCannotAcquireManagementAuthority() {
        val route = MessageRoute("platform", "conversation", "account", "owner",
            ToolInstallationIdentity("platform", "runtime"), PlatformMessageScene.PRIVATE)
        val origin = ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE
        val initiator = AgentTurnInitiator(route, "original")
        assertTrue(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", route, initiator, origin))
        for (changed in listOf(route.copy(accountId = "other"), route.copy(actorId = "other"),
            route.copy(conversationId = "other"), route.copy(installationIdentity = ToolInstallationIdentity("platform", "new")),
            route.copy(scene = PlatformMessageScene.GROUP), route.copy(scene = PlatformMessageScene.COMMENT))) {
            assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", changed, initiator, origin))
            assertNull(classifyToolPermissionSource(ToolScope.MAIN_SESSION, "main", changed, initiator, origin, false))
        }
        assertFalse(scheduledTaskRouteAllows(ToolScope.MAIN_SESSION, "main", route, initiator, null))
    }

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
