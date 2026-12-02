package com.elymbot.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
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
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.firstOrNull

internal enum class PluginTab(val title: Int) {
    Discover(R.string.elym_plugins_discover), Installed(R.string.elym_plugins_installed),
}

internal sealed interface PluginRefreshFeedback {
    data object Loading : PluginRefreshFeedback
    data class Success(val releaseCount: Int, val updateCount: Int) : PluginRefreshFeedback
    data class Cached(val releaseCount: Int) : PluginRefreshFeedback
    data class Failed(val reasonRes: Int) : PluginRefreshFeedback
}

internal fun resolvePluginRefreshFeedback(state: PluginManagementState?): PluginRefreshFeedback = when {
    state == null || state.directoryStatus == PluginDistributionStatus.Loading -> PluginRefreshFeedback.Loading
    state.trustConfigurationStatus == PluginTrustConfigurationStatus.NotConfigured ->
        PluginRefreshFeedback.Failed(R.string.elym_plugins_unconfigured)
    state.trustConfigurationStatus == PluginTrustConfigurationStatus.Invalid ->
        PluginRefreshFeedback.Failed(R.string.elym_plugins_trust_invalid)
    state.usingLastGoodDirectory ->
        PluginRefreshFeedback.Cached(state.releases.size)
    state.directoryStatus == PluginDistributionStatus.Ready ->
        PluginRefreshFeedback.Success(state.releases.size, state.availableUpdateCount)
    state.directoryStatus == PluginDistributionStatus.NetworkError ->
        PluginRefreshFeedback.Failed(R.string.elym_plugins_network_error)
    state.directoryStatus == PluginDistributionStatus.InvalidDirectory ->
        PluginRefreshFeedback.Failed(R.string.elym_plugins_directory_invalid)
    else -> PluginRefreshFeedback.Failed(R.string.elym_plugins_directory_missing)
}

