package com.elymbot.android.session

import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ToolPermissionAccountScope
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.ToolPermissionStorage
import com.elymbot.android.runtime.pluginpackage.PluginToolAccessState
import com.elymbot.android.runtime.pluginpackage.PluginToolRuntimeSnapshot
import com.elymbot.android.runtime.pluginpackage.ToolRuntimeAccess
import com.elymbot.core.contract.AgentMessage
import com.elymbot.core.contract.AgentMessageSegment
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolImageAccessBinding
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolScope
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Image bindings are host-only and follow live account and source permissions. */
class AppToolImageAccessPolicyTest {
    private val identity = ToolInstallationIdentity("fixture", "runtime")
    private val firstAccount = ToolPermissionAccountScope("fixture", "installation", "first")
    private val definition = ToolDefinition("fixture.read", "read", "Read", "{}", ToolScope.entries.toSet())
    private val owner = ToolRegistrationOwner.Plugin(identity)

    private class Storage : ToolPermissionStorage {
        private val values = mutableMapOf<String, String>()
        override fun read() = values.toMap()
        override fun write(key: String, value: String): Boolean {
            values[key] = value
            return true
        }
    }

    private inner class Runtime : ToolRuntimeAccess {
        var currentIdentity = identity
        var currentDefinition = definition
        var state = PluginToolAccessState.ACTIVE
        var account: ToolPermissionAccountScope? = firstAccount
        var declaration = PluginToolDeclaration(definition.id, PluginToolAccess.ACCOUNT_READ, requiresAccount = true)
        var configured = true
        var platform = true

        override fun pluginToolDiscoverySnapshot() = listOf(
            PluginToolRuntimeSnapshot(currentDefinition, currentIdentity, PluginToolAvailability.AVAILABLE),
        )

        override fun toolAccessState(identity: ToolInstallationIdentity) =
            if (identity == currentIdentity) state else PluginToolAccessState.REPLACED

        override fun activeToolDeclaration(identity: ToolInstallationIdentity, toolId: String) =
            declaration.takeIf { toolAccessState(identity) == PluginToolAccessState.ACTIVE && it.toolId == toolId }

        override fun isToolConfigured(identity: ToolInstallationIdentity, toolId: String) =
            configured && activeToolDeclaration(identity, toolId) != null

        override fun isPlatformInstallation(identity: ToolInstallationIdentity) =
            platform && toolAccessState(identity) == PluginToolAccessState.ACTIVE

        override fun activePlatformPermissionScope(identity: ToolInstallationIdentity) =
            account.takeIf { isPlatformInstallation(identity) }
    }

    private inner class Fixture {
        val runtime = Runtime()
        val permissions = AppToolPermissionStore(Storage())
        var originVisible = true
        var platformVisible = true
        var scheduledAuthorized = false
        var authorityRevision = 0L
        var onPlatformVisible: () -> Unit = {}
        val policy = AppToolAccessPolicy(
            runtime, permissions,
            originVisible = { _, _ -> originVisible },
            platformToolVisible = { context, _ ->
                onPlatformVisible()
                if (context.isScheduledTurn) scheduledAuthorized else platformVisible
            },
            platformAuthorityRevision = { pluginId ->
                assertEquals(identity.pluginId, pluginId)
                authorityRevision
            },
        )

        suspend fun grant(
            account: ToolPermissionAccountScope,
            level: ToolPermissionLevel = ToolPermissionLevel.ALLOW,
            source: ToolPermissionSource = ToolPermissionSource.APP_MAIN,
            platformId: String? = null,
        ) {
            permissions.set(ToolPermissionKey(definition.id, source, account, platformId),
                level, runtime.declaration.access, runtime.declaration.requiresAccount)
        }

        fun binding(context: ToolAccessContext = appContext()) = policy.currentToolImageBinding(definition, owner, context)
    }

    private fun requestContext(
        route: MessageRoute,
        scope: ToolScope,
        sessionId: String,
        origin: ScheduledTaskManagementOrigin? = null,
        scheduled: Boolean = false,
        publicScopeId: String? = null,
    ): ToolAccessContext {
        val input = AgentMessage("input", origin = route, segments = listOf(AgentMessageSegment.Text("read")))
        val context = ToolAccessContext(scope, sessionId = sessionId, inputMessage = input, publicScopeId = publicScopeId)
        val initiator = AgentTurnInitiator(route, "input")
            .withHostScheduledTaskManagementOrigin(origin)
        // Core stamps this host-only value when creating a real request.
        val stamp = ToolAccessContext::class.java.declaredMethods.single {
            it.name.startsWith("withTurnInitiator") && !java.lang.reflect.Modifier.isStatic(it.modifiers) &&
                it.parameterTypes.contentEquals(arrayOf(AgentTurnInitiator::class.java, java.lang.Boolean.TYPE))
        }
        return stamp.invoke(context, initiator, scheduled) as ToolAccessContext
    }

