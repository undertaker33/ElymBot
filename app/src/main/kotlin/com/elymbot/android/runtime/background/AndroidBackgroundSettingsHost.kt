package com.elymbot.android.runtime.background

import android.Manifest
import android.app.ActivityManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

internal enum class BackgroundSystemStatus {
    ENABLED,
    DISABLED,
    BATTERY_OPTIMIZED,
    BATTERY_EXEMPT,
    BACKGROUND_RESTRICTED,
    BACKGROUND_UNRESTRICTED,
    NOT_REQUIRED,
    NOT_CREATED,
    UNKNOWN,
    UNAVAILABLE,
}

internal data class AndroidBackgroundSettingsSnapshot(
    val notificationPermission: BackgroundSystemStatus,
    val appNotifications: BackgroundSystemStatus,
    val foregroundServiceChannel: BackgroundSystemStatus,
    val messageNotificationChannel: BackgroundSystemStatus,
    val messageNotificationsEnabled: Boolean?,
    val batteryOptimization: BackgroundSystemStatus,
    val appBackgroundRestriction: BackgroundSystemStatus,
    val vendorAutoStart: BackgroundSystemStatus,
    val guestProcessLimit: BackgroundSystemStatus,
    val foregroundRuntimeRequirement: ForegroundRuntimeRequirement,
    val foregroundService: ForegroundServiceObservation,
    val wakeLock: ForegroundWakeLockObservation,
    val wakeLockEnabled: Boolean?,
)

internal const val APP_BATTERY_SETTINGS = "android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL"

internal enum class BackgroundSettingsAction {
    REQUEST_NOTIFICATION_PERMISSION,
    OPEN_APP_NOTIFICATIONS,
    OPEN_FOREGROUND_SERVICE_CHANNEL,
    OPEN_MESSAGE_NOTIFICATION_CHANNEL,
    OPEN_APP_BATTERY,
    OPEN_APP_DETAILS,
    OPEN_VENDOR_AUTO_START,
    OPEN_GUEST_PROCESS_LIMITS,
}

internal enum class BackgroundSettingsUnavailableReason {
    API_NOT_SUPPORTED,
    CHANNEL_STATE_UNKNOWN,
    NO_PUBLIC_SYSTEM_ACTION,
    NO_RESOLVABLE_ACTIVITY,
    PERMISSION_STATE_UNKNOWN,
}

internal sealed interface BackgroundSettingsActionResult {
    data object NotNeeded : BackgroundSettingsActionResult

    data class RequestRuntimePermission(val permission: String) : BackgroundSettingsActionResult

    data class OpenSystemSettings(
        val intent: Intent,
        val usedFallback: Boolean = false,
    ) : BackgroundSettingsActionResult

    data class Unavailable(val reason: BackgroundSettingsUnavailableReason) : BackgroundSettingsActionResult
}

internal sealed interface BackgroundSettingsActionPlan {
    data object NotNeeded : BackgroundSettingsActionPlan

    data class RequestRuntimePermission(val permission: String) : BackgroundSettingsActionPlan

    data class IntentSpec(
        val action: String,
        val packageUri: String? = null,
        val extras: Map<String, String> = emptyMap(),
        val usedFallback: Boolean = false,
    ) : BackgroundSettingsActionPlan

    data class Unavailable(val reason: BackgroundSettingsUnavailableReason) : BackgroundSettingsActionPlan
}

