package com.elymbot.android.session

import com.elymbot.android.ui.QqPlatformAutoLoginSettingsUiState
import com.elymbot.android.ui.QqPlatformCommandSettingsUiState
import com.elymbot.android.ui.QqPlatformSettingsUiState
import com.elymbot.android.ui.QqOwnerBinding
import com.elymbot.core.contract.QqAutoLoginSettingsSnapshot
import com.elymbot.core.contract.QqPlatformCommandSettingsSnapshot
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import com.elymbot.core.contract.ToolInstallationIdentity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine

internal fun projectQqPlatformSettings(
    identity: ToolInstallationIdentity,
    available: Boolean,
    ownerBinding: QqOwnerBinding?,
    settings: Flow<QqPlatformSettingsSnapshot>,
    commands: Flow<QqPlatformCommandSettingsSnapshot?>,
    autoLogin: Flow<QqAutoLoginSettingsSnapshot?>,
): Flow<QqPlatformSettingsUiState> = combine(settings, commands, autoLogin) { snapshot, command, login ->
    QqPlatformSettingsUiState(
        available = available,
        snapshot = snapshot,
        ownerBinding = ownerBinding,
        commandSettings = command?.let { QqPlatformCommandSettingsUiState(identity, it) },
        autoLoginSettings = login?.let { QqPlatformAutoLoginSettingsUiState(identity, it) },
    )
}
