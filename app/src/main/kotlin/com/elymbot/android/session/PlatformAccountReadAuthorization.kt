package com.elymbot.android.session

import com.elymbot.android.data.ToolPermissionSource
import com.elymbot.core.contract.MessageRoute
import com.elymbot.core.contract.PlatformMessageScene
import com.elymbot.core.contract.ToolInstallationIdentity

/** Compare the durable source identity with the currently verified plugin installation and account. */
internal fun platformAccountReadSourceMatches(
    source: ToolPermissionSource,
    route: MessageRoute?,
    installation: ToolInstallationIdentity,
    account: String,
    owner: PlatformOwnerIdentity?,
): Boolean {
    if (route == null || account.isBlank() || route.installationIdentity != installation || route.accountId != account) return false
    val actor = route.actorId?.takeIf(String::isNotBlank) ?: return false
    return when (source) {
        ToolPermissionSource.PLATFORM_OWNER -> route.scene == PlatformMessageScene.PRIVATE &&
            owner == PlatformOwnerIdentity(installation, account, actor)
        ToolPermissionSource.PLATFORM_OTHER -> true
        else -> false
    }
}