/** Resolves Android-owned status and user-selected Settings destinations without changing them. */
internal class AndroidBackgroundSettingsHost(
    context: Context,
    private val runtimeState: PlatformForegroundRuntimeState = platformForegroundRuntimeState,
    private val wakeLockPreferences: PlatformWakeLockPreferenceStore =
        SharedPreferencesPlatformWakeLockPreferenceStore(context),
    private val apiLevel: Int = Build.VERSION.SDK_INT,
    private val messageNotificationPreferences: PlatformMessageNotificationPreferenceStore =
        SharedPreferencesPlatformMessageNotificationPreferenceStore(context),
) {
    private val appContext = context.applicationContext

    fun refresh(): AndroidBackgroundSettingsSnapshot {
        val notificationPermissionGranted = if (apiLevel >= Build.VERSION_CODES.TIRAMISU) {
            runCatching {
                ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                    PackageManager.PERMISSION_GRANTED
            }.getOrNull()
        } else {
            null
        }
        val appNotificationsEnabled = runCatching {
            NotificationManagerCompat.from(appContext).areNotificationsEnabled()
        }.getOrNull()
        val foregroundChannelState = if (apiLevel >= Build.VERSION_CODES.O) {
            runCatching {
                val manager = appContext.getSystemService(NotificationManager::class.java)
                    ?: return@runCatching null
                val channel = manager.getNotificationChannel(PLATFORM_FOREGROUND_NOTIFICATION_CHANNEL_ID)
                    ?: return@runCatching false to null
                true to (channel.importance != NotificationManager.IMPORTANCE_NONE)
            }.getOrNull()
        } else {
            null
        }
        val messageChannelState = if (apiLevel >= Build.VERSION_CODES.O) {
            runCatching {
                val manager = appContext.getSystemService(NotificationManager::class.java)
                    ?: return@runCatching null
                val channel = manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID)
                    ?: return@runCatching false to null
                true to (channel.importance != NotificationManager.IMPORTANCE_NONE)
            }.getOrNull()
        } else {
            null
        }
        val batteryOptimizationIgnored = if (apiLevel >= Build.VERSION_CODES.M) {
            runCatching {
                appContext.getSystemService(PowerManager::class.java)
                    ?.isIgnoringBatteryOptimizations(appContext.packageName)
            }.getOrNull()
        } else {
            null
        }
        val appBackgroundRestricted = if (apiLevel >= Build.VERSION_CODES.P) {
            runCatching {
                appContext.getSystemService(ActivityManager::class.java)?.isBackgroundRestricted()
            }.getOrNull()
        } else {
            null
        }

        return projectBackgroundSettings(
            apiLevel = apiLevel,
            notificationPermissionGranted = notificationPermissionGranted,
            appNotificationsEnabled = appNotificationsEnabled,
            foregroundServiceChannelExists = foregroundChannelState?.first,
            foregroundServiceChannelEnabled = foregroundChannelState?.second,
            messageNotificationChannelExists = messageChannelState?.first,
            messageNotificationChannelEnabled = messageChannelState?.second,
            messageNotificationsEnabled = runCatching { messageNotificationPreferences.areEnabled() }.getOrNull(),
            batteryOptimizationIgnored = batteryOptimizationIgnored,
            appBackgroundRestricted = appBackgroundRestricted,
            runtimeObservation = runtimeState.observation(),
            wakeLockEnabled = runCatching { wakeLockPreferences.isEnabled() }.getOrNull(),
        )
    }

    suspend fun setWakeLockEnabled(enabled: Boolean): Boolean = wakeLockPreferences.setEnabled(enabled)

    suspend fun setMessageNotificationsEnabled(enabled: Boolean): Boolean =
        messageNotificationPreferences.setEnabled(enabled)

    fun resolveAction(action: BackgroundSettingsAction): BackgroundSettingsActionResult {
        if (action == BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL && apiLevel >= Build.VERSION_CODES.O) {
            ensurePlatformMessageNotificationChannel(appContext)
        }
        val plan = planBackgroundSettingsAction(
            action = action,
            apiLevel = apiLevel,
            packageName = appContext.packageName,
            foregroundServiceChannelExists = foregroundServiceChannelExists(),
            messageNotificationChannelExists = messageNotificationChannelExists(),
            notificationPermissionGranted = notificationPermissionGranted(),
        )
        return when (plan) {
            BackgroundSettingsActionPlan.NotNeeded -> BackgroundSettingsActionResult.NotNeeded
            is BackgroundSettingsActionPlan.RequestRuntimePermission ->
                BackgroundSettingsActionResult.RequestRuntimePermission(plan.permission)
            is BackgroundSettingsActionPlan.Unavailable -> BackgroundSettingsActionResult.Unavailable(plan.reason)
            is BackgroundSettingsActionPlan.IntentSpec -> {
                val intent = Intent(plan.action).apply {
                    plan.packageUri?.let { data = Uri.parse(it) }
                    plan.extras.forEach { (key, value) -> putExtra(key, value) }
                }
                val resolvable = runCatching {
                    intent.resolveActivity(appContext.packageManager) != null
                }.getOrDefault(false)
                if (resolvable) {
                    BackgroundSettingsActionResult.OpenSystemSettings(intent, usedFallback = plan.usedFallback)
                } else if (action == BackgroundSettingsAction.OPEN_APP_BATTERY) {
                    when (val fallback = resolveAction(BackgroundSettingsAction.OPEN_APP_DETAILS)) {
                        is BackgroundSettingsActionResult.OpenSystemSettings -> fallback.copy(usedFallback = true)
                        else -> fallback
                    }
                } else {
                    BackgroundSettingsActionResult.Unavailable(BackgroundSettingsUnavailableReason.NO_RESOLVABLE_ACTIVITY)
                }
            }
        }
    }

    private fun notificationPermissionGranted(): Boolean? = if (apiLevel >= Build.VERSION_CODES.TIRAMISU) {
        runCatching {
            ContextCompat.checkSelfPermission(appContext, Manifest.permission.POST_NOTIFICATIONS) ==
                PackageManager.PERMISSION_GRANTED
        }.getOrNull()
    } else {
        null
    }

    private fun foregroundServiceChannelExists(): Boolean? = if (apiLevel >= Build.VERSION_CODES.O) {
        runCatching {
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return@runCatching null
            manager.getNotificationChannel(PLATFORM_FOREGROUND_NOTIFICATION_CHANNEL_ID) != null
        }.getOrNull()
    } else {
        null
    }

    private fun messageNotificationChannelExists(): Boolean? = if (apiLevel >= Build.VERSION_CODES.O) {
        runCatching {
            val manager = appContext.getSystemService(NotificationManager::class.java) ?: return@runCatching null
            manager.getNotificationChannel(PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID) != null
        }.getOrNull()
    } else {
        null
    }
}

