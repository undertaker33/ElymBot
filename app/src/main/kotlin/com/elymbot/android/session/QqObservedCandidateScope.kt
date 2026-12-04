package com.elymbot.android.session

import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.ToolInstallationIdentity

internal fun isCurrentQqObservedCandidateScope(
    identity: ToolInstallationIdentity,
    expectedPluginId: String,
    installationIsActive: Boolean,
    runtimePlatformId: String,
    runtimeState: PlatformRuntimeState,
    accountId: String,
): Boolean {
    val expectedAccountId = accountId.trim().takeIf(String::isNotEmpty) ?: return false
    return identity.pluginId == expectedPluginId &&
        installationIsActive &&
        runtimePlatformId == expectedPluginId &&
        runtimeState.phase == PlatformRuntimePhase.CONNECTED &&
        runtimeState.accountId?.trim() == expectedAccountId
}
