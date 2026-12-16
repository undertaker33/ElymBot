package com.elymbot.android.ui

import android.content.ActivityNotFoundException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.BuildConfig
import com.elymbot.android.R
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun AppUpdatePrompt(
    model: ElymBotViewModel,
    candidate: AppUpdateCandidate?,
    update: AppUpdateState = AppUpdateState(
        status = if (candidate != null) AppUpdateUiStatus.UpdateAvailable else AppUpdateUiStatus.UpToDate,
        availableUpdate = candidate,
    ),
    manualOpen: Boolean = false,
    onCheckAgain: () -> Unit = {},
    onDismiss: () -> Unit,
) {
    val service = model.service
    val scope = rememberCoroutineScope()
    val reduced = LocalReducedMotion.current
    var downloading by remember { mutableStateOf(false) }
    var failure by rememberSaveable { mutableStateOf<AppUpdateInstallFailure?>(null) }
    var ticketId by rememberSaveable { mutableStateOf<String?>(null) }
    var permissionRequired by remember { mutableStateOf(false) }
    val installer = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        val completed = ticketId
        ticketId = null
        if (completed != null) model.perform { service.finishAppUpdateInstall(completed) }
    }
    val settings = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) {
        permissionRequired = false
    }

    fun prepare(offer: AppUpdateCandidate) {
        if (downloading || ticketId != null) return
        failure = null
        if (!service.canRequestAppUpdateInstall()) {
            permissionRequired = true
            return
        }
        downloading = true
        scope.launch {
            var unhandedTicket: String? = null
            try {
                when (val result = service.prepareAppUpdateInstall(offer.id)) {
                    is AppUpdateInstallResult.Ready -> {
                        unhandedTicket = result.ticket.id
                        ensureActive()
                        ticketId = result.ticket.id
                        val launched = try {
                            installer.launch(result.ticket.intent)
                            true
                        } catch (_: ActivityNotFoundException) {
                            false
                        } catch (_: SecurityException) {
                            false
                        } catch (_: IllegalStateException) {
                            false
                        }
                        if (launched) {
                            unhandedTicket = null
                            onDismiss()
                        } else {
                            failure = AppUpdateInstallFailure.InstallerUnavailable
                        }
                    }
                    AppUpdateInstallResult.InstallerPermissionRequired -> permissionRequired = true
                    is AppUpdateInstallResult.Rejected -> failure = result.reason
                }
            } finally {
                downloading = false
                unhandedTicket?.let { id ->
                    ticketId = null
                    withContext(NonCancellable) { service.finishAppUpdateInstall(id) }
                }
            }
        }
    }

    val installedVersionInfo = rememberInstalledVersionInfo()
    val transferProgress = update.transferProgress
    val transferActive = downloading || transferProgress != null
    val currentVersionLabel = resolveCurrentVersionLabel(
        installedVersionName = update.installedVersionName,
        installedVersionCode = update.installedVersionCode,
        fallbackVersionName = installedVersionInfo?.versionName,
        fallbackVersionCode = installedVersionInfo?.versionCode,
        releaseChannel = BuildConfig.RELEASE_CHANNEL,
        isDebug = BuildConfig.DEBUG,
    )
    val activeCandidate = candidate ?: update.availableUpdate?.takeIf {
        manualOpen && update.status == AppUpdateUiStatus.UpdateAvailable
    }
    val installFailure = failure
    val visible = ticketId == null && (
        installFailure != null ||
            permissionRequired ||
            activeCandidate != null ||
            manualOpen
        )
    if (!visible) return

    val dismissAll: () -> Unit = {
        if (!transferActive) {
            failure = null
            permissionRequired = false
            onDismiss()
        }
    }

    val titleRes = when {
        permissionRequired -> R.string.elym_update_permission
        installFailure != null -> R.string.elym_update_failed_title
        activeCandidate != null -> R.string.elym_update_available
        else -> R.string.elym_update_check
    }

    Sheet(stringResource(titleRes), dismissAll, canDismiss = !transferActive) {
        when {
            installFailure != null -> {
                Group {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Danger.copy(alpha = 0.12f)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.elym_info), null, Modifier.size(19.dp), tint = Danger)
                        }
                        Text(
                            text = stringResource(installFailure.label),
                            color = Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (activeCandidate != null) {
                        Action(
                            label = stringResource(R.string.elym_retry),
                            onClick = { prepare(activeCandidate) },
                            primary = true,
                        )
                    }
                    Action(stringResource(R.string.elym_close), dismissAll)
                }
            }

            permissionRequired -> {
                Group {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(36.dp).clip(RoundedCornerShape(11.dp)).background(Soft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.elym_lock), null, Modifier.size(19.dp), tint = Accent)
                        }
                        Text(
                            text = stringResource(R.string.elym_update_permission),
                            color = Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Action(
                        label = stringResource(R.string.elym_update_permissions_settings),
                        onClick = {
                            try {
                                settings.launch(service.appUpdatePermissionSettingsIntent())
                            } catch (_: ActivityNotFoundException) {
                                permissionRequired = false
                                failure = AppUpdateInstallFailure.InstallerUnavailable
                            } catch (_: SecurityException) {
                                permissionRequired = false
                                failure = AppUpdateInstallFailure.InstallerUnavailable
                            }
                        },
                        primary = true,
                    )
                    Action(stringResource(R.string.elym_cancel), { permissionRequired = false })
                }
            }

            activeCandidate != null -> {
                val candidateVersionLabel = formatUpdateCandidateVersionLabel(
                    versionName = activeCandidate.versionName,
                    versionCode = activeCandidate.versionCode,
                    releaseChannel = BuildConfig.RELEASE_CHANNEL,
                )
                Group {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Image(
                            painter = painterResource(R.mipmap.icon),
                            contentDescription = null,
                            modifier = Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                        )
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = stringResource(R.string.app_name),
                                color = Ink,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = stringResource(R.string.elym_about_version, candidateVersionLabel),
                                color = Accent,
                                fontSize = 13.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            if (currentVersionLabel != null) {
                                Text(
                                    text = stringResource(R.string.elym_update_current_version, currentVersionLabel),
                                    color = Muted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                        Badge(stringResource(R.string.elym_update_available))
                    }
                    if (transferActive) {
                        HorizontalDivider(color = Line)
                        UpdateProgressPanel(
                            label = stringResource(
                                transferProgress?.phaseLabelRes(isUpdate = true)
                                    ?: R.string.elym_update_downloading_verifying,
                            ),
                            versionTag = candidateVersionLabel,
                            reduced = reduced,
                            transferProgress = transferProgress,
                        )
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    val downloadPercent = transferProgress?.takeIf { it.phase == ArtifactTransferPhase.Downloading }?.percentage
                    val ctaLabel = when {
                        !transferActive -> stringResource(R.string.elym_update_download)
                        transferProgress?.phase == ArtifactTransferPhase.Verifying ->
                            stringResource(R.string.elym_transfer_badge_verifying)
                        downloadPercent != null ->
                            stringResource(R.string.elym_transfer_badge_percent, downloadPercent)
                        else -> stringResource(R.string.elym_update_downloading)
                    }
                    Action(
                        label = ctaLabel,
                        onClick = { prepare(activeCandidate) },
                        primary = true,
                        enabled = !transferActive,
                    )
                    Action(
                        label = stringResource(R.string.elym_guide_later),
                        onClick = dismissAll,
                        enabled = !transferActive,
                    )
                }
            }

            update.status == AppUpdateUiStatus.Checking -> {
                Group {
                    UpdateProgressPanel(
                        label = stringResource(R.string.elym_update_checking),
                        versionTag = currentVersionLabel,
                        reduced = reduced,
                    )
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Action(stringResource(R.string.elym_close), dismissAll)
                }
            }

            update.status == AppUpdateUiStatus.UpToDate -> {
                Group {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(ElymColors.successBackground),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.elym_check), null, Modifier.size(20.dp), tint = ElymColors.success)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(R.string.elym_update_current),
                                color = Ink,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            if (currentVersionLabel != null) {
                                Text(
                                    text = stringResource(R.string.elym_update_current_version, currentVersionLabel),
                                    color = Muted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Action(stringResource(R.string.elym_help_got_it), dismissAll, primary = true)
                    Action(stringResource(R.string.elym_update_check), onCheckAgain)
                }
            }

            else -> {
                Group {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier.size(38.dp).clip(RoundedCornerShape(12.dp)).background(ElymColors.warningBackground),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(painterResource(R.drawable.elym_info), null, Modifier.size(20.dp), tint = ElymColors.warning)
                        }
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = stringResource(update.status.label),
                                color = Ink,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                            )
                            if (currentVersionLabel != null) {
                                Text(
                                    text = stringResource(R.string.elym_update_current_version, currentVersionLabel),
                                    color = Muted,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
                Row(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Action(stringResource(R.string.elym_retry), onCheckAgain, primary = true)
                    Action(stringResource(R.string.elym_close), dismissAll)
                }
            }
        }
    }
}

