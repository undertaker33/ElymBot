package com.elymbot.android.session

import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.data.requiresAccountPermission
import com.elymbot.android.runtime.pluginpackage.ToolRuntimeAccess
import com.elymbot.android.runtime.pluginpackage.PluginToolAccessState
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.BuiltInOnlyToolAccessPolicy
import com.elymbot.core.contract.CommunityActionReceipt
import com.elymbot.core.contract.CommunityDispatchResult
import com.elymbot.core.contract.PlatformActionArguments
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.PluginToolAccess
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.PluginToolDeclaration
import com.elymbot.core.contract.PluginToolDiscovery
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolImageAccessBinding
import com.elymbot.core.contract.ToolImageAccessPolicy
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolScope

/** Discovery is a projection of current grants; execution repeats all checks. */
internal class AppToolAccessPolicy(
    private val pluginRuntimeManager: ToolRuntimeAccess,
    private val permissionStore: AppToolPermissionStore? = null,
    private val originVisible: (ToolAccessContext, ToolPermissionSource) -> Boolean = { _, _ -> false },
    private val authorizeOrigin: suspend (ToolAccessContext, ToolPermissionSource) -> Boolean = { _, _ -> false },
    private val platformToolVisible: (ToolAccessContext, PluginToolDeclaration) -> Boolean = { _, _ -> false },
    private val platformToolAccess: suspend (ToolAccessContext, PluginToolDeclaration) -> Boolean = { _, _ -> false },
    private val authorizePlatformAction: suspend (ToolAccessContext, PluginToolDeclaration) -> Boolean = { _, _ -> false },
    private val recordCommunityAction: suspend (PlatformActionArguments, CommunityActionReceipt) -> Boolean = { _, _ -> false },
    private val dispatchCommunityAction: suspend (
        ToolAccessContext, PluginToolDeclaration, suspend () -> Boolean,
    ) -> CommunityDispatchResult = { _, _, _ -> CommunityDispatchResult.Rejected },
    private val platformAuthorityRevision: (String) -> Long = { 0L },
    private val timeAwarenessEnabled: () -> Boolean = { true },
) : ToolAccessPolicy, ToolImageAccessPolicy {
    override fun supportsPluginToolDiscovery(): Boolean = true

    /** Upper bound for a public reply. The live source and target are checked again on use. */
    fun visiblePublicToolIds(source: ToolPermissionSource, platformId: String? = null): Set<String> {
        if (source != ToolPermissionSource.PLATFORM_OTHER) return emptySet()
        val store = permissionStore ?: return emptySet()
        val ids = mutableSetOf<String>()
        val clock = "elymbot.current-time"
        if (store.effective(ToolPermissionKey(clock, source, platformId = platformId)) != ToolPermissionLevel.DENY) ids += clock
        for (snapshot in pluginRuntimeManager.pluginToolDiscoverySnapshot()) {
            val identity = snapshot.installationIdentity ?: continue
            if (snapshot.availability != PluginToolAvailability.AVAILABLE || ToolScope.MAIN_SESSION !in snapshot.definition.scopes) continue
            val declaration = pluginRuntimeManager.activeToolDeclaration(identity, snapshot.definition.id) ?: continue
            if (declaration.access != PluginToolAccess.PUBLIC_READ || declaration.requiresAccount) continue
            if (!pluginRuntimeManager.isToolConfigured(identity, declaration.toolId)) continue
            val account = pluginRuntimeManager.activePlatformPermissionScope(identity)
            if (account != null && !store.platformToolEnabled(account, declaration.toolId)) continue
            if (store.effective(ToolPermissionKey(declaration.toolId, source, platformId = platformId), declaration.access) != ToolPermissionLevel.DENY) {
                ids += declaration.toolId
            }
        }
        return ids
    }

    override fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> =
        pluginRuntimeManager.pluginToolDiscoverySnapshot().map { snapshot ->
            val owner = snapshot.installationIdentity?.let(ToolRegistrationOwner::Plugin)
            val availability = if (snapshot.availability == PluginToolAvailability.AVAILABLE &&
                (owner == null || !advertisable(snapshot.definition, owner, context, checkPreconditions = false))
            ) PluginToolAvailability.DENIED else snapshot.availability
            val missingConfiguration = availability == PluginToolAvailability.AVAILABLE &&
                snapshot.installationIdentity?.let { !pluginRuntimeManager.isToolConfigured(it, snapshot.definition.id) } == true
            val missingTime = availability == PluginToolAvailability.AVAILABLE &&
                snapshot.definition.id == SCHEDULED_TASKS_TOOL_ID && !timeAwarenessEnabled()
            PluginToolDiscovery(
                snapshot.definition, snapshot.installationIdentity,
                if (missingConfiguration || missingTime) PluginToolAvailability.PRECONDITION_MISSING else availability,
                buildList {
                    if (missingConfiguration) add(CONFIGURATION_PRECONDITION)
                    if (missingTime) add(TIME_AWARENESS_PRECONDITION)
                },
            )
        }

    override fun canAdvertise(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): Boolean = advertisable(definition, owner, context, checkPreconditions = true)

    /** Bind only currently permitted read results, using the live host account when required. */
    override fun currentToolImageBinding(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner.Plugin,
        context: ToolAccessContext,
    ): ToolImageAccessBinding? {
        val identity = owner.installation
        if (lifecycleDenial(identity) != null) return null
        val declaration = pluginRuntimeManager.activeToolDeclaration(identity, definition.id) ?: return null
        if (declaration.access !in setOf(PluginToolAccess.PUBLIC_READ, PluginToolAccess.ACCOUNT_READ)) return null
        val accountRequired = declaration.access == PluginToolAccess.ACCOUNT_READ || declaration.requiresAccount ||
            (pluginRuntimeManager.isPlatformInstallation(identity) && declaration.requiresTarget)
        val authorityRevision = if (accountRequired) platformAuthorityRevision(identity.pluginId) else 0L
        val account = if (accountRequired) {
            pluginRuntimeManager.activePlatformPermissionScope(identity)?.takeIf { it.pluginId == identity.pluginId }
                ?: return null
        } else null
        if (!canAdvertise(definition, owner, context)) return null
        if (account != null) {
            val source = toolPermissionSource(context) ?: return null
            val store = permissionStore ?: return null
            val key = ToolPermissionKey(definition.id, source, account, permissionPlatformId(context, source))
            val permissionAllowed = if (source == ToolPermissionSource.SCHEDULED &&
                declaration.access == PluginToolAccess.PUBLIC_READ && declaration.requiresAccount
            ) platformToolVisible(context, declaration)
            else store.effective(key, declaration.access, declaration.requiresAccount) == ToolPermissionLevel.ALLOW
            if (!store.platformToolEnabled(account, definition.id) ||
                !permissionAllowed ||
                pluginRuntimeManager.activePlatformPermissionScope(identity) != account
            ) return null
        }
        if (lifecycleDenial(identity) != null ||
            pluginRuntimeManager.activeToolDeclaration(identity, definition.id) != declaration
        ) return null
        if (account != null && platformAuthorityRevision(identity.pluginId) != authorityRevision) return null
        return account?.let { ToolImageAccessBinding.Account(it.accountId, authorityRevision) }
            ?: ToolImageAccessBinding.Installation
    }

    private fun advertisable(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
        checkPreconditions: Boolean,
    ): Boolean {
        if (context.scope !in definition.scopes ||
            context.publicAllowedToolIds?.let { definition.id !in it } == true
        ) return false
        if (definition.id !in CONTROL_TOOLS) {
            val source = toolPermissionSource(context) ?: return false
            if (!originVisible(context, source)) return false
        }
        if (owner == ToolRegistrationOwner.Host) {
            return permissionStore == null || definition.id in CONTROL_TOOLS || permissionAllows(definition.id, context)
        }
        val identity = (owner as ToolRegistrationOwner.Plugin).installation
        val declaration = pluginRuntimeManager.activeToolDeclaration(identity, definition.id) ?: return false
        if (checkPreconditions && !pluginRuntimeManager.isToolConfigured(identity, definition.id)) return false
        if (checkPreconditions && declaration.access == PluginToolAccess.TASK_MANAGEMENT && !timeAwarenessEnabled()) return false
        if (!declarationAllows(declaration, identity, context)) return false
        return permissionAllows(definition.id, context, declaration, identity)
    }

    override suspend fun authorize(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): ToolAccessDecision {
        fun deny(reason: ToolAccessDenial = ToolAccessDenial.ROUTE_NOT_AUTHORIZED) =
            ToolAccessDecision.Rejected(reason)
        if (context.scope !in definition.scopes ||
            context.publicAllowedToolIds?.let { definition.id !in it } == true
        ) return deny(ToolAccessDenial.SESSION_NOT_AUTHORIZED)
        if (owner == ToolRegistrationOwner.Host && (permissionStore == null || definition.id in CONTROL_TOOLS)) {
            return BuiltInOnlyToolAccessPolicy.authorize(definition, owner, context)
        }
        val identity = (owner as? ToolRegistrationOwner.Plugin)?.installation
        if (identity != null) lifecycleDenial(identity)?.let { return deny(it) }
        val declaration = identity?.let { pluginRuntimeManager.activeToolDeclaration(it, definition.id) }
        if (identity != null && declaration == null) return deny(ToolAccessDenial.CAPABILITY_UNDECLARED)
        if (identity != null && !pluginRuntimeManager.isToolConfigured(identity, definition.id)) {
            return deny(ToolAccessDenial.PRECONDITION_MISSING)
        }
        if (declaration?.access == PluginToolAccess.TASK_MANAGEMENT && !timeAwarenessEnabled()) {
            return deny(ToolAccessDenial.PRECONDITION_MISSING)
        }
        if (declaration != null && identity != null && !declarationAllows(declaration, identity, context)) return deny()
        if (!permissionAllows(definition.id, context, declaration, identity)) return deny()
        val source = toolPermissionSource(context) ?: return deny()
        if (!authorizeOrigin(context, source)) return deny()
        if (declaration != null && identity != null && needsPlatformCheck(declaration, identity) &&
            !platformToolAccess(context, declaration)
        ) return deny()
        val action = if (declaration?.access == PluginToolAccess.PLATFORM_ACTION && context.isToolInvocation) {
            val candidate = context.platformAction ?: return deny()
            if (!authorizePlatformAction(context, declaration)) return deny()
            candidate
        } else null
        if (identity != null) {
            lifecycleDenial(identity)?.let { return deny(it) }
            if (pluginRuntimeManager.activeToolDeclaration(identity, definition.id) != declaration) {
                return deny(ToolAccessDenial.CAPABILITY_UNDECLARED)
            }
            if (!pluginRuntimeManager.isToolConfigured(identity, definition.id)) return deny(ToolAccessDenial.PRECONDITION_MISSING)
        }
        if (!permissionAllows(definition.id, context, declaration, identity)) return deny()
        if (action == null) return ToolAccessDecision.Allowed
        val actionDeclaration = declaration ?: return deny()
        return ToolAccessDecision.PlatformActionAllowed(action).withCommunityRecorder(recordCommunityAction)
            .withCommunityDispatch(singleCommunityDispatch { dispatch ->
                dispatchCommunityAction(context, actionDeclaration, dispatch)
            })
    }

    private fun declarationAllows(
        declaration: PluginToolDeclaration,
        identity: ToolInstallationIdentity,
        context: ToolAccessContext,
    ): Boolean {
        if (declaration.access == PluginToolAccess.TASK_MANAGEMENT) {
            if (!scheduledTaskRouteAllows(
                    context.scope, context.sessionId, context.inputMessage?.origin,
                    context.turnInitiator, context.scheduledTaskManagementOrigin,
                )
            ) return false
        }
        if (needsPlatformCheck(declaration, identity) && !platformToolVisible(context, declaration)) return false
        return true
    }

    private fun needsPlatformCheck(declaration: PluginToolDeclaration, identity: ToolInstallationIdentity): Boolean =
        pluginRuntimeManager.isPlatformInstallation(identity) &&
            (declaration.requiresAccount || declaration.requiresTarget ||
                declaration.access == PluginToolAccess.ACCOUNT_READ || declaration.access == PluginToolAccess.PLATFORM_ACTION)

    private fun permissionAllows(
        toolId: String,
        context: ToolAccessContext,
        declaration: PluginToolDeclaration? = null,
        identity: ToolInstallationIdentity? = null,
    ): Boolean {
        val source = toolPermissionSource(context) ?: return false
        if (!allowsToolMaterialAccess(context.scope, source, context.publicScopeId, toolId)) return false
        if (identity != null && pluginRuntimeManager.isPlatformInstallation(identity)) {
            val account = pluginRuntimeManager.activePlatformPermissionScope(identity)
            if (account != null && permissionStore?.platformToolEnabled(account, toolId) == false) return false
        }
        // Scheduled platform actions are constrained by the persisted task grant and its live
        // original-source permission, checked by the host's platform visibility callback.
        if (source == ToolPermissionSource.SCHEDULED && declaration != null &&
            (declaration.access == PluginToolAccess.PLATFORM_ACTION ||
                declaration.access == PluginToolAccess.PUBLIC_READ && declaration.requiresAccount)
        ) {
            return identity != null && pluginRuntimeManager.isPlatformInstallation(identity) &&
                platformToolVisible(context, declaration)
        }
        val store = permissionStore ?: return declaration == null
        val sensitive = requiresAccountPermission(declaration?.access, declaration?.requiresAccount == true)
        val accountScope = if (sensitive) identity?.let(pluginRuntimeManager::activePlatformPermissionScope) ?: return false else null
        return store.effective(
            ToolPermissionKey(toolId, source, accountScope, permissionPlatformId(context, source)),
            declaration?.access, declaration?.requiresAccount == true,
        ) != ToolPermissionLevel.DENY
    }

    private fun lifecycleDenial(identity: ToolInstallationIdentity): ToolAccessDenial? =
        when (pluginRuntimeManager.toolAccessState(identity)) {
            PluginToolAccessState.ACTIVE -> null
            PluginToolAccessState.DISABLED -> ToolAccessDenial.TOOL_DISABLED
            PluginToolAccessState.UNINSTALLED -> ToolAccessDenial.TOOL_UNINSTALLED
            PluginToolAccessState.REPLACED -> ToolAccessDenial.INSTALLATION_REPLACED
            PluginToolAccessState.RESTORING, PluginToolAccessState.UNAVAILABLE -> ToolAccessDenial.INSTALLATION_UNAVAILABLE
        }

    private companion object {
        val CONTROL_TOOLS = setOf("core.reply", "core.tool_query")
        const val SCHEDULED_TASKS_TOOL_ID = "elymbot.scheduled-tasks"
        const val CONFIGURATION_PRECONDITION = "Configure the required plugin settings to use this tool."
        const val TIME_AWARENESS_PRECONDITION =
            "Enable time awareness to create, update, or list scheduled tasks."
    }
}

