package com.elymbot.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.elymbot.android.ElymBotApplication
import com.elymbot.android.R
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsHost
import com.elymbot.android.runtime.background.AndroidBackgroundSettingsSnapshot
import com.elymbot.android.runtime.background.BackgroundSettingsAction
import com.elymbot.android.runtime.background.BackgroundSettingsActionResult
import com.elymbot.android.runtime.background.BackgroundSettingsUnavailableReason
import com.elymbot.android.runtime.background.BackgroundSystemStatus
import com.elymbot.android.runtime.background.ForegroundRuntimeRequirement
import com.elymbot.android.runtime.background.ForegroundServiceObservation
import com.elymbot.android.runtime.background.ForegroundWakeLockObservation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Narrow UI port mirroring [AndroidBackgroundSettingsHost] for real wiring and explicit test injection. */
internal interface BackgroundSettingsPort {
    fun refresh(): AndroidBackgroundSettingsSnapshot

    suspend fun setWakeLockEnabled(enabled: Boolean): Boolean

    suspend fun setMessageNotificationsEnabled(enabled: Boolean): Boolean

    fun resolveAction(action: BackgroundSettingsAction): BackgroundSettingsActionResult
}

internal fun AndroidBackgroundSettingsHost.asBackgroundSettingsPort(): BackgroundSettingsPort =
    object : BackgroundSettingsPort {
        override fun refresh(): AndroidBackgroundSettingsSnapshot =
            this@asBackgroundSettingsPort.refresh()

        override suspend fun setWakeLockEnabled(enabled: Boolean): Boolean =
            this@asBackgroundSettingsPort.setWakeLockEnabled(enabled)

        override suspend fun setMessageNotificationsEnabled(enabled: Boolean): Boolean =
            this@asBackgroundSettingsPort.setMessageNotificationsEnabled(enabled)

        override fun resolveAction(action: BackgroundSettingsAction): BackgroundSettingsActionResult =
            this@asBackgroundSettingsPort.resolveAction(action)
    }

@Composable
internal fun rememberBackgroundSettingsPort(): BackgroundSettingsPort {
    val appContext = LocalContext.current.applicationContext
    val application = appContext as? ElymBotApplication
    return remember(application) {
        val host = requireNotNull(application) {
            "BackgroundSettingsPage requires ElymBotApplication.backgroundSettingsHost or an explicit BackgroundSettingsPort."
        }.backgroundSettingsHost
        host.asBackgroundSettingsPort()
    }
}

internal enum class BackgroundPermissionGuideStepState {
    PENDING,
    SATISFIED,
    SKIPPED,
}

internal fun AndroidBackgroundSettingsSnapshot.isBackgroundPermissionGuideSatisfied(): Boolean {
    val notificationReady = notificationPermission == BackgroundSystemStatus.ENABLED ||
        notificationPermission == BackgroundSystemStatus.NOT_REQUIRED
    val appNotificationsReady = appNotifications == BackgroundSystemStatus.ENABLED ||
        appNotifications == BackgroundSystemStatus.NOT_REQUIRED
    val batteryReady = batteryOptimization == BackgroundSystemStatus.BATTERY_EXEMPT ||
        batteryOptimization == BackgroundSystemStatus.NOT_REQUIRED
    return notificationReady && appNotificationsReady && batteryReady
}

internal fun resolveBackgroundPermissionGuideStepState(
    snapshot: AndroidBackgroundSettingsSnapshot,
    skipped: Boolean,
): BackgroundPermissionGuideStepState = when {
    snapshot.isBackgroundPermissionGuideSatisfied() -> BackgroundPermissionGuideStepState.SATISFIED
    skipped -> BackgroundPermissionGuideStepState.SKIPPED
    else -> BackgroundPermissionGuideStepState.PENDING
}

internal fun AndroidBackgroundSettingsSnapshot.needsBackgroundSettingsAttention(): Boolean =
    notificationPermission == BackgroundSystemStatus.DISABLED ||
        appNotifications == BackgroundSystemStatus.DISABLED ||
        batteryOptimization == BackgroundSystemStatus.BATTERY_OPTIMIZED ||
        appBackgroundRestriction == BackgroundSystemStatus.BACKGROUND_RESTRICTED ||
        (foregroundRuntimeRequirement == ForegroundRuntimeRequirement.REQUIRED &&
            foregroundService == ForegroundServiceObservation.STOPPED)

