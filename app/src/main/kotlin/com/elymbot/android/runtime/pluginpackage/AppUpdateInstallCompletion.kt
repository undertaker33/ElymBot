package com.elymbot.android.runtime.pluginpackage

import com.elymbot.android.ui.AppUpdateState
import com.elymbot.android.ui.AppUpdateUiStatus

/** Returns a cleared state only after the installed package reaches the ticket and no newer offer remains. */
internal fun appUpdateStateAfterInstall(
    current: AppUpdateState,
    ticketVersionCode: Long?,
    installedVersionCode: Long?,
    installedVersionName: String?,
): AppUpdateState? {
    if (ticketVersionCode == null || installedVersionCode == null || installedVersionCode < ticketVersionCode) {
        return null
    }
    if (current.availableUpdate?.versionCode?.let { installedVersionCode < it } == true) return null
    return AppUpdateState(
        status = AppUpdateUiStatus.UpToDate,
        installedVersionCode = installedVersionCode,
        installedVersionName = installedVersionName,
    )
}