internal fun projectBackgroundSettings(
    apiLevel: Int,
    notificationPermissionGranted: Boolean?,
    appNotificationsEnabled: Boolean?,
    foregroundServiceChannelExists: Boolean?,
    foregroundServiceChannelEnabled: Boolean?,
    messageNotificationChannelExists: Boolean? = null,
    messageNotificationChannelEnabled: Boolean? = null,
    messageNotificationsEnabled: Boolean? = null,
    batteryOptimizationIgnored: Boolean?,
    appBackgroundRestricted: Boolean?,
    runtimeObservation: ForegroundRuntimeObservation,
    wakeLockEnabled: Boolean?,
): AndroidBackgroundSettingsSnapshot = AndroidBackgroundSettingsSnapshot(
    notificationPermission = when {
        apiLevel < 33 -> BackgroundSystemStatus.NOT_REQUIRED
        notificationPermissionGranted == true -> BackgroundSystemStatus.ENABLED
        notificationPermissionGranted == false -> BackgroundSystemStatus.DISABLED
        else -> BackgroundSystemStatus.UNKNOWN
    },
    appNotifications = appNotificationsEnabled.toSettingStatus(),
    foregroundServiceChannel = when {
        apiLevel < Build.VERSION_CODES.O -> BackgroundSystemStatus.NOT_REQUIRED
        foregroundServiceChannelExists == false -> BackgroundSystemStatus.NOT_CREATED
        foregroundServiceChannelExists == true && foregroundServiceChannelEnabled == true -> BackgroundSystemStatus.ENABLED
        foregroundServiceChannelExists == true && foregroundServiceChannelEnabled == false -> BackgroundSystemStatus.DISABLED
        else -> BackgroundSystemStatus.UNKNOWN
    },
    messageNotificationChannel = when {
        apiLevel < Build.VERSION_CODES.O -> BackgroundSystemStatus.NOT_REQUIRED
        messageNotificationChannelExists == false -> BackgroundSystemStatus.NOT_CREATED
        messageNotificationChannelExists == true && messageNotificationChannelEnabled == true ->
            BackgroundSystemStatus.ENABLED
        messageNotificationChannelExists == true && messageNotificationChannelEnabled == false ->
            BackgroundSystemStatus.DISABLED
        else -> BackgroundSystemStatus.UNKNOWN
    },
    messageNotificationsEnabled = messageNotificationsEnabled,
    batteryOptimization = when {
        apiLevel < Build.VERSION_CODES.M -> BackgroundSystemStatus.NOT_REQUIRED
        batteryOptimizationIgnored == true -> BackgroundSystemStatus.BATTERY_EXEMPT
        batteryOptimizationIgnored == false -> BackgroundSystemStatus.BATTERY_OPTIMIZED
        else -> BackgroundSystemStatus.UNKNOWN
    },
    appBackgroundRestriction = when {
        apiLevel < Build.VERSION_CODES.P -> BackgroundSystemStatus.NOT_REQUIRED
        appBackgroundRestricted == true -> BackgroundSystemStatus.BACKGROUND_RESTRICTED
        appBackgroundRestricted == false -> BackgroundSystemStatus.BACKGROUND_UNRESTRICTED
        else -> BackgroundSystemStatus.UNKNOWN
    },
    vendorAutoStart = BackgroundSystemStatus.UNAVAILABLE,
    guestProcessLimit = BackgroundSystemStatus.UNAVAILABLE,
    foregroundRuntimeRequirement = runtimeObservation.requirement,
    foregroundService = runtimeObservation.service,
    wakeLock = runtimeObservation.wakeLock,
    wakeLockEnabled = wakeLockEnabled,
)