    private fun appContext(persona: Boolean = false): ToolAccessContext = if (persona) {
        requestContext(MessageRoute("app", "persona", actorId = "local-user"), ToolScope.PERSONA_SESSION, "persona")
    } else {
        requestContext(MessageRoute("app", "main", actorId = "local-user"), ToolScope.MAIN_SESSION, "main",
            ScheduledTaskManagementOrigin.APP_MAIN)
    }

    @Test
    fun trailingLambdaStillControlsTimeAwareness() {
        val runtime = Runtime().apply {
            currentDefinition = definition.copy(id = "elymbot.scheduled-tasks")
            declaration = PluginToolDeclaration(currentDefinition.id, PluginToolAccess.TASK_MANAGEMENT)
        }
        var enabled = false
        val policy = AppToolAccessPolicy(runtime, AppToolPermissionStore(Storage()),
            originVisible = { _, _ -> true }) { enabled }
        assertEquals(PluginToolAvailability.PRECONDITION_MISSING, policy.discoverPluginTools(appContext()).single().availability)
        enabled = true
        assertEquals(PluginToolAvailability.AVAILABLE, policy.discoverPluginTools(appContext()).single().availability)
    }

    @Test
    fun accountSwitchRequiresTheNewAccountGrant() = runBlocking {
        val fixture = Fixture()
        fixture.grant(firstAccount)
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding())

        val second = firstAccount.copy(accountId = "second")
        fixture.runtime.account = second
        assertNull(fixture.binding())
        fixture.grant(second)
        assertEquals(ToolImageAccessBinding.Account("second"), fixture.binding())

