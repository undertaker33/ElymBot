package com.elymbot.android.ui

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContract
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.PlatformTextStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineHeightStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import com.elymbot.android.R
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

internal sealed interface MediaSpaceTreePickResult {
    data class Selected(val treeUri: Uri, val grantFlags: Int) : MediaSpaceTreePickResult
    data object Cancelled : MediaSpaceTreePickResult
    data object Invalid : MediaSpaceTreePickResult
}

internal class OpenMediaSpaceTreeContract : ActivityResultContract<Unit, MediaSpaceTreePickResult>() {
    override fun createIntent(context: Context, input: Unit): Intent =
        Intent(Intent.ACTION_OPEN_DOCUMENT_TREE).apply {
            addFlags(
                Intent.FLAG_GRANT_READ_URI_PERMISSION or
                    Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
                    Intent.FLAG_GRANT_PREFIX_URI_PERMISSION,
            )
        }

    override fun parseResult(resultCode: Int, intent: Intent?): MediaSpaceTreePickResult {
        if (resultCode == Activity.RESULT_CANCELED) return MediaSpaceTreePickResult.Cancelled
        if (resultCode != Activity.RESULT_OK) return MediaSpaceTreePickResult.Invalid
        val uri = intent?.data ?: return MediaSpaceTreePickResult.Invalid
        return MediaSpaceTreePickResult.Selected(treeUri = uri, grantFlags = intent.flags)
    }
}

internal enum class MediaSpaceOperation {
    Updating,
    Clearing,
}