internal fun permissionPlatformId(context: ToolAccessContext, source: ToolPermissionSource): String? =
    if (source == ToolPermissionSource.PLATFORM_OWNER || source == ToolPermissionSource.PLATFORM_OTHER)
        context.inputMessage?.origin?.installationIdentity?.pluginId else null

/** Public context cannot use file roots or unscoped result references, even if advertised by mistake. */
internal fun allowsToolMaterialAccess(
    scope: ToolScope,
    source: ToolPermissionSource,
    publicScopeId: String?,
    toolId: String,
): Boolean {
    val privateFiles = toolId in setOf("core.tool_result_read",
        "core.material_list", "core.material_search", "core.material_read", "core.material_create",
        "core.material_modify", "core.material_move", "core.material_delete")
    if (publicScopeId != null && privateFiles) return false
    if (scope == ToolScope.MAIN_SESSION && source == ToolPermissionSource.PLATFORM_OTHER) {
        if (privateFiles) return false
        if (publicScopeId == null && toolId == "core.history-read") return false
    }
    return true
}

/** The origin marker is supplied by the host after checking the original binding. */
internal fun toolPermissionSource(context: ToolAccessContext): ToolPermissionSource? =
    classifyToolPermissionSource(
        context.scope, context.sessionId, context.inputMessage?.origin, context.turnInitiator,
        context.scheduledTaskManagementOrigin, context.isScheduledTurn,
    )