internal fun planBackgroundSettingsAction(
    action: BackgroundSettingsAction,
    apiLevel: Int,
    packageName: String,
    foregroundServiceChannelExists: Boolean?,
    notificationPermissionGranted: Boolean?,
    messageNotificationChannelExists: Boolean? = null,
): BackgroundSettingsActionPlan = when (action) {
    BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION -> when {
        apiLevel < 33 -> BackgroundSettingsActionPlan.NotNeeded
        notificationPermissionGranted == true -> BackgroundSettingsActionPlan.NotNeeded
        notificationPermissionGranted == false -> BackgroundSettingsActionPlan.RequestRuntimePermission(
            Manifest.permission.POST_NOTIFICATIONS,
        )
        else -> BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.PERMISSION_STATE_UNKNOWN)
    }
    BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS -> if (apiLevel >= 26) {
        appNotificationsIntentSpec(packageName)
    } else {
        BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.API_NOT_SUPPORTED)
    }
    BackgroundSettingsAction.OPEN_FOREGROUND_SERVICE_CHANNEL -> when {
        apiLevel < 26 -> BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.API_NOT_SUPPORTED)
        foregroundServiceChannelExists == null -> BackgroundSettingsActionPlan.Unavailable(
            BackgroundSettingsUnavailableReason.CHANNEL_STATE_UNKNOWN,
        )
        foregroundServiceChannelExists -> BackgroundSettingsActionPlan.IntentSpec(
            action = Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS,
            extras = mapOf(
                Settings.EXTRA_APP_PACKAGE to packageName,
                Settings.EXTRA_CHANNEL_ID to PLATFORM_FOREGROUND_NOTIFICATION_CHANNEL_ID,
            ),
        )
        else -> appNotificationsIntentSpec(packageName, usedFallback = true)
    }
    BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL -> when {
        apiLevel < 26 -> BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.API_NOT_SUPPORTED)
        messageNotificationChannelExists == null -> BackgroundSettingsActionPlan.Unavailable(
            BackgroundSettingsUnavailableReason.CHANNEL_STATE_UNKNOWN,
        )
        messageNotificationChannelExists -> BackgroundSettingsActionPlan.IntentSpec(
            action = Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS,
            extras = mapOf(
                Settings.EXTRA_APP_PACKAGE to packageName,
                Settings.EXTRA_CHANNEL_ID to PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID,
            ),
        )
        else -> appNotificationsIntentSpec(packageName, usedFallback = true)
    }
    BackgroundSettingsAction.OPEN_APP_BATTERY -> if (apiLevel >= 23) {
        BackgroundSettingsActionPlan.IntentSpec(APP_BATTERY_SETTINGS, packageUri = "package:$packageName")
    } else {
        BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.API_NOT_SUPPORTED)
    }
    BackgroundSettingsAction.OPEN_APP_DETAILS -> BackgroundSettingsActionPlan.IntentSpec(
        action = Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        packageUri = "package:$packageName",
    )
    BackgroundSettingsAction.OPEN_VENDOR_AUTO_START,
    BackgroundSettingsAction.OPEN_GUEST_PROCESS_LIMITS -> BackgroundSettingsActionPlan.Unavailable(
        BackgroundSettingsUnavailableReason.NO_PUBLIC_SYSTEM_ACTION,
    )
}

private fun appNotificationsIntentSpec(
    packageName: String,
    usedFallback: Boolean = false,
) = BackgroundSettingsActionPlan.IntentSpec(
    action = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
    extras = mapOf(Settings.EXTRA_APP_PACKAGE to packageName),
    usedFallback = usedFallback,
)

private fun Boolean?.toSettingStatus(): BackgroundSystemStatus = when (this) {
    true -> BackgroundSystemStatus.ENABLED
    false -> BackgroundSystemStatus.DISABLED
    null -> BackgroundSystemStatus.UNKNOWN
}
