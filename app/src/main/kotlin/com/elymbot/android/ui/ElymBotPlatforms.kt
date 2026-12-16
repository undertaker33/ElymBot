@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.elymbot.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import com.elymbot.core.contract.PlatformLoginChallenge
import com.elymbot.core.contract.PlatformRuntimeFailureReason
import com.elymbot.core.contract.PlatformRuntimePhase
import com.elymbot.core.contract.PlatformRuntimeState
import com.elymbot.core.contract.PlatformStartupStage
import com.elymbot.core.contract.QqAccountRecord
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqPlatformCommandSettings
import com.elymbot.core.contract.QqPlatformSettingsRejection
import com.elymbot.core.contract.QqPlatformSettingsSnapshot
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val QqPluginId = "qq"

@Composable
internal fun PlatformPage(
    state: PlatformConnectionsState?,
    current: Boolean,
    footerClearance: Dp,
    onQq: () -> Unit,
    onPlugins: (() -> Unit)?,
    model: ElymBotViewModel? = null,
    sessionId: String? = null,
    selectedLaunchIds: Set<String> = emptySet(),
    onActivatePersona: (() -> Unit)? = null,
) {
    val browse = rememberScrollState()
    val installedConnections = remember(state) {
        state?.takeIf { it.authorized }?.connections
            ?.filter { it.availability != PlatformAvailability.NotInstalled }
            .orEmpty()
    }
    val hasStartupProgress = installedConnections.any { connection ->
        connection.availability == PlatformAvailability.Active && connection.runtime?.isShowingStartupProgress() == true
    }
    KeepScreenOnForStartup(current = current, startupActive = hasStartupProgress)
    var pickerOpen by remember { mutableStateOf(false) }
    var batchBusy by remember { mutableStateOf(false) }
    var batchAction by remember { mutableStateOf<PlatformBatchAction?>(null) }
    var batchResult by remember { mutableStateOf<PlatformBatchActionResult?>(null) }
    var selectionFailure by remember { mutableStateOf<PlatformUiFailure?>(null) }
    val selectionWrites = remember(model) { Mutex() }
    LaunchedEffect(current) {
        if (!current) pickerOpen = false
    }

    val showSplitFab = model != null && sessionId != null &&
        state?.authorized == true && state.restorationComplete && installedConnections.isNotEmpty()
    val extraBottomClearance = if (showSplitFab) 76.dp else 0.dp

    Box(Modifier.fillMaxSize()) {
        PrimaryPage(
            R.string.elym_platform, current, footerClearance + extraBottomClearance,
            canScrollBackward = { browse.canScrollBackward }, isScrollInProgress = { browse.isScrollInProgress },
        ) { query, clearance ->
            Column(
                Modifier.fillMaxWidth().verticalScroll(browse).padding(clearance).padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    state != null && state.authorized && !state.restorationComplete ->
                        LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel(stringResource(R.string.elym_platform_loading)))
                    sessionId == null && onActivatePersona != null ->
                        EmptyMessage(platformDisplayName(QqPluginId), R.drawable.elym_platform) {
                            if (query == null) Action(stringResource(R.string.elym_guide_activate_persona), onActivatePersona)
                        }
                    installedConnections.isEmpty() -> EmptyMessage(stringResource(R.string.elym_no_platforms), R.drawable.elym_platform) {
                        if (query == null && onPlugins != null) Action(stringResource(R.string.elym_platform_find_plugins), onPlugins)
                    }
                    else -> {
                        val visible = installedConnections.filter { conn ->
                            val label = platformDisplayName(conn.pluginId)
                            query.matchesPageSearch(label, conn.runtime?.accountId.orEmpty())
                        }
                        if (visible.isEmpty()) {
                            EmptyMessage(stringResource(R.string.elym_no_search_results), R.drawable.elym_search)
                        } else Group {
                            visible.forEachIndexed { index, conn ->
                                if (index > 0) HorizontalDivider(color = Line)
                                val runtime = conn.runtime
                                val startingRuntime = runtime?.takeIf {
                                    conn.availability == PlatformAvailability.Active && it.isShowingStartupProgress()
                                }
                                val percent = startingRuntime?.progressPercent?.coerceIn(0, 100)
                                ListRow(
                                    title = platformDisplayName(conn.pluginId),
                                    icon = R.drawable.elym_platform,
                                    onClick = { if (conn.pluginId == QqPluginId) onQq() },
                                    subtitle = if (startingRuntime != null) {
                                        stringResource(startingRuntime.startupLabelRes())
                                    } else {
                                        runtime?.accountId
                                    },
                                    badge = if (startingRuntime != null && percent != null) {
                                        stringResource(R.string.elym_progress_approx_percent, percent)
                                    } else {
                                        stringResource(conn.statusLabel)
                                    },
                                    selected = conn.availability == PlatformAvailability.Active &&
                                        runtime?.phase == PlatformRuntimePhase.CONNECTED,
                                )
                                if (startingRuntime != null) {
                                    PlatformCompactStartupBar(
                                        progressPercent = percent,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(start = 57.dp, end = 14.dp, bottom = 12.dp),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }

        if (showSplitFab) {
            val activeModel = checkNotNull(model)
            val activeSession = checkNotNull(sessionId)
            val selectedInstalled = installedConnections.filter { it.pluginId in selectedLaunchIds }
            val allSelectedRunning = selectedInstalled.isNotEmpty() && selectedInstalled.all { it.isRunningOrActive }
            val nextBatchAction = if (allSelectedRunning) PlatformBatchAction.Stop else PlatformBatchAction.Start

            Column(
                modifier = Modifier
                    .align(Alignment.BottomEnd)
                    .padding(end = 18.dp, bottom = footerClearance + 14.dp),
                horizontalAlignment = Alignment.End,
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (batchResult != null || selectionFailure != null) {
                    PlatformBatchFeedbackBanner(
                        result = batchResult,
                        selectionFailure = selectionFailure,
                        onDismiss = {
                            batchResult = null
                            selectionFailure = null
                        },
                    )
                }

                PlatformSplitLaunchFab(
                    installedConnections = installedConnections,
                    selectedLaunchIds = selectedLaunchIds,
                    nextAction = nextBatchAction,
                    busy = batchBusy,
                    runningAction = batchAction,
                    pickerOpen = current && pickerOpen,
                    onTogglePicker = { pickerOpen = !pickerOpen },
                    onDismissPicker = { pickerOpen = false },
                    onPrimaryClick = {
                        if (batchBusy) return@PlatformSplitLaunchFab
                        pickerOpen = false
                        selectionFailure = null
                        batchBusy = true
                        batchAction = nextBatchAction
                        activeModel.perform {
                            try {
                                val outcome = if (nextBatchAction == PlatformBatchAction.Stop) {
                                    activeModel.service.stopSelectedPlatforms(activeSession)
                                } else {
                                    activeModel.service.startSelectedPlatforms(activeSession)
                                }
                                batchResult = outcome
                                if (outcome.outcomes.any {
                                        it is PlatformBatchActionOutcome.Skipped &&
                                            it.reason == PlatformBatchSkipReason.NoSelection
                                    }
                                ) {
                                    pickerOpen = true
                                }
                            } finally {
                                batchBusy = false
                                batchAction = null
                            }
                        }
                    },
                    onTogglePlatform = { pluginId ->
                        if (batchBusy) return@PlatformSplitLaunchFab
                        selectionFailure = null
                        activeModel.perform {
                            selectionWrites.withLock {
                                val selected = activeModel.service.selectedLaunchPlatformIds.first()
                                val updated = if (pluginId in selected) selected - pluginId else selected + pluginId
                                val res = activeModel.service.setSelectedLaunchPlatformIds(activeSession, updated)
                                selectionFailure = (res as? PlatformUiActionResult.Rejected)?.reason
                            }
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun PlatformSplitLaunchFab(
    installedConnections: List<PlatformConnectionState>,
    selectedLaunchIds: Set<String>,
    nextAction: PlatformBatchAction,
    busy: Boolean,
    runningAction: PlatformBatchAction?,
    pickerOpen: Boolean,
    onTogglePicker: () -> Unit,
    onDismissPicker: () -> Unit,
    onPrimaryClick: () -> Unit,
    onTogglePlatform: (String) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val menuOffsetY = remember(density) { with(density) { (-62).dp.roundToPx() } }
    val selectedCount = installedConnections.count { it.pluginId in selectedLaunchIds }
    val mainInteraction = remember { MutableInteractionSource() }
    val mainPressed by mainInteraction.collectIsPressedAsState()
    val toggleInteraction = remember { MutableInteractionSource() }
    val togglePressed by toggleInteraction.collectIsPressedAsState()

    val chevronRotation by animateFloatAsState(
        targetValue = if (pickerOpen) 180f else 0f,
        animationSpec = if (reduced) snap() else tween(ElymBotMotion.ChevronFlipMillis, easing = ElymBotMotion.ChevronSpringEasing),
        label = "Split FAB chevron rotation",
    )
    val mainScaleX by animateFloatAsState(
        targetValue = if (mainPressed && !busy && !reduced) 0.94f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Split FAB main scaleX",
    )
    val mainScaleY by animateFloatAsState(
        targetValue = if (mainPressed && !busy && !reduced) 0.96f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Split FAB main scaleY",
    )
    val mainOuterCorner by animateDpAsState(
        targetValue = if (mainPressed && !busy && !reduced) 16.dp else 26.dp,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Split FAB main corner",
    )
    val toggleScale by animateFloatAsState(
        targetValue = when {
            reduced -> 1f
            togglePressed -> 0.92f
            pickerOpen -> 0.96f
            else -> 1f
        },
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Split FAB toggle scale",
    )
    val trailingInnerCorner by animateDpAsState(
        targetValue = when {
            pickerOpen -> 26.dp
            togglePressed && !reduced -> 14.dp
            else -> 8.dp
        },
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Split FAB trailing corner",
    )
    val primaryLabel = when {
        busy && runningAction == PlatformBatchAction.Stop -> stringResource(R.string.elym_platform_stopping)
        busy -> stringResource(R.string.elym_platform_starting)
        nextAction == PlatformBatchAction.Stop -> if (selectedCount > 1) {
            stringResource(R.string.elym_platform_quick_stop_count, selectedCount)
        } else {
            stringResource(R.string.elym_platform_quick_stop)
        }
        else -> if (selectedCount > 1) {
            stringResource(R.string.elym_platform_quick_start_count, selectedCount)
        } else {
            stringResource(R.string.elym_platform_quick_start)
        }
    }
    val isIdleEmpty = selectedCount == 0 && !busy
    val isRunningTone = nextAction == PlatformBatchAction.Stop && !busy
    val primaryBg by animateColorAsState(
        targetValue = when {
            isIdleEmpty -> SurfaceColor
            isRunningTone -> Soft
            else -> Accent
        },
        animationSpec = if (reduced) snap() else tween(300),
        label = "Split FAB bg",
    )
    val primaryFg by animateColorAsState(
        targetValue = when {
            isIdleEmpty -> Muted
            isRunningTone -> Accent
            else -> AccentInk
        },
        animationSpec = if (reduced) snap() else tween(260),
        label = "Split FAB fg",
    )
    val fabBorder = if (isIdleEmpty || isRunningTone) BorderStroke(1.dp, Line) else null
    val primaryIcon = if (nextAction == PlatformBatchAction.Stop) R.drawable.elym_stop else R.drawable.elym_play

    Box {
        Row(
            horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Surface(
                modifier = Modifier.graphicsLayer { scaleX = mainScaleX; scaleY = mainScaleY },
                shape = RoundedCornerShape(
                    topStart = mainOuterCorner,
                    bottomStart = mainOuterCorner,
                    topEnd = 8.dp,
                    bottomEnd = 8.dp,
                ),
                color = primaryBg,
                border = fabBorder,
                shadowElevation = 6.dp,
            ) {
                Row(
                    Modifier
                        .height(52.dp)
                        .clickable(
                            interactionSource = mainInteraction,
                            indication = null,
                            enabled = !busy,
                            role = Role.Button,
                            onClick = onPrimaryClick,
                        )
                        .padding(start = 19.dp, end = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Glyph(primaryIcon, Modifier.size(18.dp), primaryFg)
                    Text(primaryLabel, color = primaryFg, fontSize = 14.sp, fontWeight = FontWeight.Bold, maxLines = 1)
                }
            }
            Surface(
                modifier = Modifier.graphicsLayer { scaleX = toggleScale; scaleY = toggleScale },
                shape = RoundedCornerShape(
                    topStart = trailingInnerCorner,
                    bottomStart = trailingInnerCorner,
                    topEnd = 26.dp,
                    bottomEnd = 26.dp,
                ),
                color = primaryBg,
                border = fabBorder,
                shadowElevation = 6.dp,
            ) {
                Box(
                    Modifier
                        .size(width = 48.dp, height = 52.dp)
                        .clickable(
                            interactionSource = toggleInteraction,
                            indication = null,
                            role = Role.Button,
                            onClick = onTogglePicker,
                        )
                        .semanticsLabel(stringResource(R.string.elym_platform_pick_desc)),
                    contentAlignment = Alignment.Center,
                ) {
                    Glyph(
                        R.drawable.elym_chevron_down,
                        Modifier.size(18.dp).graphicsLayer { rotationZ = chevronRotation },
                        primaryFg,
                    )
                }
            }
        }

        FlClashAnchoredMenu(
            expanded = pickerOpen,
            onDismissRequest = onDismissPicker,
            alignment = Alignment.BottomEnd,
            offset = IntOffset(0, menuOffsetY),
            upward = true,
            minWidth = 196.dp,
            maxWidth = 260.dp,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(stringResource(R.string.elym_platform_pick_title), color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                Text(
                    stringResource(R.string.elym_platform_pick_count, selectedCount, installedConnections.size),
                    color = Muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            HorizontalDivider(color = Line.copy(alpha = 0.7f))
            installedConnections.forEach { conn ->
                val checked = conn.pluginId in selectedLaunchIds
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable(role = Role.Checkbox, onClick = { onTogglePlatform(conn.pluginId) })
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Checkbox(checked = checked, onCheckedChange = null)
                    Column(Modifier.weight(1f)) {
                        Text(
                            platformDisplayName(conn.pluginId),
                            color = Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            stringResource(conn.statusLabel),
                            color = Muted,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlatformBatchFeedbackBanner(
    result: PlatformBatchActionResult?,
    selectionFailure: PlatformUiFailure?,
    onDismiss: () -> Unit,
) {
    val lines = buildList {
        if (selectionFailure != null) {
            add(stringResource(selectionFailure.label) to true)
        }
        result?.outcomes?.forEach { outcome ->
            when (outcome) {
                is PlatformBatchActionOutcome.Succeeded -> {
                    val name = platformDisplayName(outcome.pluginId)
                    val res = if (result.action == PlatformBatchAction.Stop) {
                        R.string.elym_platform_batch_stopped
                    } else {
                        R.string.elym_platform_batch_started
                    }
                    add(stringResource(res, name) to false)
                }
                is PlatformBatchActionOutcome.Failed -> {
                    val reason = stringResource(outcome.reason.label)
                    val text = if (outcome.pluginId != null) {
                        stringResource(R.string.elym_platform_batch_failed, platformDisplayName(outcome.pluginId), reason)
                    } else {
                        reason
                    }
                    add(text to true)
                }
                is PlatformBatchActionOutcome.Skipped -> {
                    val text = when (outcome.reason) {
                        PlatformBatchSkipReason.NoSelection -> stringResource(R.string.elym_platform_skip_no_selection)
                        PlatformBatchSkipReason.NotSelected -> stringResource(
                            R.string.elym_platform_skip_not_selected,
                            outcome.pluginId?.let { platformDisplayName(it) }.orEmpty(),
                        )
                        PlatformBatchSkipReason.PlatformUnavailable -> stringResource(
                            R.string.elym_platform_skip_unavailable,
                            outcome.pluginId?.let { platformDisplayName(it) }.orEmpty(),
                        )
                    }
                    add(text to true)
                }
            }
        }
    }
    if (lines.isEmpty()) return
    Surface(
        modifier = Modifier
            .widthIn(max = 310.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(18.dp),
        color = SurfaceColor,
        border = BorderStroke(1.dp, Line),
        shadowElevation = 4.dp,
    ) {
        Row(
            Modifier.padding(start = 14.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                lines.forEach { (text, isIssue) ->
                    Text(
                        text = text,
                        color = if (isIssue) Danger else Ink,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                    )
                }
            }
            RoundAction(R.drawable.elym_close, stringResource(R.string.elym_close), onDismiss)
        }
    }
}

@Composable
private fun platformDisplayName(pluginId: String): String = when (pluginId) {
    QqPluginId -> stringResource(R.string.elym_plugin_qq)
    else -> pluginId
}

private val PlatformConnectionState.isRunningOrActive: Boolean
    get() = availability == PlatformAvailability.Active && runtime?.phase in setOf(
        PlatformRuntimePhase.PREPARING,
        PlatformRuntimePhase.STARTING,
        PlatformRuntimePhase.WAITING_FOR_LOGIN,
        PlatformRuntimePhase.CONNECTING,
        PlatformRuntimePhase.CONNECTED,
    )

private fun QqPlatformSettingsUiState.matchesAccount(runtime: PlatformRuntimeState?): Boolean {
    val directory = accountManagement?.snapshot ?: return true
    return runtime?.phase == PlatformRuntimePhase.CONNECTED && !runtime.accountId.isNullOrBlank() &&
        runtime.accountId == directory.activeAccountId
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QqPlatformPage(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    onPlugins: (() -> Unit)?,
    onEditRules: (() -> Unit)? = null,
    policyState: QqPlatformSettingsUiState? = null,
) {
    var working by remember(sessionId) { mutableStateOf(false) }
    var failure by remember(sessionId) { mutableStateOf<PlatformUiFailure?>(null) }
    var helpTopic by remember(sessionId) { mutableStateOf<QqHelpTopic?>(null) }
    val runtime = connection?.runtime
    val phase = runtime?.phase
    val active = connection != null && connection.availability == PlatformAvailability.Active && connection.enabled
    KeepScreenOnForStartup(
        current = current,
        startupActive = runtime?.isShowingStartupProgress() == true,
    )
    val account = runtime?.accountId
    val platformPolicy = policyState?.takeIf { connection?.enabled == true && sessionId != null }
    val accountReady = platformPolicy?.let { it.available && it.matchesAccount(runtime) } == true
    val binding = if (platformPolicy?.accountManagement == null) {
        connection?.ownerBinding?.takeIf { phase == PlatformRuntimePhase.CONNECTED && it.accountId == account }
    } else {
        platformPolicy.ownerBinding?.takeIf { accountReady && it.accountId == account }
    }
    val canBind = active && account != null && phase == PlatformRuntimePhase.CONNECTED &&
        (platformPolicy?.accountManagement == null || accountReady)
    val policy = platformPolicy?.snapshot?.takeIf { accountReady }
    val commandPolicy = platformPolicy?.commandSettings?.takeIf { accountReady }
    val autoLoginPolicy = platformPolicy?.autoLoginSettings
    val management = platformPolicy?.accountManagement?.takeIf { current && active }
    val accountKey = Triple(account, accountReady, platformPolicy?.accountManagement?.installationIdentity)
    var chooseBinding by remember(sessionId, accountKey) { mutableStateOf(false) }
    var confirmation by remember(sessionId, accountKey) { mutableStateOf<QqConfirmation?>(null) }
    var editingSettings by remember(sessionId, accountKey) { mutableStateOf<QqPlatformSettingsSnapshot?>(null) }
    var settingsFailure by remember(sessionId, accountKey) { mutableStateOf<PlatformUiFailure?>(null) }
    var settingsRejection by remember(sessionId, accountKey) { mutableStateOf<QqPlatformSettingsRejection?>(null) }
    var choosingAccount by remember(sessionId, management?.installationIdentity) { mutableStateOf(false) }
    var removing by remember(sessionId, management, account, phase) { mutableStateOf<QqAccountRecord?>(null) }
    fun act(request: suspend ElymBotUiService.(String) -> PlatformUiActionResult) {
        if (!current || sessionId == null || working || !active) return
        working = true
        failure = null
        model.perform {
            try {
                val result = model.service.request(sessionId)
                if (result is PlatformUiActionResult.Rejected) failure = result.reason
            } finally {
                working = false
            }
        }
    }
    fun updateCommandPolicy(policy: QqPlatformCommandSettingsUiState, settings: QqPlatformCommandSettings) {
        act { id -> updateQqPlatformCommandSettings(id, policy.installationIdentity, policy.snapshot.revision, settings) }
    }
    fun updateAutoLoginPolicy(policy: QqPlatformAutoLoginSettingsUiState, enabled: Boolean) {
        act { id -> updateQqAutoLoginSettings(id, policy.installationIdentity, policy.snapshot.revision, enabled) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
            Text(stringResource(R.string.elym_plugin_qq), Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Ink)
        }
        Column(
            Modifier.fillMaxWidth().then(LocalPageBodyMotion.current).verticalScroll(rememberScrollState())
                .padding(horizontal = 18.dp).padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Section(stringResource(R.string.elym_qq_account_connection)) {
                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(account?.let { stringResource(R.string.elym_qq_account, it) } ?: stringResource(R.string.elym_qq_signed_out), color = Ink)
                    Text(stringResource(connection?.statusLabel ?: R.string.elym_qq_unavailable), color = Muted)
                    if (runtime != null && runtime.isShowingStartupProgress()) {
                        PlatformStartupProgressPanel(runtime = runtime)
                    }
                    runtime?.failure?.let { Text(stringResource(it.reason.label), color = Danger) }
                    if (current && active && phase == PlatformRuntimePhase.WAITING_FOR_LOGIN) {
                        runtime.loginChallenge?.let { challenge ->
                            QqLoginQr(challenge, Modifier.align(Alignment.CenterHorizontally))
                        }
                    }
                    if (active && sessionId != null) FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (phase == null || phase == PlatformRuntimePhase.STOPPED ||
                            phase == PlatformRuntimePhase.FAILED && runtime.failure?.retryable == true) {
                            Action(stringResource(R.string.elym_qq_start), { act { id -> startPlatform(id, QqPluginId) } }, primary = true, enabled = !working)
                        }
                        if (phase == PlatformRuntimePhase.WAITING_FOR_LOGIN) {
                            val loginLabel = if (runtime?.isQqManualLoginWait == true) {
                                R.string.elym_qq_login
                            } else {
                                R.string.elym_qq_refresh_login
                            }
                            Action(stringResource(loginLabel), { act { id -> refreshPlatformLogin(id, QqPluginId) } }, enabled = !working)
                        }
                        if (management != null) {
                            Action(stringResource(R.string.elym_qq_switch_account), { choosingAccount = true }, enabled = !working)
                        }
                        if (account != null && (phase == PlatformRuntimePhase.CONNECTED || phase == PlatformRuntimePhase.FAILED)) {
                            Action(stringResource(R.string.elym_qq_reconnect), { act { id -> reconnectPlatform(id, QqPluginId) } }, enabled = !working)
                            Action(stringResource(R.string.elym_qq_logout), { confirmation = QqConfirmation.Logout }, enabled = !working)
                        }
                        if (phase != null && phase != PlatformRuntimePhase.STOPPED && phase != PlatformRuntimePhase.STOPPING) {
                            Action(stringResource(R.string.elym_qq_stop), { act { id -> stopPlatform(id, QqPluginId) } }, enabled = !working)
                        }
                    }
                    if (!active && onPlugins != null) Action(stringResource(R.string.elym_faq_open_plugins), onPlugins)
                }
            }
            if (binding != null || canBind) {
                Section(
                    title = stringResource(R.string.elym_qq_binding),
                    scopeBadge = { RuleScopeBadge(qqOnly = false) },
                    helpAction = {
                        helpTopic = QqHelpTopic(R.string.elym_qq_binding, R.string.elym_help_owner_binding, false)
                    },
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (binding != null) {
                            Text(stringResource(R.string.elym_qq_binding_values, binding.accountId, binding.userId), color = Ink)
                            if (!binding.activeInstallation) Text(stringResource(R.string.elym_qq_binding_inactive), color = Muted)
                        }
                        val canUnbind = binding != null && active
                        if (canBind || canUnbind) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                if (canBind) {
                                    Action(stringResource(R.string.elym_qq_bind), { chooseBinding = true }, primary = true, enabled = !working)
                                }
                                if (canUnbind) {
                                    Action(stringResource(R.string.elym_qq_unbind), { confirmation = QqConfirmation.Unbind }, enabled = !working)
                                }
                            }
                        }
                    }
                }
            }
            if (policy != null || commandPolicy != null || autoLoginPolicy != null) Section(stringResource(R.string.elym_qq_rules)) {
                if (policy != null) {
                    ListRow(stringResource(R.string.elym_qq_edit_rules), R.drawable.elym_sliders, {
                        if (!current) return@ListRow
                        if (onEditRules != null) {
                            onEditRules()
                        } else {
                            settingsFailure = null
                            settingsRejection = null
                            editingSettings = policy
                        }
                    })
                }
                if (commandPolicy != null || autoLoginPolicy != null) {
                    if (policy != null) HorizontalDivider(color = Line)
                    Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp)) {
                        if (commandPolicy != null) {
                            val settings = commandPolicy.snapshot.settings
                            PolicySwitch(
                                R.string.elym_qq_plugin_commands_admin_only,
                                settings.pluginCommandsAdminOnlyEnabled,
                                enabled = current && !working,
                            ) { checked ->
                                updateCommandPolicy(commandPolicy, settings.copy(pluginCommandsAdminOnlyEnabled = checked))
                            }
                            HorizontalDivider(color = Line)
                            PolicySwitch(
                                label = R.string.elym_qq_reply_permission_denied,
                                checked = settings.replyWhenPermissionDenied,
                                enabled = current && !working,
                                helpAction = {
                                    helpTopic = QqHelpTopic(R.string.elym_qq_reply_permission_denied, R.string.elym_help_cmd_deny, false)
                                },
                            ) { checked ->
                                updateCommandPolicy(commandPolicy, settings.copy(replyWhenPermissionDenied = checked))
                            }
                        }
                        if (commandPolicy != null && autoLoginPolicy != null) {
                            HorizontalDivider(color = Line)
                        }
                        if (autoLoginPolicy != null) {
                            PolicySwitch(
                                label = R.string.elym_qq_auto_login,
                                checked = autoLoginPolicy.snapshot.enabled,
                                enabled = current && active && !working,
                            ) { checked ->
                                updateAutoLoginPolicy(autoLoginPolicy, checked)
                            }
                        }
                    }
                }
            }
        }
    }
    editingSettings?.takeIf { current && policy != null && sessionId != null }?.let { original ->
        val id = checkNotNull(sessionId)
        QqPolicyEditor(
            original = original,
            busy = working,
            failure = settingsFailure,
            dismiss = { editingSettings = null },
            rejection = settingsRejection,
            loadFriends = { model.service.listQqFriends(id) },
            loadGroups = { model.service.listQqGroups(id) },
            loadGroupMembers = { groupId -> model.service.listQqGroupMembers(id, groupId) },
        ) { revision, draft ->
            settingsFailure = null
            settingsRejection = null
            working = true
            try {
                val result = model.service.updateQqPlatformSettings(id, revision, draft)
                when (result) {
                    is QqPlatformSettingsUiResult.Saved -> {
                        if (editingSettings != null) editingSettings = result.snapshot
                    }
                    is QqPlatformSettingsUiResult.Conflict -> {
                        editingSettings = result.current
                        settingsFailure = PlatformUiFailure.SettingsConflict
                    }
                    is QqPlatformSettingsUiResult.Rejected -> {
                        settingsFailure = result.reason
                        settingsRejection = result.rejection
                    }
                }
                result
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                settingsFailure = PlatformUiFailure.RuntimeFailure
                QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.RuntimeFailure)
            } finally {
                working = false
            }
        }
    }
    if (current && canBind && account != null && sessionId != null && chooseBinding) {
        val activeSession = checkNotNull(sessionId)
        var userId by remember(account) { mutableStateOf("") }
        var friendsResult by remember(account) { mutableStateOf<QqDirectoryResult?>(null) }
        LaunchedEffect(account, activeSession) {
            friendsResult = runCatching { model.service.listQqFriends(activeSession) }.getOrNull()
        }
        val candidates = (friendsResult as? QqDirectoryResult.Available)?.entries.orEmpty()
        Sheet(stringResource(R.string.elym_qq_bind), { if (!working) chooseBinding = false }) {
            Text(stringResource(R.string.elym_qq_account, account), color = Ink)
            Field(stringResource(R.string.elym_qq_binding_user), userId, { userId = it.filter(Char::isDigit).take(20) })
            if (candidates.isNotEmpty()) {
                Group {
                    candidates.take(12).forEachIndexed { index, entry ->
                        if (index > 0) HorizontalDivider(color = Line)
                        val displayName = entry.name?.takeIf { it.isNotBlank() } ?: entry.id
                        val subtitle = entry.id.takeIf { displayName != entry.id }
                        DirectoryCandidateRow(
                            primary = displayName,
                            secondary = subtitle,
                            checked = userId == entry.id,
                            onToggle = { userId = entry.id },
                        )
                    }
                }
            }
            Action(stringResource(R.string.elym_qq_bind), {
                val selectedUser = userId
                chooseBinding = false
                act { id -> bindQqOwnerPrivate(id, account, selectedUser) }
            }, primary = true, enabled = !working && userId.isNotBlank())
        }
    }
    if (management != null && choosingAccount) {
        val directory = management.snapshot
        val installation = management.installationIdentity
        val currentAccount = directory.activeAccountId ?: account?.takeIf { phase == PlatformRuntimePhase.CONNECTED }
        val target = removing
        if (target == null) {
            Sheet(stringResource(R.string.elym_qq_switch_account), { choosingAccount = false }) {
                Action(stringResource(R.string.elym_qq_add_qr), {
                    choosingAccount = false
                    act { id -> addQqAccountByQr(id, installation, directory.revision) }
                }, primary = true, enabled = !working)
                directory.accounts.forEach { record ->
                    HorizontalDivider(color = Line)
                    if (record.accountId == currentAccount) {
                        Text(stringResource(R.string.elym_qq_current_account, record.accountId), color = Ink)
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Action(stringResource(R.string.elym_qq_account, record.accountId), {
                                choosingAccount = false
                                act { id -> switchQqAccount(id, installation, record.recordId, directory.revision) }
                            }, enabled = !working)
                            Action(stringResource(R.string.elym_qq_remove_record), { removing = record },
                                danger = true, enabled = !working)
                        }
                    }
                }
            }
        } else {
            ElymDialog(
                onDismissRequest = { removing = null },
                title = stringResource(R.string.elym_qq_account, target.accountId),
                message = stringResource(R.string.elym_qq_remove_local, target.accountId),
                confirmLabel = stringResource(R.string.elym_qq_remove_record),
                onConfirm = {
                    choosingAccount = false
                    removing = null
                    act { id -> removeQqAccountRecord(id, installation, target.recordId, directory.revision) }
                },
                confirmDanger = true,
                dismissLabel = stringResource(R.string.elym_cancel),
                onDismissAction = { removing = null },
            )
        }
    }
    confirmation?.takeIf { current && active }?.let { requested ->
        ElymDialog(
            onDismissRequest = { confirmation = null },
            title = stringResource(requested.label),
            message = if (requested == QqConfirmation.Logout && management != null) {
                stringResource(R.string.elym_qq_logout_effect)
            } else null,
            confirmLabel = stringResource(requested.label),
            onConfirm = {
                confirmation = null
                act { id ->
                    when (requested) {
                        QqConfirmation.Logout -> logoutPlatform(id, QqPluginId)
                        QqConfirmation.Unbind -> unbindQqOwnerPrivate(id)
                    }
                }
            },
            confirmDanger = true,
            dismissLabel = stringResource(R.string.elym_cancel),
            onDismissAction = { confirmation = null },
        )
    }
    failure?.takeIf { current }?.let { reason ->
        ElymDialog(
            onDismissRequest = { failure = null },
            message = stringResource(reason.label),
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = { failure = null },
        )
    }
    helpTopic?.takeIf { current }?.let { topic ->
        ConfigHelpDialog(
            title = stringResource(topic.titleRes),
            qqOnly = topic.qqOnly,
            body = stringResource(topic.bodyRes),
            onDismiss = { helpTopic = null },
        )
    }
}

@Composable
internal fun QqRulesScreen(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    policyState: QqPlatformSettingsUiState?,
) {
    val availablePolicy = policyState?.takeIf { it.available && it.matchesAccount(connection?.runtime) }
    val snapshot = availablePolicy?.snapshot

    if (snapshot == null || sessionId == null || connection?.enabled != true ||
        connection.availability == PlatformAvailability.NotInstalled
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
                Text(stringResource(R.string.elym_qq_rules), Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Ink)
            }
            EmptyMessage(stringResource(R.string.elym_qq_settings_unavailable), R.drawable.elym_sliders)
        }
        return
    }

    key(
        sessionId, availablePolicy.commandSettings?.installationIdentity,
        availablePolicy.accountManagement?.installationIdentity, availablePolicy.accountManagement?.snapshot?.activeAccountId,
    ) {
        var original by remember { mutableStateOf(snapshot) }
        var working by remember { mutableStateOf(false) }
        var failure by remember { mutableStateOf<PlatformUiFailure?>(null) }
        var rejection by remember { mutableStateOf<QqPlatformSettingsRejection?>(null) }
        QqPolicyPage(
            original = original,
            busy = working,
            failure = failure,
            rejection = rejection,
            back = back,
            loadFriends = { model.service.listQqFriends(sessionId) },
            loadGroups = { model.service.listQqGroups(sessionId) },
            loadGroupMembers = { groupId -> model.service.listQqGroupMembers(sessionId, groupId) },
        ) { revision, draft ->
            if (current) {
                failure = null
                rejection = null
                working = true
                try {
                    val result = model.service.updateQqPlatformSettings(sessionId, revision, draft)
                    when (result) {
                        is QqPlatformSettingsUiResult.Saved -> original = result.snapshot
                        is QqPlatformSettingsUiResult.Conflict -> {
                            original = result.current
                            failure = PlatformUiFailure.SettingsConflict
                        }
                        is QqPlatformSettingsUiResult.Rejected -> {
                            failure = result.reason
                            rejection = result.rejection
                        }
                    }
                    result
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    failure = PlatformUiFailure.RuntimeFailure
                    QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.RuntimeFailure)
                } finally {
                    working = false
                }
            } else {
                QqPlatformSettingsUiResult.Rejected(PlatformUiFailure.UnauthorizedSession)
            }
        }
    }
}

@Composable
private fun QqLoginQr(challenge: PlatformLoginChallenge, modifier: Modifier = Modifier) {
    val expiresAt = challenge.expiresAtEpochMillis
    var expired by remember(challenge) { mutableStateOf(expiresAt != null && expiresAt <= System.currentTimeMillis()) }
    LaunchedEffect(challenge) {
        if (expiresAt != null && !expired) {
            delay((expiresAt - System.currentTimeMillis()).coerceAtLeast(0L))
            expired = true
        }
    }
    if (expired) {
        Text(stringResource(R.string.elym_qq_login_qr_expired), modifier, color = Muted)
    } else {
        val matrix = challenge.qrMatrix
        val quietZone = 4
        Canvas(modifier.widthIn(max = 248.dp).fillMaxWidth().aspectRatio(1f)
            .semanticsLabel(stringResource(R.string.elym_qq_login_qr))) {
            drawRect(Color.White)
            val cells = matrix.dimension + quietZone * 2
            val modulePx = (minOf(size.width, size.height) / cells).toInt()
            if (modulePx <= 0) return@Canvas
            val offsetX = ((size.width - cells * modulePx) / 2).toInt() + quietZone * modulePx
            val offsetY = ((size.height - cells * modulePx) / 2).toInt() + quietZone * modulePx
            val moduleSize = Size(modulePx.toFloat(), modulePx.toFloat())
            matrix.darkModules.forEachIndexed { index, dark ->
                if (dark) drawRect(
                    Color.Black,
                    topLeft = Offset(
                        (offsetX + index % matrix.dimension * modulePx).toFloat(),
                        (offsetY + index / matrix.dimension * modulePx).toFloat(),
                    ),
                    size = moduleSize,
                )
            }
        }
    }
}

@Composable
private fun PlatformStartupProgressPanel(runtime: PlatformRuntimeState) {
    val reduced = LocalReducedMotion.current
    val shape = RoundedCornerShape(16.dp)
    val percent = runtime.progressPercent?.coerceIn(0, 100)
    val animatedFraction by animateFloatAsState(
        targetValue = (percent ?: 0) / 100f,
        animationSpec = if (reduced) snap() else tween(220),
        label = "QQ startup progress",
    )
    Column(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Soft.copy(alpha = 0.55f))
            .border(1.dp, Line, shape)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(runtime.startupLabelRes()),
                color = Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (percent != null) {
                Text(
                    text = stringResource(R.string.elym_progress_approx_percent, percent),
                    color = Accent,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                )
            }
        }
        when {
            percent != null -> LinearProgressIndicator(
                progress = { animatedFraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                color = Accent,
                trackColor = Line,
                strokeCap = StrokeCap.Round,
            )
            reduced -> Box(
                Modifier
                    .fillMaxWidth()
                    .height(7.dp)
                    .clip(CircleShape)
                    .background(Accent.copy(alpha = 0.45f)),
            )
            else -> LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                color = Accent,
                trackColor = Line,
                strokeCap = StrokeCap.Round,
            )
        }
        Text(
            text = stringResource(runtime.startupNoticeRes()),
            color = Muted,
            fontSize = 12.sp,
            lineHeight = 18.sp,
        )
    }
}

@Composable
private fun KeepScreenOnForStartup(current: Boolean, startupActive: Boolean) {
    val view = LocalView.current
    DisposableEffect(view, current, startupActive) {
        val keepScreenOn = current && startupActive
        val previous = view.keepScreenOn
        if (keepScreenOn) view.keepScreenOn = true
        onDispose { if (keepScreenOn) view.keepScreenOn = previous }
    }
}

@Composable
private fun PlatformCompactStartupBar(
    progressPercent: Int?,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val animatedFraction by animateFloatAsState(
        targetValue = (progressPercent ?: 0) / 100f,
        animationSpec = if (reduced) snap() else tween(220),
        label = "Platform compact startup progress",
    )
    when {
        progressPercent != null -> LinearProgressIndicator(
            progress = { animatedFraction.coerceIn(0f, 1f) },
            modifier = modifier.height(4.dp).clip(CircleShape),
            color = Accent,
            trackColor = Line,
            strokeCap = StrokeCap.Round,
        )
        reduced -> Box(
            modifier
                .height(4.dp)
                .clip(CircleShape)
                .background(Accent.copy(alpha = 0.45f)),
        )
        else -> LinearProgressIndicator(
            modifier = modifier.height(4.dp).clip(CircleShape),
            color = Accent,
            trackColor = Line,
            strokeCap = StrokeCap.Round,
        )
    }
}

internal fun PlatformRuntimeState.isShowingStartupProgress(): Boolean =
    phase == PlatformRuntimePhase.PREPARING ||
        phase == PlatformRuntimePhase.STARTING ||
        phase == PlatformRuntimePhase.CONNECTING

internal fun PlatformRuntimeState.startupLabelRes(): Int {
    return startupStage?.labelRes ?: when (phase) {
        PlatformRuntimePhase.PREPARING -> R.string.elym_qq_preparing
        PlatformRuntimePhase.STARTING -> R.string.elym_qq_starting
        PlatformRuntimePhase.CONNECTING -> R.string.elym_qq_connecting
        else -> R.string.elym_qq_starting
    }
}

internal fun PlatformRuntimeState.startupNoticeRes(): Int {
    return if (phase == PlatformRuntimePhase.CONNECTING) {
        R.string.elym_qq_startup_notice_connecting
    } else {
        R.string.elym_qq_startup_notice_foreground
    }
}

internal val PlatformStartupStage.labelRes: Int get() = when (this) {
    PlatformStartupStage.PREPARING_ASSETS -> R.string.elym_qq_stage_preparing_assets
    PlatformStartupStage.EXTRACTING_ROOTFS -> R.string.elym_qq_stage_extracting_rootfs
    PlatformStartupStage.INITIALIZING_RUNTIME -> R.string.elym_qq_stage_initializing_runtime
    PlatformStartupStage.STARTING_LOCAL_SERVICE -> R.string.elym_qq_stage_starting_local_service
    PlatformStartupStage.STARTING_GUEST -> R.string.elym_qq_stage_starting_guest
    PlatformStartupStage.CONNECTING -> R.string.elym_qq_stage_connecting
}

private enum class QqConfirmation(val label: Int) {
    Logout(R.string.elym_qq_logout), Unbind(R.string.elym_qq_unbind),
}

private val PlatformRuntimeState.isQqManualLoginWait: Boolean
    get() = phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && progressPercent == null && loginChallenge == null

private val PlatformConnectionState.statusLabel: Int get() = when (availability) {
    PlatformAvailability.NotInstalled -> R.string.elym_plugin_not_installed
    PlatformAvailability.Disabled -> R.string.elym_plugin_disabled
    PlatformAvailability.Restoring -> R.string.elym_plugin_restoring
    PlatformAvailability.Unavailable -> R.string.elym_qq_unavailable
    PlatformAvailability.Active -> when (runtime?.phase) {
        null, PlatformRuntimePhase.STOPPED -> R.string.elym_qq_stopped
        PlatformRuntimePhase.PREPARING -> R.string.elym_qq_preparing
        PlatformRuntimePhase.STARTING -> R.string.elym_qq_starting
        PlatformRuntimePhase.WAITING_FOR_LOGIN -> if (pluginId == QqPluginId && runtime?.isQqManualLoginWait == true) {
            R.string.elym_qq_waiting_manual_login
        } else {
            R.string.elym_qq_waiting_login
        }
        PlatformRuntimePhase.CONNECTING -> R.string.elym_qq_connecting
        PlatformRuntimePhase.CONNECTED -> R.string.elym_qq_connected
        PlatformRuntimePhase.STOPPING -> R.string.elym_qq_stopping
        PlatformRuntimePhase.FAILED -> R.string.elym_qq_failed
    }
}

private val PlatformRuntimeFailureReason.label: Int get() = when (this) {
    PlatformRuntimeFailureReason.ASSET_PREPARATION -> R.string.elym_qq_assets_failed
    PlatformRuntimeFailureReason.STARTUP -> R.string.elym_qq_start_failed
    PlatformRuntimeFailureReason.AUTHENTICATION -> R.string.elym_qq_login_failed
    PlatformRuntimeFailureReason.CONNECTION -> R.string.elym_qq_connect_failed
    PlatformRuntimeFailureReason.PROTOCOL, PlatformRuntimeFailureReason.INTERNAL -> R.string.elym_qq_failed
}

internal val PlatformUiFailure.label: Int get() = when (this) {
    PlatformUiFailure.UnauthorizedSession, PlatformUiFailure.PluginUnavailable -> R.string.elym_qq_unavailable
    PlatformUiFailure.RuntimeFailure -> R.string.elym_qq_failed
    PlatformUiFailure.InvalidBinding -> R.string.elym_qq_invalid_binding
    PlatformUiFailure.SettingsUnavailable -> R.string.elym_qq_settings_unavailable
    PlatformUiFailure.SettingsConflict -> R.string.elym_qq_settings_conflict
}
