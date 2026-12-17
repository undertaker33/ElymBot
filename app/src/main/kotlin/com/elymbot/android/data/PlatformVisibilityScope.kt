package com.elymbot.android.data

import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity
import java.security.MessageDigest

/** Stable across stop/start and distinct across installations, accounts and community actors. */
internal fun platformVisibilityScopeId(identity: ToolInstallationIdentity, route: MessageRoute): String {
    return platformConversationScopeId(identity, route, route.scene == PlatformMessageScene.GROUP)
}

internal fun platformConversationScopeId(identity: ToolInstallationIdentity, route: MessageRoute, sharedGroup: Boolean): String {
    val actor = route.actorId.takeUnless { sharedGroup && route.scene == PlatformMessageScene.GROUP }
    val fields = listOf(identity.pluginId, identity.instanceId, route.channelId, route.accountId,
        route.conversationId, route.contentId, route.threadId, actor)
    val bytes = fields.joinToString("") { value -> if (value == null) "-1:" else "${value.length}:$value" }
        .toByteArray(Charsets.UTF_8)
    return MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }
}
