package com.elymbot.android.runtime.background

import android.Manifest
import android.provider.Settings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidBackgroundSettingsHostTest {
    @Test
    fun permissionAndSystemStatusesRespectApiAvailabilityAndActualInputs() {
        val runtime = ForegroundRuntimeObservation(
            requirement = ForegroundRuntimeRequirement.REQUIRED,
            service = ForegroundServiceObservation.RUNNING,
            wakeLock = ForegroundWakeLockObservation.HELD,
        )
        val oldAndroid = projectBackgroundSettings(
            apiLevel = 27,
            notificationPermissionGranted = null,
            appNotificationsEnabled = true,
            messageNotificationChannelExists = true,
            messageNotificationChannelEnabled = true,
            messageNotificationsEnabled = true,
            batteryOptimizationIgnored = true,
            appBackgroundRestricted = null,
            runtimeObservation = runtime,
            wakeLockEnabled = true,
        )

        assertEquals(BackgroundSystemStatus.NOT_REQUIRED, oldAndroid.notificationPermission)
        assertEquals(BackgroundSystemStatus.ENABLED, oldAndroid.appNotifications)
        assertEquals(BackgroundSystemStatus.ENABLED, oldAndroid.messageNotificationChannel)
        assertEquals(true, oldAndroid.messageNotificationsEnabled)
        assertEquals(BackgroundSystemStatus.BATTERY_EXEMPT, oldAndroid.batteryOptimization)
        assertEquals(BackgroundSystemStatus.NOT_REQUIRED, oldAndroid.appBackgroundRestriction)
        assertEquals(ForegroundServiceObservation.RUNNING, oldAndroid.foregroundService)
        assertEquals(ForegroundRuntimeRequirement.REQUIRED, oldAndroid.foregroundRuntimeRequirement)
        assertEquals(ForegroundWakeLockObservation.HELD, oldAndroid.wakeLock)

        val restrictedAndroid = projectBackgroundSettings(
            apiLevel = 37,
            notificationPermissionGranted = false,
            appNotificationsEnabled = false,
            messageNotificationChannelExists = true,
            messageNotificationChannelEnabled = false,
            messageNotificationsEnabled = false,
            batteryOptimizationIgnored = false,
            appBackgroundRestricted = true,
            runtimeObservation = runtime.copy(
                service = ForegroundServiceObservation.STOPPED,
                wakeLock = ForegroundWakeLockObservation.NOT_HELD,
            ),
            wakeLockEnabled = false,
        )

        assertEquals(BackgroundSystemStatus.DISABLED, restrictedAndroid.notificationPermission)
        assertEquals(BackgroundSystemStatus.DISABLED, restrictedAndroid.appNotifications)
        assertEquals(BackgroundSystemStatus.DISABLED, restrictedAndroid.messageNotificationChannel)
        assertEquals(false, restrictedAndroid.messageNotificationsEnabled)
        assertEquals(BackgroundSystemStatus.BATTERY_OPTIMIZED, restrictedAndroid.batteryOptimization)
        assertEquals(BackgroundSystemStatus.BACKGROUND_RESTRICTED, restrictedAndroid.appBackgroundRestriction)
        assertEquals(BackgroundSystemStatus.UNAVAILABLE, restrictedAndroid.vendorAutoStart)
        assertEquals(BackgroundSystemStatus.UNAVAILABLE, restrictedAndroid.guestProcessLimit)
        assertEquals(false, restrictedAndroid.wakeLockEnabled)
    }

    @Test
    fun missingSystemObservationsRemainUnknown() {
        val snapshot = projectBackgroundSettings(
            apiLevel = 37,
            notificationPermissionGranted = null,
            appNotificationsEnabled = null,
            batteryOptimizationIgnored = null,
            appBackgroundRestricted = null,
            runtimeObservation = ForegroundRuntimeObservation(
                requirement = ForegroundRuntimeRequirement.UNKNOWN,
                service = ForegroundServiceObservation.UNKNOWN,
                wakeLock = ForegroundWakeLockObservation.UNKNOWN,
            ),
            wakeLockEnabled = DEFAULT_PLATFORM_WAKE_LOCK_ENABLED,
        )

        assertEquals(BackgroundSystemStatus.UNKNOWN, snapshot.notificationPermission)
        assertEquals(BackgroundSystemStatus.UNKNOWN, snapshot.appNotifications)
        assertEquals(BackgroundSystemStatus.UNKNOWN, snapshot.messageNotificationChannel)
        assertEquals(null, snapshot.messageNotificationsEnabled)
        assertEquals(BackgroundSystemStatus.UNKNOWN, snapshot.batteryOptimization)
        assertEquals(BackgroundSystemStatus.UNKNOWN, snapshot.appBackgroundRestriction)
        assertEquals(ForegroundRuntimeRequirement.UNKNOWN, snapshot.foregroundRuntimeRequirement)
    }

    @Test
    fun notificationPermissionActionRequestsOrOpensSettingsFromSystemPermissionState() {
        assertEquals(
            BackgroundSettingsActionPlan.IntentSpec(
                action = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                extras = mapOf(Settings.EXTRA_APP_PACKAGE to "com.elymbot.android"),
            ),
            plan(BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION, apiLevel = 32),
        )
        assertEquals(
            BackgroundSettingsActionPlan.RequestRuntimePermission(Manifest.permission.POST_NOTIFICATIONS),
            plan(
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                apiLevel = 33,
                permissionGranted = false,
            ),
        )
        assertEquals(
            BackgroundSettingsActionPlan.IntentSpec(
                action = Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                extras = mapOf(Settings.EXTRA_APP_PACKAGE to "com.elymbot.android"),
            ),
            plan(
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                apiLevel = 33,
                permissionGranted = true,
            ),
        )
        assertEquals(
            BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.PERMISSION_STATE_UNKNOWN),
            plan(
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                apiLevel = 33,
                permissionGranted = null,
            ),
        )
    }

    @Test
    fun manualFailureRoutesOnlyTheNextBlockedUserRequestToSettings() {
        assertFalse(
            shouldRouteManualNotificationPermissionToSettings(
                permissionGranted = false,
                manualRequestFailed = false,
                shouldShowRationale = false,
            ),
        )
        assertFalse(
            shouldRouteManualNotificationPermissionToSettings(
                permissionGranted = false,
                manualRequestFailed = true,
                shouldShowRationale = true,
            ),
        )
        assertTrue(
            shouldRouteManualNotificationPermissionToSettings(
                permissionGranted = false,
                manualRequestFailed = true,
                shouldShowRationale = false,
            ),
        )
        assertFalse(
            shouldRouteManualNotificationPermissionToSettings(
                permissionGranted = true,
                manualRequestFailed = true,
                shouldShowRationale = false,
            ),
        )
    }

    @Test
    fun startupPermissionRequestCanOnlyBeginOnceOnAndroid13OrLater() {
        assertFalse(shouldBeginStartupNotificationPermissionRequest(apiLevel = 32, attemptAlreadyHandled = false))
        assertTrue(shouldBeginStartupNotificationPermissionRequest(apiLevel = 33, attemptAlreadyHandled = false))
        assertFalse(shouldBeginStartupNotificationPermissionRequest(apiLevel = 33, attemptAlreadyHandled = true))
    }

    @Test
    fun notificationSettingsUseTheExistingAppAndMessageChannel() {
        val appSettings = plan(BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS, apiLevel = 26)
            as BackgroundSettingsActionPlan.IntentSpec
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, appSettings.action)
        assertEquals("com.elymbot.android", appSettings.extras[Settings.EXTRA_APP_PACKAGE])

        val messageChannel = plan(
            BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL,
            apiLevel = 26,
            messageChannelExists = true,
        ) as BackgroundSettingsActionPlan.IntentSpec
        assertEquals(Settings.ACTION_CHANNEL_NOTIFICATION_SETTINGS, messageChannel.action)
        assertEquals("com.elymbot.android", messageChannel.extras[Settings.EXTRA_APP_PACKAGE])
        assertEquals(
            PLATFORM_MESSAGE_NOTIFICATION_CHANNEL_ID,
            messageChannel.extras[Settings.EXTRA_CHANNEL_ID],
        )
        val messageFallback = plan(
            BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL,
            apiLevel = 26,
            messageChannelExists = false,
        ) as BackgroundSettingsActionPlan.IntentSpec
        assertEquals(Settings.ACTION_APP_NOTIFICATION_SETTINGS, messageFallback.action)
        assertTrue(messageFallback.usedFallback)
        assertEquals(
            BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.CHANNEL_STATE_UNKNOWN),
            plan(
                BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL,
                apiLevel = 26,
                messageChannelExists = null,
            ),
        )
    }

    @Test
    fun batteryAndAppDetailsActionsTargetThisApplication() {
        assertEquals(
            BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.API_NOT_SUPPORTED),
            plan(BackgroundSettingsAction.OPEN_APP_BATTERY, apiLevel = 22),
        )
        val batterySettings = plan(
            BackgroundSettingsAction.OPEN_APP_BATTERY,
            apiLevel = 23,
        ) as BackgroundSettingsActionPlan.IntentSpec
        assertEquals("android.settings.VIEW_ADVANCED_POWER_USAGE_DETAIL", batterySettings.action)
        assertEquals("package:com.elymbot.android", batterySettings.packageUri)
        assertFalse(batterySettings.action == Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS)

        val appDetails = plan(BackgroundSettingsAction.OPEN_APP_DETAILS, apiLevel = 26)
            as BackgroundSettingsActionPlan.IntentSpec
        assertEquals(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, appDetails.action)
        assertEquals("package:com.elymbot.android", appDetails.packageUri)
    }

    @Test
    fun vendorAutostartAndGuestProcessLimitsHaveNoInventedSettingsTarget() {
        assertEquals(
            BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.NO_PUBLIC_SYSTEM_ACTION),
            plan(BackgroundSettingsAction.OPEN_VENDOR_AUTO_START, apiLevel = 37),
        )
        assertEquals(
            BackgroundSettingsActionPlan.Unavailable(BackgroundSettingsUnavailableReason.NO_PUBLIC_SYSTEM_ACTION),
            plan(BackgroundSettingsAction.OPEN_GUEST_PROCESS_LIMITS, apiLevel = 37),
        )
    }

    private fun plan(
        action: BackgroundSettingsAction,
        apiLevel: Int,
        permissionGranted: Boolean? = null,
        messageChannelExists: Boolean? = null,
    ) = planBackgroundSettingsAction(
        action = action,
        apiLevel = apiLevel,
        packageName = "com.elymbot.android",
        notificationPermissionGranted = permissionGranted,
        messageNotificationChannelExists = messageChannelExists,
    )
}
