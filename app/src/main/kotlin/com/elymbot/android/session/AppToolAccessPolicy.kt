package com.elymbot.android.session

import com.elymbot.android.data.AppToolPermissionStore
import com.elymbot.android.data.ToolPermissionKey
import com.elymbot.android.data.ToolPermissionLevel
import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.android.runtime.pluginpackage.PluginRuntimeManager
import com.elymbot.android.runtime.pluginpackage.PluginToolAccessState
import com.elymbot.core.contract.BuiltInOnlyToolAccessPolicy
import com.elymbot.core.contract.AgentTurnInitiator
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PluginToolAvailability
import com.elymbot.core.contract.PluginToolDiscovery
import com.elymbot.core.contract.ScheduledTaskManagementOrigin
import com.elymbot.core.contract.ToolAccessContext
import com.elymbot.core.contract.ToolAccessDecision
import com.elymbot.core.contract.ToolAccessDenial
import com.elymbot.core.contract.ToolAccessPolicy
import com.elymbot.core.contract.ToolDefinition
import com.elymbot.core.contract.ToolRegistrationOwner
import com.elymbot.core.contract.ToolScope

/** Rechecks the host-stamped installation and scheduled-task main-session boundary. */
internal class AppToolAccessPolicy(
    private val pluginRuntimeManager: PluginRuntimeManager,
    private val permissionStore: AppToolPermissionStore? = null,
    private val authorizeOrigin: suspend (ToolAccessContext, ToolPermissionSource) -> Boolean = { _, _ -> false },
    private val timeAwarenessEnabled: () -> Boolean = { true },
) : ToolAccessPolicy {
    override fun supportsPluginToolDiscovery(): Boolean = true

    override fun discoverPluginTools(context: ToolAccessContext): List<PluginToolDiscovery> =
        pluginRuntimeManager.pluginToolDiscoverySnapshot().map { snapshot ->
            val availability = if (
                snapshot.availability == PluginToolAvailability.AVAILABLE &&
                snapshot.installationIdentity != null &&
                (!routeAllows(ToolRegistrationOwner.Plugin(snapshot.installationIdentity), context) ||
                    !pluginDeclared(snapshot.definition, snapshot.installationIdentity) ||
                    !permissionAllows(snapshot.definition, context))
            ) {
                PluginToolAvailability.DENIED
            } else {
                snapshot.availability
            }
            val missingPreconditions = if (
                availability == PluginToolAvailability.AVAILABLE &&
                snapshot.definition.id == SCHEDULED_TASKS_TOOL_ID &&
                !timeAwarenessEnabled()
            ) {
                listOf(TIME_AWARENESS_PRECONDITION)
            } else {
                emptyList()
            }
            PluginToolDiscovery(
                definition = snapshot.definition,
                installationIdentity = snapshot.installationIdentity,
                availability = availability,
                preconditions = missingPreconditions,
            )
        }

    override fun canAdvertise(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): Boolean = when (owner) {
        ToolRegistrationOwner.Host -> BuiltInOnlyToolAccessPolicy.canAdvertise(definition, owner, context) &&
            (permissionStore == null || definition.id in CONTROL_TOOLS || permissionAllows(definition, context))
        is ToolRegistrationOwner.Plugin ->
            pluginRuntimeManager.toolAccessState(owner.installation) == PluginToolAccessState.ACTIVE &&
                context.scope in definition.scopes && routeAllows(owner, context) && preconditionsAllow(definition) &&
                pluginDeclared(definition, owner.installation) && permissionAllows(definition, context)
    }

    override suspend fun authorize(
        definition: ToolDefinition,
        owner: ToolRegistrationOwner,
        context: ToolAccessContext,
    ): ToolAccessDecision = when (owner) {
        ToolRegistrationOwner.Host -> if (permissionStore == null || definition.id in CONTROL_TOOLS) {
            BuiltInOnlyToolAccessPolicy.authorize(definition, owner, context)
        } else {
            authorizePermission(definition, context)
        }
        is ToolRegistrationOwner.Plugin -> {
            val lifecycleDenial = lifecycleDenial(owner.installation)
            when {
                lifecycleDenial != null -> ToolAccessDecision.Rejected(lifecycleDenial)
                context.scope !in definition.scopes ->
                    ToolAccessDecision.Rejected(ToolAccessDenial.SESSION_NOT_AUTHORIZED)
                !routeAllows(owner, context) ->
                    ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
                !preconditionsAllow(definition) ->
                    ToolAccessDecision.Rejected(ToolAccessDenial.PRECONDITION_MISSING)
                !pluginDeclared(definition, owner.installation) ->
                    ToolAccessDecision.Rejected(ToolAccessDenial.CAPABILITY_UNDECLARED)
                else -> {
                    val decision = authorizePermission(definition, context)
                    val currentDenial = lifecycleDenial(owner.installation)
                    if (currentDenial != null) ToolAccessDecision.Rejected(currentDenial) else decision
                }
            }
        }
    }

    private fun pluginDeclared(
        definition: ToolDefinition,
        identity: com.elymbot.core.contract.ToolInstallationIdentity,
    ): Boolean = permissionStore == null ||
        identity.pluginId == SCHEDULED_TASKS_PLUGIN_ID && definition.id == SCHEDULED_TASKS_TOOL_ID

    private fun permissionAllows(definition: ToolDefinition, context: ToolAccessContext): Boolean {
        val store = permissionStore ?: return true
        val source = toolPermissionSource(context) ?: return false
        return context.scope in definition.scopes &&
            store.effective(ToolPermissionKey(definition.id, source)) != ToolPermissionLevel.DENY
    }

    private suspend fun authorizePermission(definition: ToolDefinition, context: ToolAccessContext): ToolAccessDecision {
        if (permissionStore == null) return ToolAccessDecision.Allowed
        val source = toolPermissionSource(context)
            ?: return ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
        if (context.scope !in definition.scopes || !permissionAllows(definition, context) ||
            !authorizeOrigin(context, source) || !permissionAllows(definition, context)
        ) {
            return ToolAccessDecision.Rejected(ToolAccessDenial.ROUTE_NOT_AUTHORIZED)
        }
        return ToolAccessDecision.Allowed
    }

    private fun lifecycleDenial(identity: com.elymbot.core.contract.ToolInstallationIdentity): ToolAccessDenial? =
        when (pluginRuntimeManager.toolAccessState(identity)) {
            PluginToolAccessState.ACTIVE -> null
            PluginToolAccessState.DISABLED -> ToolAccessDenial.TOOL_DISABLED
            PluginToolAccessState.UNINSTALLED -> ToolAccessDenial.TOOL_UNINSTALLED
            PluginToolAccessState.REPLACED -> ToolAccessDenial.INSTALLATION_REPLACED
            PluginToolAccessState.RESTORING,
            PluginToolAccessState.UNAVAILABLE -> ToolAccessDenial.INSTALLATION_UNAVAILABLE
        }

    private fun preconditionsAllow(definition: ToolDefinition): Boolean =
        definition.id != SCHEDULED_TASKS_TOOL_ID || timeAwarenessEnabled()

    private fun routeAllows(owner: ToolRegistrationOwner.Plugin, context: ToolAccessContext): Boolean {
        if (owner.installation.pluginId != SCHEDULED_TASKS_PLUGIN_ID) return true
        return scheduledTaskRouteAllows(
            context.scope, context.sessionId, context.inputMessage?.origin,
            context.turnInitiator, context.scheduledTaskManagementOrigin,
        )
    }

    private companion object {
        val CONTROL_TOOLS = setOf("core.reply", "core.tool_query")
        const val SCHEDULED_TASKS_TOOL_ID = "elymbot.scheduled-tasks"
        const val TIME_AWARENESS_PRECONDITION =
            "Enable time awareness to create, update, or list scheduled tasks."
    }
}

