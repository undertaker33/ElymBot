package com.elymbot.android.data

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.ToolScope

/** Rechecks the original turn and the live main-session binding before exposing the workspace. */
internal class AppMainWorkspaceAccess(
    private val database: ElymBotDatabase,
    private val isAuthorizedQqAccount: suspend (ToolInstallationIdentity, String, String) -> Boolean,
) {
    suspend fun allows(context: ToolExecutionContext): Boolean {
        if (context.scope != ToolScope.MAIN_SESSION || context.sessionId != MAIN_ID) return false
        val message = context.inputMessage ?: return false
        val conversations = database.conversationDao()
        val main = conversations.getMain() ?: return false
        if (conversations.countMain() != 1 || main.id != MAIN_ID || main.kind != "MAIN" ||
            main.mainKey != MAIN_ID
        ) return false
        val turn = database.turnDao().get(context.sessionId, context.turnSequence) ?: return false
        if (turn.executionId != context.executionId || turn.attemptId != context.attemptId ||
            turn.status != "RUNNING"
        ) return false

        val route = message.origin
        if (route == MessageRoute("app", MAIN_ID, actorId = "local-user")) {
            return context.matchesHostTurnInitiator(route, message.messageId)
        }
        if (route.channelId != QQ_ID) return false
        val account = route.accountId?.takeIf(String::isNotBlank) ?: return false
        val actor = route.actorId?.takeIf(String::isNotBlank) ?: return false
        if (route.conversationId != "private:$actor") return false
        val routes = database.platformRouteDao()
        val turnRoute = routes.getTurnRoute(context.sessionId, context.turnSequence) ?: return false
        val inbound = routes.getTriggeredInboundForTurn(context.sessionId, context.turnSequence) ?: return false
        val owner = routes.getOwnerBinding(QQ_ID, turnRoute.installationInstanceId, account) ?: return false
        if (turnRoute.pluginId != QQ_ID || turnRoute.channelId != route.channelId ||
            turnRoute.accountId != account || turnRoute.conversationId != route.conversationId ||
            turnRoute.actorId != actor || inbound.status != "RUNNING" || inbound.historyVisibility != "PRIVATE" ||
            inbound.installationInstanceId != turnRoute.installationInstanceId ||
            inbound.pluginId != QQ_ID || inbound.channelId != route.channelId ||
            inbound.accountId != account || inbound.conversationId != route.conversationId ||
            inbound.actorId != actor || !context.matchesHostTurnInitiator(route, inbound.messageId) ||
            !owner.ownerBound || owner.installationInstanceId != turnRoute.installationInstanceId ||
            owner.channelId != route.channelId || owner.accountId != account ||
            owner.conversationId != route.conversationId || owner.actorId != actor
        ) return false
        return isAuthorizedQqAccount(ToolInstallationIdentity(QQ_ID, turnRoute.installationInstanceId), account, actor)
    }

    private companion object {
        const val MAIN_ID = "main"
        const val QQ_ID = "qq"
    }
}