@Stable
internal class MediaSpaceSettingsController(
    private val service: ElymBotUiService,
    private val scope: CoroutineScope,
    private val sheetOpenState: MutableState<Boolean>,
    private val pendingPickerTokenState: MutableState<Long?>,
    private val hasPausedDuringPickerState: MutableState<Boolean>,
    private val isCurrent: () -> Boolean,
    private val launchPicker: () -> Unit,
) {
    var sheetOpen: Boolean
        get() = sheetOpenState.value
        private set(value) {
            sheetOpenState.value = value
        }

    var activeOperation by mutableStateOf<MediaSpaceOperation?>(null)
        private set

    @get:StringRes
    var errorMessageRes by mutableStateOf<Int?>(null)
        private set

    val isBusy: Boolean
        get() = pendingPickerTokenState.value != null || activeOperation != null

    private var nextPickerToken = (pendingPickerTokenState.value ?: 0L) + 1L
    private var operationGeneration = 0L
    private var activeJob: Job? = null

    fun onEntryClick(state: MediaSpaceUiState, current: Boolean) {
        if (!current || isBusy) return
        errorMessageRes = null
        if (!state.configured) {
            launchDirectoryPicker()
        } else {
            sheetOpen = true
        }
    }

    fun onChangeDirectory(current: Boolean) {
        if (!current || isBusy) return
        errorMessageRes = null
        launchDirectoryPicker()
    }

    fun onRevokeAccess(current: Boolean) {
        if (!current || isBusy) return
        errorMessageRes = null
        val opToken = ++operationGeneration
        activeOperation = MediaSpaceOperation.Clearing
        activeJob = scope.launch {
            try {
                try {
                    service.clearMediaSpace()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (failure: UiServiceException) {
                    if (operationGeneration == opToken && isCurrent()) {
                        errorMessageRes = if (failure.issue == UiIssue.Busy) {
                            issueLabel(UiIssue.Busy)
                        } else {
                            R.string.media_space_clear_failed
                        }
                    }
                    return@launch
                } catch (_: Exception) {
                    if (operationGeneration == opToken && isCurrent()) {
                        errorMessageRes = R.string.media_space_clear_failed
                    }
                    return@launch
                }
                if (operationGeneration != opToken) return@launch
                errorMessageRes = null
                sheetOpen = false
            } finally {
                if (operationGeneration == opToken) {
                    activeOperation = null
                    activeJob = null
                }
            }
        }
    }

    fun onPickerResult(result: MediaSpaceTreePickResult) {
        if (pendingPickerTokenState.value == null) return
        pendingPickerTokenState.value = null
        hasPausedDuringPickerState.value = false
        if (!isCurrent() || activeOperation != null) return
        when (result) {
            MediaSpaceTreePickResult.Cancelled -> Unit
            MediaSpaceTreePickResult.Invalid -> {
                errorMessageRes = R.string.media_space_update_failed
            }
            is MediaSpaceTreePickResult.Selected -> {
                val opToken = ++operationGeneration
                activeOperation = MediaSpaceOperation.Updating
                activeJob = scope.launch {
                    try {
                        val updated = try {
                            service.setMediaSpace(result.treeUri, result.grantFlags)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: UiServiceException) {
                            if (operationGeneration == opToken && isCurrent()) {
                                errorMessageRes = if (failure.issue == UiIssue.Busy) {
                                    issueLabel(UiIssue.Busy)
                                } else {
                                    R.string.media_space_update_failed
                                }
                            }
                            return@launch
                        } catch (_: Exception) {
                            if (operationGeneration == opToken && isCurrent()) {
                                errorMessageRes = R.string.media_space_update_failed
                            }
                            return@launch
                        }
                        if (operationGeneration != opToken) return@launch
                        if (updated) {
                            errorMessageRes = null
                            sheetOpen = false
                        } else if (isCurrent()) {
                            errorMessageRes = R.string.media_space_update_failed
                        }
                    } finally {
                        if (operationGeneration == opToken) {
                            activeOperation = null
                            activeJob = null
                        }
                    }
                }
            }
        }
    }

    fun onStateChanged(state: MediaSpaceUiState) {
        if (!state.configured && sheetOpen && activeOperation == null) {
            sheetOpen = false
        }
    }

    fun onCurrentChanged(current: Boolean) {
        if (!current) {
            sheetOpen = false
            errorMessageRes = null
            pendingPickerTokenState.value = null
            hasPausedDuringPickerState.value = false
        }
    }

    fun onHostPaused() {
        if (pendingPickerTokenState.value != null) {
            hasPausedDuringPickerState.value = true
        }
    }

    fun onHostResumed() {
        if (pendingPickerTokenState.value != null && hasPausedDuringPickerState.value) {
            pendingPickerTokenState.value = null
            hasPausedDuringPickerState.value = false
        }
    }

    fun dismissSheet() {
        if (!isBusy) {
            sheetOpen = false
        }
    }

    fun dismissError() {
        errorMessageRes = null
    }

    fun dispose() {
        operationGeneration++
        activeJob?.cancel()
        activeJob = null
        activeOperation = null
    }

    private fun launchDirectoryPicker() {
        val token = nextPickerToken++
        pendingPickerTokenState.value = token
        hasPausedDuringPickerState.value = false
        try {
            launchPicker()
        } catch (_: ActivityNotFoundException) {
            clearPendingPickerIfMatches(token)
            errorMessageRes = R.string.media_space_picker_unavailable
        } catch (_: SecurityException) {
            clearPendingPickerIfMatches(token)
            errorMessageRes = R.string.media_space_picker_unavailable
        } catch (_: IllegalStateException) {
            clearPendingPickerIfMatches(token)
            errorMessageRes = R.string.media_space_picker_unavailable
        }
    }

    private fun clearPendingPickerIfMatches(token: Long) {
        if (pendingPickerTokenState.value == token) {
            pendingPickerTokenState.value = null
        }
        hasPausedDuringPickerState.value = false
    }
}

@Composable
internal fun rememberMediaSpaceSettingsController(
    service: ElymBotUiService,
    current: Boolean,
): MediaSpaceSettingsController {
    val scope = rememberCoroutineScope()
    val sheetOpenState = rememberSaveable { mutableStateOf(false) }
    val pendingPickerTokenState = rememberSaveable { mutableStateOf<Long?>(null) }
    val hasPausedDuringPickerState = rememberSaveable { mutableStateOf(false) }
    val latestCurrent by rememberUpdatedState(current)
    var lastService by remember { mutableStateOf(service) }
    if (lastService !== service) {
        lastService = service
        sheetOpenState.value = false
        pendingPickerTokenState.value = null
        hasPausedDuringPickerState.value = false
    }
    val launchHolder = remember { mutableStateOf<(() -> Unit)?>(null) }
    val controller = remember(service, scope) {
        MediaSpaceSettingsController(
            service = service,
            scope = scope,
            sheetOpenState = sheetOpenState,
            pendingPickerTokenState = pendingPickerTokenState,
            hasPausedDuringPickerState = hasPausedDuringPickerState,
            isCurrent = { latestCurrent },
            launchPicker = {
                val launch = launchHolder.value ?: throw IllegalStateException("Media space picker unavailable")
                launch()
            },
        )
    }
    val pickerLauncher = rememberLauncherForActivityResult(
        contract = OpenMediaSpaceTreeContract(),
        onResult = controller::onPickerResult,
    )
    launchHolder.value = { pickerLauncher.launch(Unit) }

    DisposableEffect(controller) {
        onDispose {
            controller.dispose()
        }
    }
    LaunchedEffect(controller, current) {
        controller.onCurrentChanged(current)
    }
    LifecycleResumeEffect(controller) {
        controller.onHostResumed()
        onPauseOrDispose {
            controller.onHostPaused()
        }
    }
    return controller
}

@Composable
internal fun mediaSpaceSummaryLabel(
    state: MediaSpaceUiState,
    busy: Boolean,
): String {
    if (busy) return stringResource(R.string.media_space_updating)
    if (!state.configured) return stringResource(R.string.media_space_not_selected)
    val directoryName = state.directoryName?.trim()?.takeIf { it.isNotEmpty() }
    return when {
        state.available && directoryName != null ->
            stringResource(R.string.media_space_status_available_named, directoryName)
        state.available ->
            stringResource(R.string.media_space_status_available)
        directoryName != null ->
            stringResource(R.string.media_space_status_unavailable_named, directoryName)
        else ->
            stringResource(R.string.media_space_status_unavailable)
    }
}

@Composable
internal fun MediaSpaceSettingsOverlays(
    state: MediaSpaceUiState,
    controller: MediaSpaceSettingsController,
    current: Boolean,
) {
    if (!current) return
    if (controller.sheetOpen && state.configured) {
        MediaSpaceSheet(
            state = state,
            busy = controller.isBusy,
            onChangeDirectory = { controller.onChangeDirectory(current) },
            onRevokeAccess = { controller.onRevokeAccess(current) },
            onDismiss = controller::dismissSheet,
        )
    }
    controller.errorMessageRes?.let { messageRes ->
        ElymDialog(
            onDismissRequest = controller::dismissError,
            message = stringResource(messageRes),
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = controller::dismissError,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MediaSpaceSheet(
    state: MediaSpaceUiState,
    busy: Boolean,
    onChangeDirectory: () -> Unit,
    onRevokeAccess: () -> Unit,
    onDismiss: () -> Unit,
) {
    val directoryLabel = state.directoryName?.trim()?.takeIf { it.isNotEmpty() }
        ?: stringResource(R.string.media_space_selected_directory)
    val statusLabel = stringResource(
        if (state.available) R.string.media_space_status_available else R.string.media_space_status_unavailable,
    )
    Sheet(
        title = stringResource(R.string.media_space_title),
        onDismiss = onDismiss,
        canDismiss = !busy,
    ) {
        Group {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 58.dp)
                    .semantics(mergeDescendants = true) {}
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(R.drawable.elym_box),
                    contentDescription = null,
                    modifier = Modifier.size(22.dp),
                    tint = if (state.available) Accent else ElymColors.warning,
                )
                Text(
                    text = directoryLabel,
                    modifier = Modifier.weight(1f),
                    color = Ink,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                MediaSpaceStatusBadge(
                    label = statusLabel,
                    available = state.available,
                )
            }
        }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Action(
                label = stringResource(R.string.media_space_change_directory),
                onClick = onChangeDirectory,
                primary = true,
                enabled = !busy,
            )
            Action(
                label = stringResource(R.string.media_space_revoke_access),
                onClick = onRevokeAccess,
                danger = true,
                enabled = !busy,
            )
        }
    }
}

@Composable
private fun MediaSpaceStatusBadge(
    label: String,
    available: Boolean,
) {
    val foreground = if (available) ElymColors.success else ElymColors.warning
    val background = if (available) ElymColors.successBackground else ElymColors.warningBackground
    Text(
        text = label,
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