/** Classifies only host-attested turns. Scheduled runs have their own host flag. */
internal fun toolPermissionSource(context: ToolAccessContext): ToolPermissionSource? {
    return classifyToolPermissionSource(
        context.scope, context.sessionId, context.inputMessage?.origin, context.turnInitiator,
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
    if (scheduled) {
        return ToolPermissionSource.SCHEDULED.takeIf {
            scope == ToolScope.MAIN_SESSION && sessionId == "main" && route.channelId == "scheduled-task"
        }
    }
    if (initiator == null) return null
    if (initiator.route != route || initiator.messageId.isNullOrBlank()) return null
    return when {
        scope == ToolScope.MAIN_SESSION && sessionId == "main" &&
            origin == ScheduledTaskManagementOrigin.APP_MAIN &&
            route.channelId == "app" && route.conversationId == "main" && route.actorId == "local-user" ->
            ToolPermissionSource.APP_MAIN
        scope == ToolScope.MAIN_SESSION && sessionId == "main" &&
            origin == ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE &&
            route.channelId == "qq" && !route.accountId.isNullOrBlank() && !route.actorId.isNullOrBlank() &&
            route.conversationId == "private:${route.actorId}" -> ToolPermissionSource.QQ_OWNER
        scope == ToolScope.PERSONA_SESSION && route.channelId == "app" &&
            route.conversationId == sessionId && route.actorId == "local-user" -> ToolPermissionSource.APP_PERSONA
        scope == ToolScope.PERSONA_SESSION && route.channelId == "qq" &&
            !route.accountId.isNullOrBlank() && !route.actorId.isNullOrBlank() -> ToolPermissionSource.QQ_OTHER
        else -> null
    }
}

/** Checks the host's original-turn attestation against the current input route. */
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
            route.channelId == "app" && route.conversationId == "main" && route.actorId == "local-user"
        ScheduledTaskManagementOrigin.BOUND_OWNER_QQ_PRIVATE ->
            initiator != null && initiator.route == route && !initiator.messageId.isNullOrBlank() &&
                route.channelId == "qq" && !route.accountId.isNullOrBlank() &&
                !route.actorId.isNullOrBlank() && route.conversationId == "private:${route.actorId}"
        ScheduledTaskManagementOrigin.BOUND_OWNER_PLATFORM_PRIVATE -> false
        null -> false
    }
}
