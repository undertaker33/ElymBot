package com.elymbot.android.data

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.security.MessageDigest

/** Stable across stop/start. An authorized community thread shares history across its participants. */
internal fun platformVisibilityScopeId(
    identity: ToolInstallationIdentity,
    route: MessageRoute,
    sharedCommunityThread: Boolean = false,
): String = platformConversationScopeId(identity, route,
    route.scene == PlatformMessageScene.GROUP || sharedCommunityThread)

internal fun platformConversationScopeId(identity: ToolInstallationIdentity, route: MessageRoute, sharedGroup: Boolean): String {
    val actor = route.actorId.takeUnless { sharedGroup && route.scene in setOf(
        PlatformMessageScene.GROUP, PlatformMessageScene.COMMENT, PlatformMessageScene.DISCUSSION,
    ) }
    val fields = listOf(identity.pluginId, identity.instanceId, route.channelId, route.accountId,
        route.conversationId, route.contentId, route.threadId, actor)
    val bytes = fields.joinToString("") { value -> if (value == null) "-1:" else "${value.length}:$value" }
        .toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
