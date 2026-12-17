package com.elymbot.android.data

import com.elymbot.core.contract.ToolExecutionContext
import com.elymbot.core.contract.ToolScope

/** Rechecks the original turn and the live main-session binding before exposing the workspace. */
internal class AppMainWorkspaceAccess(
    private val database: ElymBotDatabase,
    private val isAuthorizedPlatformOwner: suspend (ToolExecutionContext) -> Boolean,
) {
    suspend fun allows(context: ToolExecutionContext): Boolean {
        if (context.scope != ToolScope.MAIN_SESSION || context.sessionId != MAIN_ID || context.publicScopeId != null) return false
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
        if (route.channelId == "app" && route.conversationId == MAIN_ID && route.actorId == "local-user" &&
            route.installationIdentity == null
        ) {
            return context.matchesHostTurnInitiator(route, message.messageId)
        }
        return route.installationIdentity != null && context.matchesHostTurnInitiator(route, message.messageId) &&
            isAuthorizedPlatformOwner(context)
    }

    private companion object {
        const val MAIN_ID = "main"
    }
}