@Composable
internal fun PluginsPage(
    model: ElymBotViewModel,
    state: PluginManagementState?,
    current: Boolean,
    footerClearance: Dp,
    tab: PluginTab,
    onTabChange: (PluginTab) -> Unit,
    onBack: (() -> Unit)?,
    onOpenPlugin: (String, PluginReleaseReference?) -> Unit,
) {
    var refreshing by remember { mutableStateOf(false) }
    var refreshFeedback by remember { mutableStateOf<PluginRefreshFeedback?>(null) }
    var refreshFeedbackSeq by remember { mutableIntStateOf(0) }
    val latestState = rememberUpdatedState(state)
    val browse = rememberScrollState()
    val reduced = LocalReducedMotion.current
    val directoryLoading = refreshing || state?.directoryStatus == PluginDistributionStatus.Loading
    val refreshable = state != null &&
        state.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready &&
        !directoryLoading
    val hasUpdates = state?.hasAvailableUpdates == true
    val updateBadgeDesc = stringResource(R.string.elym_plugin_update_badge)

    LaunchedEffect(refreshFeedbackSeq, refreshFeedback) {
        if (refreshFeedback != null) {
            delay(2800L)
            refreshFeedback = null
        }
    }

    fun triggerRefresh() {
        if (!current || !refreshable) return
        refreshing = true
        refreshFeedback = null
        model.perform {
            try {
                model.service.refreshPluginDirectory()
                val snapshot = model.service.pluginManagement.firstOrNull() ?: latestState.value
                val resolved = resolvePluginRefreshFeedback(snapshot)
                if (resolved !is PluginRefreshFeedback.Loading) {
                    refreshFeedback = resolved
                    refreshFeedbackSeq += 1
                }
            } finally {
                refreshing = false
            }
        }
    }

    Box(Modifier.fillMaxSize()) {
        PrimaryPage(
            R.string.elym_plugins,
            current,
            footerClearance,
            section = tab,
            onBack = onBack,
            canScrollBackward = { browse.canScrollBackward },
            isScrollInProgress = { browse.isScrollInProgress },
            action = if (tab == PluginTab.Discover) {
                {
                    RefreshRoundAction(
                        label = stringResource(R.string.elym_plugins_refresh),
                        spinning = directoryLoading,
                        enabled = refreshable,
                        onClick = ::triggerRefresh,
                    )
                }
            } else null,
            tags = {
                PluginTab.entries.forEach { item ->
                    TagChip(
                        label = stringResource(item.title),
                        selected = item == tab,
                        badgeDot = item == PluginTab.Installed && hasUpdates,
                        badgeDotDescription = if (item == PluginTab.Installed && hasUpdates) updateBadgeDesc else null,
                        onClick = { onTabChange(item) },
                    )
                }
            },
        ) { query, clearance ->
            val scroll = if (query == null) browse else key(query) { rememberScrollState() }
            Column(
                Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 18.dp)
                    .padding(top = clearance.calculateTopPadding(), bottom = clearance.calculateBottomPadding() + 12.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                when (tab) {
                    PluginTab.Discover -> {
                        val releases = state?.releases.orEmpty().filter {
                            query.matchesPageSearch(pluginName(it.reference.pluginId), it.reference.publisherId, it.reference.version)
                        }
                        if (releases.isEmpty() && query != null) {
                            EmptyMessage(stringResource(R.string.elym_no_search_results), R.drawable.elym_search)
                        } else if (releases.isEmpty()) {
                            val emptyLabel = state.directoryFailureLabel()
                                ?: if (directoryLoading) R.string.elym_plugins_loading else R.string.elym_plugins_empty_directory
                            EmptyMessage(stringResource(emptyLabel), R.drawable.elym_plugin) {
                                if (refreshable) {
                                    Action(stringResource(R.string.elym_plugins_refresh), ::triggerRefresh)
                                }
                            }
                        } else Group {
                            releases.forEachIndexed { index, release ->
                                if (index > 0) HorizontalDivider(color = Line)
                                val ref = release.reference
                                val installed = state?.installed.orEmpty().firstOrNull { it.pluginId == ref.pluginId }
                                val sameVersion = installed != null && installed.publisherId == ref.publisherId && installed.version == ref.version
                                val isUpdateOffer = installed?.availableUpdate == ref
                                val liveTransfer = state?.transferProgress?.get(ref)
                                val rowBadge = if (liveTransfer != null) {
                                    transferCompactBadge(liveTransfer)
                                } else {
                                    stringResource(
                                        when {
                                            sameVersion -> R.string.elym_plugins_installed
                                            isUpdateOffer -> R.string.elym_plugin_update_available
                                            !release.compatible -> R.string.elym_plugin_incompatible
                                            installed != null -> R.string.elym_plugin_compatible
                                            else -> R.string.elym_plugin_install
                                        },
                                    )
                                }
                                ListRow(
                                    pluginName(ref.pluginId),
                                    pluginIcon(ref.pluginId),
                                    { if (current) onOpenPlugin(ref.pluginId, ref) },
                                    subtitle = stringResource(R.string.elym_plugin_version, ref.version),
                                    badge = rowBadge,
                                    selected = liveTransfer == null && sameVersion,
                                    badgeDot = liveTransfer == null && isUpdateOffer,
                                    badgeDotDescription = if (liveTransfer == null && isUpdateOffer) updateBadgeDesc else null,
                                )
                            }
                        }
                    }
                    PluginTab.Installed -> {
                        val plugins = state?.installed.orEmpty().filter {
                            query.matchesPageSearch(pluginName(it.pluginId), it.publisherId, it.version)
                        }
                        if (plugins.isEmpty()) EmptyMessage(
                            stringResource(
                                when {
                                    query != null -> R.string.elym_no_search_results
                                    state?.restorationComplete != true -> R.string.elym_plugin_restoring
                                    else -> R.string.elym_no_plugins
                                },
                            ),
                            R.drawable.elym_plugin,
                        ) else Group {
                            plugins.forEachIndexed { index, installed ->
                                if (index > 0) HorizontalDivider(color = Line)
                                val hasUpdate = installed.availableUpdate != null
                                val liveTransfer = installed.availableUpdate?.let { state?.transferProgress?.get(it) }
                                    ?: state?.transferProgress?.entries?.firstOrNull { it.key.pluginId == installed.pluginId }?.value
                                ListRow(
                                    pluginName(installed.pluginId),
                                    pluginIcon(installed.pluginId),
                                    { if (current) onOpenPlugin(installed.pluginId, null) },
                                    subtitle = stringResource(R.string.elym_plugin_version, installed.version),
                                    badge = if (liveTransfer != null) {
                                        transferCompactBadge(liveTransfer)
                                    } else {
                                        stringResource(if (hasUpdate) R.string.elym_plugin_update_available else installed.statusLabel)
                                    },
                                    selected = liveTransfer == null && !hasUpdate && installed.availability == PluginRuntimeAvailability.Active,
                                    badgeDot = liveTransfer == null && hasUpdate,
                                    badgeDotDescription = if (liveTransfer == null && hasUpdate) updateBadgeDesc else null,
                                )
                            }
                        }
                    }
                }
            }
        }

        AnimatedVisibility(
            visible = current && refreshFeedback != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 18.dp)
                .padding(bottom = footerClearance + 14.dp),
            enter = if (reduced) {
                EnterTransition.None
            } else {
                slideInHorizontally(tween(320, easing = ElymBotMotion.SpringForwardEasing)) { it / 2 } +
                    fadeIn(tween(200, easing = ElymBotMotion.EaseEffects))
            },
            exit = if (reduced) {
                ExitTransition.None
            } else {
                slideOutHorizontally(tween(260, easing = ElymBotMotion.SmoothExitEasing)) { -it / 2 } +
                    fadeOut(tween(200, easing = ElymBotMotion.SmoothExitEasing))
            },
        ) {
            refreshFeedback?.let { feedback ->
                PluginRefreshFloatingToast(
                    feedback = feedback,
                    onDismiss = { refreshFeedback = null },
                )
            }
        }
    }
}

private enum class PluginDetailActionKind {
    Installing,
    Updating,
    Enabling,
    Disabling,
    Uninstalling,
}