        fixture.runtime.account = firstAccount
        fixture.onPlatformVisible = { fixture.runtime.account = second }
        assertNull(fixture.binding())
    }

    @Test
    fun returningToTheSameAccountDoesNotReuseAnEarlierBinding() = runBlocking {
        val fixture = Fixture()
        fixture.authorityRevision = 1L
        fixture.grant(firstAccount)
        val original = fixture.binding()
        assertEquals(ToolImageAccessBinding.Account("first", 1L), original)

        val second = firstAccount.copy(accountId = "second")
        fixture.runtime.account = second
        fixture.authorityRevision = 2L
        fixture.grant(second)
        assertEquals(ToolImageAccessBinding.Account("second", 2L), fixture.binding())

        fixture.runtime.account = firstAccount
        fixture.authorityRevision = 3L
        val returned = fixture.binding()
        assertEquals(ToolImageAccessBinding.Account("first", 3L), returned)
        assertNotEquals(original, returned)

        // Signing in again can retain the same account and installation.
        fixture.authorityRevision = 4L
        assertEquals(ToolImageAccessBinding.Account("first", 4L), fixture.binding())
        assertNotEquals(returned, fixture.binding())
    }

    @Test
    fun revisionChangeDuringBindingDeniesTheImage() = runBlocking {
        val fixture = Fixture()
        fixture.authorityRevision = 5L
        fixture.grant(firstAccount)
        fixture.onPlatformVisible = { fixture.authorityRevision++ }
        assertNull(fixture.binding())
    }

    @Test
    fun liveRevocationAndInstallationChangesDenyImages() = runBlocking {
        val fixture = Fixture()
        fixture.grant(firstAccount)
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding())

        fixture.permissions.setPlatformToolEnabled(firstAccount, definition.id, false)
        assertNull(fixture.binding())
        fixture.permissions.setPlatformToolEnabled(firstAccount, definition.id, true)
        fixture.grant(firstAccount, ToolPermissionLevel.DENY)
        assertNull(fixture.binding())
        fixture.grant(firstAccount)

        fixture.originVisible = false
        assertNull(fixture.binding())
        fixture.originVisible = true
        fixture.platformVisible = false
        assertNull(fixture.binding())
        fixture.platformVisible = true
        fixture.runtime.configured = false
        assertNull(fixture.binding())
        fixture.runtime.configured = true
        fixture.runtime.account = null
        assertNull(fixture.binding())
        fixture.runtime.declaration = PluginToolDeclaration(definition.id, PluginToolAccess.ACCOUNT_READ)
        assertNull(fixture.binding())
        fixture.runtime.account = firstAccount.copy(pluginId = "other")
        assertNull(fixture.binding())
        fixture.runtime.account = firstAccount

        for (state in listOf(PluginToolAccessState.DISABLED, PluginToolAccessState.UNINSTALLED,
            PluginToolAccessState.REPLACED, PluginToolAccessState.UNAVAILABLE, PluginToolAccessState.RESTORING)) {
            fixture.runtime.state = state
            assertNull("$state", fixture.binding())
        }
        fixture.runtime.state = PluginToolAccessState.ACTIVE
        fixture.runtime.currentIdentity = identity.copy(instanceId = "replacement")
        assertNull(fixture.binding())
    }

    @Test
    fun accountRequirementsBindEvenWhenTheReadDeclarationIsPublic() = runBlocking {
        val fixture = Fixture()
        fixture.runtime.declaration = PluginToolDeclaration(definition.id, PluginToolAccess.PUBLIC_READ, requiresAccount = true)
        assertNull(fixture.binding())
        fixture.grant(firstAccount)
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding())
        fixture.grant(firstAccount, ToolPermissionLevel.DENY)
        assertNull(fixture.binding())
        assertEquals(false, fixture.policy.canAdvertise(definition, owner, appContext()))
        fixture.runtime.account = null
        assertNull(fixture.binding())

        fixture.runtime.declaration = PluginToolDeclaration(definition.id, PluginToolAccess.PUBLIC_READ, requiresTarget = true)
        assertNull(fixture.binding())
        fixture.runtime.account = firstAccount
        fixture.grant(firstAccount)
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding())
    }

    @Test
    fun accountPublicReadsRequireSeparateSourceGrantsAndScheduledRecheck() = runBlocking {
        val fixture = Fixture()
        fixture.runtime.declaration = PluginToolDeclaration(definition.id, PluginToolAccess.PUBLIC_READ, requiresAccount = true)
        val persona = appContext(persona = true)
        val scheduled = requestContext(MessageRoute("scheduled-task", "run", actorId = "scheduler"),
            ToolScope.MAIN_SESSION, "main", scheduled = true)
        val other = requestContext(MessageRoute("fixture", "group", "first", "other", identity,
            PlatformMessageScene.GROUP), ToolScope.PERSONA_SESSION, "persona")
        val ownerRoute = MessageRoute("fixture", "private:owner", "first", "owner", identity,
            PlatformMessageScene.PRIVATE)
        val platformOwner = requestContext(ownerRoute, ToolScope.MAIN_SESSION, "main",
            ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE)

        fixture.grant(firstAccount)
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding())
        assertNull(fixture.binding(persona))
        assertNull(fixture.binding(other))
        assertNull(fixture.binding(platformOwner))
        assertNull(fixture.binding(scheduled))
        fixture.grant(firstAccount, source = ToolPermissionSource.APP_PERSONA)
        fixture.grant(firstAccount, source = ToolPermissionSource.PLATFORM_OWNER, platformId = "fixture")
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding(persona))
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding(platformOwner))
        assertNull(fixture.binding(other))
        // The host callback represents the exact persisted grant and its current APP_MAIN permission.
        fixture.scheduledAuthorized = true
        assertEquals(ToolImageAccessBinding.Account("first"), fixture.binding(scheduled))
        fixture.scheduledAuthorized = false
        assertNull(fixture.binding(scheduled))
        fixture.permissions.setPlatformToolEnabled(firstAccount, definition.id, false)
        assertNull(fixture.binding())
        assertNull(fixture.binding(persona))
        assertNull(fixture.binding(platformOwner))
    }

    @Test
    fun ordinaryReadsUseInstallationAndWritesNeverFallBack() = runBlocking {
        val fixture = Fixture()
        fixture.runtime.platform = false
        fixture.runtime.account = null
        fixture.runtime.declaration = PluginToolDeclaration(definition.id, PluginToolAccess.PUBLIC_READ)
        assertEquals(ToolImageAccessBinding.Installation, fixture.binding())
        assertTrue(fixture.policy.canAdvertise(definition, owner, appContext()))
        fixture.originVisible = false
        assertNull(fixture.binding())
        fixture.originVisible = true

        fixture.permissions.set(ToolPermissionKey(definition.id, ToolPermissionSource.APP_MAIN),
            ToolPermissionLevel.DENY, PluginToolAccess.PUBLIC_READ)
        assertNull(fixture.binding())
        fixture.permissions.set(ToolPermissionKey(definition.id, ToolPermissionSource.APP_MAIN),
            ToolPermissionLevel.ALLOW, PluginToolAccess.PUBLIC_READ)
        assertEquals(ToolImageAccessBinding.Installation, fixture.binding())

        fixture.runtime.declaration = PluginToolDeclaration(definition.id, PluginToolAccess.PUBLIC_READ, requiresAccount = true)
        assertNull(fixture.binding())
        fixture.runtime.platform = true
        fixture.runtime.account = firstAccount
        for (access in listOf(PluginToolAccess.PLATFORM_ACTION, PluginToolAccess.TASK_MANAGEMENT)) {
            fixture.runtime.declaration = PluginToolDeclaration(definition.id, access)
            val key = ToolPermissionKey(definition.id, ToolPermissionSource.APP_MAIN,
                firstAccount.takeIf { access == PluginToolAccess.PLATFORM_ACTION })
            fixture.permissions.set(key, ToolPermissionLevel.ALLOW, access)
            assertTrue("$access", fixture.policy.canAdvertise(definition, owner, appContext()))
            assertNull("$access", fixture.binding())
        }
    }
}
