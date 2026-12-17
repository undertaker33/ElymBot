package com.elymbot.android.session

import com.elymbot.android.ui.QqPlatformAutoLoginSettingsUiState
import com.elymbot.android.ui.QqPlatformCommandSettingsUiState
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.android.ui.QqOwnerBinding
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

internal fun projectQqPlatformSettings(
    identity: ToolInstallationIdentity,
    available: Boolean,
    ownerBindings: List<PlatformOwnerBindingEntity>,
    runtime: Flow<PlatformRuntimeState>,
    settings: Flow<QqPlatformSettingsSnapshot>,
    commands: Flow<QqPlatformCommandSettingsSnapshot?>,
    autoLogin: Flow<QqAutoLoginSettingsSnapshot?>,
): Flow<QqPlatformSettingsUiState> = combine(settings, commands, autoLogin, runtime) { snapshot, command, login, state ->
    val accountId = state.accountId?.takeIf {
        state.phase == PlatformRuntimePhase.CONNECTED && it.isNotBlank()
    }
    val owner = ownerBindings.currentOwnerBinding()?.takeIf {
        it.pluginId == identity.pluginId && it.channelId == identity.pluginId &&
            it.installationInstanceId == identity.instanceId && it.accountId == accountId
    }
    QqPlatformSettingsUiState(
        available = available,
        snapshot = snapshot,
        ownerBinding = owner?.let { QqOwnerBinding(it.accountId, it.actorId, true) },
        commandSettings = command?.let { QqPlatformCommandSettingsUiState(identity, it) },
        autoLoginSettings = login?.let { QqPlatformAutoLoginSettingsUiState(identity, it) },
    )
}