internal enum class BackgroundStatusTone {
    Positive,
    Warning,
    Neutral,
    Accent,
}

internal data class BackgroundStatusDisplay(
    @StringRes val labelRes: Int,
    val tone: BackgroundStatusTone,
)

internal data class BackgroundSettingsFeedback(
    val id: Long,
    @StringRes val messageRes: Int,
    val tone: BackgroundStatusTone,
)

@Stable
internal class BackgroundSettingsUiController(
    private val port: BackgroundSettingsPort,
    private val scope: CoroutineScope,
    private val launchPermission: (String) -> Unit,
    private val launchSettingsIntent: (Intent) -> Unit,
) {
    var snapshot by mutableStateOf(port.refresh())
        private set

    var savingWakeLock by mutableStateOf(false)
        private set

    var savingMessageNotifications by mutableStateOf(false)
        private set

    var feedback by mutableStateOf<BackgroundSettingsFeedback?>(null)
        private set

    var refreshTick by mutableIntStateOf(0)
        private set

    private var nextFeedbackId by mutableLongStateOf(1L)

    fun refresh(notifyUser: Boolean = false) {
        snapshot = port.refresh()
        if (notifyUser) {
            refreshTick += 1
            postFeedback(R.string.elym_bg_settings_refreshed, BackgroundStatusTone.Positive)
        }
    }

    fun invokeAction(action: BackgroundSettingsAction) {
        when (val result = port.resolveAction(action)) {
            BackgroundSettingsActionResult.NotNeeded -> {
                snapshot = port.refresh()
                postFeedback(R.string.elym_bg_action_not_needed, BackgroundStatusTone.Neutral)
            }
            is BackgroundSettingsActionResult.RequestRuntimePermission -> {
                val launched = try {
                    launchPermission(result.permission)
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                } catch (_: SecurityException) {
                    false
                } catch (_: IllegalStateException) {
                    false
                }
                if (!launched) {
                    postFeedback(R.string.elym_bg_action_launch_failed, BackgroundStatusTone.Warning)
                }
            }
            is BackgroundSettingsActionResult.OpenSystemSettings -> {
                val launched = try {
                    launchSettingsIntent(result.intent)
                    true
                } catch (_: ActivityNotFoundException) {
                    false
                } catch (_: SecurityException) {
                    false
                } catch (_: IllegalStateException) {
                    false
                }
                if (!launched) {
                    postFeedback(R.string.elym_bg_action_launch_failed, BackgroundStatusTone.Warning)
                }
            }
            is BackgroundSettingsActionResult.Unavailable -> {
                postFeedback(result.reason.toMessageRes(), BackgroundStatusTone.Warning)
            }
        }
    }

    fun setWakeLockEnabled(enabled: Boolean) {
        if (savingWakeLock || snapshot.wakeLockEnabled == null) return
        savingWakeLock = true
        scope.launch {
            try {
                val saved = try {
                    port.setWakeLockEnabled(enabled)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                snapshot = port.refresh()
                if (!saved) {
                    postFeedback(R.string.elym_bg_wakelock_save_failed, BackgroundStatusTone.Warning)
                }
            } finally {
                savingWakeLock = false
            }
        }
    }

    fun setMessageNotificationsEnabled(enabled: Boolean) {
        if (savingMessageNotifications || snapshot.messageNotificationsEnabled == null) return
        savingMessageNotifications = true
        scope.launch {
            try {
                val saved = try {
                    port.setMessageNotificationsEnabled(enabled)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                snapshot = port.refresh()
                if (!saved) {
                    postFeedback(R.string.elym_bg_message_notifications_save_failed, BackgroundStatusTone.Warning)
                }
            } finally {
                savingMessageNotifications = false
            }
        }
    }

    fun dismissFeedback() {
        feedback = null
    }

    private fun postFeedback(@StringRes messageRes: Int, tone: BackgroundStatusTone) {
        val id = nextFeedbackId
        nextFeedbackId = id + 1L
        feedback = BackgroundSettingsFeedback(id = id, messageRes = messageRes, tone = tone)
    }
}

@Composable
internal fun rememberBackgroundSettingsController(
    port: BackgroundSettingsPort,
    current: Boolean = true,
    onLaunchPermission: ((String) -> Unit)? = null,
    onLaunchSettingsIntent: ((Intent) -> Unit)? = null,
): BackgroundSettingsUiController {
    val scope = rememberCoroutineScope()
    val latestPermissionOverride by rememberUpdatedState(onLaunchPermission)
    val latestSettingsOverride by rememberUpdatedState(onLaunchSettingsIntent)
    val refreshRef = remember { mutableStateOf<(() -> Unit)?>(null) }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        refreshRef.value?.invoke()
    }
    val settingsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        refreshRef.value?.invoke()
    }
    val controller = remember(port, scope) {
        BackgroundSettingsUiController(
            port = port,
            scope = scope,
            launchPermission = { permission ->
                val override = latestPermissionOverride
                if (override != null) override(permission) else permissionLauncher.launch(permission)
            },
            launchSettingsIntent = { intent ->
                val override = latestSettingsOverride
                if (override != null) override(intent) else settingsLauncher.launch(intent)
            },
        )
    }
    SideEffect {
        refreshRef.value = { controller.refresh(notifyUser = false) }
    }

    var hasPaused by remember(port) { mutableStateOf(false) }
    LifecycleResumeEffect(port, current) {
        if (current && hasPaused) {
            hasPaused = false
            controller.refresh(notifyUser = false)
        }
        onPauseOrDispose {
            if (current) {
                hasPaused = true
            }
        }
    }

    val activeFeedbackId = controller.feedback?.id
    LaunchedEffect(activeFeedbackId) {
        if (activeFeedbackId != null) {
            delay(FeedbackDisplayMillis)
            if (controller.feedback?.id == activeFeedbackId) {
                controller.dismissFeedback()
            }
        }
    }
    return controller
}

