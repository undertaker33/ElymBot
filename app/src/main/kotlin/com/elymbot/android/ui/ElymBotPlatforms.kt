@file:OptIn(androidx.compose.foundation.layout.ExperimentalLayoutApi::class)

package com.elymbot.android.ui

import com.elymbot.core.contract.PlatformLoginException.Reason
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.updateTransition
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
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
import androidx.compose.foundation.progressSemantics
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
import androidx.compose.ui.res.pluralStringResource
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
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.session.*
import com.elymbot.core.contract.PlatformAccountType
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal const val QqPluginId = "qq"

internal val LocalDynamicPlatformNames = compositionLocalOf<Map<String, String>> { emptyMap() }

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
    qqAccount: PlatformAccountUiState? = null,
    onWechat: (() -> Unit)? = null,
    onBot: (() -> Unit)? = null,
    onQrBot: (() -> Unit)? = null,
    onCommunity: ((String) -> Unit)? = null,
) {
    val browse = rememberScrollState()
    val communities = LocalCommunityAccounts.current
    val installedConnections = remember(state) {
        state?.takeIf { it.authorized }?.connections
            ?.filter { it.availability != PlatformAvailability.NotInstalled }
            .orEmpty()
    }
    val hasStartupProgress = installedConnections.any { connection ->
        connection.availability == PlatformAvailability.Active && connection.runtime?.isShowingStartupProgress() == true
    }
    KeepScreenOnForStartup(current = current, startupActive = hasStartupProgress)
    var selectedAccount by remember(sessionId, current) { mutableStateOf<String?>(null) }
    val selected = installedConnections.firstOrNull { it.pluginId == selectedAccount }
    LaunchedEffect(selectedAccount, selectedAccount?.let(communities::containsKey)) {
        val id = selectedAccount
        if (current && id != null && id in communities) {
            selectedAccount = null
            onCommunity?.invoke(id)
        }
    }
    if (current && model != null && sessionId != null && selected != null && selected.pluginId !in communities) {
        PlatformAccountSheet(model, sessionId, selected.pluginId) { selectedAccount = null }
    }
    var performanceOpen by remember(sessionId, current) { mutableStateOf(false) }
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
    if (performanceOpen) PlatformPerformanceSheet { performanceOpen = false }
    val extraBottomClearance = if (showSplitFab) 76.dp else 0.dp

    Box(Modifier.fillMaxSize()) {
        PrimaryPage(
            R.string.elym_platform, current, footerClearance + extraBottomClearance,
            canScrollBackward = { browse.canScrollBackward }, isScrollInProgress = { browse.isScrollInProgress },
            action = {
                RoundAction(R.drawable.elym_sliders, stringResource(R.string.pa_performance), { performanceOpen = true })
            },
        ) { query, clearance ->
            Column(
                Modifier.fillMaxWidth().verticalScroll(browse).padding(clearance).padding(horizontal = 18.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when {
                    state != null && state.authorized && !state.restorationComplete ->
                        LinearProgressIndicator(Modifier.fillMaxWidth().semanticsLabel(stringResource(R.string.elym_platform_loading)))
                    sessionId == null && onActivatePersona != null ->
                        EmptyMessage(stringResource(R.string.elym_platform), R.drawable.elym_platform) {
                            if (query == null) Action(stringResource(R.string.elym_guide_activate_persona), onActivatePersona)
                        }
                    installedConnections.isEmpty() -> EmptyMessage(stringResource(R.string.elym_no_platforms), R.drawable.elym_platform) {
                        if (query == null && onPlugins != null) Action(stringResource(R.string.elym_platform_find_plugins), onPlugins)
                    }
                    else -> {
                        val visible = installedConnections.filter { conn ->
                            val label = platformDisplayName(conn.pluginId)
                            query.matchesPageSearch(label, conn.displayAccount(qqAccount, communities).orEmpty())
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
                                    onClick = {
                                        when (conn.pluginId) {
                                            QqPluginId -> onQq()
                                            BotPluginId -> onBot?.invoke()
                                            WechatPluginId -> onWechat?.invoke()
                                            QrBotPluginId -> onQrBot?.invoke()
                                            in communities -> onCommunity?.invoke(conn.pluginId)
                                            else -> selectedAccount = conn.pluginId
                                        }
                                    },
                                    subtitle = if (startingRuntime != null) {
                                        stringResource(startingRuntime.startupLabelRes(conn.pluginId == QqPluginId))
                                    } else {
                                        conn.displayAccount(qqAccount, communities) ?: if (
                                            conn.pluginId !in communities && conn.availability == PlatformAvailability.Active &&
                                            conn.pluginId != WechatPluginId && conn.pluginId != QrBotPluginId &&
                                            (conn.pluginId != QqPluginId || qqAccount?.policy == null)) stringResource(R.string.pa_first) else null
                                    },
                                    badge = if (startingRuntime != null && percent != null) {
                                        stringResource(R.string.elym_progress_approx_percent, percent)
                                    } else {
                                        stringResource(communities[conn.pluginId]?.status ?: conn.statusLabel)
                                    },
                                    enabled = when (conn.pluginId) {
                                        in communities -> onCommunity != null
                                        BotPluginId -> onBot != null && conn.enabled && conn.availability == PlatformAvailability.Active
                                        QrBotPluginId -> onQrBot != null && conn.enabled && conn.availability == PlatformAvailability.Active
                                        WechatPluginId -> onWechat != null && conn.enabled && conn.availability == PlatformAvailability.Active
                                        else -> true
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
internal fun PlatformBatchFeedbackBanner(
    result: PlatformBatchActionResult?,
    selectionFailure: PlatformUiFailure?,
    onDismiss: () -> Unit,
) {
    val lines = buildList {
        if (selectionFailure != null) {
            add(stringResource(R.string.elym_failed) to true)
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
                    val reason = stringResource(
                        if (outcome.pluginId == QqPluginId && result.action == PlatformBatchAction.Start &&
                            outcome.reason == PlatformUiFailure.InvalidBinding
                        ) {
                            R.string.qq_type_required
                        } else when (outcome.pluginId) {
                            null -> R.string.elym_unavailable
                            WechatPluginId -> outcome.reason.wechatLabel
                            else -> outcome.reason.label
                        },
                    )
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
internal fun platformDisplayName(pluginId: String): String = when (pluginId) {
    QqPluginId -> stringResource(R.string.pa_qq)
    BotPluginId -> pluginId.replaceFirstChar { it.uppercaseChar() }
    WechatPluginId -> stringResource(R.string.wx_name)
    else -> LocalDynamicPlatformNames.current[pluginId]?.takeIf { it.isNotBlank() } ?: pluginId
}

internal fun PlatformConnectionState.displayAccount(
    qq: PlatformAccountUiState?,
    communities: Map<String, CommunityAccount>,
): String? = communities[pluginId]?.accountId ?: if (pluginId == WechatPluginId) null else runtime?.accountId ?: qq?.editingAccountId?.takeIf {
        pluginId == QqPluginId && availability == PlatformAvailability.Active && runtime?.phase == PlatformRuntimePhase.STOPPED
    }

private val PlatformConnectionState.isRunningOrActive: Boolean
    get() = availability == PlatformAvailability.Active && runtime?.phase in setOf(
        PlatformRuntimePhase.PREPARING,
        PlatformRuntimePhase.STARTING,
        PlatformRuntimePhase.WAITING_FOR_LOGIN,
        PlatformRuntimePhase.CONNECTING,
        PlatformRuntimePhase.CONNECTED,
    )

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QqPlatformPage(
    model: ElymBotViewModel,
    sessionId: String?,
    connection: PlatformConnectionState?,
    current: Boolean,
    back: () -> Unit,
    onPlugins: (() -> Unit)?,
    onEditRules: ((Boolean) -> Unit)? = null,
    policyState: QqPlatformSettingsUiState? = null,
    accountState: PlatformAccountUiState? = null,
) {
    var working by remember(sessionId) { mutableStateOf(false) }
    var failure by remember(sessionId) { mutableStateOf<PlatformUiActionResult.Rejected?>(null) }
    val plugin = connection?.pluginId ?: QqPluginId
    val qq = plugin == QqPluginId
    val identity = accountState?.editingAccountId to accountState?.accountId
    var pendingHosting by remember(sessionId, accountState?.installation, identity) {
        mutableStateOf<PlatformHostingSettings?>(null)
    }
    var committed by remember(sessionId, accountState?.installation, identity) {
        mutableStateOf<PlatformAccountPolicySnapshot?>(null)
    }
    // A successful write can precede the policy projection. Never display an older revision in between.
    val observed = accountState?.policy
    val policy = committed?.takeIf { observed != null && it.revision > observed.revision } ?: observed
    val live = accountState?.copy(policy = policy)
    val runtime = connection?.runtime
    val phase = runtime?.phase
    val active = connection?.availability == PlatformAvailability.Active && connection.enabled && sessionId != null
    KeepScreenOnForStartup(current, runtime?.isShowingStartupProgress() == true)
    val account = runtime?.accountId ?: live?.accountId
    val settings = live?.let { state -> state.policy?.settings?.takeIf { it.type in state.supportedAccountTypes } }
    val autoLogin = policyState?.autoLoginSettings
    val personas by model.service.personas.collectAsStateWithLifecycle(emptyList())
    var confirmLogout by remember(sessionId, live?.installation, account) { mutableStateOf(false) }
    var page by remember(sessionId, plugin) {
        mutableStateOf(if (phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && settings != null) AccountPage.Login else AccountPage.Detail)
    }
    // 登录过程可能先收到账号投影，再收到连接成功。其他编辑页不得跨身份复用。
    LaunchedEffect(live?.installation, live?.editingAccountId, account, active) {
        if (page != AccountPage.Login) page = AccountPage.Detail
    }
    LaunchedEffect(phase, working) {
        if (!working && phase == PlatformRuntimePhase.CONNECTED && page == AccountPage.Login) page = AccountPage.Detail
    }
    LaunchedEffect(phase, live?.installation, settings != null) {
        if (phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && settings != null && page == AccountPage.Detail) {
            page = AccountPage.Login
        }
    }
    val detail: () -> Unit = { page = AccountPage.Detail }
    var operation by remember(sessionId, plugin) { mutableStateOf<Job?>(null) }
    var cancelling by remember(sessionId, plugin) { mutableStateOf(false) }
    var awaitingStartup by remember(sessionId, plugin) { mutableStateOf(false) }
    LaunchedEffect(phase, awaitingStartup) {
        if (!awaitingStartup) return@LaunchedEffect
        // 启动请求已返回，给异步连接投影留出同步时间。真实启动阶段始终由运行状态驱动。
        if (phase == null || phase == PlatformRuntimePhase.STOPPED) delay(2_000)
        awaitingStartup = false
    }
    fun act(request: suspend ElymBotUiService.(String) -> PlatformUiActionResult) {
        if (!current || sessionId == null || working || cancelling || !active) return
        working = true
        failure = null
        model.perform {
            try {
                operation = currentCoroutineContext().job
                val result = model.service.request(sessionId)
                if (result is PlatformUiActionResult.Rejected) failure = result
            } finally {
                operation = null
                working = false
            }
        }
    }
    suspend fun launchPlatform(id: String, reconnect: Boolean = false): PlatformUiActionResult {
        page = AccountPage.Login
        val result = if (reconnect) model.service.reconnectPlatform(id, plugin) else model.service.startPlatform(id, plugin)
        awaitingStartup = result == PlatformUiActionResult.Completed
        return result
    }
    fun start() {
        act { id -> launchPlatform(id) }
    }
    fun cancelLogin() {
        if (!current || !active || cancelling) return
        cancelling = true
        model.perform {
            try {
                operation?.cancelAndJoin()
                awaitingStartup = false
                when (val result = model.service.stopPlatform(sessionId, plugin)) {
                    PlatformUiActionResult.Completed -> detail()
                    is PlatformUiActionResult.Rejected -> failure = result
                }
            } finally {
                cancelling = false
            }
        }
    }
    fun save(next: PlatformAccountSettings, full: Boolean = false) {
        if (live == null) return
        if (qq && page == AccountPage.Hosting && policy != null) {
            if (pendingHosting != null) {
                pendingHosting = next.hosting
                return
            }
            if (!current || sessionId == null || working || cancelling || !active || next.hosting == policy.settings.hosting) return
            pendingHosting = next.hosting
            act { id ->
                var base: PlatformAccountPolicySnapshot = policy
                try {
                    // Serialize writes and coalesce taps while the previous revision is in flight.
                    while (true) {
                        val target = pendingHosting ?: break
                        if (target == base.settings.hosting) break
                        val updated = base.settings.copy(hosting = target)
                        val result = savePlatformAccountSettings(id, live.installation, live.editingAccountId, base.revision, updated)
                        if (result is PlatformUiActionResult.Rejected) return@act result
                        base = PlatformAccountPolicySnapshot(base.revision + 1, updated)
                        committed = base
                    }
                    PlatformUiActionResult.Completed
                } finally {
                    pendingHosting = null
                }
            }
            return
        }
        val first = page == AccountPage.First
        act { id ->
            val result = savePlatformAccountSettings(id, live.installation, live.editingAccountId, live.policy?.revision, next, full)
            if (result == PlatformUiActionResult.Completed) {
                if (first && page == AccountPage.First) {
                    launchPlatform(id)
                } else {
                    detail()
                    result
                }
            } else result
        }
    }
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val background = pageBackgroundBrush()
    val detailScroll = rememberScrollState()
    val navigation = updateTransition(page, label = "Platform account navigation")
    val moving = navigation.currentState != navigation.targetState || navigation.isRunning
    val gesture = rememberPageBackGesture(current && (page != AccountPage.Detail || moving), reduced) {
        if (page != AccountPage.Detail) detail()
    }
    Box(Modifier.fillMaxSize()) {
        navigation.AnimatedContent(
            modifier = gesture.pageModifier(reduced),
            transitionSpec = {
                val kind = if (targetState == AccountPage.Detail) NavTransitionKind.Back else NavTransitionKind.Forward
                pageTransition(kind, reduced, density)
            },
        ) { screen ->
            val interactive = current && screen == page
            val inactive = if (interactive) Modifier else Modifier.clearAndSetSemantics {}.pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) {
                        awaitPointerEvent(androidx.compose.ui.input.pointer.PointerEventPass.Initial).changes.forEach { it.consume() }
                    }
                }
            }
            val title = when (screen) {
                AccountPage.Detail -> platformDisplayName(plugin)
                AccountPage.Login -> stringResource(R.string.pa_login_title, platformDisplayName(plugin))
                else -> stringResource(screen.title)
            }
            Column(Modifier.fillMaxSize().background(background).then(inactive)) {
                Row(Modifier.fillMaxWidth().heightIn(min = 65.dp).padding(start = 5.dp, end = 18.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), if (screen == AccountPage.Detail) back else detail,
                        enabled = interactive && (screen != AccountPage.Detail || !moving))
                    Text(title, Modifier.semantics { heading() }, fontWeight = FontWeight.Bold, fontSize = 20.sp, color = Ink)
                }
                Column(Modifier.fillMaxWidth().then(LocalPageBodyMotion.current).verticalScroll(if (screen == AccountPage.Detail) detailScroll else rememberScrollState())
                    .padding(horizontal = 18.dp).padding(bottom = 24.dp)) {
                    val enabled = interactive && !working && !cancelling && active
                    when {
                        screen == AccountPage.Login && active -> {
                            val starting = runtime?.isShowingStartupProgress() == true
                            val stopped = phase == null || phase == PlatformRuntimePhase.STOPPED
                            val loading = cancelling || starting || (awaitingStartup && stopped) ||
                                (working && phase != PlatformRuntimePhase.WAITING_FOR_LOGIN)
                            val retryable = phase == PlatformRuntimePhase.FAILED && runtime.failure?.retryable == true
                            if (!loading && settings != null) Section(stringResource(R.string.pa_type)) {
                                ListRow(stringResource(settings.type.label), settings.type.icon, {}, subtitle = platformDisplayName(plugin), trailing = false)
                            }
                            Section(stringResource(R.string.pa_auth)) {
                                Column(Modifier.fillMaxWidth().padding(14.dp), horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (loading) {
                                        PlatformStartupProgress(runtime?.takeIf { starting }, qq)
                                    } else {
                                        Text(stringResource(connection.statusLabel), color = Ink)
                                        runtime?.failure?.let { Text(stringResource(it.reason.label), color = Danger) }
                                    }
                                    if (!loading && current && settings != null && phase == PlatformRuntimePhase.WAITING_FOR_LOGIN) {
                                        runtime.loginChallenge?.let { QqLoginQr(it) }
                                        val label = if (!qq) R.string.pa_login else if (runtime.isQqManualLoginWait) R.string.elym_qq_login else R.string.elym_qq_refresh_login
                                        Action(stringResource(label), { act { id -> refreshPlatformLogin(id, plugin) } }, true, enabled = enabled)
                                    }
                                    if (!loading && enabled && settings != null && (stopped || retryable)) {
                                        Action(stringResource(R.string.pa_start), ::start, true)
                                    }
                                    Action(stringResource(R.string.elym_cancel), ::cancelLogin,
                                        enabled = interactive && !cancelling && phase != PlatformRuntimePhase.STOPPING)
                                }
                            }
                        }
                        !active || live == null || live.supportedAccountTypes.isEmpty() -> {
                            Text(stringResource(if (active) R.string.pa_unavailable else connection?.statusLabel ?: R.string.elym_qq_unavailable), color = Muted)
                            if (!active && onPlugins != null) Action(stringResource(R.string.elym_faq_open_plugins), onPlugins)
                        }
                        screen == AccountPage.Detail -> {
                            Section(stringResource(R.string.elym_qq_account_connection), scopeBadge = {
                                if (autoLogin != null && settings != null) {
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.End) {
                                        val label = stringResource(R.string.elym_qq_auto_login)
                                        Text(label, fontSize = 12.sp, color = Muted)
                                        RightAlignedSwitch(autoLogin.snapshot.enabled, { value ->
                                            act { id -> updateQqAutoLoginSettings(id, autoLogin.installationIdentity, autoLogin.snapshot.revision, value) }
                                        }, label, enabled)
                                    }
                                }
                            }) {
                                val stopped = phase == null || phase == PlatformRuntimePhase.STOPPED
                                val waiting = phase == PlatformRuntimePhase.WAITING_FOR_LOGIN
                                val failed = phase == PlatformRuntimePhase.FAILED
                                val online = phase == PlatformRuntimePhase.CONNECTED
                                AccountHeader(platformDisplayName(plugin), settings?.type, account ?: live.editingAccountId,
                                    if (settings == null && stopped) R.string.pa_signed_out else connection.statusLabel,
                                    online, settings == null && stopped)
                                Column(Modifier.padding(horizontal = 14.dp).padding(bottom = 12.dp)) {
                                    if (runtime?.isShowingStartupProgress() == true) PlatformStartupProgress(runtime, qq)
                                    runtime?.failure?.let { Text(stringResource(it.reason.label), color = Danger) }
                                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        when {
                                            settings == null -> Action(stringResource(R.string.pa_begin),
                                                { page = AccountPage.First }, primary = true, enabled = enabled && (stopped || failed))
                                            waiting -> Action(stringResource(R.string.pa_begin), { page = AccountPage.Login }, true, enabled = enabled)
                                            stopped || failed && account == null -> Action(stringResource(R.string.pa_start), ::start,
                                                primary = true, enabled = enabled && (!failed || runtime.failure?.retryable == true))
                                            online || failed -> Action(stringResource(R.string.pa_reconnect), {
                                                act { id -> launchPlatform(id, reconnect = true) }
                                            }, enabled = enabled)
                                        }
                                        if (!stopped && phase != PlatformRuntimePhase.STOPPING) {
                                            Action(stringResource(R.string.pa_stop), { act { id -> stopPlatform(id, plugin) } }, enabled = enabled)
                                        }
                                        if (account != null && (online || failed)) {
                                            Action(stringResource(R.string.elym_qq_logout), { confirmLogout = true }, enabled = enabled)
                                        }
                                    }
                                }
                                if (settings != null) {
                                    HorizontalDivider(color = Line)
                                    AccountLine(R.string.pa_type, stringResource(settings.type.label),
                                        if (live.supportedAccountTypes.size > 1 && enabled) ({ page = AccountPage.Type }) else null)
                                }
                            }
                            if (settings == null) PlatformCapabilitiesGroup(live, model)
                            else AccountLinks(live, settings, personas, onEditRules, model) { if (enabled) page = it }
                        }
                        (screen == AccountPage.Owner || screen == AccountPage.Hosting) && live.accountId != account -> Unit
                        else -> key(if (qq && screen == AccountPage.Hosting) live.installation else live.policy, live.ownerActorId, live.editingAccountId) {
                            val pauseAccount = live.accountId?.takeIf {
                                enabled && it == runtime?.accountId && phase == PlatformRuntimePhase.CONNECTED
                            }
                            val editing = pendingHosting?.takeIf { screen == AccountPage.Hosting && interactive && active }
                            val editorState = if (editing != null && policy != null) {
                                live.copy(policy = policy.copy(settings = policy.settings.copy(hosting = editing)))
                            } else live
                            AccountEditor(screen, editorState, personas, plugin, !enabled && editing == null, ::save, pause = pauseAccount?.let { id ->
                                { minutes ->
                                    act { session ->
                                        val result = setPlatformAccountHostingPause(session, live.installation, id, minutes)
                                        if (result is PlatformUiActionResult.Rejected && result.reason == PlatformUiFailure.InvalidBinding) {
                                            PlatformUiActionResult.Rejected(PlatformUiFailure.SettingsUnavailable)
                                        } else result
                                    }
                                }
                            }) { actor ->
                                live.accountId?.let { accountId ->
                                    act { id -> bindPlatformOwner(id, live.installation, accountId, actor) }
                                }
                            }
                        }
                    }
                }
            }
        }
        PageBackIndicator(gesture, reduced)
    }
    if (confirmLogout && current && active) {
        ElymDialog(
            onDismissRequest = { confirmLogout = false },
            title = stringResource(R.string.elym_qq_logout),
            message = stringResource(R.string.elym_qq_logout_effect),
            confirmLabel = stringResource(R.string.elym_qq_logout),
            onConfirm = {
                confirmLogout = false
                act { id -> logoutPlatform(id, plugin) }
            },
            confirmDanger = true,
            dismissLabel = stringResource(R.string.elym_cancel),
            onDismissAction = { confirmLogout = false },
        )
    }
    failure?.takeIf { current }?.let { rejected ->
        val seconds = rejected.retryAfterSeconds?.takeIf { it in 1L..31_536_000L }?.toInt()
        val message = when (rejected.loginReason) {
            Reason.COOLDOWN -> if (seconds == null) stringResource(R.string.elym_qq_login_cooldown)
                else pluralStringResource(R.plurals.elym_qq_login_retry_after, seconds, seconds)
            Reason.RATE_LIMITED -> if (seconds == null) stringResource(R.string.elym_qq_login_rate_limited)
                else pluralStringResource(R.plurals.elym_qq_login_rate_retry_after, seconds, seconds)
            Reason.STORAGE -> stringResource(R.string.elym_qq_login_state_unavailable)
            Reason.BUSY -> stringResource(R.string.elym_qq_login_busy)
            Reason.NOT_READY -> stringResource(R.string.elym_qq_login_not_ready)
            Reason.ACCESS_DENIED -> stringResource(R.string.elym_qq_login_access_denied)
            Reason.REJECTED -> stringResource(R.string.elym_qq_login_request_rejected)
            Reason.UNKNOWN -> stringResource(R.string.elym_qq_login_outcome_unknown)
            null -> stringResource(
                when {
                    page == AccountPage.Owner -> R.string.pa_owner_operation_failed
                    rejected.reason != PlatformUiFailure.InvalidBinding -> rejected.reason.label
                    settings == null -> R.string.qq_type_required
                    else -> rejected.reason.label
                },
            )
        }
        ElymDialog(
            onDismissRequest = { failure = null },
            message = message,
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = { failure = null },
        )
    }
}

@Composable
internal fun QqLoginQr(challenge: PlatformLoginChallenge, modifier: Modifier = Modifier, label: Int = R.string.elym_qq_login_qr) {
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
            .semanticsLabel(stringResource(label))) {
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
private fun PlatformStartupProgress(runtime: PlatformRuntimeState?, qq: Boolean) {
    val percent = runtime?.progressPercent?.coerceIn(0, 100)
    val stage = runtime.startupLabelRes(qq)
    PlatformCompactStartupBar(
        percent,
        Modifier.fillMaxWidth().semanticsLabel(stringResource(R.string.elym_platform_loading)),
    )
    Row(
        Modifier.fillMaxWidth().padding(top = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(stringResource(stage), Modifier.weight(3f), color = Ink,
            fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
            if (percent != null) {
                Text(stringResource(R.string.elym_progress_approx_percent, percent), color = Accent,
                    fontSize = 12.sp, fontWeight = FontWeight.Bold)
            }
        }
    }
    if (qq) {
        Text(stringResource(runtime.startupNoticeRes()), color = Muted, fontSize = 12.sp, lineHeight = 18.sp)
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
                .progressSemantics()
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

internal fun PlatformRuntimeState?.startupLabelRes(qq: Boolean = true): Int {
    if (!qq) return this?.phase?.platformLabel ?: R.string.elym_platform_starting
    return this?.startupStage?.labelRes ?: when (this?.phase) {
        PlatformRuntimePhase.PREPARING -> R.string.elym_qq_preparing
        PlatformRuntimePhase.CONNECTING -> R.string.elym_qq_connecting
        else -> R.string.elym_qq_stage_starting_guest
    }
}

internal fun PlatformRuntimeState?.startupNoticeRes(): Int {
    return if (this?.phase == PlatformRuntimePhase.CONNECTING) {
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

private val PlatformRuntimeState.isQqManualLoginWait: Boolean
    get() = phase == PlatformRuntimePhase.WAITING_FOR_LOGIN && progressPercent == null && loginChallenge == null

internal val PlatformConnectionState.statusLabel: Int get() = when (availability) {
    PlatformAvailability.NotInstalled -> R.string.elym_plugin_not_installed
    PlatformAvailability.Disabled -> R.string.elym_plugin_disabled
    PlatformAvailability.Restoring -> R.string.elym_plugin_restoring
    PlatformAvailability.Unavailable -> if (pluginId == WechatPluginId) R.string.wx_unavailable else R.string.elym_qq_unavailable
    PlatformAvailability.Active -> if (pluginId != QqPluginId) runtime?.phase.platformLabel else when (runtime?.phase) {
        null, PlatformRuntimePhase.STOPPED -> R.string.elym_qq_stopped
        PlatformRuntimePhase.PREPARING -> R.string.elym_qq_preparing
        PlatformRuntimePhase.STARTING -> R.string.elym_qq_starting
        PlatformRuntimePhase.WAITING_FOR_LOGIN -> if (pluginId == QqPluginId && runtime.isQqManualLoginWait) {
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
    PlatformUiFailure.LoginFailed -> R.string.elym_qq_login_failed
    PlatformUiFailure.InvalidBinding -> R.string.elym_qq_invalid_binding
    PlatformUiFailure.SettingsUnavailable -> R.string.elym_qq_settings_unavailable
    PlatformUiFailure.SettingsConflict -> R.string.elym_qq_settings_conflict
}

private val PlatformUiFailure.wechatLabel: Int get() = when (this) {
    PlatformUiFailure.UnauthorizedSession, PlatformUiFailure.PluginUnavailable -> R.string.wx_unavailable
    PlatformUiFailure.RuntimeFailure -> R.string.wx_failed
    PlatformUiFailure.LoginFailed, PlatformUiFailure.InvalidBinding -> R.string.wx_rejected
    PlatformUiFailure.SettingsUnavailable -> R.string.pa_unavailable
    PlatformUiFailure.SettingsConflict -> R.string.elym_failed
}

internal val PlatformRuntimePhase?.platformLabel: Int get() = when (this) {
        null, PlatformRuntimePhase.STOPPED -> R.string.elym_stopped
        PlatformRuntimePhase.PREPARING -> R.string.pa_preparing
        PlatformRuntimePhase.STARTING -> R.string.elym_platform_starting
        PlatformRuntimePhase.WAITING_FOR_LOGIN -> R.string.pa_waiting
        PlatformRuntimePhase.CONNECTING -> R.string.pa_connecting
        PlatformRuntimePhase.CONNECTED -> R.string.elym_qq_connected
        PlatformRuntimePhase.STOPPING -> R.string.elym_platform_stopping
        PlatformRuntimePhase.FAILED -> R.string.pa_failed
    }