private data class PluginShowcaseSpec(
    val icon: Int,
    val titleRes: Int,
    val summaryRes: Int,
)

private data class PluginPermissionSpec(
    val icon: Int,
    val titleRes: Int,
    val detailRes: Int,
)

private data class PluginStoreProfile(
    val categoryRes: Int,
    val introRes: Int,
    val showcases: List<PluginShowcaseSpec>,
    val permissions: List<PluginPermissionSpec>,
)

private fun pluginStoreProfile(pluginId: String): PluginStoreProfile? = when (pluginId) {
    QqPluginId -> PluginStoreProfile(
        categoryRes = R.string.elym_plugin_cat_platform,
        introRes = R.string.elym_plugin_qq_intro,
        showcases = listOf(
            PluginShowcaseSpec(R.drawable.elym_platform, R.string.elym_plugin_qq_shot1_title, R.string.elym_plugin_qq_shot1_desc),
            PluginShowcaseSpec(R.drawable.elym_sliders, R.string.elym_plugin_qq_shot2_title, R.string.elym_plugin_qq_shot2_desc),
        ),
        permissions = listOf(
            PluginPermissionSpec(R.drawable.elym_platform, R.string.elym_plugin_qq_perm1_title, R.string.elym_plugin_qq_perm1_desc),
            PluginPermissionSpec(R.drawable.elym_chat, R.string.elym_plugin_qq_perm2_title, R.string.elym_plugin_qq_perm2_desc),
            PluginPermissionSpec(R.drawable.elym_lock, R.string.elym_plugin_qq_perm3_title, R.string.elym_plugin_qq_perm3_desc),
        ),
    )
    "scheduled-tasks" -> PluginStoreProfile(
        categoryRes = R.string.elym_plugin_cat_automation,
        introRes = R.string.elym_plugin_tasks_intro,
        showcases = listOf(
            PluginShowcaseSpec(R.drawable.elym_clock, R.string.elym_plugin_tasks_shot1_title, R.string.elym_plugin_tasks_shot1_desc),
            PluginShowcaseSpec(R.drawable.elym_chat, R.string.elym_plugin_tasks_shot2_title, R.string.elym_plugin_tasks_shot2_desc),
        ),
        permissions = listOf(
            PluginPermissionSpec(R.drawable.elym_clock, R.string.elym_plugin_tasks_perm1_title, R.string.elym_plugin_tasks_perm1_desc),
            PluginPermissionSpec(R.drawable.elym_chat, R.string.elym_plugin_tasks_perm2_title, R.string.elym_plugin_tasks_perm2_desc),
            PluginPermissionSpec(R.drawable.elym_check, R.string.elym_plugin_tasks_perm3_title, R.string.elym_plugin_tasks_perm3_desc),
        ),
    )
    else -> null
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun PluginDetailPage(
    model: ElymBotViewModel,
    pluginId: String,
    releaseReference: PluginReleaseReference?,
    state: PluginManagementState?,
    current: Boolean,
    onBack: () -> Unit,
    onOpenQq: (() -> Unit)? = null,
    onOpenTasks: (() -> Unit)? = null,
) {
    var activeAction by remember(pluginId) { mutableStateOf<PluginDetailActionKind?>(null) }
    var activeTargetVersion by remember(pluginId) { mutableStateOf<String?>(null) }
    var failure by remember(pluginId) { mutableStateOf<PluginManagementFailure?>(null) }
    var lastRetry by remember(pluginId) { mutableStateOf<(() -> Unit)?>(null) }
    var confirmUninstall by remember(pluginId) { mutableStateOf(false) }
    var deleteData by remember(pluginId) { mutableStateOf(false) }

    val installedById = state?.installed.orEmpty().firstOrNull { it.pluginId == pluginId }
    val installedReference = installedById?.let { PluginReleaseReference(it.pluginId, it.publisherId, it.version) }
    val installed = installedById?.takeIf {
        releaseReference == null || releaseReference == installedReference || releaseReference == it.availableUpdate
    }
    val catalogReference = releaseReference ?: installed?.availableUpdate ?: installedReference
    val releases = state?.releases.orEmpty()
    val release = if (catalogReference != null) {
        releases.singleOrNull { it.reference == catalogReference }
    } else {
        releases.singleOrNull { it.reference.pluginId == pluginId }
    }
    val profile = remember(pluginId) { pluginStoreProfile(pluginId) }
    val name = pluginName(pluginId)
    val activeTransferEntry = state?.transferProgress?.entries?.firstOrNull { (ref, _) ->
        ref.pluginId == pluginId
    }
    val transferProgress = activeTransferEntry?.value
    val busy = activeAction != null || transferProgress != null
    val trustReady = state?.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready
    val reduced = LocalReducedMotion.current

    fun runAction(
        kind: PluginDetailActionKind,
        version: String? = null,
        request: suspend ElymBotUiService.() -> PluginManagementActionResult,
    ) {
        if (!current || activeAction != null || transferProgress != null) return
        activeAction = kind
        activeTargetVersion = version
        failure = null
        lastRetry = { runAction(kind, version, request) }
        model.perform {
            try {
                val result = model.service.request()
                if (result is PluginManagementActionResult.Rejected) {
                    failure = result.reason
                } else {
                    lastRetry = null
                }
            } finally {
                activeAction = null
                activeTargetVersion = null
            }
        }
    }

    val publisher = releaseReference?.publisherId ?: installed?.publisherId ?: release?.reference?.publisherId
    val categoryLabel = stringResource(profile?.categoryRes ?: R.string.elym_plugin_cat_general)
    val updateRef = installed?.availableUpdate?.takeIf { releaseReference == null || it == releaseReference }
    val quickEntry = if (installed?.availability == PluginRuntimeAvailability.Active) {
        when {
            pluginId == QqPluginId && onOpenQq != null ->
                Triple(R.string.elym_faq_open_qq, R.drawable.elym_platform, onOpenQq)
            pluginId == "scheduled-tasks" && onOpenTasks != null ->
                Triple(R.string.elym_faq_open_tasks, R.drawable.elym_clock, onOpenTasks)
            else -> null
        }
    } else null

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 5.dp, end = 18.dp, top = 8.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), onBack)
            Text(
                text = name,
                modifier = Modifier.weight(1f).semantics { heading() },
                color = Ink,
                fontSize = 22.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }

        if (installed == null && release == null) {
            Box(Modifier.fillMaxSize().padding(horizontal = 18.dp), contentAlignment = Alignment.Center) {
                EmptyMessage(stringResource(R.string.elym_plugin_not_found), R.drawable.elym_plugin) {
                    Action(stringResource(R.string.elym_back), onBack)
                }
            }
        } else {
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 18.dp)
                    .padding(top = 6.dp, bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                val heroShape = RoundedCornerShape(24.dp)
                Column(
                    Modifier
                        .fillMaxWidth()
                        .clip(heroShape)
                        .background(SurfaceColor)
                        .border(1.dp, Line.copy(alpha = 0.85f), heroShape)
                        .padding(18.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        PluginStoreEmblem(pluginId = pluginId)
                        Column(
                            Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = name,
                                color = Ink,
                                fontSize = 21.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            val meta = if (publisher != null) {
                                stringResource(R.string.elym_plugin_meta_line, publisher, categoryLabel)
                            } else {
                                categoryLabel
                            }
                            Text(
                                text = meta,
                                color = Muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Spacer(Modifier.height(2.dp))
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                val displayVersion = releaseReference?.version ?: installed?.version ?: release?.reference?.version
                                if (displayVersion != null) {
                                    Badge(stringResource(R.string.elym_plugin_version, displayVersion))
                                }
                                when {
                                    updateRef != null -> Badge(stringResource(R.string.elym_plugin_update_available))
                                    installed != null -> Badge(
                                        label = stringResource(installed.statusLabel),
                                        success = installed.availability == PluginRuntimeAvailability.Active,
                                    )
                                    release != null -> Badge(
                                        label = stringResource(
                                            if (release.compatible) R.string.elym_plugin_compatible else R.string.elym_plugin_incompatible,
                                        ),
                                        success = release.compatible,
                                    )
                                }
                            }
                        }
                    }

                    val progressVisible = activeAction != null || transferProgress != null
                    AnimatedVisibility(
                        visible = progressVisible,
                        enter = if (reduced) EnterTransition.None else fadeIn(tween(160)) + expandVertically(tween(220, easing = ElymBotMotion.SpringSnappyEasing)),
                        exit = if (reduced) ExitTransition.None else fadeOut(tween(140)) + shrinkVertically(tween(180)),
                    ) {
                        val effectiveKind = activeAction ?: if (installed != null) {
                            PluginDetailActionKind.Updating
                        } else {
                            PluginDetailActionKind.Installing
                        }
                        PluginActionProgressPanel(
                            kind = effectiveKind,
                            targetVersion = activeTargetVersion ?: activeTransferEntry?.key?.version,
                            transferProgress = transferProgress,
                        )
                    }

                    AnimatedVisibility(
                        visible = failure != null,
                        enter = if (reduced) EnterTransition.None else fadeIn(tween(160)) + expandVertically(tween(220, easing = ElymBotMotion.SpringSnappyEasing)),
                        exit = if (reduced) ExitTransition.None else fadeOut(tween(140)) + shrinkVertically(tween(180)),
                    ) {
                        failure?.let { reason ->
                            PluginInlineFailureBanner(
                                reason = reason,
                                onRetry = lastRetry?.takeIf { !busy },
                                onDismiss = { failure = null },
                            )
                        }
                    }

                    if (installedById == null && release != null) {
                        val canInstall = !busy && release.compatible && trustReady
                        val buttonLabel = when {
                            !release.compatible -> stringResource(R.string.elym_plugin_incompatible)
                            !trustReady -> stringResource(R.string.elym_plugins_unconfigured)
                            else -> stringResource(R.string.elym_plugin_install_version, release.reference.version)
                        }
                        PluginStorePrimaryButton(
                            label = buttonLabel,
                            primary = true,
                            enabled = canInstall,
                            onClick = {
                                runAction(PluginDetailActionKind.Installing, release.reference.version) {
                                    installPlugin(release.reference)
                                }
                            },
                        )
                    } else if (installed != null) {
                        if (updateRef != null) {
                            val canUpdate = !busy &&
                                installed.availability != PluginRuntimeAvailability.Restoring &&
                                !installed.cleanupPending &&
                                trustReady
                            PluginStorePrimaryButton(
                                label = stringResource(R.string.elym_plugin_update_version, updateRef.version),
                                primary = true,
                                enabled = canUpdate,
                                onClick = {
                                    runAction(PluginDetailActionKind.Updating, updateRef.version) {
                                        installPlugin(updateRef)
                                    }
                                },
                            )
                        }
                        if (quickEntry != null) {
                            PluginStorePrimaryButton(
                                label = stringResource(quickEntry.first),
                                primary = false,
                                icon = quickEntry.second,
                                enabled = !busy,
                                onClick = quickEntry.third,
                            )
                        }
                        HorizontalDivider(color = Line.copy(alpha = 0.8f))
                        val canToggle = !busy &&
                            installed.availability != PluginRuntimeAvailability.Restoring &&
                            !installed.cleanupPending
                        val checked = installed.enabled && installed.availability != PluginRuntimeAvailability.Unavailable
                        Row(
                            Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Text(
                                    text = stringResource(R.string.elym_plugin_enable_toggle),
                                    color = Ink,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = stringResource(installed.statusLabel),
                                    color = Muted,
                                    fontSize = 12.sp,
                                )
                            }
                            RightAlignedSwitch(
                                checked = checked,
                                onCheckedChange = { enable ->
                                    if (enable) {
                                        runAction(PluginDetailActionKind.Enabling) { enablePlugin(installed.pluginId) }
                                    } else {
                                        runAction(PluginDetailActionKind.Disabling) { disablePlugin(installed.pluginId) }
                                    }
                                },
                                enabled = canToggle,
                            )
                        }
                    }
                }

                if (profile != null && profile.showcases.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        profile.showcases.forEachIndexed { index, spec ->
                            PluginShowcaseCard(
                                spec = spec,
                                accentShift = index % 2 == 1,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    }
                }

                if (profile != null) {
                    Section(stringResource(R.string.elym_plugin_section_intro)) {
                        Text(
                            text = stringResource(profile.introRes),
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                            color = Ink,
                            fontSize = 14.sp,
                            lineHeight = 22.sp,
                        )
                    }
                }

                Section(stringResource(R.string.elym_plugin_section_info)) {
                    val infoRows = buildList<Pair<String, String>> {
                        if (publisher != null) {
                            add(stringResource(R.string.elym_plugin_info_publisher) to publisher)
                        }
                        if (installed != null) {
                            add(
                                stringResource(R.string.elym_plugin_info_installed_version) to
                                    stringResource(R.string.elym_plugin_version, installed.version),
                            )
                            add(
                                stringResource(R.string.elym_plugin_info_runtime_status) to
                                    stringResource(installed.statusLabel),
                            )
                        }
                        if (release != null) {
                            add(
                                stringResource(R.string.elym_plugin_info_catalog_version) to
                                    stringResource(R.string.elym_plugin_version, release.reference.version),
                            )
                            add(
                                stringResource(R.string.elym_plugin_info_compatibility) to
                                    stringResource(
                                        if (release.compatible) R.string.elym_plugin_compatible else R.string.elym_plugin_incompatible,
                                    ),
                            )
                        }
                        add(stringResource(R.string.elym_plugin_info_id) to pluginId)
                    }
                    infoRows.forEachIndexed { index, (k, v) ->
                        if (index > 0) HorizontalDivider(color = Line)
                        PluginInfoPairRow(label = k, value = v)
                    }
                }

                if (profile != null && profile.permissions.isNotEmpty()) {
                    Section(stringResource(R.string.elym_plugin_section_permissions)) {
                        profile.permissions.forEachIndexed { index, perm ->
                            if (index > 0) HorizontalDivider(color = Line)
                            PluginPermissionRow(spec = perm)
                        }
                    }
                }

                if (installed != null) {
                    val canUninstall = !busy && installed.availability != PluginRuntimeAvailability.Restoring
                    val shape = RoundedCornerShape(22.dp)
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .clip(shape)
                            .background(SurfaceColor)
                            .border(1.dp, Danger.copy(alpha = 0.28f), shape)
                            .clickable(
                                enabled = canUninstall,
                                role = Role.Button,
                                onClick = {
                                    deleteData = false
                                    confirmUninstall = true
                                },
                            )
                            .padding(horizontal = 16.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.elym_plugin_uninstall),
                            color = if (canUninstall) Danger else Muted.copy(alpha = 0.55f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }
    }

    if (confirmUninstall && installed != null && current) {
        val dismiss = { confirmUninstall = false }
        Sheet(stringResource(R.string.elym_plugin_uninstall), dismiss) {
            Group {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Box(
                        Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Soft),
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(painterResource(pluginIcon(installed.pluginId)), null, Modifier.size(19.dp), tint = Accent)
                    }
                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(name, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Bold)
                        Text(
                            stringResource(R.string.elym_plugin_version, installed.version),
                            color = Muted,
                            fontSize = 12.sp,
                        )
                    }
                }
                HorizontalDivider(color = Line)
                Row(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .clickable { deleteData = !deleteData }
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = stringResource(R.string.elym_plugin_clear_data),
                        color = Ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    RightAlignedSwitch(
                        checked = deleteData,
                        onCheckedChange = { deleteData = it },
                        modifier = Modifier.semanticsLabel(stringResource(R.string.elym_plugin_clear_data)),
                    )
                }
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Action(
                    label = stringResource(R.string.elym_plugin_uninstall),
                    onClick = {
                        val clear = deleteData
                        confirmUninstall = false
                        runAction(PluginDetailActionKind.Uninstalling) {
                            uninstallPlugin(installed.pluginId, clear)
                        }
                    },
                    danger = true,
                    enabled = !busy,
                )
                Action(stringResource(R.string.elym_cancel), dismiss)
            }
        }
    }
}

