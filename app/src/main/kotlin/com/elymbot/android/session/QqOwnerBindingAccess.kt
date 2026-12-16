package com.elymbot.android.session

import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.PlatformRouteDao
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.QqAccountManagementHandle

/** Look up only the binding belonging to the verified account and this installation. */
internal suspend fun PlatformRouteDao.getOwnerBinding(
    identity: ToolInstallationIdentity,
    accountId: String?,
): PlatformOwnerBindingEntity? = accountId?.takeIf(String::isNotBlank)?.let {
    getOwnerBinding(identity.pluginId, identity.instanceId, it)
}

internal suspend fun PlatformRouteDao.deleteOwnerBinding(binding: PlatformOwnerBindingEntity): Int =
    deleteOwnerBinding(binding.pluginId, binding.installationInstanceId, binding.accountId)

/** The directory selection alone cannot establish a logged-in account. */
internal fun PlatformPluginHandle.verifiedQqAccountId(): String? {
    val runtime = state.value
    val account = runtime.accountId?.takeIf { runtime.phase == PlatformRuntimePhase.CONNECTED && it.isNotBlank() }
        ?: return null
    val directory = (this as? QqAccountManagementHandle)?.accountDirectory?.value
    return account.takeIf { directory == null || directory.activeAccountId == account }
}

/** An automatically granted peer cannot outlive the binding that justified that grant. */
internal fun hasStaleAutomaticOwnerGrant(
    bindings: List<PlatformOwnerBindingEntity>,
    identity: ToolInstallationIdentity,
    accountId: String,
    actorId: String,
    conversationId: String,
    accountScoped: Boolean,
): Boolean {
    val grants = bindings.filter {
        it.autoGrantedPrivatePermission && it.actorId == actorId && (!accountScoped || it.accountId == accountId)
    }
    if (grants.isEmpty()) return false
    return bindings.none {
        it.ownerBound && it.pluginId == identity.pluginId && it.installationInstanceId == identity.instanceId &&
            it.accountId == accountId && it.actorId == actorId && it.conversationId == conversationId
    }
}
