package com.elymbot.android.session

import com.elymbot.android.ui.QqPlatformAutoLoginSettingsUiState
import com.elymbot.android.ui.QqPlatformCommandSettingsUiState
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.android.ui.QqOwnerBinding
import com.elymbot.android.ui.QqAccountManagementUiState
import com.elymbot.android.data.PlatformOwnerBindingEntity
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.QqAccountDirectorySnapshot
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf

internal fun projectQqPlatformSettings(
    identity: ToolInstallationIdentity,
    available: Boolean,
    ownerBindings: List<PlatformOwnerBindingEntity>,
    runtime: Flow<PlatformRuntimeState>,
    settings: Flow<QqPlatformSettingsSnapshot>,
    commands: Flow<QqPlatformCommandSettingsSnapshot?>,
    autoLogin: Flow<QqAutoLoginSettingsSnapshot?>,
    accounts: Flow<QqAccountDirectorySnapshot?> = flowOf(null),
): Flow<QqPlatformSettingsUiState> = combine(settings, commands, autoLogin, accounts, runtime) { snapshot, command, login, directory, state ->
    val accountId = state.accountId?.takeIf {
        state.phase == PlatformRuntimePhase.CONNECTED && it.isNotBlank() &&
            (directory == null || directory.activeAccountId == it)
    }
    val settingsAvailable = directory == null || accountId != null
    val owner = ownerBindings.singleOrNull {
        it.ownerBound && it.installationInstanceId == identity.instanceId && it.accountId == accountId
    }
    QqPlatformSettingsUiState(
        available = available && settingsAvailable,
        snapshot = snapshot.takeIf { settingsAvailable },
        ownerBinding = owner?.let { QqOwnerBinding(it.accountId, it.actorId, true) },
        commandSettings = command?.takeIf { settingsAvailable }?.let { QqPlatformCommandSettingsUiState(identity, it) },
        autoLoginSettings = login?.let { QqPlatformAutoLoginSettingsUiState(identity, it) },
        accountManagement = directory?.let { QqAccountManagementUiState(identity, it) },
    )
}