@Composable
private fun UpdateProgressPanel(
    label: String,
    versionTag: String?,
    reduced: Boolean,
    transferProgress: ArtifactTransferProgress? = null,
) {
    val percent = transferProgress?.takeIf { it.phase == ArtifactTransferPhase.Downloading }?.percentage
    val animatedFraction by animateFloatAsState(
        targetValue = (percent ?: 0) / 100f,
        animationSpec = if (reduced) snap() else tween(160),
        label = "App update transfer progress",
    )
    val byteSummary = transferProgress?.takeIf { it.phase == ArtifactTransferPhase.Downloading }?.byteSummaryText()
    val rightTag = when {
        percent != null -> stringResource(R.string.elym_progress_percent, percent)
        transferProgress != null && transferProgress.phase != ArtifactTransferPhase.Downloading ->
            stringResource(R.string.elym_progress_percent, 100)
        else -> versionTag
    }
    Column(
        Modifier
            .fillMaxWidth()
            .background(Soft.copy(alpha = 0.45f))
            .padding(horizontal = 14.dp, vertical = 13.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = label,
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
                    .border(0.5.dp, Line, CircleShape)
                    .background(Accent.copy(alpha = 0.45f)),
            )
            else -> LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth().height(7.dp).clip(CircleShape),
                color = Accent,
                trackColor = Line,
                strokeCap = StrokeCap.Round,
            )
        }
        if (byteSummary != null) {
            Text(
                text = byteSummary,
                color = Muted,
                fontSize = 11.sp,
            )
        }
    }
}

private val AppUpdateInstallFailure.label: Int get() = when (this) {
    AppUpdateInstallFailure.OfferExpired -> R.string.elym_update_expired
    AppUpdateInstallFailure.InstallerUnavailable -> R.string.elym_update_installer_unavailable
    AppUpdateInstallFailure.DownloadFailed -> R.string.elym_update_download_failed
}
