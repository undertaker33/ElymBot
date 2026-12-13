package com.elymbot.android

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Looper
import android.provider.Settings
import android.view.KeyEvent
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsSnapshot
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.runtime.background.BackgroundSettingsActionResult
import com.elymbot.android.runtime.background.BackgroundSettingsUnavailableReason
import com.elymbot.android.runtime.background.BackgroundSystemStatus
import com.elymbot.android.runtime.background.ForegroundRuntimeRequirement
import com.elymbot.android.runtime.background.ForegroundServiceObservation
import com.elymbot.android.runtime.background.ForegroundWakeLockObservation
import com.elymbot.android.ui.BackgroundPermissionsSetupStep
import com.elymbot.android.ui.BackgroundSettingsPage
import com.elymbot.android.ui.BackgroundSettingsPort
import com.elymbot.android.ui.ElymBotTheme
import com.elymbot.android.ui.ElymBotViewModel
import com.elymbot.android.ui.SettingsPage
import com.elymbot.android.ui.asBackgroundSettingsPort
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class BackgroundSettingsUiTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    @Test
    fun rendersSnapshotFieldsLaunchesOnlyOnClickAndRefreshesOnResume() {
        val port = batterySettingsPort()
        val launchedPermissions = mutableListOf<String>()
        val launchedIntents = mutableListOf<Intent>()
        var lifecycleOwner: TestLifecycleOwner? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val activityLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                lifecycleOwner = activityLifecycleOwner
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        CompositionLocalProvider(LocalLifecycleOwner provides activityLifecycleOwner) {
                            BackgroundSettingsPage(
                                back = {},
                                port = port,
                                onLaunchPermission = { launchedPermissions += it },
                                onLaunchSettingsIntent = { launchedIntents += it },
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()

            assertEquals(1, port.refreshCount)
            assertTrue(launchedPermissions.isEmpty())
            assertTrue(launchedIntents.isEmpty())

            val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
            compose.onNode(hasText(label(R.string.elym_bg_settings_title)) and heading).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_section_notifications)).assertIsDisplayed()
            compose.onNode(
                hasText(label(R.string.elym_bg_foreground_service)) and
                    hasStateDescription(label(R.string.elym_bg_service_running)),
            ).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_requirement_required)).assertIsDisplayed()
            compose.onNode(hasContentDescription(label(R.string.elym_bg_wake_lock)) and isToggleable()).assertIsOn()
            compose.onNodeWithText(label(R.string.elym_bg_wakelock_held)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_message_notifications)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_app_notifications)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_message_channel)).assertDoesNotExist()

            val notifPermNode = compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_not_granted)),
            )
            notifPermNode.performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), launchedPermissions)
            assertTrue(launchedIntents.isEmpty())

            val batteryNode = compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and
                    hasStateDescription(label(R.string.elym_bg_status_battery_optimized)),
            )
            batteryNode.performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_title)) and !hasClickAction(),
            ).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
            assertTrue(launchedIntents.isEmpty())
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            assertEquals(
                listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                launchedIntents.map { it.action },
            )
            assertEquals("package:${BuildConfig.APPLICATION_ID}", launchedIntents.single().dataString)

            compose.onNodeWithText(label(R.string.elym_bg_background_restriction)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_vendor_autostart)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_guest_process_limit)).assertDoesNotExist()
            assertEquals(
                listOf(
                    BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                    BackgroundSettingsAction.OPEN_APP_BATTERY,
                ),
                port.resolvedActions,
            )

            val refreshCountBeforeResume = port.refreshCount
            assertEquals(1, refreshCountBeforeResume)
            port.snapshot = port.snapshot.copy(
                notificationPermission = BackgroundSystemStatus.ENABLED,
                batteryOptimization = BackgroundSystemStatus.BATTERY_EXEMPT,
            )
            port.actions = port.actions + (
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION to
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                    )
                )
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.STARTED)
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()

            assertEquals(refreshCountBeforeResume + 1, port.refreshCount)
            val grantedNotifNode = compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_granted)),
            )
            grantedNotifNode.performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_message)).assertIsDisplayed()
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), launchedPermissions)
            assertEquals(
                listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                launchedIntents.map { it.action },
            )
            assertEquals(
                listOf(
                    BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                    BackgroundSettingsAction.OPEN_APP_BATTERY,
                    BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION,
                ),
                port.resolvedActions,
            )
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and
                    hasStateDescription(label(R.string.elym_bg_status_battery_exempt)),
            ).performScrollTo().assertIsDisplayed()

            port.snapshot = port.snapshot.copy(
                notificationPermission = BackgroundSystemStatus.ENABLED,
                appNotifications = BackgroundSystemStatus.ENABLED,
                messageNotificationsEnabled = false,
                messageNotificationChannel = BackgroundSystemStatus.ENABLED,
            )
            compose.onNodeWithContentDescription(label(R.string.elym_bg_settings_refresh)).performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_disabled)),
            ).performScrollTo().assertIsDisplayed()

            port.snapshot = port.snapshot.copy(
                messageNotificationsEnabled = true,
                messageNotificationChannel = BackgroundSystemStatus.DISABLED,
            )
            compose.onNodeWithContentDescription(label(R.string.elym_bg_settings_refresh)).performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_disabled)),
            ).performScrollTo().assertIsDisplayed()

            port.snapshot = port.snapshot.copy(
                notificationPermission = BackgroundSystemStatus.DISABLED,
                messageNotificationsEnabled = false,
                messageNotificationChannel = BackgroundSystemStatus.DISABLED,
            )
            compose.onNodeWithContentDescription(label(R.string.elym_bg_settings_refresh)).performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_not_granted)),
            ).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun batteryReturnRefreshesOnceWhenFocusReturnsAfterEarlyResume() {
        val port = batterySettingsPort()
        val focused = mutableStateOf(true)
        val launchedIntents = mutableListOf<Intent>()
        lateinit var owner: TestLifecycleOwner
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                owner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        val window = LocalWindowInfo.current
                        val testWindow = object : WindowInfo by window {
                            override val isWindowFocused: Boolean get() = focused.value
                        }
                        CompositionLocalProvider(
                            LocalLifecycleOwner provides owner,
                            LocalWindowInfo provides testWindow,
                        ) {
                            BackgroundSettingsPage(
                                back = {},
                                port = port,
                                onLaunchSettingsIntent = { launchedIntents += it },
                            )
                        }
                    }
                }
            }
            compose.onNodeWithText(label(R.string.elym_bg_battery_optimization))
                .performScrollTo().performClick()
            compose.waitForIdle()
            compose.runOnIdle { focused.value = false }
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
            assertTrue(launchedIntents.isEmpty())
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })
            // Dialog dismissal returning focus before the settings activity opens must not consume the return refresh.
            compose.runOnIdle { focused.value = true }
            compose.waitForIdle()
            assertEquals(1, port.refreshCount)
            compose.runOnIdle { focused.value = false }
            compose.waitForIdle()
            owner.setState(Lifecycle.State.STARTED)
            owner.setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            assertEquals(2, port.refreshCount)
            compose.runOnIdle {
                port.snapshot = port.snapshot.copy(batteryOptimization = BackgroundSystemStatus.BATTERY_EXEMPT)
                focused.value = true
            }
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and
                    hasStateDescription(label(R.string.elym_bg_status_battery_exempt)),
            ).performScrollTo().assertIsDisplayed()
            compose.runOnIdle { focused.value = false }
            compose.runOnIdle { focused.value = true }
            compose.waitForIdle()
            assertEquals(3, port.refreshCount)
        }
    }

    @Test
    fun batterySettingsPromptGuardsEntryAcrossCancelBackConfirmAndResume() {
        val port = batterySettingsPort()
        val focused = mutableStateOf(true)
        val launchedIntents = mutableListOf<Intent>()
        var lifecycleOwner: TestLifecycleOwner? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val activityLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                lifecycleOwner = activityLifecycleOwner
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        val window = LocalWindowInfo.current
                        val testWindow = object : WindowInfo by window {
                            override val isWindowFocused: Boolean get() = focused.value
                        }
                        CompositionLocalProvider(
                            LocalLifecycleOwner provides activityLifecycleOwner,
                            LocalWindowInfo provides testWindow,
                        ) {
                            BackgroundSettingsPage(
                                back = {},
                                port = port,
                                onLaunchPermission = {},
                                onLaunchSettingsIntent = { launchedIntents += it },
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()

            val batteryRow = compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and
                    hasStateDescription(label(R.string.elym_bg_status_battery_optimized)),
            )

            batteryRow.performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_title)) and !hasClickAction(),
            ).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
            assertTrue(launchedIntents.isEmpty())

            compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            assertTrue(launchedIntents.isEmpty())

            batteryRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            assertTrue(launchedIntents.isEmpty())

            batteryRow.performScrollTo().performClick()
            compose.waitForIdle()
            // Simulates real device dialog taking window focus away from the host Activity before confirm.
            compose.runOnIdle { focused.value = false }
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })
            assertEquals("package:${BuildConfig.APPLICATION_ID}", launchedIntents.single().dataString)

            checkNotNull(lifecycleOwner).setState(Lifecycle.State.STARTED)
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            assertEquals(2, port.refreshCount)
            compose.runOnIdle {
                port.snapshot = port.snapshot.copy(batteryOptimization = BackgroundSystemStatus.BATTERY_EXEMPT)
                focused.value = true
            }
            compose.waitForIdle()
            assertEquals(3, port.refreshCount)
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and
                    hasStateDescription(label(R.string.elym_bg_status_battery_exempt)),
            ).performScrollTo().assertIsDisplayed()
        }
    }

    private fun batterySettingsPort() = TestBackgroundSettingsPort(
        initial = AndroidBackgroundSettingsSnapshot(
            notificationPermission = BackgroundSystemStatus.DISABLED,
            appNotifications = BackgroundSystemStatus.ENABLED,
            messageNotificationChannel = BackgroundSystemStatus.NOT_CREATED,
            messageNotificationsEnabled = true,
            batteryOptimization = BackgroundSystemStatus.BATTERY_OPTIMIZED,
            appBackgroundRestriction = BackgroundSystemStatus.BACKGROUND_RESTRICTED,
            vendorAutoStart = BackgroundSystemStatus.UNAVAILABLE,
            guestProcessLimit = BackgroundSystemStatus.UNAVAILABLE,
            foregroundRuntimeRequirement = ForegroundRuntimeRequirement.REQUIRED,
            foregroundService = ForegroundServiceObservation.RUNNING,
            wakeLock = ForegroundWakeLockObservation.HELD,
            wakeLockEnabled = true,
        ),
        actions = mapOf(
            BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION to
                BackgroundSettingsActionResult.RequestRuntimePermission(Manifest.permission.POST_NOTIFICATIONS),
            BackgroundSettingsAction.OPEN_APP_BATTERY to
                BackgroundSettingsActionResult.OpenSystemSettings(
                    Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.parse("package:${BuildConfig.APPLICATION_ID}"),
                    ),
                ),
        ),
    )

    @Test
    fun unknownAndUnavailableReportTruthfullyAndSwitchesUpdateThroughPort() {
        val port = TestBackgroundSettingsPort(
            initial = AndroidBackgroundSettingsSnapshot(
                notificationPermission = BackgroundSystemStatus.UNKNOWN,
                appNotifications = BackgroundSystemStatus.UNKNOWN,
                messageNotificationChannel = BackgroundSystemStatus.UNKNOWN,
                messageNotificationsEnabled = false,
                batteryOptimization = BackgroundSystemStatus.UNKNOWN,
                appBackgroundRestriction = BackgroundSystemStatus.UNKNOWN,
                vendorAutoStart = BackgroundSystemStatus.UNKNOWN,
                guestProcessLimit = BackgroundSystemStatus.UNKNOWN,
                foregroundRuntimeRequirement = ForegroundRuntimeRequirement.UNKNOWN,
                foregroundService = ForegroundServiceObservation.UNKNOWN,
                wakeLock = ForegroundWakeLockObservation.UNKNOWN,
                wakeLockEnabled = true,
            ),
            actions = mapOf(
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION to
                    BackgroundSettingsActionResult.Unavailable(
                        BackgroundSettingsUnavailableReason.PERMISSION_STATE_UNKNOWN,
                    ),
            ),
        )
        val launchedPermissions = mutableListOf<String>()
        val launchedIntents = mutableListOf<Intent>()

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        BackgroundSettingsPage(
                            back = {},
                            port = port,
                            onLaunchPermission = { launchedPermissions += it },
                            onLaunchSettingsIntent = { launchedIntents += it },
                        )
                    }
                }
            }
            compose.waitForIdle()

            compose.onNode(
                hasText(label(R.string.elym_bg_foreground_service)) and
                    hasStateDescription(label(R.string.elym_bg_service_unknown)),
            ).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_wakelock_unknown)).assertIsDisplayed()

            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_unknown)),
            ).performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_unavailable_permission_unknown)).assertIsDisplayed()

            compose.onNodeWithText(label(R.string.elym_bg_message_notifications)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_app_notifications)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_message_channel)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_background_restriction)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_vendor_autostart)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_guest_process_limit)).assertDoesNotExist()
            assertEquals(
                listOf(BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION),
                port.resolvedActions,
            )
            assertTrue(launchedPermissions.isEmpty())
            assertTrue(launchedIntents.isEmpty())

            val wakeLockSwitch = compose.onNode(
                hasContentDescription(label(R.string.elym_bg_wake_lock)) and isToggleable(),
            )
            wakeLockSwitch.performScrollTo().assertIsOn().performClick()
            compose.waitForIdle()
            wakeLockSwitch.assertIsOff()
            assertEquals(listOf(false), port.wakeLockUpdates)

            port.snapshot = port.snapshot.copy(
                wakeLockEnabled = null,
            )
            compose.onNodeWithContentDescription(label(R.string.elym_bg_settings_refresh)).performClick()
            compose.waitForIdle()
            val unknownPreference = label(R.string.elym_bg_preference_unknown)
            compose.onNode(
                hasText(label(R.string.elym_bg_wake_lock)) and hasStateDescription(unknownPreference),
            ).performScrollTo().assertIsDisplayed()
            compose.onNode(
                hasContentDescription(label(R.string.elym_bg_wake_lock)) and isToggleable(),
            ).assertDoesNotExist()
        }
    }

    @Test
    fun setupPermissionStepIsAccessibleExplicitlySkippableAndRefreshesOnResume() {
        val port = TestBackgroundSettingsPort(
            initial = AndroidBackgroundSettingsSnapshot(
                notificationPermission = BackgroundSystemStatus.DISABLED,
                appNotifications = BackgroundSystemStatus.DISABLED,
                messageNotificationChannel = BackgroundSystemStatus.NOT_CREATED,
                messageNotificationsEnabled = true,
                batteryOptimization = BackgroundSystemStatus.BATTERY_OPTIMIZED,
                appBackgroundRestriction = BackgroundSystemStatus.BACKGROUND_UNRESTRICTED,
                vendorAutoStart = BackgroundSystemStatus.UNAVAILABLE,
                guestProcessLimit = BackgroundSystemStatus.UNAVAILABLE,
                foregroundRuntimeRequirement = ForegroundRuntimeRequirement.NOT_REQUIRED,
                foregroundService = ForegroundServiceObservation.STOPPED,
                wakeLock = ForegroundWakeLockObservation.NOT_HELD,
                wakeLockEnabled = true,
            ),
            actions = mapOf(
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION to
                    BackgroundSettingsActionResult.RequestRuntimePermission(Manifest.permission.POST_NOTIFICATIONS),
                BackgroundSettingsAction.OPEN_APP_BATTERY to
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(
                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            Uri.parse("package:${BuildConfig.APPLICATION_ID}"),
                        ),
                    ),
            ),
        )
        val skipped = mutableStateOf(false)
        val launchedPermissions = mutableListOf<String>()
        val launchedIntents = mutableListOf<Intent>()
        var lifecycleOwner: TestLifecycleOwner? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val activityLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                lifecycleOwner = activityLifecycleOwner
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        CompositionLocalProvider(LocalLifecycleOwner provides activityLifecycleOwner) {
                            BackgroundPermissionsSetupStep(
                                skipped = skipped.value,
                                onSkip = { skipped.value = true },
                                port = port,
                                onLaunchPermission = { launchedPermissions += it },
                                onLaunchSettingsIntent = { launchedIntents += it },
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()

            assertTrue(launchedPermissions.isEmpty())
            assertTrue(launchedIntents.isEmpty())
            val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)
            compose.onNode(hasText(label(R.string.elym_bg_setup_step_title)) and heading).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_setup_skippable)).assertIsDisplayed()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_not_granted)),
            ).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_app_notifications)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_message_notifications)).assertDoesNotExist()
            compose.onNodeWithText(label(R.string.elym_bg_message_channel)).assertDoesNotExist()

            compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and hasClickAction(),
            ).performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_title)) and !hasClickAction(),
            ).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertIsDisplayed()
            assertTrue(launchedIntents.isEmpty())
            compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            assertTrue(launchedIntents.isEmpty())

            compose.onNode(
                hasText(label(R.string.elym_bg_battery_optimization)) and hasClickAction(),
            ).performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_battery_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_battery_settings_prompt_message)).assertDoesNotExist()
            assertEquals(
                listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                launchedIntents.map { it.action },
            )
            assertEquals("package:${BuildConfig.APPLICATION_ID}", launchedIntents.single().dataString)

            compose.onNode(
                hasText(label(R.string.elym_bg_setup_skip_action)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertTrue(skipped.value)
            assertTrue(launchedPermissions.isEmpty())
            compose.onNodeWithText(label(R.string.elym_bg_setup_skipped)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_setup_skip_action)).assertDoesNotExist()

            port.snapshot = port.snapshot.copy(
                notificationPermission = BackgroundSystemStatus.ENABLED,
                appNotifications = BackgroundSystemStatus.ENABLED,
                batteryOptimization = BackgroundSystemStatus.BATTERY_EXEMPT,
            )
            port.actions = port.actions + (
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION to
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                    )
                )
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.STARTED)
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_setup_completed)).assertIsDisplayed()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_granted)),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_message)).assertIsDisplayed()
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })
            compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS), launchedIntents.map { it.action })

            compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_granted)),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(
                listOf(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                launchedIntents.map { it.action },
            )
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.STARTED)
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
        }
    }

    @Test
    fun notificationSettingsPromptGuardsGrantedEntryAcrossCancelBackConfirmAndResume() {
        val port = batterySettingsPort().apply {
            snapshot = snapshot.copy(notificationPermission = BackgroundSystemStatus.ENABLED)
            actions = actions + (
                BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION to
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                    )
                )
        }
        val launchedIntents = mutableListOf<Intent>()
        var lifecycleOwner: TestLifecycleOwner? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val activityLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                lifecycleOwner = activityLifecycleOwner
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        CompositionLocalProvider(LocalLifecycleOwner provides activityLifecycleOwner) {
                            BackgroundSettingsPage(
                                back = {},
                                port = port,
                                onLaunchPermission = {},
                                onLaunchSettingsIntent = { launchedIntents += it },
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()

            val notifRow = compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_granted)),
            )

            notifRow.performScrollTo().assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_message)).assertIsDisplayed()
            assertTrue(launchedIntents.isEmpty())

            compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertTrue(launchedIntents.isEmpty())

            notifRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertTrue(launchedIntents.isEmpty())

            notifRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_settings_prompt_confirm)) and hasClickAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS), launchedIntents.map { it.action })

            checkNotNull(lifecycleOwner).setState(Lifecycle.State.STARTED)
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS), launchedIntents.map { it.action })
        }
    }

    @Test
    fun notificationPermissionManualFallbackPromptsBeforeOpeningSettingsAndFallsBackToAppDetails() {
        val port = batterySettingsPort().apply {
            actions = actions + mapOf(
                BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS to
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS),
                    ),
                BackgroundSettingsAction.OPEN_APP_DETAILS to
                    BackgroundSettingsActionResult.OpenSystemSettings(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS),
                    ),
            )
        }
        val routeToSettings = mutableStateOf(false)
        val launchedPermissions = mutableListOf<String>()
        val launchedIntents = mutableListOf<Intent>()
        var lifecycleOwner: TestLifecycleOwner? = null

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val activityLifecycleOwner = TestLifecycleOwner(Lifecycle.State.RESUMED)
                lifecycleOwner = activityLifecycleOwner
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        CompositionLocalProvider(LocalLifecycleOwner provides activityLifecycleOwner) {
                            BackgroundSettingsPage(
                                back = {},
                                port = port,
                                onLaunchPermission = { launchedPermissions += it },
                                onLaunchSettingsIntent = { launchedIntents += it },
                                shouldRouteNotificationPermissionToSettings = { routeToSettings.value },
                            )
                        }
                    }
                }
            }
            compose.waitForIdle()

            val notifRow = compose.onNode(
                hasText(label(R.string.elym_bg_notification_permission)) and
                    hasStateDescription(label(R.string.elym_bg_status_not_granted)),
            )

            notifRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), launchedPermissions)
            assertTrue(launchedIntents.isEmpty())

            compose.runOnIdle { routeToSettings.value = true }
            notifRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_message)).assertIsDisplayed()
            assertEquals(listOf(Manifest.permission.POST_NOTIFICATIONS), launchedPermissions)
            assertTrue(launchedIntents.isEmpty())

            compose.onNode(hasText(label(R.string.elym_cancel)) and hasClickAction()).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertTrue(launchedIntents.isEmpty())

            notifRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_settings_prompt_confirm)) and hasClickAction(),
            ).performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()
            assertEquals(listOf(Settings.ACTION_APP_NOTIFICATION_SETTINGS), launchedIntents.map { it.action })

            checkNotNull(lifecycleOwner).setState(Lifecycle.State.STARTED)
            checkNotNull(lifecycleOwner).setState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertDoesNotExist()

            port.actions = port.actions + (
                BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS to
                    BackgroundSettingsActionResult.Unavailable(
                        BackgroundSettingsUnavailableReason.NO_RESOLVABLE_ACTIVITY,
                    )
                )
            notifRow.performScrollTo().performClick()
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_notification_settings_prompt_title)).assertIsDisplayed()
            compose.onNode(
                hasText(label(R.string.elym_bg_notification_settings_prompt_confirm)) and hasClickAction(),
            ).performClick()
            compose.waitForIdle()
            assertEquals(
                listOf(
                    Settings.ACTION_APP_NOTIFICATION_SETTINGS,
                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                ),
                launchedIntents.map { it.action },
            )
        }
    }

    @Test
    fun settingsPageOptionalBackgroundEntryInvokesCallbackAndRespectsSearch() {
        val opened = mutableStateOf(false)
        val provideEntry = mutableStateOf(false)

        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val model = ElymBotViewModel((activity.application as ElymBotApplication).uiService)
                activity.setContent {
                    ElymBotTheme(dark = false, reducedMotion = true) {
                        SettingsPage(
                            model = model,
                            names = emptyMap(),
                            current = true,
                            appearanceMode = AppearanceMode.SYSTEM,
                            onAppearanceModeChange = {},
                            footerClearance = 0.dp,
                            onAbout = {},
                            onFaq = {},
                            onBackgroundSettings = if (provideEntry.value) {
                                { opened.value = true }
                            } else {
                                null
                            },
                        )
                    }
                }
            }
            compose.waitForIdle()
            compose.onNodeWithText(label(R.string.elym_bg_settings_title)).assertDoesNotExist()

            compose.runOnIdle { provideEntry.value = true }
            compose.waitForIdle()
            val search = label(R.string.elym_search)
            compose.onNodeWithContentDescription(search).performClick()
            compose.onNode(hasContentDescription(search) and hasSetTextAction())
                .performTextInput(label(R.string.elym_bg_settings_title))
            compose.onNode(
                hasText(label(R.string.elym_bg_settings_title)) and hasClickAction() and !hasSetTextAction(),
            ).assertIsDisplayed().performClick()
            compose.waitForIdle()
            assertTrue(opened.value)
        }
    }

    @Test
    fun realApplicationBackgroundSettingsHostPersistsAndRestoresSwitches() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val host = (context.applicationContext as ElymBotApplication).backgroundSettingsHost
        val initial = host.refresh()
        val initialWakeLock = initial.wakeLockEnabled
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                scenario.onActivity { activity ->
                    activity.setContent {
                        ElymBotTheme(dark = false, reducedMotion = true) {
                            BackgroundSettingsPage(
                                back = {},
                                port = host.asBackgroundSettingsPort(),
                                onLaunchPermission = {},
                                onLaunchSettingsIntent = {},
                            )
                        }
                    }
                }
                compose.waitForIdle()
                compose.onNodeWithText(label(R.string.elym_bg_notification_permission))
                    .performScrollTo()
                    .assertIsDisplayed()
                compose.onNodeWithText(label(R.string.elym_bg_message_notifications)).assertDoesNotExist()
                compose.onNodeWithText(label(R.string.elym_bg_app_notifications)).assertDoesNotExist()
                compose.onNodeWithText(label(R.string.elym_bg_message_channel)).assertDoesNotExist()
                if (initialWakeLock != null) {
                    val wakeSwitch = compose.onNode(
                        hasContentDescription(label(R.string.elym_bg_wake_lock)) and isToggleable(),
                    )
                    wakeSwitch.performScrollTo().performClick()
                    compose.waitUntil(5_000) { host.refresh().wakeLockEnabled == !initialWakeLock }
                    assertEquals(!initialWakeLock, host.refresh().wakeLockEnabled)
                }
            }
        } finally {
            runBlocking {
                if (initialWakeLock != null) host.setWakeLockEnabled(initialWakeLock)
            }
        }
    }

    private fun label(resource: Int): String =
        InstrumentationRegistry.getInstrumentation().targetContext.getString(resource)

    private class TestLifecycleOwner(initialState: Lifecycle.State) : LifecycleOwner {
        private val registry = LifecycleRegistry(this).apply {
            currentState = initialState
        }

        override val lifecycle: Lifecycle get() = registry

        fun setState(state: Lifecycle.State) {
            val instrumentation = InstrumentationRegistry.getInstrumentation()
            if (Looper.myLooper() == Looper.getMainLooper()) {
                registry.currentState = state
            } else {
                instrumentation.runOnMainSync { registry.currentState = state }
            }
        }
    }

    private class TestBackgroundSettingsPort(
        initial: AndroidBackgroundSettingsSnapshot,
        var actions: Map<BackgroundSettingsAction, BackgroundSettingsActionResult> = emptyMap(),
    ) : BackgroundSettingsPort {
        var snapshot: AndroidBackgroundSettingsSnapshot = initial
        var refreshCount: Int = 0
            private set
        val wakeLockUpdates = mutableListOf<Boolean>()
        val resolvedActions = mutableListOf<BackgroundSettingsAction>()

        override fun refresh(): AndroidBackgroundSettingsSnapshot {
            refreshCount += 1
            return snapshot
        }

        override suspend fun setWakeLockEnabled(enabled: Boolean): Boolean {
            wakeLockUpdates += enabled
            snapshot = snapshot.copy(wakeLockEnabled = enabled)
            return true
        }

        override fun resolveAction(action: BackgroundSettingsAction): BackgroundSettingsActionResult {
            resolvedActions += action
            return actions[action]
                ?: BackgroundSettingsActionResult.Unavailable(BackgroundSettingsUnavailableReason.NO_PUBLIC_SYSTEM_ACTION)
        }
    }
}
