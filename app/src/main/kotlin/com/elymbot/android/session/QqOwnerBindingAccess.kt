package com.elymbot.android.session

import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.android.data.PlatformRouteDao
import com.elymbot.core.contract.ToolInstallationIdentity
import com.elymbot.core.contract.PlatformPluginHandle
import com.elymbot.core.contract.PlatformRuntimePhase

/** Look up only the binding belonging to the verified account and this installation. */
internal suspend fun PlatformRouteDao.getOwnerBinding(
    identity: ToolInstallationIdentity,
    accountId: String?,
): PlatformOwnerBindingEntity? = accountId?.takeIf(String::isNotBlank)?.let {
    val binding = getOwnerBinding(identity.pluginId, identity.instanceId, it) ?: return@let null
    if (!binding.ownerBound) return@let binding
    val latest = listOwnerBindings(identity.pluginId).currentOwnerBinding()
    binding.takeIf { row -> row == latest }
}

/** A legacy database may contain multiple rows. Ambiguous grants remain inactive. */
internal fun List<PlatformOwnerBindingEntity>.currentOwnerBinding(): PlatformOwnerBindingEntity? {
    val bound = filter { it.ownerBound }
    val latest = bound.maxOfOrNull { it.updatedAtEpochMillis } ?: return null
    return bound.singleOrNull { it.updatedAtEpochMillis == latest }
}

internal suspend fun PlatformRouteDao.deleteOwnerBinding(binding: PlatformOwnerBindingEntity): Int =
    deleteOwnerBinding(binding.pluginId, binding.installationInstanceId, binding.accountId)

/** Only a connected platform state establishes the current account. */
internal fun PlatformPluginHandle.verifiedQqAccountId(): String? {
    val runtime = state.value
    val account = runtime.accountId?.takeIf { runtime.phase == PlatformRuntimePhase.CONNECTED && it.isNotBlank() }
        ?: return null
    return account
}

/** Convert only a confirmed binding for the currently connected installation and account. */
internal fun PlatformOwnerBindingEntity.verifiedOwnerIdentity(
    identity: ToolInstallationIdentity,
    runtime: com.elymbot.core.contract.PlatformRuntimeState,
    installationActive: Boolean,
    platformId: String = identity.pluginId,
): PlatformOwnerIdentity? {
    val account = runtime.accountId?.takeIf(String::isNotBlank) ?: return null
    if (!installationActive || runtime.phase != PlatformRuntimePhase.CONNECTED || !ownerBound ||
        pluginId != identity.pluginId || installationInstanceId != identity.instanceId ||
        channelId != platformId || accountId != account || actorId.isBlank()
    ) return null
    return PlatformOwnerIdentity(identity, account, actorId)
}

/** Read-only projection for the last explicitly stopped account. Never grants live authority. */
internal fun PlatformOwnerBindingEntity.stoppedOwnerProjection(
    identity: ToolInstallationIdentity, stoppedAccount: String?, platformId: String,
): PlatformOwnerIdentity? = if (stoppedAccount != null && ownerBound && pluginId == identity.pluginId &&
    installationInstanceId == identity.instanceId && channelId == platformId && accountId == stoppedAccount && actorId.isNotBlank()
) PlatformOwnerIdentity(identity, stoppedAccount, actorId) else null

/** An automatically granted peer cannot outlive the binding that justified that grant. */
internal fun hasStaleAutomaticOwnerGrant(
    bindings: List<PlatformOwnerBindingEntity>,
    identity: ToolInstallationIdentity,
    accountId: String,
    actorId: String,
    conversationId: String,
    accountScopedSettings: Boolean,
): Boolean {
    val grants = bindings.filter {
        it.autoGrantedPrivatePermission && it.actorId == actorId && (!accountScopedSettings || it.accountId == accountId)
    }
    if (grants.isEmpty()) return false
    val current = bindings.currentOwnerBinding()
    return current == null || !current.let {
        it.ownerBound && it.pluginId == identity.pluginId && it.installationInstanceId == identity.instanceId &&
            it.accountId == accountId && it.actorId == actorId && it.conversationId == conversationId
    }
}

/** Normalize a user-entered stable owner ID for the selected platform. */
internal fun normalizePlatformOwnerId(plugin: String, accountId: String?, input: String): String? {
    val id = input.trim()
    if (id.isEmpty() || id == accountId || id.any { it.isWhitespace() || it.isISOControl() }) return null
    if (plugin == "qq" && !Regex("[1-9][0-9]{0,19}").matches(id)) return null
    return id
}