@Composable
internal fun BackgroundSettingsPage(
    back: () -> Unit,
    current: Boolean = true,
    port: BackgroundSettingsPort = rememberBackgroundSettingsPort(),
    onLaunchPermission: ((String) -> Unit)? = null,
    onLaunchSettingsIntent: ((Intent) -> Unit)? = null,
) {
    val controller = rememberBackgroundSettingsController(
        port = port,
        current = current,
        onLaunchPermission = onLaunchPermission,
        onLaunchSettingsIntent = onLaunchSettingsIntent,
    )
    val snapshot = controller.snapshot
    val reduced = LocalReducedMotion.current
    val scroll = rememberScrollState()

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = 65.dp)
                    .padding(start = 5.dp, end = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
                Text(
                    text = stringResource(R.string.elym_bg_settings_title),
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                    color = Ink,
                    fontSize = 20.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                BackgroundRefreshAction(
                    refreshTick = controller.refreshTick,
                    enabled = current,
                    onClick = { if (current) controller.refresh(notifyUser = true) },
                )
            }
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(LocalPageBodyMotion.current)
                    .verticalScroll(scroll)
                    .padding(horizontal = 18.dp)
                    .padding(top = 8.dp, bottom = 24.dp),
            ) {
                Section(stringResource(R.string.elym_bg_section_runtime)) {
                    val serviceDisplay = foregroundServiceDisplay(
                        service = snapshot.foregroundService,
                        requirement = snapshot.foregroundRuntimeRequirement,
                    )
                    BackgroundObservationRow(
                        title = stringResource(R.string.elym_bg_foreground_service),
                        subtitle = stringResource(snapshot.foregroundRuntimeRequirement.toLabelRes()),
                        icon = R.drawable.elym_platform,
                        status = serviceDisplay,
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundPreferenceRow(
                        title = stringResource(R.string.elym_bg_wake_lock),
                        checked = snapshot.wakeLockEnabled,
                        subtitle = stringResource(snapshot.wakeLock.toLabelRes()),
                        enabled = current && !controller.savingWakeLock,
                        onCheckedChange = { checked ->
                            if (current) controller.setWakeLockEnabled(checked)
                        },
                    )
                }

                Section(stringResource(R.string.elym_bg_section_notifications)) {
                    BackgroundPreferenceRow(
                        title = stringResource(R.string.elym_bg_message_notifications),
                        checked = snapshot.messageNotificationsEnabled,
                        enabled = current && !controller.savingMessageNotifications,
                        onCheckedChange = { checked ->
                            if (current) controller.setMessageNotificationsEnabled(checked)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_notification_permission),
                        icon = R.drawable.elym_lock,
                        status = notificationPermissionDisplay(snapshot.notificationPermission),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_app_notifications),
                        icon = R.drawable.elym_settings,
                        status = appNotificationsDisplay(snapshot.appNotifications),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_message_channel),
                        icon = R.drawable.elym_chat,
                        status = channelStatusDisplay(snapshot.messageNotificationChannel),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_MESSAGE_NOTIFICATION_CHANNEL)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_foreground_channel),
                        icon = R.drawable.elym_platform,
                        status = channelStatusDisplay(snapshot.foregroundServiceChannel),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_FOREGROUND_SERVICE_CHANNEL)
                        },
                    )
                }

                Section(stringResource(R.string.elym_bg_section_system)) {
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_battery_optimization),
                        icon = R.drawable.elym_clock,
                        status = batteryOptimizationDisplay(snapshot.batteryOptimization),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_BATTERY_OPTIMIZATION_LIST)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_background_restriction),
                        icon = R.drawable.elym_lock,
                        status = backgroundRestrictionDisplay(snapshot.appBackgroundRestriction),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_APP_DETAILS)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_vendor_autostart),
                        icon = R.drawable.elym_settings,
                        status = vendorOrProcessStatusDisplay(snapshot.vendorAutoStart),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_VENDOR_AUTO_START)
                        },
                    )
                    HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                    BackgroundActionRow(
                        title = stringResource(R.string.elym_bg_guest_process_limit),
                        icon = R.drawable.elym_sliders,
                        status = vendorOrProcessStatusDisplay(snapshot.guestProcessLimit),
                        enabled = current,
                        onClick = {
                            if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_GUEST_PROCESS_LIMITS)
                        },
                    )
                }
            }
            AnimatedVisibility(
                visible = controller.feedback != null,
                modifier = Modifier.fillMaxWidth(),
                enter = if (reduced) EnterTransition.None else {
                    fadeIn(tween(180, easing = ElymBotMotion.EaseEffects)) +
                        slideInVertically(tween(240, easing = ElymBotMotion.SmoothDecelEasing)) { it / 2 }
                },
                exit = if (reduced) ExitTransition.None else {
                    fadeOut(tween(160, easing = ElymBotMotion.SmoothExitEasing)) +
                        slideOutVertically(tween(200, easing = ElymBotMotion.SmoothExitEasing)) { it / 2 }
                },
                label = "Background settings feedback",
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    controller.feedback?.let { active ->
                        BackgroundFeedbackBanner(
                            feedback = active,
                            onDismiss = controller::dismissFeedback,
                        )
                    }
                }
            }
        }
    }
}