/** Execution contexts expose only a host-attestation comparison for their original initiator. */
internal fun toolPermissionSource(context: ToolExecutionContext): ToolPermissionSource? {
    val message = context.inputMessage ?: return null
    val initiator = if (context.matchesHostTurnInitiator(message.origin, message.messageId)) {
        AgentTurnInitiator(message.origin, message.messageId)
    } else null
    return classifyToolPermissionSource(
        context.scope, context.sessionId, message.origin, initiator,
        context.scheduledTaskManagementOrigin, context.isScheduledTurn,
    )
}

internal fun classifyToolPermissionSource(
    scope: ToolScope,
    sessionId: String?,
    route: MessageRoute?,
    initiator: AgentTurnInitiator?,
    origin: ScheduledTaskManagementOrigin?,
    scheduled: Boolean,
): ToolPermissionSource? {
    if (route == null) return null
    if (scheduled) return ToolPermissionSource.SCHEDULED.takeIf {
        scope == ToolScope.MAIN_SESSION && sessionId == "main" && route.channelId == "scheduled-task"
    }
    if (initiator == null || initiator.route != route || initiator.messageId.isNullOrBlank()) return null
    return when {
        scope == ToolScope.MAIN_SESSION && sessionId == "main" && origin == ScheduledTaskManagementOrigin.APP_MAIN &&
            route.channelId == "app" && route.conversationId == "main" && route.actorId == "local-user" -> ToolPermissionSource.APP_MAIN
        scope == ToolScope.MAIN_SESSION && sessionId == "main" &&
            origin in setOf(ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE, ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE) &&
            isPrivatePlatformRoute(route) -> ToolPermissionSource.PLATFORM_OWNER
        scope == ToolScope.PERSONA_SESSION && route.channelId == "app" &&
            route.conversationId == sessionId && route.actorId == "local-user" -> ToolPermissionSource.APP_PERSONA
        route.installationIdentity != null && !route.accountId.isNullOrBlank() && !route.actorId.isNullOrBlank() &&
            (scope == ToolScope.PERSONA_SESSION || scope == ToolScope.MAIN_SESSION && route.scene != PlatformMessageScene.PRIVATE) ->
            ToolPermissionSource.PLATFORM_OTHER
        else -> null
    }
}

private fun isPrivatePlatformRoute(route: MessageRoute): Boolean =
    route.installationIdentity != null && !route.accountId.isNullOrBlank() && !route.actorId.isNullOrBlank() &&
        route.scene == PlatformMessageScene.PRIVATE

/** The host-attested origin, original sender and current route must still agree. */
internal fun scheduledTaskRouteAllows(
    scope: ToolScope,
    sessionId: String?,
    route: MessageRoute?,
    initiator: AgentTurnInitiator?,
    origin: ScheduledTaskManagementOrigin?,
): Boolean {
    if (scope != ToolScope.MAIN_SESSION || sessionId != "main" || route == null) return false
    return when (origin) {
        ScheduledTaskManagementOrigin.APP_MAIN ->
            route.channelId == "app" && route.conversationId == "main" && route.actorId == "local-user" &&
                initiator != null && initiator.route == route && !initiator.messageId.isNullOrBlank()
        ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE, ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE ->
            isPrivatePlatformRoute(route) && initiator != null && initiator.route == route && !initiator.messageId.isNullOrBlank()
        null -> false
    }
}
