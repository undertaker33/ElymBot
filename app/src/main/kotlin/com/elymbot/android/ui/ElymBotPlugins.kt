package com.elymbot.android.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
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
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import com.elymbot.android.R
import com.elymbot.android.runtime.pluginpackage.comparePluginVersionPrecedence
import com.elymbot.android.runtime.pluginpackage.isPluginVersionNewer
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

internal data class PluginCatalogIdentity(
    val publisherId: String,
    val pluginId: String,
)

internal data class PluginDiscoverGroup(
    val identity: PluginCatalogIdentity,
    val releases: List<PluginReleaseOption>,
    val installed: InstalledPluginSummary?,
    val compatibleUpdate: PluginReleaseOption?,
    val latestCompatible: PluginReleaseOption?,
    val latestRelease: PluginReleaseOption,
    val defaultSelection: PluginReleaseOption,
)

internal data class PluginDetailVersionItem(
    val version: String,
    val release: PluginReleaseOption?,
    val isInstalled: Boolean,
    val isCompatibleUpdate: Boolean,
    val packageSizeBytes: Long? = null,
)

internal fun requiresQqInstallRiskPrompt(
    pluginId: String,
    primaryActionKind: PluginDetailPrimaryActionKind,
): Boolean = pluginId == QqPluginId && primaryActionKind == PluginDetailPrimaryActionKind.Install

internal enum class PluginDetailPrimaryActionKind {
    Install,
    Update,
    Incompatible,
    None,
}

internal data class PluginDetailVersionPresentation(
    val selected: PluginDetailVersionItem,
    val compatible: Boolean?,
    val requiresHostUpdate: Boolean,
    val minHostVersionCode: Long?,
    val minHostVersionName: String?,
    val primaryActionKind: PluginDetailPrimaryActionKind,
    val primaryActionEnabled: Boolean,
    val transferProgress: ArtifactTransferProgress?,
)

private fun comparePluginVersionsDescending(leftVersion: String, rightVersion: String): Int {
    val precedence = comparePluginVersionPrecedence(rightVersion, leftVersion)
    if (precedence != null) return precedence.takeIf { it != 0 } ?: rightVersion.compareTo(leftVersion)
    val leftHasPrecedence = comparePluginVersionPrecedence(leftVersion, leftVersion) != null
    val rightHasPrecedence = comparePluginVersionPrecedence(rightVersion, rightVersion) != null
    return rightHasPrecedence.compareTo(leftHasPrecedence).takeIf { it != 0 }
        ?: rightVersion.compareTo(leftVersion)
}

internal fun groupPluginDiscoverReleases(state: PluginManagementState?): List<PluginDiscoverGroup> {
    val allReleases = state?.releases.orEmpty()
    if (allReleases.isEmpty()) return emptyList()
    val installedList = state?.installed.orEmpty()
    val trustReady = state?.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready
    val grouped = LinkedHashMap<PluginCatalogIdentity, MutableList<PluginReleaseOption>>()
    for (release in allReleases) {
        val key = PluginCatalogIdentity(release.reference.publisherId, release.reference.pluginId)
        grouped.getOrPut(key) { mutableListOf() }.add(release)
    }
    return grouped.map { (identity, rawReleases) ->
        val sorted = rawReleases.sortedWith { left, right ->
            comparePluginVersionsDescending(left.reference.version, right.reference.version)
        }
        val installed = installedList.firstOrNull {
            it.publisherId == identity.publisherId && it.pluginId == identity.pluginId
        }
        val compatibleUpdate = installed?.availableUpdate?.let { updateRef ->
            sorted.firstOrNull { it.reference == updateRef && it.compatible }
        } ?: if (installed != null && trustReady) {
            sorted.firstOrNull { it.compatible && isPluginVersionNewer(installed.version, it.reference.version) }
        } else {
            null
        }
        val latestCompatible = sorted.firstOrNull { it.compatible }
        val latestRelease = sorted.first()
        val installedRelease = installed?.let { current ->
            sorted.firstOrNull { it.reference.version == current.version }
        }
        val defaultSelection = compatibleUpdate ?: installedRelease ?: latestCompatible ?: latestRelease
        PluginDiscoverGroup(
            identity = identity,
            releases = sorted,
            installed = installed,
            compatibleUpdate = compatibleUpdate,
            latestCompatible = latestCompatible,
            latestRelease = latestRelease,
            defaultSelection = defaultSelection,
        )
    }
}