/**
 * Reusable, explicitly skippable permission step for first-time setup (`AppSetupPage` integration).
 * Only dispatches runtime permission / system settings intents when the user taps an item,
 * refreshes when returning from system settings, and never blocks skipping.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackgroundPermissionsSetupStep(
    skipped: Boolean,
    onSkip: () -> Unit,
    modifier: Modifier = Modifier,
    current: Boolean = true,
    port: BackgroundSettingsPort = rememberBackgroundSettingsPort(),
    onSnapshotChanged: ((AndroidBackgroundSettingsSnapshot) -> Unit)? = null,
    onOpenFullSettings: (() -> Unit)? = null,
    onLaunchPermission: ((String) -> Unit)? = null,
    onLaunchSettingsIntent: ((Intent) -> Unit)? = null,
) {
    val controller = rememberBackgroundSettingsController(
        port = port,
        current = current,
        onLaunchPermission = onLaunchPermission,
        onLaunchSettingsIntent = onLaunchSettingsIntent,
    )
    val snapshot = controller.snapshot
    val latestSnapshotChanged by rememberUpdatedState(onSnapshotChanged)
    LaunchedEffect(snapshot) {
        latestSnapshotChanged?.invoke(snapshot)
    }

    val stepState = resolveBackgroundPermissionGuideStepState(snapshot = snapshot, skipped = skipped)
    val stepBadge = when (stepState) {
        BackgroundPermissionGuideStepState.SATISFIED ->
            BackgroundStatusDisplay(R.string.elym_bg_setup_completed, BackgroundStatusTone.Positive)
        BackgroundPermissionGuideStepState.SKIPPED ->
            BackgroundStatusDisplay(R.string.elym_bg_setup_skipped, BackgroundStatusTone.Neutral)
        BackgroundPermissionGuideStepState.PENDING ->
            BackgroundStatusDisplay(R.string.elym_bg_setup_skippable, BackgroundStatusTone.Accent)
    }
    val showAppNotificationsRow = snapshot.appNotifications == BackgroundSystemStatus.DISABLED ||
        snapshot.appNotifications == BackgroundSystemStatus.UNKNOWN

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.elym_bg_setup_step_title),
                modifier = Modifier
                    .weight(1f)
                    .semantics { heading() },
                color = Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            BackgroundStatusBadge(stepBadge)
        }

        Group {
            BackgroundActionRow(
                title = stringResource(R.string.elym_bg_notification_permission),
                icon = R.drawable.elym_lock,
                status = notificationPermissionDisplay(snapshot.notificationPermission),
                enabled = current,
                onClick = {
                    if (current) controller.invokeAction(BackgroundSettingsAction.REQUEST_NOTIFICATION_PERMISSION)
                },
            )
            if (showAppNotificationsRow) {
                HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
                BackgroundActionRow(
                    title = stringResource(R.string.elym_bg_app_notifications),
                    icon = R.drawable.elym_settings,
                    status = appNotificationsDisplay(snapshot.appNotifications),
                    enabled = current,
                    onClick = {
                        if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_APP_NOTIFICATIONS)
                    },
                )
            }
            HorizontalDivider(Modifier.padding(start = 57.dp, end = 12.dp), color = Line)
            BackgroundActionRow(
                title = stringResource(R.string.elym_bg_battery_optimization),
                icon = R.drawable.elym_clock,
                status = batteryOptimizationDisplay(snapshot.batteryOptimization),
                enabled = current,
                onClick = {
                    if (current) controller.invokeAction(BackgroundSettingsAction.OPEN_BATTERY_OPTIMIZATION_LIST)
                },
            )
        }

        if (stepState == BackgroundPermissionGuideStepState.PENDING || onOpenFullSettings != null) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (stepState == BackgroundPermissionGuideStepState.PENDING) {
                    Action(
                        label = stringResource(R.string.elym_bg_setup_skip_action),
                        onClick = { if (current) onSkip() },
                        enabled = current,
                    )
                }
                if (onOpenFullSettings != null) {
                    Action(
                        label = stringResource(R.string.elym_bg_setup_open_full),
                        onClick = { if (current) onOpenFullSettings() },
                        enabled = current,
                    )
                }
            }
        }

        controller.feedback?.let { active ->
            BackgroundFeedbackBanner(
                feedback = active,
                onDismiss = controller::dismissFeedback,
            )
        }
    }
}

@Composable
private fun BackgroundRefreshAction(
    refreshTick: Int,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val rotation = remember { Animatable(0f) }
    var spinning by remember { mutableStateOf(false) }
    LaunchedEffect(refreshTick, reduced) {
        if (refreshTick == 0 || reduced) return@LaunchedEffect
        spinning = true
        try {
            rotation.snapTo(0f)
            rotation.animateTo(
                targetValue = 360f,
                animationSpec = tween(durationMillis = 480, easing = ElymBotMotion.SmoothDecelEasing),
            )
            rotation.snapTo(0f)
        } finally {
            spinning = false
        }
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.88f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Background refresh press",
    )
    val label = stringResource(R.string.elym_bg_settings_refresh)
    Box(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            id = R.drawable.elym_refresh,
            modifier = Modifier.graphicsLayer { rotationZ = rotation.value },
            color = when {
                spinning -> Accent
                !enabled -> Muted.copy(alpha = 0.5f)
                else -> Ink
            },
        )
    }
}

@Composable
private fun BackgroundObservationRow(
    title: String,
    subtitle: String,
    @DrawableRes icon: Int,
    status: BackgroundStatusDisplay,
) {
    val badgeText = stringResource(status.labelRes)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 63.dp)
            .semantics(mergeDescendants = true) { stateDescription = badgeText }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackgroundRowIcon(icon = icon, tone = status.tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = subtitle,
                fontSize = 12.sp,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        BackgroundStatusBadge(status)
    }
}

@Composable
private fun BackgroundPreferenceRow(
    title: String,
    checked: Boolean?,
    subtitle: String? = null,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    if (checked == null) {
        BackgroundUnknownPreferenceRow(title)
    } else {
        BackgroundSwitchRow(
            title = title,
            checked = checked,
            subtitle = subtitle,
            enabled = enabled,
            onCheckedChange = onCheckedChange,
        )
    }
}

@Composable
private fun BackgroundUnknownPreferenceRow(title: String) {
    val status = stringResource(R.string.elym_bg_preference_unknown)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .semantics(mergeDescendants = true) { stateDescription = status }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = status,
                fontSize = 12.sp,
                color = Muted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun BackgroundSwitchRow(
    title: String,
    checked: Boolean,
    subtitle: String?,
    enabled: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 58.dp)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = title,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                color = Ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    fontSize = 12.sp,
                    color = Muted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        RightAlignedSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            contentDescription = title,
            enabled = enabled,
        )
    }
}

@Composable
private fun BackgroundActionRow(
    title: String,
    @DrawableRes icon: Int,
    status: BackgroundStatusDisplay,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.988f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Background row press",
    )
    val badgeText = stringResource(status.labelRes)
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 63.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics(mergeDescendants = true) { stateDescription = badgeText }
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        BackgroundRowIcon(icon = icon, tone = status.tone)
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            color = Ink,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        BackgroundStatusBadge(status)
        Icon(painterResource(R.drawable.elym_chevron), null, Modifier.size(15.dp), tint = Muted)
    }
}

@Composable
private fun BackgroundRowIcon(
    @DrawableRes icon: Int,
    tone: BackgroundStatusTone,
) {
    val background = when (tone) {
        BackgroundStatusTone.Positive -> ElymColors.successBackground
        BackgroundStatusTone.Warning -> ElymColors.warningBackground
        BackgroundStatusTone.Neutral -> Soft
        BackgroundStatusTone.Accent -> Soft
    }
    val tint = when (tone) {
        BackgroundStatusTone.Positive -> ElymColors.success
        BackgroundStatusTone.Warning -> ElymColors.warning
        BackgroundStatusTone.Neutral -> Muted
        BackgroundStatusTone.Accent -> Accent
    }
    Box(
        Modifier
            .size(34.dp)
            .clip(RoundedCornerShape(11.dp))
            .background(background),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), null, Modifier.size(18.dp), tint = tint)
    }
}

@Composable
private fun BackgroundStatusBadge(status: BackgroundStatusDisplay) {
    val foreground: Color
    val background: Color
    when (status.tone) {
        BackgroundStatusTone.Positive -> {
            foreground = ElymColors.success
            background = ElymColors.successBackground
        }
        BackgroundStatusTone.Warning -> {
            foreground = ElymColors.warning
            background = ElymColors.warningBackground
        }
        BackgroundStatusTone.Neutral -> {
            foreground = Muted
            background = Soft
        }
        BackgroundStatusTone.Accent -> {
            foreground = Accent
            background = Soft
        }
    }
    Text(
        text = stringResource(status.labelRes),
        color = foreground,
        style = TextStyle(
            fontSize = 11.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.Bold,
            platformStyle = PlatformTextStyle(includeFontPadding = false),
            lineHeightStyle = LineHeightStyle(
                alignment = LineHeightStyle.Alignment.Center,
                trim = LineHeightStyle.Trim.Both,
            ),
        ),
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun BackgroundFeedbackBanner(
    feedback: BackgroundSettingsFeedback,
    onDismiss: () -> Unit,
) {
    val tint = when (feedback.tone) {
        BackgroundStatusTone.Positive -> ElymColors.success
        BackgroundStatusTone.Warning -> ElymColors.warning
        BackgroundStatusTone.Neutral -> Muted
        BackgroundStatusTone.Accent -> Accent
    }
    val icon = when (feedback.tone) {
        BackgroundStatusTone.Positive -> R.drawable.elym_check
        BackgroundStatusTone.Warning,
        BackgroundStatusTone.Neutral,
        BackgroundStatusTone.Accent,
        -> R.drawable.elym_info
    }
    val shape = RoundedCornerShape(18.dp)
    Surface(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .clip(shape)
            .clickable(role = Role.Button, onClick = onDismiss)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = shape,
        color = SurfaceColor,
        border = BorderStroke(1.dp, tint.copy(alpha = 0.30f)),
        shadowElevation = 4.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = tint)
            Text(
                text = stringResource(feedback.messageRes),
                color = Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
            )
        }
    }
}

internal fun foregroundServiceDisplay(
    service: ForegroundServiceObservation,
    requirement: ForegroundRuntimeRequirement,
): BackgroundStatusDisplay = when (service) {
    ForegroundServiceObservation.RUNNING ->
        BackgroundStatusDisplay(R.string.elym_bg_service_running, BackgroundStatusTone.Positive)
    ForegroundServiceObservation.STARTING ->
        BackgroundStatusDisplay(R.string.elym_bg_service_starting, BackgroundStatusTone.Accent)
    ForegroundServiceObservation.STOPPING ->
        BackgroundStatusDisplay(R.string.elym_bg_service_stopping, BackgroundStatusTone.Neutral)
    ForegroundServiceObservation.STOPPED ->
        BackgroundStatusDisplay(
            labelRes = R.string.elym_bg_service_stopped,
            tone = if (requirement == ForegroundRuntimeRequirement.REQUIRED) {
                BackgroundStatusTone.Warning
            } else {
                BackgroundStatusTone.Neutral
            },
        )
    ForegroundServiceObservation.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_service_unknown, BackgroundStatusTone.Warning)
}

@StringRes
internal fun ForegroundRuntimeRequirement.toLabelRes(): Int = when (this) {
    ForegroundRuntimeRequirement.REQUIRED -> R.string.elym_bg_requirement_required
    ForegroundRuntimeRequirement.NOT_REQUIRED -> R.string.elym_bg_requirement_not_required
    ForegroundRuntimeRequirement.UNKNOWN -> R.string.elym_bg_requirement_unknown
}

@StringRes
internal fun ForegroundWakeLockObservation.toLabelRes(): Int = when (this) {
    ForegroundWakeLockObservation.HELD -> R.string.elym_bg_wakelock_held
    ForegroundWakeLockObservation.NOT_HELD -> R.string.elym_bg_wakelock_not_held
    ForegroundWakeLockObservation.UNKNOWN -> R.string.elym_bg_wakelock_unknown
}

internal fun notificationPermissionDisplay(status: BackgroundSystemStatus): BackgroundStatusDisplay = when (status) {
    BackgroundSystemStatus.ENABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_granted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.DISABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_granted, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_REQUIRED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_required, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unknown, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.UNAVAILABLE ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unavailable, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.NOT_CREATED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_created, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.BATTERY_EXEMPT ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_exempt, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BATTERY_OPTIMIZED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_optimized, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.BACKGROUND_UNRESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_unrestricted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BACKGROUND_RESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_restricted, BackgroundStatusTone.Warning)
}

internal fun appNotificationsDisplay(status: BackgroundSystemStatus): BackgroundStatusDisplay = when (status) {
    BackgroundSystemStatus.ENABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_enabled, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.DISABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_disabled, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_REQUIRED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_required, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unknown, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.UNAVAILABLE ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unavailable, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.NOT_CREATED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_created, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.BATTERY_EXEMPT ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_exempt, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BATTERY_OPTIMIZED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_optimized, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.BACKGROUND_UNRESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_unrestricted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BACKGROUND_RESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_restricted, BackgroundStatusTone.Warning)
}

internal fun channelStatusDisplay(status: BackgroundSystemStatus): BackgroundStatusDisplay = when (status) {
    BackgroundSystemStatus.ENABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_enabled, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.DISABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_disabled, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_CREATED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_created, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.NOT_REQUIRED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_required, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unknown, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.UNAVAILABLE ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unavailable, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.BATTERY_EXEMPT ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_exempt, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BATTERY_OPTIMIZED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_optimized, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.BACKGROUND_UNRESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_unrestricted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BACKGROUND_RESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_restricted, BackgroundStatusTone.Warning)
}

internal fun batteryOptimizationDisplay(status: BackgroundSystemStatus): BackgroundStatusDisplay = when (status) {
    BackgroundSystemStatus.BATTERY_EXEMPT ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_exempt, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BATTERY_OPTIMIZED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_optimized, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_REQUIRED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_required, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unknown, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.UNAVAILABLE ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unavailable, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.ENABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_enabled, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.DISABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_disabled, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_CREATED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_created, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.BACKGROUND_UNRESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_unrestricted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BACKGROUND_RESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_restricted, BackgroundStatusTone.Warning)
}

internal fun backgroundRestrictionDisplay(status: BackgroundSystemStatus): BackgroundStatusDisplay = when (status) {
    BackgroundSystemStatus.BACKGROUND_UNRESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_unrestricted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BACKGROUND_RESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_restricted, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_REQUIRED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_required, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unknown, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.UNAVAILABLE ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unavailable, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.ENABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_enabled, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.DISABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_disabled, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_CREATED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_created, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.BATTERY_EXEMPT ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_exempt, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BATTERY_OPTIMIZED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_optimized, BackgroundStatusTone.Warning)
}

internal fun vendorOrProcessStatusDisplay(status: BackgroundSystemStatus): BackgroundStatusDisplay = when (status) {
    BackgroundSystemStatus.UNAVAILABLE ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unavailable, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.UNKNOWN ->
        BackgroundStatusDisplay(R.string.elym_bg_status_unknown, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.ENABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_enabled, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.DISABLED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_disabled, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.NOT_REQUIRED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_required, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.NOT_CREATED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_not_created, BackgroundStatusTone.Neutral)
    BackgroundSystemStatus.BATTERY_EXEMPT ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_exempt, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BATTERY_OPTIMIZED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_battery_optimized, BackgroundStatusTone.Warning)
    BackgroundSystemStatus.BACKGROUND_UNRESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_unrestricted, BackgroundStatusTone.Positive)
    BackgroundSystemStatus.BACKGROUND_RESTRICTED ->
        BackgroundStatusDisplay(R.string.elym_bg_status_bg_restricted, BackgroundStatusTone.Warning)
}

@StringRes
internal fun BackgroundSettingsUnavailableReason.toMessageRes(): Int = when (this) {
    BackgroundSettingsUnavailableReason.API_NOT_SUPPORTED -> R.string.elym_bg_unavailable_api
    BackgroundSettingsUnavailableReason.CHANNEL_STATE_UNKNOWN -> R.string.elym_bg_unavailable_channel_unknown
    BackgroundSettingsUnavailableReason.NO_PUBLIC_SYSTEM_ACTION -> R.string.elym_bg_unavailable_no_public_action
    BackgroundSettingsUnavailableReason.NO_RESOLVABLE_ACTIVITY -> R.string.elym_bg_unavailable_no_activity
    BackgroundSettingsUnavailableReason.PERMISSION_STATE_UNKNOWN -> R.string.elym_bg_unavailable_permission_unknown
}

private const val FeedbackDisplayMillis = 3_200L