@Composable
private fun RefreshRoundAction(
    label: String,
    spinning: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val rotation = if (spinning && !reduced) {
        val transition = rememberInfiniteTransition(label = "Plugin refresh spin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Refresh icon angle",
        ).value
    } else {
        0f
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.88f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "RefreshRoundAction press",
    )
    Box(
        Modifier
            .graphicsLayer { val s = scale.value; scaleX = s; scaleY = s }
            .size(48.dp)
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                onClickLabel = label,
                onClick = onClick,
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(
            id = R.drawable.elym_refresh,
            modifier = Modifier.graphicsLayer { rotationZ = rotation },
            color = when {
                spinning -> Accent
                !enabled -> Muted.copy(alpha = 0.5f)
                else -> Ink
            },
        )
    }
}

@Composable
private fun PluginRefreshFloatingToast(
    feedback: PluginRefreshFeedback,
    onDismiss: () -> Unit,
) {
    val tint: Color
    val borderColor: Color
    val icon: Int
    val message: String
    when (feedback) {
        PluginRefreshFeedback.Loading -> return
        is PluginRefreshFeedback.Success -> {
            tint = ElymColors.success
            borderColor = ElymColors.success.copy(alpha = 0.28f)
            icon = R.drawable.elym_check
            message = when {
                feedback.updateCount > 0 ->
                    stringResource(R.string.elym_plugins_refresh_updates, feedback.updateCount)
                feedback.releaseCount > 0 ->
                    stringResource(R.string.elym_plugins_refresh_ok_count, feedback.releaseCount)
                else ->
                    stringResource(R.string.elym_plugins_refresh_ok_empty)
            }
        }
        is PluginRefreshFeedback.Cached -> {
            tint = ElymColors.warning
            borderColor = ElymColors.warning.copy(alpha = 0.30f)
            icon = R.drawable.elym_info
            message = stringResource(R.string.elym_plugins_refresh_cached_count, feedback.releaseCount)
        }
        is PluginRefreshFeedback.Failed -> {
            tint = Danger
            borderColor = Danger.copy(alpha = 0.30f)
            icon = R.drawable.elym_info
            message = stringResource(feedback.reasonRes)
        }
    }

    Surface(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .clickable(onClick = onDismiss),
        shape = CircleShape,
        color = SurfaceColor,
        border = BorderStroke(1.dp, borderColor),
        shadowElevation = 5.dp,
    ) {
        Row(
            Modifier.padding(horizontal = 15.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(painterResource(icon), null, Modifier.size(16.dp), tint = tint)
            Text(
                text = message,
                color = Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun PluginStoreEmblem(pluginId: String) {
    val shape = RoundedCornerShape(20.dp)
    val gradient = Brush.linearGradient(
        colors = listOf(Soft, ElymColors.surfaceHigh),
        start = Offset(0f, 0f),
        end = Offset(180f, 180f),
    )
    Box(
        Modifier
            .size(72.dp)
            .clip(shape)
            .background(gradient)
            .border(1.dp, Accent.copy(alpha = 0.16f), shape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(pluginIcon(pluginId)),
            contentDescription = null,
            modifier = Modifier.size(34.dp),
            tint = Accent,
        )
    }
}

@Composable
private fun PluginActionProgressPanel(
    kind: PluginDetailActionKind,
    targetVersion: String?,
    transferProgress: ArtifactTransferProgress? = null,
) {
    val reduced = LocalReducedMotion.current
    val shape = RoundedCornerShape(16.dp)
    val isUpdate = kind == PluginDetailActionKind.Updating
    val isTransferAction = kind == PluginDetailActionKind.Installing || kind == PluginDetailActionKind.Updating
    val activeTransfer = transferProgress?.takeIf { isTransferAction }
    val labelRes = activeTransfer?.phaseLabelRes(isUpdate = isUpdate) ?: when (kind) {
        PluginDetailActionKind.Installing -> R.string.elym_plugin_progress_installing
        PluginDetailActionKind.Updating -> R.string.elym_plugin_progress_updating
        PluginDetailActionKind.Enabling -> R.string.elym_plugin_progress_enabling
        PluginDetailActionKind.Disabling -> R.string.elym_plugin_progress_disabling
        PluginDetailActionKind.Uninstalling -> R.string.elym_plugin_progress_uninstalling
    }
    val percent = activeTransfer?.takeIf { it.phase == ArtifactTransferPhase.Downloading }?.percentage
    val animatedFraction by animateFloatAsState(
        targetValue = (percent ?: 0) / 100f,
        animationSpec = if (reduced) snap() else tween(160),
        label = "Plugin transfer progress",
    )
    val byteSummary = activeTransfer?.takeIf { it.phase == ArtifactTransferPhase.Downloading }?.byteSummaryText()
    val rightTag = when {
        percent != null -> stringResource(R.string.elym_progress_percent, percent)
        activeTransfer != null && activeTransfer.phase != ArtifactTransferPhase.Downloading ->
            stringResource(R.string.elym_progress_percent, 100)
        targetVersion != null -> stringResource(R.string.elym_plugin_version, targetVersion)
        else -> null
    }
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
                text = stringResource(labelRes),
                color = Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.weight(1f),
            )
            if (rightTag != null) {
                Text(
                    text = rightTag,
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
        val footerText = listOfNotNull(
            byteSummary,
            targetVersion?.takeIf { percent != null || activeTransfer != null }?.let {
                stringResource(R.string.elym_plugin_version, it)
            },
        ).joinToString(" · ")
        if (footerText.isNotEmpty()) {
            Text(
                text = footerText,
                color = Muted,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun transferCompactBadge(progress: ArtifactTransferProgress): String = when (progress.phase) {
    ArtifactTransferPhase.Downloading -> {
        val percent = progress.percentage
        if (percent != null) stringResource(R.string.elym_transfer_badge_percent, percent)
        else stringResource(R.string.elym_transfer_badge_downloading)
    }
    ArtifactTransferPhase.Verifying -> stringResource(R.string.elym_transfer_badge_verifying)
    ArtifactTransferPhase.Installing -> stringResource(R.string.elym_transfer_badge_installing)
}

internal fun ArtifactTransferProgress.phaseLabelRes(isUpdate: Boolean = false): Int = when (phase) {
    ArtifactTransferPhase.Downloading ->
        if (resumed) R.string.elym_transfer_resuming else R.string.elym_transfer_downloading
    ArtifactTransferPhase.Verifying -> R.string.elym_transfer_verifying
    ArtifactTransferPhase.Installing ->
        if (isUpdate) R.string.elym_plugin_progress_updating_install else R.string.elym_transfer_installing
}

internal fun ArtifactTransferProgress.byteSummaryText(): String? {
    val downloaded = downloadedBytes.coerceAtLeast(0L)
    val total = totalBytes?.takeIf { it > 0L }
    return when {
        total != null -> "${formatTransferBytes(downloaded)} / ${formatTransferBytes(total)}"
        downloaded > 0L -> formatTransferBytes(downloaded)
        else -> null
    }
}

internal fun formatTransferBytes(bytes: Long): String {
    val safe = bytes.coerceAtLeast(0L)
    val kb = 1024.0
    val mb = kb * 1024.0
    val gb = mb * 1024.0
    return when {
        safe >= gb -> String.format(Locale.US, "%.2f GB", safe / gb)
        safe >= mb -> String.format(Locale.US, "%.1f MB", safe / mb)
        safe >= kb -> String.format(Locale.US, "%.0f KB", safe / kb)
        else -> "$safe B"
    }
}

@Composable
private fun PluginInlineFailureBanner(
    reason: PluginManagementFailure,
    onRetry: (() -> Unit)?,
    onDismiss: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Danger.copy(alpha = 0.10f))
            .border(1.dp, Danger.copy(alpha = 0.28f), shape)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(R.drawable.elym_info), null, Modifier.size(18.dp), tint = Danger)
        Text(
            text = stringResource(reason.label),
            color = Danger,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            modifier = Modifier.weight(1f),
        )
        if (onRetry != null) {
            Text(
                text = stringResource(R.string.elym_retry),
                color = Accent,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier
                    .clip(CircleShape)
                    .clickable(onClick = onRetry)
                    .padding(horizontal = 8.dp, vertical = 4.dp),
            )
        }
        Box(
            Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(onClick = onDismiss)
                .semanticsLabel(stringResource(R.string.elym_close)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(R.drawable.elym_close), null, Modifier.size(15.dp), tint = Danger)
        }
    }
}

@Composable
private fun PluginStorePrimaryButton(
    label: String,
    primary: Boolean,
    enabled: Boolean,
    icon: Int? = null,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.97f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Store CTA press",
    )
    val shape = RoundedCornerShape(16.dp)
    val bg = if (primary) Accent else Soft
    val fg = if (primary) AccentInk else Accent
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .graphicsLayer { val s = scale.value; scaleX = s; scaleY = s }
            .clip(shape)
            .background(bg.copy(alpha = if (enabled) 1f else 0.48f))
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = fg)
            Spacer(Modifier.width(8.dp))
        }
        Text(
            text = label,
            color = fg,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PluginShowcaseCard(
    spec: PluginShowcaseSpec,
    accentShift: Boolean,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(18.dp)
    val ringColor = Accent.copy(alpha = 0.11f)
    val bg = Brush.linearGradient(
        colors = if (accentShift) listOf(ElymColors.surfaceHigh, SurfaceColor) else listOf(Soft.copy(alpha = 0.72f), SurfaceColor),
    )
    Box(
        modifier
            .heightIn(min = 116.dp)
            .clip(shape)
            .background(bg)
            .border(1.dp, Line.copy(alpha = 0.85f), shape),
    ) {
        Canvas(Modifier.matchParentSize()) {
            val center = if (accentShift) Offset(size.width * 0.9f, size.height * 0.15f) else Offset(size.width * 0.88f, size.height * 0.85f)
            drawCircle(ringColor, radius = size.minDimension * 0.46f, center = center, style = Stroke(width = 1.dp.toPx()))
            drawCircle(ringColor, radius = size.minDimension * 0.72f, center = center, style = Stroke(width = 1.dp.toPx()))
        }
        Column(
            Modifier.fillMaxWidth().padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .size(32.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .background(SurfaceColor.copy(alpha = 0.92f))
                    .border(1.dp, Line.copy(alpha = 0.75f), RoundedCornerShape(10.dp)),
                contentAlignment = Alignment.Center,
            ) {
                Icon(painterResource(spec.icon), null, Modifier.size(17.dp), tint = Accent)
            }
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text(
                    text = stringResource(spec.titleRes),
                    color = Ink,
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = stringResource(spec.summaryRes),
                    color = Muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun PluginInfoPairRow(label: String, value: String) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 13.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text(
            text = label,
            color = Muted,
            fontSize = 13.sp,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = value,
            color = Ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PluginPermissionRow(spec: PluginPermissionSpec) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 14.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Box(
            Modifier.size(32.dp).clip(RoundedCornerShape(10.dp)).background(Soft),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(spec.icon), null, Modifier.size(16.dp), tint = Accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = stringResource(spec.titleRes),
                color = Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(spec.detailRes),
                color = Muted,
                fontSize = 12.sp,
                lineHeight = 18.sp,
            )
        }
    }
}

@Composable
private fun pluginName(id: String): String = when (id) {
    "scheduled-tasks" -> stringResource(R.string.elym_scheduled_tasks)
    QqPluginId -> stringResource(R.string.elym_plugin_qq)
    else -> id
}

private fun pluginIcon(id: String): Int = when (id) {
    "scheduled-tasks" -> R.drawable.elym_clock
    QqPluginId -> R.drawable.elym_platform
    else -> R.drawable.elym_plugin
}

private fun PluginManagementState?.directoryFailureLabel(): Int? = when {
    this == null || directoryStatus == PluginDistributionStatus.Loading -> null
    trustConfigurationStatus == PluginTrustConfigurationStatus.NotConfigured -> R.string.elym_plugins_unconfigured
    trustConfigurationStatus == PluginTrustConfigurationStatus.Invalid -> R.string.elym_plugins_trust_invalid
    directoryStatus == PluginDistributionStatus.NetworkError -> R.string.elym_plugins_network_error
    directoryStatus == PluginDistributionStatus.InvalidDirectory -> R.string.elym_plugins_directory_invalid
    directoryStatus == PluginDistributionStatus.DirectoryMissing -> R.string.elym_plugins_directory_missing
    else -> null
}

private val InstalledPluginSummary.statusLabel: Int get() = when {
    cleanupPending -> R.string.elym_plugin_cleanup_pending
    availability == PluginRuntimeAvailability.Restoring -> R.string.elym_plugin_restoring
    availability == PluginRuntimeAvailability.Active -> R.string.elym_plugin_active
    availability == PluginRuntimeAvailability.Disabled -> R.string.elym_plugin_disabled
    else -> R.string.elym_plugin_unavailable
}

private val PluginManagementFailure.label: Int get() = when (this) {
    PluginManagementFailure.TrustNotConfigured -> R.string.elym_plugins_unconfigured
    PluginManagementFailure.DirectoryUnavailable -> R.string.elym_plugins_directory_missing
    PluginManagementFailure.ReleaseNotVerified -> R.string.elym_plugins_directory_invalid
    PluginManagementFailure.IncompatibleRelease -> R.string.elym_plugin_incompatible
    PluginManagementFailure.PluginNotInstalled -> R.string.elym_plugin_not_installed
    PluginManagementFailure.RuntimeUnavailable -> R.string.elym_plugin_unavailable
    PluginManagementFailure.InstallFailed -> R.string.elym_plugin_install_failed
    PluginManagementFailure.UninstallCleanupPending -> R.string.elym_plugin_cleanup_pending
}