internal fun resolvePluginDetailVersions(
    pluginId: String,
    publisherId: String?,
    state: PluginManagementState?,
): Pair<List<PluginDetailVersionItem>, InstalledPluginSummary?> {
    val installedList = state?.installed.orEmpty()
    val allReleases = state?.releases.orEmpty()
    val installed = if (publisherId != null) {
        installedList.firstOrNull { it.pluginId == pluginId && it.publisherId == publisherId }
    } else {
        installedList.firstOrNull { it.pluginId == pluginId }
    }
    val effectivePublisherId = publisherId
        ?: installed?.publisherId
        ?: allReleases.firstOrNull { it.reference.pluginId == pluginId }?.reference?.publisherId
    val matchingReleases = allReleases
        .filter { release ->
            release.reference.pluginId == pluginId &&
                (effectivePublisherId == null || release.reference.publisherId == effectivePublisherId)
        }
        .sortedWith { left, right ->
            comparePluginVersionsDescending(left.reference.version, right.reference.version)
        }
    val trustReady = state?.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready
    val items = matchingReleases.map { release ->
        val isInstalled = installed != null &&
            installed.publisherId == release.reference.publisherId &&
            installed.version == release.reference.version
        val isCompatibleUpdate = installed != null &&
            installed.publisherId == release.reference.publisherId &&
            trustReady &&
            release.compatible &&
            isPluginVersionNewer(installed.version, release.reference.version)
        PluginDetailVersionItem(
            version = release.reference.version,
            release = release,
            isInstalled = isInstalled,
            isCompatibleUpdate = isCompatibleUpdate,
            packageSizeBytes = release.packageSizeBytes,
        )
    }.toMutableList()
    if (installed != null && items.none { it.isInstalled }) {
        items.add(
            PluginDetailVersionItem(
                version = installed.version,
                release = null,
                isInstalled = true,
                isCompatibleUpdate = false,
            ),
        )
        items.sortWith { left, right -> comparePluginVersionsDescending(left.version, right.version) }
    }
    return items.toList() to installed
}

internal fun resolveDefaultPluginDetailVersion(
    versions: List<PluginDetailVersionItem>,
): PluginDetailVersionItem? =
    versions.firstOrNull { it.isCompatibleUpdate }
        ?: versions.firstOrNull { it.isInstalled }
        ?: versions.firstOrNull { it.release?.compatible == true }
        ?: versions.firstOrNull()

internal fun resolvePluginDetailVersionPresentation(
    selected: PluginDetailVersionItem,
    installed: InstalledPluginSummary?,
    installedById: InstalledPluginSummary?,
    state: PluginManagementState?,
    busy: Boolean,
): PluginDetailVersionPresentation {
    val release = selected.release
    val trustReady = state?.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready
    val transferProgress = release?.reference?.let { state?.transferProgress?.get(it) }
    val activeInstalled = installed ?: installedById
    val runtimeReadyForMutation = activeInstalled == null ||
        (activeInstalled.availability != PluginRuntimeAvailability.Restoring && !activeInstalled.cleanupPending)
    val (actionKind, actionEnabled) = when {
        release == null -> PluginDetailPrimaryActionKind.None to false
        !release.compatible -> PluginDetailPrimaryActionKind.Incompatible to false
        selected.isInstalled -> PluginDetailPrimaryActionKind.None to false
        activeInstalled == null -> PluginDetailPrimaryActionKind.Install to (!busy && trustReady)
        installed != null && isPluginVersionNewer(installed.version, release.reference.version) ->
            PluginDetailPrimaryActionKind.Update to (!busy && runtimeReadyForMutation && trustReady)
        else -> PluginDetailPrimaryActionKind.None to false
    }
    return PluginDetailVersionPresentation(
        selected = selected,
        compatible = release?.compatible,
        requiresHostUpdate = release?.requiresHostUpdate == true,
        minHostVersionCode = release?.minHostVersionCode,
        minHostVersionName = release?.minHostVersionName,
        primaryActionKind = actionKind,
        primaryActionEnabled = actionEnabled,
        transferProgress = transferProgress,
    )
}

internal fun resolvePluginRefreshFeedback(state: PluginManagementState?): PluginRefreshFeedback = when {
    state == null || state.directoryStatus == PluginDistributionStatus.Loading -> PluginRefreshFeedback.Loading
    state.trustConfigurationStatus == PluginTrustConfigurationStatus.NotConfigured ->
        PluginRefreshFeedback.Failed(R.string.elym_plugins_unconfigured)
    state.trustConfigurationStatus == PluginTrustConfigurationStatus.Invalid ->
        PluginRefreshFeedback.Failed(R.string.elym_plugins_trust_invalid)
    state.usingLastGoodDirectory ->
        PluginRefreshFeedback.Cached(groupPluginDiscoverReleases(state).size)
    state.directoryStatus == PluginDistributionStatus.Ready ->
        PluginRefreshFeedback.Success(groupPluginDiscoverReleases(state).size, state.availableUpdateCount)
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
    onOpenPlugin: (String, String?) -> Unit,
    platformConnections: List<PlatformConnectionState> = emptyList(),
    sessionId: String? = null,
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
                        val groups = groupPluginDiscoverReleases(state).filter { group ->
                            val fields = buildList {
                                add(pluginName(group.identity.pluginId))
                                add(group.identity.pluginId)
                                add(group.identity.publisherId)
                                group.releases.forEach { add(it.reference.version) }
                            }
                            query.matchesPageSearch(*fields.toTypedArray())
                        }
                        if (groups.isEmpty() && query != null) {
                            EmptyMessage(stringResource(R.string.elym_no_search_results), R.drawable.elym_search)
                        } else if (groups.isEmpty()) {
                            val emptyLabel = state.directoryFailureLabel()
                                ?: if (directoryLoading) R.string.elym_plugins_loading else R.string.elym_plugins_empty_directory
                            EmptyMessage(stringResource(emptyLabel), R.drawable.elym_plugin) {
                                if (refreshable) {
                                    Action(stringResource(R.string.elym_plugins_refresh), ::triggerRefresh)
                                }
                            }
                        } else Group {
                            groups.forEachIndexed { index, group ->
                                if (index > 0) HorizontalDivider(color = Line)
                                val identity = group.identity
                                val liveTransferEntry = state?.transferProgress?.entries?.firstOrNull { (ref, _) ->
                                    ref.publisherId == identity.publisherId && ref.pluginId == identity.pluginId
                                }
                                val liveTransfer = liveTransferEntry?.value
                                val hasCompatibleUpdate = group.compatibleUpdate != null
                                val displayVersion = liveTransferEntry?.key?.version
                                    ?: group.compatibleUpdate?.reference?.version
                                    ?: group.installed?.version
                                    ?: group.latestCompatible?.reference?.version
                                    ?: group.latestRelease.reference.version
                                val rowBadge = if (liveTransfer != null) {
                                    transferCompactBadge(liveTransfer)
                                } else {
                                    stringResource(
                                        when {
                                            hasCompatibleUpdate -> R.string.elym_plugin_update_available
                                            group.installed != null -> R.string.elym_plugins_installed
                                            group.latestCompatible != null -> R.string.elym_plugin_install
                                            else -> R.string.elym_plugin_incompatible
                                        },
                                    )
                                }
                                ListRow(
                                    pluginName(identity.pluginId),
                                    pluginIcon(identity.pluginId),
                                    { if (current) onOpenPlugin(identity.pluginId, identity.publisherId) },
                                    subtitle = stringResource(R.string.elym_plugin_version, displayVersion),
                                    badge = rowBadge,
                                    selected = liveTransfer == null && !hasCompatibleUpdate && group.installed != null,
                                    badgeDot = liveTransfer == null && hasCompatibleUpdate,
                                    badgeDotDescription = if (liveTransfer == null && hasCompatibleUpdate) updateBadgeDesc else null,
                                )
                            }
                        }
                    }
                    PluginTab.Installed -> {
                        val platforms = platformConnections.associateBy { it.pluginId }
                        val configs = state?.installed.orEmpty().filter {
                            it.enabled && it.availability == PluginRuntimeAvailability.Active && !it.cleanupPending
                        }.associate { plugin ->
                            plugin.pluginId to key(plugin.pluginId) { pluginConfigurationState(model, sessionId, plugin.pluginId) }
                        }
                        val plugins = state?.installed.orEmpty().filter {
                            query.matchesPageSearch(
                                pluginName(it.pluginId), it.pluginId, it.publisherId, it.version,
                                configs[it.pluginId]?.configurationTitle().orEmpty(),
                            )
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
                        ) else {
                            val (platformPlugins, others) = plugins.partition { it.pluginId in platforms }
                            for ((title, group) in listOf(
                                R.string.elym_plugins_installed to others,
                                R.string.pc_platform_plugins to platformPlugins,
                            )) {
                                if (group.isEmpty()) continue
                                Section(stringResource(title)) {
                                    group.forEachIndexed { index, installed ->
                                        if (index > 0) HorizontalDivider(color = Line)
                                        val hasUpdate = installed.availableUpdate != null
                                        val liveTransfer = installed.availableUpdate?.let { state?.transferProgress?.get(it) }
                                            ?: state?.transferProgress?.entries?.firstOrNull {
                                                it.key.publisherId == installed.publisherId && it.key.pluginId == installed.pluginId
                                            }?.value
                                        val connection = platforms[installed.pluginId]
                                        val config = configs[installed.pluginId]
                                        ListRow(
                                            if (connection != null) platformDisplayName(installed.pluginId) else pluginName(installed.pluginId),
                                            if (connection != null) R.drawable.elym_plugin else pluginIcon(installed.pluginId),
                                            { if (current) onOpenPlugin(installed.pluginId, installed.publisherId) },
                                            subtitle = if (connection == null) config?.configurationSummary() ?: stringResource(R.string.elym_plugin_version, installed.version) else null,
                                            badge = if (liveTransfer != null) {
                                                transferCompactBadge(liveTransfer)
                                            } else {
                                                stringResource(when {
                                                    hasUpdate -> R.string.elym_plugin_update_available
                                                    connection?.availability == PlatformAvailability.Active -> connection.runtime?.phase.platformLabel
                                                    else -> installed.statusLabel
                                                })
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

private data class PluginDetailActionFailure(
    val reason: PluginManagementFailure,
    val kind: PluginDetailActionKind,
    val request: suspend ElymBotUiService.() -> PluginManagementActionResult,
)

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
    publisherId: String?,
    state: PluginManagementState?,
    current: Boolean,
    onBack: () -> Unit,
    onOpenQq: (() -> Unit)? = null,
    onOpenTasks: (() -> Unit)? = null,
    sessionId: String? = null,
    onConfigure: () -> Unit = {},
    onOpenWechat: (() -> Unit)? = null,
    onOpenBot: (() -> Unit)? = null,
    onOpenQrBot: (() -> Unit)? = null,
) {
    val detailKey = "$pluginId:${publisherId.orEmpty()}"
    var activeAction by remember(detailKey) { mutableStateOf<PluginDetailActionKind?>(null) }
    var activeTarget by remember(detailKey) { mutableStateOf<PluginReleaseReference?>(null) }
    var failures by remember(detailKey) {
        mutableStateOf<Map<PluginReleaseReference?, PluginDetailActionFailure>>(emptyMap())
    }
    var confirmUninstall by remember(detailKey) { mutableStateOf(false) }
    var deleteData by remember(detailKey) { mutableStateOf(false) }
    var pendingQqRiskInstall by remember(detailKey) { mutableStateOf<PluginReleaseReference?>(null) }
    var userSelectedVersion by rememberSaveable(detailKey) { mutableStateOf<String?>(null) }

    val (versions, installed) = remember(pluginId, publisherId, state) {
        resolvePluginDetailVersions(pluginId, publisherId, state)
    }
    val installedById = state?.installed.orEmpty().firstOrNull { it.pluginId == pluginId }
    val defaultVersionItem = remember(versions) { resolveDefaultPluginDetailVersion(versions) }
    val selectedItem = versions.firstOrNull { it.version == userSelectedVersion } ?: defaultVersionItem
    val selectedRelease = selectedItem?.release
    val selectedReference = selectedRelease?.reference
    val failureTarget = selectedReference?.takeIf(failures::containsKey)
    val selectedFailure = failures[failureTarget]
    val profile = remember(pluginId) { pluginStoreProfile(pluginId) }
    val name = pluginName(pluginId)
    val anyPluginTransferActive = state?.transferProgress?.keys?.any { it.pluginId == pluginId } == true
    val busy = activeAction != null || anyPluginTransferActive
    val presentation = selectedItem?.let { item ->
        resolvePluginDetailVersionPresentation(
            selected = item,
            installed = installed,
            installedById = installedById,
            state = state,
            busy = busy,
        )
    }
    val trustReady = state?.trustConfigurationStatus == PluginTrustConfigurationStatus.Ready
    val reduced = LocalReducedMotion.current
    val updateBadgeDesc = stringResource(R.string.elym_plugin_update_badge)

    fun runAction(
        kind: PluginDetailActionKind,
        target: PluginReleaseReference? = null,
        request: suspend ElymBotUiService.() -> PluginManagementActionResult,
    ) {
        if (!current || activeAction != null || anyPluginTransferActive) return
        activeAction = kind
        activeTarget = target
        failures = failures - target
        model.perform {
            try {
                val result = model.service.request()
                if (result is PluginManagementActionResult.Rejected) {
                    failures = failures + (target to PluginDetailActionFailure(result.reason, kind, request))
                }
            } finally {
                activeAction = null
                activeTarget = null
            }
        }
    }

    val publisher = publisherId ?: installed?.publisherId ?: selectedRelease?.reference?.publisherId
    val requiredHostVersionText = presentation?.minHostVersionCode?.let { code ->
        formatRequiredHostVersion(code, presentation.minHostVersionName)
    }
    val quickEntry = if (installed?.availability == PluginRuntimeAvailability.Active) {
        when {
            pluginId == BotPluginId && onOpenBot != null ->
                Triple(R.string.pa_settings, R.drawable.elym_platform, onOpenBot)
            pluginId == QrBotPluginId && onOpenQrBot != null ->
                Triple(R.string.pa_settings, R.drawable.elym_platform, onOpenQrBot)
            pluginId == WechatPluginId && onOpenWechat != null ->
                Triple(R.string.wx_open, R.drawable.elym_platform, onOpenWechat)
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

        if (selectedItem == null || presentation == null) {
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
                    .then(LocalPageBodyMotion.current)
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
                    val selectedPackageSizeBytes = selectedItem.packageSizeBytes?.takeIf { it > 0L }
                        ?: presentation.transferProgress?.totalBytes?.takeIf { it > 0L }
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
                            Row(
                                Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = name,
                                    modifier = Modifier.weight(1f),
                                    color = Ink,
                                    fontSize = 21.sp,
                                    fontWeight = FontWeight.Bold,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                if (versions.isNotEmpty()) {
                                    PluginVersionDropdown(
                                        versions = versions,
                                        selected = selectedItem,
                                        state = state,
                                        current = current,
                                        updateBadgeDesc = updateBadgeDesc,
                                        onSelect = { userSelectedVersion = it.version },
                                    )
                                }
                            }
                            if (selectedPackageSizeBytes != null) {
                                Text(
                                    text = formatTransferBytes(selectedPackageSizeBytes),
                                    color = Muted,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    val hasStatusBadges = (selectedItem.isInstalled && installed != null) ||
                        selectedItem.isCompatibleUpdate ||
                        presentation.compatible != null
                    if (hasStatusBadges) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            if (selectedItem.isInstalled && installed != null) {
                                Badge(
                                    label = stringResource(installed.statusLabel),
                                    success = installed.availability == PluginRuntimeAvailability.Active,
                                )
                            } else if (selectedItem.isCompatibleUpdate) {
                                Badge(stringResource(R.string.elym_plugin_update_available))
                            }
                            presentation.compatible?.let { isCompatible ->
                                Badge(
                                    label = stringResource(
                                        if (isCompatible) R.string.elym_plugin_compatible else R.string.elym_plugin_incompatible,
                                    ),
                                    success = isCompatible,
                                )
                            }
                        }
                    }

                    key(selectedItem.version, selectedReference) {
                        val actionMatchesSelected = activeAction != null &&
                            (activeTarget == null || activeTarget == selectedReference)
                        val selectedTransfer = presentation.transferProgress
                        AnimatedVisibility(
                            visible = actionMatchesSelected || selectedTransfer != null,
                            enter = if (reduced) EnterTransition.None else fadeIn(tween(160)) + expandVertically(tween(220, easing = ElymBotMotion.SpringSnappyEasing)),
                            exit = if (reduced) ExitTransition.None else fadeOut(tween(140)) + shrinkVertically(tween(180)),
                        ) {
                            val effectiveKind = activeAction?.takeIf { actionMatchesSelected } ?: if (
                                installed != null && isPluginVersionNewer(installed.version, selectedItem.version)
                            ) {
                                PluginDetailActionKind.Updating
                            } else {
                                PluginDetailActionKind.Installing
                            }
                            PluginActionProgressPanel(
                                kind = effectiveKind,
                                targetVersion = if (selectedTransfer != null) selectedItem.version else activeTarget?.version,
                                transferProgress = selectedTransfer,
                            )
                        }
                    }

                    selectedFailure?.let { feedback ->
                        val canRetry = !busy && when (feedback.kind) {
                            PluginDetailActionKind.Installing ->
                                presentation.primaryActionEnabled && presentation.primaryActionKind == PluginDetailPrimaryActionKind.Install
                            PluginDetailActionKind.Updating ->
                                presentation.primaryActionEnabled && presentation.primaryActionKind == PluginDetailPrimaryActionKind.Update
                            PluginDetailActionKind.Enabling, PluginDetailActionKind.Disabling, PluginDetailActionKind.Uninstalling ->
                                installed != null && installed.availability != PluginRuntimeAvailability.Restoring && !installed.cleanupPending
                        }
                        PluginInlineFailureBanner(
                            reason = feedback.reason,
                            onRetry = { runAction(feedback.kind, failureTarget, feedback.request) }.takeIf { canRetry },
                            onDismiss = { failures = failures - failureTarget },
                        )
                    }

                    when (presentation.primaryActionKind) {
                        PluginDetailPrimaryActionKind.Install -> if (selectedRelease != null) {
                            val label = if (!trustReady) {
                                stringResource(R.string.elym_plugins_unconfigured)
                            } else {
                                stringResource(R.string.elym_plugin_install_version, selectedRelease.reference.version)
                            }
                            PluginStorePrimaryButton(
                                label = label,
                                primary = true,
                                enabled = presentation.primaryActionEnabled,
                                onClick = {
                                    if (requiresQqInstallRiskPrompt(pluginId, presentation.primaryActionKind)) {
                                        pendingQqRiskInstall = selectedRelease.reference
                                    } else {
                                        runAction(PluginDetailActionKind.Installing, selectedRelease.reference) {
                                            installPlugin(selectedRelease.reference)
                                        }
                                    }
                                },
                            )
                        }
                        PluginDetailPrimaryActionKind.Update -> if (selectedRelease != null) {
                            PluginStorePrimaryButton(
                                label = stringResource(R.string.elym_plugin_update_version, selectedRelease.reference.version),
                                primary = true,
                                enabled = presentation.primaryActionEnabled,
                                onClick = {
                                    runAction(PluginDetailActionKind.Updating, selectedRelease.reference) {
                                        installPlugin(selectedRelease.reference)
                                    }
                                },
                            )
                        }
                        PluginDetailPrimaryActionKind.Incompatible -> {
                            val label = if (presentation.requiresHostUpdate && requiredHostVersionText != null) {
                                stringResource(R.string.elym_plugin_requires_app_version, requiredHostVersionText)
                            } else {
                                stringResource(R.string.elym_plugin_incompatible)
                            }
                            PluginStorePrimaryButton(
                                label = label,
                                primary = true,
                                enabled = false,
                                onClick = {},
                            )
                        }
                        PluginDetailPrimaryActionKind.None -> Unit
                    }

                    if (installed != null) {
                        if (current && sessionId != null && selectedItem.isInstalled && installed.enabled) {
                            PluginSettingsEntry(model, sessionId, pluginId, enabled = !busy, onConfigure = onConfigure)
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
                        add(
                            stringResource(R.string.elym_plugin_info_selected_version) to
                                stringResource(R.string.elym_plugin_version, selectedItem.version),
                        )
                        presentation.compatible?.let { isCompatible ->
                            add(
                                stringResource(R.string.elym_plugin_info_compatibility) to
                                    stringResource(
                                        if (isCompatible) R.string.elym_plugin_compatible else R.string.elym_plugin_incompatible,
                                    ),
                            )
                        }
                        if (requiredHostVersionText != null) {
                            add(stringResource(R.string.elym_plugin_info_min_host_version) to requiredHostVersionText)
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

    val qqRiskTarget = pendingQqRiskInstall
    if (qqRiskTarget != null && installed == null && current) {
        QqInstallRiskDialog(
            onDismiss = { pendingQqRiskInstall = null },
            onAcknowledge = {
                pendingQqRiskInstall = null
                runAction(PluginDetailActionKind.Installing, qqRiskTarget) {
                    installPlugin(qqRiskTarget)
                }
            },
        )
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
private fun PluginVersionDropdown(
    versions: List<PluginDetailVersionItem>,
    selected: PluginDetailVersionItem,
    state: PluginManagementState?,
    current: Boolean,
    updateBadgeDesc: String,
    onSelect: (PluginDetailVersionItem) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    var triggerHeightPx by remember { mutableIntStateOf(0) }
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val selectorLabel = stringResource(R.string.elym_plugin_version_selector)
    val hasOtherUpdate = versions.any { it.isCompatibleUpdate && it.version != selected.version }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = if (reduced) snap() else tween(200, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Plugin version dropdown chevron",
    )

    LaunchedEffect(current) {
        if (!current) expanded = false
    }

    Box {
        val interaction = remember { MutableInteractionSource() }
        val pressed by interaction.collectIsPressedAsState()
        val scale by animateFloatAsState(
            targetValue = if (pressed && !reduced) 0.96f else 1f,
            animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
            label = "Plugin version dropdown press",
        )
        Row(
            modifier = Modifier
                .onSizeChanged { triggerHeightPx = it.height }
                .widthIn(max = 156.dp)
                .heightIn(min = 32.dp)
                .graphicsLayer { scaleX = scale; scaleY = scale }
                .clip(CircleShape)
                .background(Soft)
                .border(1.dp, if (expanded) Accent.copy(alpha = 0.45f) else Line, CircleShape)
                .clickable(
                    interactionSource = interaction,
                    indication = ripple(bounded = true),
                    role = Role.DropdownList,
                    onClickLabel = selectorLabel,
                    onClick = { expanded = !expanded },
                )
                .padding(start = 10.dp, end = 8.dp, top = 5.dp, bottom = 5.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (hasOtherUpdate || selected.isCompatibleUpdate) {
                UpdateDot(contentDescription = updateBadgeDesc, pulse = false)
            }
            Text(
                text = stringResource(R.string.elym_plugin_version_chip, selected.version),
                color = Accent,
                fontSize = 12.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            Icon(
                painter = painterResource(R.drawable.elym_chevron_down),
                contentDescription = null,
                modifier = Modifier
                    .size(14.dp)
                    .graphicsLayer { rotationZ = chevronRotation },
                tint = Accent,
            )
        }

        val menuGapPx = remember(density) { with(density) { 6.dp.roundToPx() } }
        FlClashAnchoredMenu(
            expanded = expanded && current,
            onDismissRequest = { expanded = false },
            alignment = Alignment.TopEnd,
            offset = IntOffset(0, triggerHeightPx + menuGapPx),
            minWidth = 144.dp,
            maxWidth = 260.dp,
        ) {
            Column(
                modifier = Modifier
                    .heightIn(max = 260.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                versions.forEach { item ->
                    val isSelected = item.version == selected.version
                    val itemSizeBytes = item.packageSizeBytes?.takeIf { it > 0L }
                        ?: item.release?.reference?.let { ref ->
                            state?.transferProgress?.get(ref)?.totalBytes?.takeIf { it > 0L }
                        }
                    val itemLabel = if (itemSizeBytes != null) {
                        stringResource(
                            R.string.elym_plugin_version_option_with_size,
                            item.version,
                            formatTransferBytes(itemSizeBytes),
                        )
                    } else {
                        stringResource(R.string.elym_plugin_version_chip, item.version)
                    }
                    val itemShape = RoundedCornerShape(14.dp)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 42.dp)
                            .clip(itemShape)
                            .then(if (isSelected) Modifier.background(Soft) else Modifier)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = ripple(bounded = true),
                                onClick = {
                                    expanded = false
                                    onSelect(item)
                                },
                            )
                            .padding(horizontal = 12.dp, vertical = 9.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = itemLabel,
                            color = if (isSelected) Accent else Ink,
                            fontSize = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        if (item.isCompatibleUpdate && !isSelected) {
                            UpdateDot(contentDescription = updateBadgeDesc, pulse = false)
                        }
                        if (isSelected) {
                            Icon(
                                painter = painterResource(R.drawable.elym_check),
                                contentDescription = null,
                                modifier = Modifier.size(15.dp),
                                tint = Accent,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QqInstallRiskDialog(
    onDismiss: () -> Unit,
    onAcknowledge: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    val title = stringResource(R.string.elym_plugin_qq_risk_title)
    LaunchedEffect(reduced) {
        if (!reduced) {
            progress.animateTo(1f, tween(ElymBotMotion.DialogOpenMillis, easing = ElymBotMotion.SpringForwardEasing))
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(26.dp)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 364.dp)
                .semantics { paneTitle = title }
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    val s = 0.90f + 0.10f * p
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 18f
                },
            shape = shape,
            color = SurfaceColor,
            border = BorderStroke(1.dp, Line),
            shadowElevation = 8.dp,
        ) {
            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Box(
                        Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(10.dp))
                            .background(ElymColors.warningBackground),
                        contentAlignment = Alignment.Center,
                    ) {
                        Glyph(R.drawable.elym_info, Modifier.size(18.dp), ElymColors.warning)
                    }
                    Text(
                        text = title,
                        color = Ink,
                        fontSize = 19.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    RoundAction(
                        icon = R.drawable.elym_close,
                        label = stringResource(R.string.elym_close),
                        onClick = onDismiss,
                    )
                }
                Text(
                    text = stringResource(R.string.elym_plugin_qq_risk_message),
                    color = Muted,
                    fontSize = 14.sp,
                    lineHeight = 22.sp,
                )
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    Action(
                        label = stringResource(R.string.elym_plugin_qq_risk_acknowledge),
                        onClick = onAcknowledge,
                        primary = true,
                    )
                }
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
private fun formatRequiredHostVersion(versionCode: Long, versionName: String?): String =
    if (!versionName.isNullOrBlank()) {
        stringResource(R.string.elym_plugin_min_host_version_full, versionName, versionCode)
    } else {
        stringResource(R.string.elym_plugin_min_host_version_code, versionCode)
    }

@Composable
internal fun pluginName(id: String): String = pluginNameResource(id)?.let { stringResource(it) } ?: platformDisplayName(id)

internal fun pluginNameResource(id: String): Int? = when (id) {
    "scheduled-tasks" -> R.string.elym_scheduled_tasks
    WechatPluginId -> R.string.wx_name
    QqPluginId -> R.string.elym_plugin_qq
    "web-search" -> R.string.elym_plugin_web_search
    else -> null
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
