package com.elymbot.android.ui

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.diagnostics.AndroidDiagnosticService
import com.elymbot.android.diagnostics.CacheDiagnosticSummary
import com.elymbot.android.diagnostics.DiagnosticCheckId
import com.elymbot.android.diagnostics.DiagnosticCheckResult
import com.elymbot.android.diagnostics.DiagnosticCheckState
import com.elymbot.android.diagnostics.DiagnosticExportHandle
import com.elymbot.android.diagnostics.DiagnosticRepairTarget
import com.elymbot.android.diagnostics.DiagnosticSnapshot
import com.elymbot.android.diagnostics.PlatformDiagnosticSummary
import com.elymbot.android.diagnostics.SessionDiagnosticSummary
import com.elymbot.android.diagnostics.SmartDiagnosticFailureCode
import com.elymbot.android.diagnostics.SmartDiagnosticPhase
import com.elymbot.android.diagnostics.SmartDiagnosticState
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

private const val DiagnosticIssueCreationUrl = "https://github.com/undertaker33/ElymBot/issues/new"
private const val DiagnosticZipMimeType = "application/zip"
private const val DiagnosticToastDurationMillis = 2_600L

internal interface DiagnosticPlatformActions {
    fun launchCreateZipDocument(suggestedName: String, onResult: (Uri?) -> Unit): Boolean
    fun launchShareIntent(intent: Intent, chooserTitle: String): Boolean
    fun copyText(label: String, text: String): Boolean
    fun openIssueUri(uri: Uri): Boolean
}

@Composable
internal fun rememberDefaultDiagnosticPlatformActions(): DiagnosticPlatformActions {
    val context = LocalContext.current
    var pendingCreateZipCallback by remember { mutableStateOf<((Uri?) -> Unit)?>(null) }
    val createZipLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(DiagnosticZipMimeType),
    ) { destinationUri ->
        val callback = pendingCreateZipCallback
        pendingCreateZipCallback = null
        callback?.invoke(destinationUri)
    }
    return remember(context, createZipLauncher) {
        object : DiagnosticPlatformActions {
            override fun launchCreateZipDocument(suggestedName: String, onResult: (Uri?) -> Unit): Boolean {
                pendingCreateZipCallback = onResult
                return try {
                    createZipLauncher.launch(suggestedName)
                    true
                } catch (_: ActivityNotFoundException) {
                    pendingCreateZipCallback = null
                    false
                }
            }

            override fun launchShareIntent(intent: Intent, chooserTitle: String): Boolean = try {
                context.startActivity(Intent.createChooser(intent, chooserTitle))
                true
            } catch (_: ActivityNotFoundException) {
                false
            }

            override fun copyText(label: String, text: String): Boolean {
                val clipboard = context.getSystemService(ClipboardManager::class.java) ?: return false
                return runCatching {
                    clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
                    true
                }.getOrDefault(false)
            }

            override fun openIssueUri(uri: Uri): Boolean = try {
                context.startActivity(Intent(Intent.ACTION_VIEW, uri))
                true
            } catch (_: ActivityNotFoundException) {
                false
            }
        }
    }
}

@Composable
internal fun DiagnosticsPage(
    diagnosticService: AndroidDiagnosticService,
    back: () -> Unit,
    onRepair: (DiagnosticRepairTarget) -> Unit,
    onConfigureModels: () -> Unit,
    current: Boolean = true,
    platformActions: DiagnosticPlatformActions? = null,
) {
    val actions = platformActions ?: rememberDefaultDiagnosticPlatformActions()
    val focusManager = LocalFocusManager.current
    val latestActions by rememberUpdatedState(actions)
    val latestCurrent by rememberUpdatedState(current)
    val latestOnRepair by rememberUpdatedState(onRepair)
    val latestOnConfigureModels by rememberUpdatedState(onConfigureModels)
    val serviceState by diagnosticService.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val releaseScope = remember(diagnosticService) { CoroutineScope(SupervisorJob() + Dispatchers.IO) }
    val releaseMutex = remember(diagnosticService) { Mutex() }

    var modelConfigured by remember(diagnosticService) { mutableStateOf<Boolean?>(null) }
    var refreshingLocal by remember(diagnosticService) { mutableStateOf(false) }
    var localLoadFailed by remember(diagnosticService) { mutableStateOf(false) }
    var showAllChecks by rememberSaveable { mutableStateOf(false) }
    var symptom by rememberSaveable { mutableStateOf("") }

    var exportSheetOpen by remember { mutableStateOf(false) }
    var exportSheetHandle by remember { mutableStateOf<DiagnosticExportHandle?>(null) }
    var inFlightSaveHandle by remember { mutableStateOf<DiagnosticExportHandle?>(null) }
    var inFlightShareHandle by remember { mutableStateOf<DiagnosticExportHandle?>(null) }
    var preparingExport by remember { mutableStateOf(false) }
    var exportPrepareFailed by remember { mutableStateOf(false) }
    var awaitingSavePicker by remember { mutableStateOf(false) }
    var savingZip by remember { mutableStateOf(false) }
    var preparingShare by remember { mutableStateOf(false) }
    var exportActionBusy by remember { mutableStateOf(false) }
    var exportPrepareJob by remember { mutableStateOf<Job?>(null) }
    var exportActionJob by remember { mutableStateOf<Job?>(null) }
    var shareJob by remember { mutableStateOf<Job?>(null) }
    var previewJob by remember { mutableStateOf<Job?>(null) }
    var previewState by remember { mutableStateOf<DiagnosticFilePreviewState?>(null) }
    var sheetFeedback by remember { mutableStateOf<DiagnosticToastMessage?>(null) }
    var toast by remember { mutableStateOf<DiagnosticToastMessage?>(null) }

    val recheckedText = stringResource(R.string.elym_diag_rechecked)
    val loadFailedText = stringResource(R.string.elym_diag_load_failed)
    val savedText = stringResource(R.string.elym_diag_export_saved)
    val saveFailedText = stringResource(R.string.elym_diag_export_save_failed)
    val shareFailedText = stringResource(R.string.elym_diag_export_share_failed)
    val shareUnavailableText = stringResource(R.string.elym_diag_export_share_unavailable)
    val pickerUnavailableText = stringResource(R.string.elym_diag_export_picker_unavailable)
    val copiedText = stringResource(R.string.elym_diag_export_copied)
    val copyFailedText = stringResource(R.string.elym_diag_export_copy_failed)
    val previewCopiedText = stringResource(R.string.elym_diag_preview_copied)
    val previewCopyFailedText = stringResource(R.string.elym_diag_preview_copy_failed)
    val issueFailedText = stringResource(R.string.elym_diag_export_issue_failed)
    val browserUnavailableText = stringResource(R.string.elym_diag_browser_unavailable)
    val clipboardLabel = stringResource(R.string.elym_diag_export_clipboard_label)
    val shareChooserTitle = stringResource(R.string.elym_diag_export_share_chooser)
    val defaultIssueTitle = stringResource(R.string.elym_diag_default_issue_title)

    fun showToast(message: String, tone: DiagnosticToastTone) {
        toast = DiagnosticToastMessage(message = message, tone = tone)
    }

    fun showSheetFeedback(message: String, tone: DiagnosticToastTone) {
        sheetFeedback = DiagnosticToastMessage(message = message, tone = tone)
    }

    fun scheduleRelease(handles: List<DiagnosticExportHandle>, cancelScopeAfter: Boolean = false) {
        val unique = handles.distinct()
        if (unique.isEmpty() && !cancelScopeAfter) return
        releaseScope.launch {
            try {
                releaseMutex.withLock {
                    unique.forEach { handle ->
                        runCatching { diagnosticService.releaseExport(handle) }
                    }
                }
            } finally {
                if (cancelScopeAfter) releaseScope.cancel()
            }
        }
    }

    fun releaseIfUnretained(handle: DiagnosticExportHandle?) {
        if (handle == null) return
        if (handle === exportSheetHandle || handle === inFlightSaveHandle || handle === inFlightShareHandle) return
        scheduleRelease(listOf(handle))
    }

    DisposableEffect(diagnosticService) {
        onDispose {
            exportPrepareJob?.cancel()
            exportPrepareJob = null
            exportActionJob?.cancel()
            exportActionJob = null
            previewJob?.cancel()
            previewJob = null
            shareJob?.cancel()
            shareJob = null
            val pending = buildList {
                exportSheetHandle?.let { handle ->
                    if (handle !== inFlightSaveHandle && handle !== inFlightShareHandle) add(handle)
                }
            }
            exportSheetHandle = null
            previewState = null
            sheetFeedback = null
            scheduleRelease(pending, cancelScopeAfter = true)
        }
    }

    LaunchedEffect(toast) {
        if (toast != null) {
            delay(DiagnosticToastDurationMillis)
            toast = null
        }
    }

    LaunchedEffect(sheetFeedback) {
        if (sheetFeedback?.tone == DiagnosticToastTone.Success) {
            delay(DiagnosticToastDurationMillis)
            sheetFeedback = null
        }
    }

    fun refreshLocal(showFeedback: Boolean) {
        if (refreshingLocal) return
        refreshingLocal = true
        scope.launch {
            try {
                val configured = diagnosticService.hasConfiguredTextModel()
                modelConfigured = configured
                diagnosticService.refreshLocalSnapshot()
                localLoadFailed = false
                if (showFeedback) {
                    showToast(recheckedText, DiagnosticToastTone.Success)
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                localLoadFailed = true
                if (showFeedback) {
                    showToast(loadFailedText, DiagnosticToastTone.Error)
                }
            } finally {
                refreshingLocal = false
            }
        }
    }

    LifecycleStartEffect(diagnosticService, current) {
        if (current) {
            refreshLocal(showFeedback = false)
        }
        onStopOrDispose {}
    }

    fun dismissExportSheet(cancelPendingShare: Boolean = false) {
        if (savingZip || awaitingSavePicker || (preparingShare && !cancelPendingShare)) return
        if (cancelPendingShare) {
            shareJob?.cancel()
        }
        exportPrepareJob?.cancel()
        exportPrepareJob = null
        previewJob?.cancel()
        previewJob = null
        exportSheetOpen = false
        preparingExport = false
        exportPrepareFailed = false
        previewState = null
        sheetFeedback = null
        val currentHandle = exportSheetHandle
        exportSheetHandle = null
        releaseIfUnretained(currentHandle)
    }

    LaunchedEffect(current) {
        if (!current) {
            exportActionJob?.cancel()
            if (!savingZip && !awaitingSavePicker) {
                dismissExportSheet(cancelPendingShare = true)
            }
        }
    }

    fun prepareExportSheet() {
        if (exportActionBusy || savingZip || awaitingSavePicker || preparingShare) return
        exportPrepareJob?.cancel()
        previewJob?.cancel()
        previewJob = null
        previewState = null
        sheetFeedback = null
        val previousHandle = exportSheetHandle
        exportSheetHandle = null
        releaseIfUnretained(previousHandle)
        exportSheetOpen = true
        preparingExport = true
        exportPrepareFailed = false
        val symptomInput = symptom.trim().ifEmpty { null }
        exportPrepareJob = scope.launch {
            val thisJob = coroutineContext[Job]
            var createdHandle: DiagnosticExportHandle? = null
            try {
                createdHandle = diagnosticService.createExport(symptomInput)
                currentCoroutineContext().ensureActive()
                if (exportSheetOpen && latestCurrent) {
                    exportSheetHandle = createdHandle
                    createdHandle = null
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                exportPrepareFailed = true
            } finally {
                createdHandle?.let { orphaned ->
                    withContext(NonCancellable) {
                        runCatching { diagnosticService.releaseExport(orphaned) }
                    }
                }
                if (exportPrepareJob === thisJob) {
                    exportPrepareJob = null
                }
                preparingExport = false
            }
        }
    }

    fun loadManifestPreview(handle: DiagnosticExportHandle, entryName: String) {
        previewJob?.cancel()
        sheetFeedback = null
        previewState = DiagnosticFilePreviewState.Loading(entryName = entryName)
        previewJob = scope.launch {
            val thisJob = coroutineContext[Job]
            try {
                val content = diagnosticService.previewExportFile(handle, entryName)
                if (exportSheetOpen && exportSheetHandle === handle && previewState?.entryName == entryName) {
                    previewState = DiagnosticFilePreviewState.Loaded(
                        entryName = entryName,
                        content = content,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (exportSheetOpen && exportSheetHandle === handle && previewState?.entryName == entryName) {
                    previewState = DiagnosticFilePreviewState.Failed(entryName = entryName)
                }
            } finally {
                if (previewJob === thisJob) {
                    previewJob = null
                }
            }
        }
    }

    fun openManifestPreview(entryName: String) {
        val handle = exportSheetHandle ?: return
        if (savingZip || awaitingSavePicker || preparingShare || previewState != null) return
        val manifestFile = handle.manifest.files.firstOrNull { it.name == entryName } ?: return
        loadManifestPreview(handle, manifestFile.name)
    }

    fun retryManifestPreview() {
        val handle = exportSheetHandle ?: return
        val failed = previewState as? DiagnosticFilePreviewState.Failed ?: return
        if (savingZip || awaitingSavePicker || preparingShare) return
        val manifestFile = handle.manifest.files.firstOrNull { it.name == failed.entryName } ?: return
        loadManifestPreview(handle, manifestFile.name)
    }

    fun closeManifestPreview() {
        previewJob?.cancel()
        previewJob = null
        previewState = null
        sheetFeedback = null
    }

    fun copyPreviewContent() {
        val loaded = previewState as? DiagnosticFilePreviewState.Loaded ?: return
        if (loaded.content.isEmpty()) return
        val copied = latestActions.copyText(loaded.entryName, loaded.content)
        showSheetFeedback(
            if (copied) previewCopiedText else previewCopyFailedText,
            if (copied) DiagnosticToastTone.Success else DiagnosticToastTone.Error,
        )
    }

    fun saveExportZip() {
        val handle = exportSheetHandle ?: return
        if (savingZip || awaitingSavePicker || preparingShare || previewState != null) return
        sheetFeedback = null
        awaitingSavePicker = true
        val suggestedName = buildDiagnosticZipFileName(serviceState.snapshot?.generatedAtEpochMillis)
        val launched = latestActions.launchCreateZipDocument(suggestedName) { destinationUri ->
            awaitingSavePicker = false
            if (destinationUri == null) return@launchCreateZipDocument
            savingZip = true
            inFlightSaveHandle = handle
            scope.launch(start = CoroutineStart.UNDISPATCHED) {
                var saved = false
                try {
                    diagnosticService.saveZipTo(handle, destinationUri)
                    saved = true
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    if (exportSheetOpen && exportSheetHandle === handle) {
                        showSheetFeedback(saveFailedText, DiagnosticToastTone.Error)
                    } else {
                        showToast(saveFailedText, DiagnosticToastTone.Error)
                    }
                } finally {
                    if (inFlightSaveHandle === handle) {
                        inFlightSaveHandle = null
                    }
                    if (saved) {
                        if (exportSheetHandle === handle) {
                            exportSheetHandle = null
                            exportSheetOpen = false
                            previewState = null
                            sheetFeedback = null
                        }
                        showToast(savedText, DiagnosticToastTone.Success)
                    }
                    if (exportSheetHandle !== handle) {
                        withContext(NonCancellable) {
                            runCatching { diagnosticService.releaseExport(handle) }
                        }
                    }
                    savingZip = false
                }
            }
        }
        if (!launched) {
            awaitingSavePicker = false
            showSheetFeedback(pickerUnavailableText, DiagnosticToastTone.Error)
        }
    }

    fun shareExportZip() {
        val handle = exportSheetHandle ?: return
        if (savingZip || awaitingSavePicker || preparingShare || previewState != null) return
        sheetFeedback = null
        preparingShare = true
        inFlightShareHandle = handle
        shareJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            val thisJob = coroutineContext[Job]
            try {
                val shareIntent = diagnosticService.createShareIntent(handle)
                currentCoroutineContext().ensureActive()
                if (exportSheetOpen && latestCurrent && exportSheetHandle === handle) {
                    val launched = latestActions.launchShareIntent(shareIntent, shareChooserTitle)
                    if (launched) {
                        exportSheetHandle = null
                        exportSheetOpen = false
                        previewState = null
                        sheetFeedback = null
                    } else {
                        showSheetFeedback(shareUnavailableText, DiagnosticToastTone.Error)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (latestCurrent && exportSheetOpen && exportSheetHandle === handle) {
                    showSheetFeedback(shareFailedText, DiagnosticToastTone.Error)
                }
            } finally {
                if (inFlightShareHandle === handle) {
                    inFlightShareHandle = null
                }
                if (exportSheetHandle !== handle) {
                    withContext(NonCancellable) {
                        runCatching { diagnosticService.releaseExport(handle) }
                    }
                }
                if (shareJob === thisJob) {
                    shareJob = null
                }
                preparingShare = false
            }
        }
    }

    fun copyMarkdownReport() {
        if (!latestCurrent || exportActionBusy || savingZip || awaitingSavePicker || preparingExport || preparingShare) return
        exportActionBusy = true
        val symptomInput = symptom.trim().ifEmpty { null }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            var handle: DiagnosticExportHandle? = null
            try {
                handle = diagnosticService.createExport(symptomInput)
                currentCoroutineContext().ensureActive()
                if (!latestCurrent) return@launch
                val copied = latestActions.copyText(clipboardLabel, handle.markdown)
                if (latestCurrent) {
                    showToast(
                        if (copied) copiedText else copyFailedText,
                        if (copied) DiagnosticToastTone.Success else DiagnosticToastTone.Error,
                    )
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (latestCurrent) showToast(copyFailedText, DiagnosticToastTone.Error)
            } finally {
                handle?.let { created ->
                    withContext(NonCancellable) {
                        runCatching { diagnosticService.releaseExport(created) }
                    }
                }
                exportActionBusy = false
                if (exportActionJob === thisJob) {
                    exportActionJob = null
                }
            }
        }
        exportActionJob = job
        job.start()
    }

    fun openPrefilledIssue() {
        if (!latestCurrent || exportActionBusy || savingZip || awaitingSavePicker || preparingExport || preparingShare) return
        exportActionBusy = true
        val symptomInput = symptom.trim().ifEmpty { null }
        val issueTitle = buildDiagnosticIssueTitle(symptom, defaultIssueTitle)
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val thisJob = coroutineContext[Job]
            var handle: DiagnosticExportHandle? = null
            try {
                handle = diagnosticService.createExport(symptomInput)
                currentCoroutineContext().ensureActive()
                if (!latestCurrent) return@launch
                val issueUri = diagnosticService.createIssueUri(
                    issueCreationPage = Uri.parse(DiagnosticIssueCreationUrl),
                    title = issueTitle,
                    handle = handle,
                )
                if (latestCurrent) {
                    currentCoroutineContext().ensureActive()
                    val opened = latestActions.openIssueUri(issueUri)
                    if (!opened && latestCurrent) {
                        showToast(browserUnavailableText, DiagnosticToastTone.Error)
                    }
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (_: Exception) {
                if (latestCurrent) showToast(issueFailedText, DiagnosticToastTone.Error)
            } finally {
                handle?.let { created ->
                    withContext(NonCancellable) {
                        runCatching { diagnosticService.releaseExport(created) }
                    }
                }
                exportActionBusy = false
                if (exportActionJob === thisJob) {
                    exportActionJob = null
                }
            }
        }
        exportActionJob = job
        job.start()
    }

    fun runSmartDiagnosis() {
        if (modelConfigured != true || serviceState.smartDiagnosis.phase == SmartDiagnosticPhase.RUNNING) return
        focusManager.clearFocus()
        val symptomInput = symptom.trim().ifEmpty { null }
        scope.launch {
            try {
                val result = diagnosticService.runSmartDiagnostics(symptomInput)
                if (result.phase == SmartDiagnosticPhase.UNAVAILABLE) {
                    modelConfigured = false
                }
            } catch (cancellation: CancellationException) {
                throw cancellation
            }
        }
    }

    val allChecks = buildDiagnosticCheckItems(
        snapshot = serviceState.snapshot,
        modelConfigured = modelConfigured,
        onConfigureModels = { latestOnConfigureModels() },
        onRepair = { target -> latestOnRepair(target) },
    )
    val issueChecks = allChecks.filter { it.isIssue }
    val unknownCount = allChecks.count { it.tone == DiagnosticCheckTone.Unknown }
    val canToggleChecks = allChecks.isNotEmpty() && allChecks.size > issueChecks.size
    val visibleChecks = if (showAllChecks) allChecks else issueChecks
    val exportBusy = exportActionBusy || savingZip || awaitingSavePicker || preparingExport || preparingShare
    val reduced = LocalReducedMotion.current

    Box(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().imePadding()) {
            DiagnosticsHeader(
                back = back,
                refreshing = refreshingLocal,
                onRefresh = { refreshLocal(showFeedback = true) },
            )
            Column(
                Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(LocalPageBodyMotion.current)
                    .verticalScroll(rememberScrollState())
                    .navigationBarsPadding()
                    .padding(horizontal = 18.dp)
                    .padding(top = 6.dp, bottom = 84.dp),
            ) {
                DiagnosticsChecksSection(
                    snapshot = serviceState.snapshot,
                    refreshingLocal = refreshingLocal,
                    localLoadFailed = localLoadFailed,
                    allChecks = allChecks,
                    visibleChecks = visibleChecks,
                    unknownCount = unknownCount,
                    canToggle = canToggleChecks,
                    showAll = showAllChecks,
                    onToggleShowAll = { showAllChecks = !showAllChecks },
                    onRetryLoad = { refreshLocal(showFeedback = false) },
                )
                DiagnosticsSmartSection(
                    symptom = symptom,
                    onSymptomChange = { symptom = it },
                    modelConfigured = modelConfigured,
                    smartState = serviceState.smartDiagnosis,
                    onRunSmartDiagnosis = ::runSmartDiagnosis,
                )
                DiagnosticsExportSection(
                    busy = exportBusy,
                    onOpenBundleExport = ::prepareExportSheet,
                    onCopyMarkdown = ::copyMarkdownReport,
                    onOpenIssue = ::openPrefilledIssue,
                )
            }
        }

        AnimatedVisibility(
            visible = toast != null,
            enter = if (reduced) {
                EnterTransition.None
            } else {
                fadeIn(tween(220)) + slideInVertically(tween(280, easing = ElymBotMotion.SmoothDecelEasing)) { it / 2 }
            },
            exit = if (reduced) {
                ExitTransition.None
            } else {
                fadeOut(tween(180)) + slideOutVertically(tween(200, easing = ElymBotMotion.SmoothExitEasing)) { it / 2 }
            },
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 18.dp, vertical = 16.dp),
        ) {
            toast?.let { currentToast ->
                DiagnosticFloatingToast(
                    toast = currentToast,
                    onDismiss = { toast = null },
                )
            }
        }
    }

    if (current && exportSheetOpen) {
        val currentHandle = exportSheetHandle
        val activePreview = previewState
        val sheetTitle = when {
            activePreview != null -> activePreview.entryName
            currentHandle != null -> stringResource(
                R.string.elym_diag_export_sheet_title_with_size,
                formatTransferBytes(currentHandle.manifest.archiveSizeBytes),
            )
            else -> stringResource(R.string.elym_diag_export_bundle)
        }
        val sheetActionsEnabled = !savingZip && !awaitingSavePicker && !preparingShare
        Sheet(
            title = sheetTitle,
            onDismiss = ::dismissExportSheet,
            canDismiss = sheetActionsEnabled,
        ) {
            when {
                preparingExport && currentHandle == null -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .padding(vertical = 18.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Accent,
                        )
                        Text(
                            text = stringResource(R.string.elym_diag_export_preparing),
                            color = Muted,
                            fontSize = 14.sp,
                        )
                    }
                }
                exportPrepareFailed && currentHandle == null -> {
                    Group {
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(11.dp),
                        ) {
                            DiagnosticLeadingIcon(DiagnosticCheckTone.Error)
                            Text(
                                text = stringResource(R.string.elym_diag_export_failed),
                                color = Ink,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.SemiBold,
                                modifier = Modifier.weight(1f),
                            )
                            CompactDiagnosticAction(
                                label = stringResource(R.string.elym_diag_retry),
                                onClick = ::prepareExportSheet,
                            )
                        }
                    }
                }
                currentHandle != null && activePreview != null -> {
                    DiagnosticExportFilePreviewContent(
                        previewState = activePreview,
                        feedback = sheetFeedback,
                        onDismissFeedback = { sheetFeedback = null },
                        onRetry = ::retryManifestPreview,
                        onCopy = ::copyPreviewContent,
                        onBack = ::closeManifestPreview,
                    )
                }
                currentHandle != null -> {
                    Group {
                        currentHandle.manifest.files.forEachIndexed { index, file ->
                            if (index > 0) HorizontalDivider(color = Line)
                            DiagnosticManifestFileRow(
                                name = file.name,
                                sizeText = formatTransferBytes(file.sizeBytes),
                                enabled = sheetActionsEnabled,
                                onClick = { openManifestPreview(file.name) },
                            )
                        }
                        HorizontalDivider(color = Line)
                        Row(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(min = 44.dp)
                                .padding(horizontal = 14.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                text = stringResource(R.string.elym_diag_export_archive_size),
                                color = Muted,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                            )
                            Text(
                                text = formatTransferBytes(currentHandle.manifest.archiveSizeBytes),
                                color = Ink,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                    }
                    sheetFeedback?.let { feedback ->
                        DiagnosticSheetFeedbackBanner(
                            feedback = feedback,
                            onDismiss = { sheetFeedback = null },
                        )
                    }
                    Row(
                        Modifier.fillMaxWidth().padding(top = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Box(Modifier.weight(1f)) {
                            DiagnosticFullWidthAction(
                                label = stringResource(
                                    if (savingZip) R.string.elym_diag_export_saving else R.string.elym_diag_export_save_zip,
                                ),
                                onClick = ::saveExportZip,
                                primary = true,
                                enabled = sheetActionsEnabled,
                            )
                        }
                        Box(Modifier.weight(1f)) {
                            DiagnosticFullWidthAction(
                                label = stringResource(
                                    if (preparingShare) R.string.elym_diag_export_sharing else R.string.elym_diag_export_share,
                                ),
                                onClick = ::shareExportZip,
                                primary = false,
                                enabled = sheetActionsEnabled,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticsHeader(
    back: () -> Unit,
    refreshing: Boolean,
    onRefresh: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 65.dp)
            .padding(start = 5.dp, end = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
        Text(
            text = stringResource(R.string.elym_diag_title),
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
            color = Ink,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        DiagnosticRefreshRoundAction(
            spinning = refreshing,
            enabled = !refreshing,
            label = stringResource(R.string.elym_diag_recheck),
            onClick = onRefresh,
        )
    }
}

@Composable
private fun DiagnosticRefreshRoundAction(
    spinning: Boolean,
    enabled: Boolean,
    label: String,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val rotation = if (spinning && !reduced) {
        val transition = rememberInfiniteTransition(label = "Diagnostics refresh spin")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 820, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Diagnostics refresh icon angle",
        ).value
    } else {
        0f
    }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.88f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Diagnostics refresh press",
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
                role = Role.Button,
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
private fun DiagnosticsChecksSection(
    snapshot: DiagnosticSnapshot?,
    refreshingLocal: Boolean,
    localLoadFailed: Boolean,
    allChecks: List<DiagnosticCheckUiItem>,
    visibleChecks: List<DiagnosticCheckUiItem>,
    unknownCount: Int,
    canToggle: Boolean,
    showAll: Boolean,
    onToggleShowAll: () -> Unit,
    onRetryLoad: () -> Unit,
) {
    Column(Modifier.padding(bottom = 19.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = stringResource(R.string.elym_diag_section_checks),
                color = Muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Bold,
                modifier = Modifier.weight(1f),
            )
            if (canToggle) {
                val toggleLabel = if (showAll) {
                    stringResource(R.string.elym_diag_collapse)
                } else {
                    stringResource(R.string.elym_diag_view_all, allChecks.size)
                }
                Box(
                    Modifier
                        .clip(CircleShape)
                        .clickable(
                            role = Role.Button,
                            onClick = onToggleShowAll,
                        )
                        .padding(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text(
                        text = toggleLabel,
                        color = Accent,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
        Group {
            when {
                snapshot == null && refreshingLocal -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(18.dp),
                            strokeWidth = 2.dp,
                            color = Accent,
                        )
                        Text(
                            text = stringResource(R.string.elym_diag_checking),
                            color = Muted,
                            fontSize = 14.sp,
                        )
                    }
                }
                snapshot == null && localLoadFailed -> {
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 60.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        DiagnosticLeadingIcon(DiagnosticCheckTone.Error)
                        Text(
                            text = stringResource(R.string.elym_diag_load_failed),
                            color = Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            modifier = Modifier.weight(1f),
                        )
                        CompactDiagnosticAction(
                            label = stringResource(R.string.elym_diag_retry),
                            onClick = onRetryLoad,
                        )
                    }
                }
                !showAll && visibleChecks.isEmpty() && allChecks.isNotEmpty() -> {
                    val checkedText = pluralStringResource(
                        R.plurals.elym_diag_checked_count,
                        allChecks.size,
                        allChecks.size,
                    )
                    val summarySubtitle = if (unknownCount > 0) {
                        stringResource(R.string.elym_diag_checked_with_unknown, checkedText, unknownCount)
                    } else {
                        checkedText
                    }
                    val allOk = unknownCount == 0
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .heightIn(min = 63.dp)
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(11.dp),
                    ) {
                        DiagnosticLeadingIcon(if (allOk) DiagnosticCheckTone.Ok else DiagnosticCheckTone.Unknown)
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                            Text(
                                text = stringResource(
                                    if (allOk) R.string.elym_diag_all_ok else R.string.elym_diag_no_issues,
                                ),
                                color = Ink,
                                fontSize = 14.sp,
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = summarySubtitle,
                                color = Muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        DiagnosticStatusPill(
                            label = stringResource(if (allOk) R.string.elym_diag_status_ok else R.string.elym_diag_status_unknown),
                            tone = if (allOk) DiagnosticCheckTone.Ok else DiagnosticCheckTone.Unknown,
                        )
                    }
                }
                else -> {
                    visibleChecks.forEachIndexed { index, item ->
                        if (index > 0) HorizontalDivider(color = Line)
                        DiagnosticCheckRow(item = item)
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticCheckRow(
    item: DiagnosticCheckUiItem,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 63.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        DiagnosticLeadingIcon(item.tone)
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(
                text = item.title,
                color = Ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (!item.subtitle.isNullOrEmpty()) {
                Text(
                    text = item.subtitle,
                    color = Muted,
                    fontSize = 12.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val onAction = item.onAction
        val actionLabel = item.actionLabel
        if (onAction != null && actionLabel != null) {
            CompactDiagnosticAction(
                label = actionLabel,
                onClick = onAction,
            )
        } else if (item.statusLabel != null) {
            DiagnosticStatusPill(
                label = item.statusLabel,
                tone = item.tone,
            )
        }
    }
}

@Composable
private fun DiagnosticsSmartSection(
    symptom: String,
    onSymptomChange: (String) -> Unit,
    modelConfigured: Boolean?,
    smartState: SmartDiagnosticState,
    onRunSmartDiagnosis: () -> Unit,
) {
    val running = smartState.phase == SmartDiagnosticPhase.RUNNING
    val canRun = modelConfigured == true && !running
    Section(stringResource(R.string.elym_diag_section_smart)) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Input(
                value = symptom,
                onChange = onSymptomChange,
                hint = stringResource(R.string.elym_diag_symptom_hint),
                modifier = Modifier.fillMaxWidth(),
                multiline = true,
                label = stringResource(R.string.elym_diag_symptom_hint),
            )
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Action(
                    label = stringResource(
                        if (running) R.string.elym_diag_smart_running else R.string.elym_diag_smart_run,
                    ),
                    onClick = onRunSmartDiagnosis,
                    primary = true,
                    enabled = canRun,
                )
                if (running) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = Accent,
                    )
                } else if (modelConfigured == false) {
                    Text(
                        text = stringResource(R.string.elym_diag_model_missing_short),
                        color = Muted,
                        fontSize = 12.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            SmartDiagnosisInlineResult(smartState)
        }
    }
}

@Composable
private fun SmartDiagnosisInlineResult(smartState: SmartDiagnosticState) {
    val resultShape = RoundedCornerShape(16.dp)
    when (smartState.phase) {
        SmartDiagnosticPhase.COMPLETED -> {
            val conclusion = smartState.conclusion?.takeIf { it.isNotBlank() } ?: return
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(resultShape)
                    .background(PaperTop)
                    .border(1.dp, Accent.copy(alpha = 0.35f), resultShape)
                    .padding(13.dp),
            ) {
                Text(
                    text = conclusion,
                    color = Ink,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            }
        }
        SmartDiagnosticPhase.UNAVAILABLE -> {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(resultShape)
                    .background(PaperTop)
                    .border(1.dp, Line, resultShape)
                    .padding(13.dp),
            ) {
                Text(
                    text = stringResource(R.string.elym_diag_smart_unavailable),
                    color = Muted,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            }
        }
        SmartDiagnosticPhase.FAILED -> {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(resultShape)
                    .background(Danger.copy(alpha = 0.08f))
                    .border(1.dp, Danger.copy(alpha = 0.28f), resultShape)
                    .padding(13.dp),
            ) {
                Text(
                    text = stringResource(smartFailureMessageRes(smartState.failureCode)),
                    color = Danger,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            }
        }
        SmartDiagnosticPhase.CANCELLED -> {
            Box(
                Modifier
                    .fillMaxWidth()
                    .clip(resultShape)
                    .background(PaperTop)
                    .border(1.dp, Line, resultShape)
                    .padding(13.dp),
            ) {
                Text(
                    text = stringResource(R.string.elym_diag_smart_cancelled),
                    color = Muted,
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                )
            }
        }
        SmartDiagnosticPhase.IDLE,
        SmartDiagnosticPhase.RUNNING,
        -> Unit
    }
}

@Composable
private fun DiagnosticsExportSection(
    busy: Boolean,
    onOpenBundleExport: () -> Unit,
    onCopyMarkdown: () -> Unit,
    onOpenIssue: () -> Unit,
) {
    Section(stringResource(R.string.elym_diag_section_export)) {
        ListRow(
            title = stringResource(R.string.elym_diag_export_bundle),
            icon = R.drawable.elym_box,
            onClick = onOpenBundleExport,
            enabled = !busy,
        )
        HorizontalDivider(color = Line)
        ListRow(
            title = stringResource(R.string.elym_diag_export_copy_md),
            icon = R.drawable.elym_info,
            onClick = onCopyMarkdown,
            enabled = !busy,
        )
        HorizontalDivider(color = Line)
        ListRow(
            title = stringResource(R.string.elym_diag_export_prefill_issue),
            icon = R.drawable.elym_send,
            onClick = onOpenIssue,
            enabled = !busy,
        )
    }
}

@Composable
private fun DiagnosticLeadingIcon(tone: DiagnosticCheckTone) {
    val background: Color
    val tint: Color
    val icon: Int
    when (tone) {
        DiagnosticCheckTone.Ok -> {
            background = ElymColors.successBackground
            tint = ElymColors.success
            icon = R.drawable.elym_check
        }
        DiagnosticCheckTone.Warning -> {
            background = ElymColors.warningBackground
            tint = ElymColors.warning
            icon = R.drawable.elym_info
        }
        DiagnosticCheckTone.Error -> {
            background = Danger.copy(alpha = 0.12f)
            tint = Danger
            icon = R.drawable.elym_info
        }
        DiagnosticCheckTone.Unknown -> {
            background = ElymColors.surfaceHigh
            tint = Muted
            icon = R.drawable.elym_info
        }
    }
    Box(
        Modifier
            .size(34.dp)
            .background(background, RoundedCornerShape(11.dp)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = tint,
        )
    }
}

@Composable
private fun DiagnosticStatusPill(label: String, tone: DiagnosticCheckTone) {
    val background = when (tone) {
        DiagnosticCheckTone.Ok -> ElymColors.successBackground
        DiagnosticCheckTone.Warning -> ElymColors.warningBackground
        DiagnosticCheckTone.Error -> Danger.copy(alpha = 0.12f)
        DiagnosticCheckTone.Unknown -> ElymColors.surfaceHigh
    }
    val foreground = when (tone) {
        DiagnosticCheckTone.Ok -> ElymColors.success
        DiagnosticCheckTone.Warning -> ElymColors.warning
        DiagnosticCheckTone.Error -> Danger
        DiagnosticCheckTone.Unknown -> Muted
    }
    Text(
        text = label,
        color = foreground,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = Modifier
            .clip(CircleShape)
            .background(background)
            .padding(horizontal = 8.dp, vertical = 4.dp),
    )
}

@Composable
private fun CompactDiagnosticAction(
    label: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.95f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "CompactDiagnosticAction scale",
    )
    Box(
        Modifier
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = 36.dp)
            .clip(CircleShape)
            .background(Soft.copy(alpha = if (enabled) 1f else 0.55f))
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 13.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = Accent,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun DiagnosticFullWidthAction(
    label: String,
    onClick: () -> Unit,
    primary: Boolean,
    enabled: Boolean = true,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.96f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "DiagnosticFullWidthAction scale",
    )
    val shape = CircleShape
    val background = if (primary) Accent else Soft
    val foreground = if (primary) AccentInk else Accent
    Box(
        Modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(background.copy(alpha = if (enabled) 1f else 0.55f))
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = foreground,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DiagnosticManifestFileRow(
    name: String,
    sizeText: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(11.dp),
    ) {
        Box(
            Modifier
                .size(32.dp)
                .background(Soft, RoundedCornerShape(10.dp)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.elym_box),
                contentDescription = null,
                modifier = Modifier.size(16.dp),
                tint = Accent,
            )
        }
        Text(
            text = name,
            color = if (enabled) Ink else Ink.copy(alpha = 0.55f),
            fontSize = 13.sp,
            fontFamily = FontFamily.Monospace,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f),
        )
        Text(
            text = sizeText,
            color = Muted,
            fontSize = 12.sp,
            maxLines = 1,
        )
        Icon(
            painter = painterResource(R.drawable.elym_chevron),
            contentDescription = null,
            modifier = Modifier.size(15.dp),
            tint = Muted,
        )
    }
}

@Composable
private fun DiagnosticExportFilePreviewContent(
    previewState: DiagnosticFilePreviewState,
    feedback: DiagnosticToastMessage?,
    onDismissFeedback: () -> Unit,
    onRetry: () -> Unit,
    onCopy: () -> Unit,
    onBack: () -> Unit,
) {
    when (previewState) {
        is DiagnosticFilePreviewState.Loading -> {
            Row(
                Modifier
                    .fillMaxWidth()
                    .padding(vertical = 18.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = Accent,
                )
                Text(
                    text = stringResource(R.string.elym_diag_preview_loading),
                    color = Muted,
                    fontSize = 14.sp,
                )
            }
            DiagnosticFullWidthAction(
                label = stringResource(R.string.elym_diag_preview_back),
                onClick = onBack,
                primary = false,
            )
        }
        is DiagnosticFilePreviewState.Failed -> {
            Group {
                Row(
                    Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(11.dp),
                ) {
                    DiagnosticLeadingIcon(DiagnosticCheckTone.Error)
                    Text(
                        text = stringResource(R.string.elym_diag_preview_failed),
                        color = Ink,
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    CompactDiagnosticAction(
                        label = stringResource(R.string.elym_diag_retry),
                        onClick = onRetry,
                    )
                }
            }
            DiagnosticFullWidthAction(
                label = stringResource(R.string.elym_diag_preview_back),
                onClick = onBack,
                primary = false,
            )
        }
        is DiagnosticFilePreviewState.Loaded -> {
            val previewShape = RoundedCornerShape(14.dp)
            if (previewState.content.isEmpty()) {
                Group {
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 22.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.elym_diag_preview_empty),
                            color = Muted,
                            fontSize = 13.sp,
                        )
                    }
                }
            } else {
                Box(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = 120.dp, max = 300.dp)
                        .clip(previewShape)
                        .background(PaperTop)
                        .border(1.dp, Line, previewShape)
                        .verticalScroll(rememberScrollState())
                        .padding(12.dp),
                ) {
                    Text(
                        text = previewState.content,
                        color = Ink,
                        fontSize = 12.sp,
                        lineHeight = 18.sp,
                        fontFamily = FontFamily.Monospace,
                    )
                }
            }
            feedback?.let { message ->
                DiagnosticSheetFeedbackBanner(
                    feedback = message,
                    onDismiss = onDismissFeedback,
                )
            }
            Row(
                Modifier.fillMaxWidth().padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Box(Modifier.weight(1f)) {
                    DiagnosticFullWidthAction(
                        label = stringResource(R.string.elym_diag_preview_copy),
                        onClick = onCopy,
                        primary = true,
                        enabled = previewState.content.isNotEmpty(),
                    )
                }
                Box(Modifier.weight(1f)) {
                    DiagnosticFullWidthAction(
                        label = stringResource(R.string.elym_diag_preview_back),
                        onClick = onBack,
                        primary = false,
                    )
                }
            }
        }
    }
}

@Composable
private fun DiagnosticSheetFeedbackBanner(
    feedback: DiagnosticToastMessage,
    onDismiss: () -> Unit,
) {
    val tint = when (feedback.tone) {
        DiagnosticToastTone.Success -> ElymColors.success
        DiagnosticToastTone.Error -> Danger
    }
    val background = when (feedback.tone) {
        DiagnosticToastTone.Success -> ElymColors.successBackground
        DiagnosticToastTone.Error -> Danger.copy(alpha = 0.08f)
    }
    val icon = when (feedback.tone) {
        DiagnosticToastTone.Success -> R.drawable.elym_check
        DiagnosticToastTone.Error -> R.drawable.elym_info
    }
    val shape = RoundedCornerShape(14.dp)
    Row(
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(background)
            .border(1.dp, tint.copy(alpha = 0.28f), shape)
            .clickable(onClick = onDismiss)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(16.dp), tint = tint)
        Text(
            text = feedback.message,
            color = if (feedback.tone == DiagnosticToastTone.Error) Danger else Ink,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun DiagnosticFloatingToast(
    toast: DiagnosticToastMessage,
    onDismiss: () -> Unit,
) {
    val tint = when (toast.tone) {
        DiagnosticToastTone.Success -> ElymColors.success
        DiagnosticToastTone.Error -> Danger
    }
    val borderColor = tint.copy(alpha = 0.30f)
    val icon = when (toast.tone) {
        DiagnosticToastTone.Success -> R.drawable.elym_check
        DiagnosticToastTone.Error -> R.drawable.elym_info
    }
    Surface(
        modifier = Modifier
            .widthIn(max = 360.dp)
            .clip(CircleShape)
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
                text = toast.message,
                color = Ink,
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

private enum class DiagnosticCheckTone {
    Ok,
    Warning,
    Error,
    Unknown,
}

private enum class DiagnosticToastTone {
    Success,
    Error,
}

private sealed interface DiagnosticFilePreviewState {
    val entryName: String

    data class Loading(override val entryName: String) : DiagnosticFilePreviewState

    data class Loaded(override val entryName: String, val content: String) : DiagnosticFilePreviewState

    data class Failed(override val entryName: String) : DiagnosticFilePreviewState
}

private data class DiagnosticToastMessage(
    val message: String,
    val tone: DiagnosticToastTone,
)

private data class DiagnosticCheckUiItem(
    val id: String,
    val title: String,
    val subtitle: String? = null,
    val tone: DiagnosticCheckTone,
    val isIssue: Boolean,
    val statusLabel: String? = null,
    val actionLabel: String? = null,
    val onAction: (() -> Unit)? = null,
)

@Composable
private fun buildDiagnosticCheckItems(
    snapshot: DiagnosticSnapshot?,
    modelConfigured: Boolean?,
    onConfigureModels: () -> Unit,
    onRepair: (DiagnosticRepairTarget) -> Unit,
): List<DiagnosticCheckUiItem> {
    if (snapshot == null && modelConfigured == null) return emptyList()
    val items = mutableListOf<DiagnosticCheckUiItem>()
    if (modelConfigured != null) {
        items += if (!modelConfigured) {
            DiagnosticCheckUiItem(
                id = "text_model",
                title = stringResource(R.string.elym_diag_check_model_missing),
                tone = DiagnosticCheckTone.Error,
                isIssue = true,
                actionLabel = stringResource(R.string.elym_diag_action_configure),
                onAction = onConfigureModels,
            )
        } else {
            DiagnosticCheckUiItem(
                id = "text_model",
                title = stringResource(R.string.elym_diag_check_model_ok),
                tone = DiagnosticCheckTone.Ok,
                isIssue = false,
                statusLabel = stringResource(R.string.elym_diag_status_ok),
            )
        }
    }
    if (snapshot != null) {
        val checksById = snapshot.checks.associateBy { it.id }
        val orderedIds = listOf(
            DiagnosticCheckId.NOTIFICATION_PERMISSION,
            DiagnosticCheckId.FOREGROUND_SERVICE_CHANNEL,
            DiagnosticCheckId.BATTERY_OPTIMIZATION,
            DiagnosticCheckId.APP_BACKGROUND_RESTRICTION,
            DiagnosticCheckId.VENDOR_AUTO_START,
            DiagnosticCheckId.GUEST_PROCESS_LIMIT,
            DiagnosticCheckId.PLATFORM_RUNTIME,
            DiagnosticCheckId.SESSION_RUNTIME,
            DiagnosticCheckId.CACHE_HEALTH,
        )
        orderedIds.forEach { checkId ->
            val check = checksById[checkId] ?: return@forEach
            items += mapDiagnosticCheckToUiItem(
                check = check,
                platforms = snapshot.platforms,
                sessions = snapshot.sessions,
                cache = snapshot.cache,
                onRepair = onRepair,
            )
        }
    }
    return items
}

@Composable
private fun repairActionLabel(target: DiagnosticRepairTarget): String = when (target) {
    is DiagnosticRepairTarget.BackgroundSettings -> stringResource(R.string.elym_diag_action_settings)
    DiagnosticRepairTarget.OpenPlatforms -> stringResource(R.string.elym_diag_action_open)
    is DiagnosticRepairTarget.OpenSession -> stringResource(R.string.elym_diag_action_open)
}

@Composable
private fun mapDiagnosticCheckToUiItem(
    check: DiagnosticCheckResult,
    platforms: PlatformDiagnosticSummary,
    sessions: SessionDiagnosticSummary,
    cache: CacheDiagnosticSummary,
    onRepair: (DiagnosticRepairTarget) -> Unit,
): DiagnosticCheckUiItem {
    val target = check.repairTarget
    val actionLabel = target?.let { repairActionLabel(it) }
    val onAction = target?.let { repairTarget -> { onRepair(repairTarget) } }
    val statusLabel = when (check.state) {
        DiagnosticCheckState.OK -> stringResource(R.string.elym_diag_status_ok)
        DiagnosticCheckState.NEEDS_ATTENTION -> stringResource(R.string.elym_diag_status_attention)
        DiagnosticCheckState.UNKNOWN -> stringResource(R.string.elym_diag_status_unknown)
    }
    val hasPlatformFailures = (platforms.failedCount ?: 0) > 0
    val hasSessionFailures = (sessions.failedCount ?: 0) > 0

    val title: String
    val subtitle: String?
    val tone: DiagnosticCheckTone
    val isIssue = check.state == DiagnosticCheckState.NEEDS_ATTENTION

    when (check.id) {
        DiagnosticCheckId.NOTIFICATION_PERMISSION -> {
            subtitle = null
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_notif_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_notif_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_notif_unknown
                },
            )
            tone = defaultTone(check.state)
        }
        DiagnosticCheckId.FOREGROUND_SERVICE_CHANNEL -> {
            subtitle = null
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_fgs_channel_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_fgs_channel_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_fgs_channel_unknown
                },
            )
            tone = defaultTone(check.state)
        }
        DiagnosticCheckId.BATTERY_OPTIMIZATION -> {
            subtitle = null
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_battery_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_battery_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_battery_unknown
                },
            )
            tone = defaultTone(check.state)
        }
        DiagnosticCheckId.APP_BACKGROUND_RESTRICTION -> {
            subtitle = null
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_bg_restriction_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_bg_restriction_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_bg_restriction_unknown
                },
            )
            tone = defaultTone(check.state)
        }
        DiagnosticCheckId.VENDOR_AUTO_START -> {
            subtitle = null
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_vendor_autostart_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_vendor_autostart_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_vendor_autostart_unknown
                },
            )
            tone = defaultTone(check.state)
        }
        DiagnosticCheckId.GUEST_PROCESS_LIMIT -> {
            subtitle = null
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_guest_process_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_guest_process_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_guest_process_unknown
                },
            )
            tone = defaultTone(check.state)
        }
        DiagnosticCheckId.PLATFORM_RUNTIME -> {
            subtitle = formatPlatformSummary(platforms)
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> {
                        if (hasPlatformFailures) {
                            R.string.elym_diag_check_platform_failed
                        } else {
                            R.string.elym_diag_check_platform_attention
                        }
                    }
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_platform_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_platform_unknown
                },
            )
            tone = when (check.state) {
                DiagnosticCheckState.NEEDS_ATTENTION -> {
                    if (hasPlatformFailures) DiagnosticCheckTone.Error else DiagnosticCheckTone.Warning
                }
                DiagnosticCheckState.OK -> DiagnosticCheckTone.Ok
                DiagnosticCheckState.UNKNOWN -> DiagnosticCheckTone.Unknown
            }
        }
        DiagnosticCheckId.SESSION_RUNTIME -> {
            subtitle = formatSessionSummary(sessions)
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_session_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_session_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_session_unknown
                },
            )
            tone = when (check.state) {
                DiagnosticCheckState.NEEDS_ATTENTION -> {
                    if (hasSessionFailures) DiagnosticCheckTone.Error else DiagnosticCheckTone.Warning
                }
                DiagnosticCheckState.OK -> DiagnosticCheckTone.Ok
                DiagnosticCheckState.UNKNOWN -> DiagnosticCheckTone.Unknown
            }
        }
        DiagnosticCheckId.CACHE_HEALTH -> {
            subtitle = formatCacheSummary(cache)
            title = stringResource(
                when (check.state) {
                    DiagnosticCheckState.NEEDS_ATTENTION -> R.string.elym_diag_check_cache_attention
                    DiagnosticCheckState.OK -> R.string.elym_diag_check_cache_ok
                    DiagnosticCheckState.UNKNOWN -> R.string.elym_diag_check_cache_unknown
                },
            )
            tone = defaultTone(check.state)
        }
    }

    return DiagnosticCheckUiItem(
        id = check.id.name,
        title = title,
        subtitle = subtitle,
        tone = tone,
        isIssue = isIssue,
        statusLabel = statusLabel,
        actionLabel = actionLabel,
        onAction = onAction,
    )
}

private fun defaultTone(state: DiagnosticCheckState): DiagnosticCheckTone = when (state) {
    DiagnosticCheckState.OK -> DiagnosticCheckTone.Ok
    DiagnosticCheckState.NEEDS_ATTENTION -> DiagnosticCheckTone.Warning
    DiagnosticCheckState.UNKNOWN -> DiagnosticCheckTone.Unknown
}

@Composable
private fun formatPlatformSummary(platforms: PlatformDiagnosticSummary): String? {
    val parts = buildList {
        platforms.failedCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_platform_failed, it)) }
        platforms.retryingCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_platform_retrying, it)) }
        platforms.connectingCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_platform_connecting, it)) }
        platforms.stoppingCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_platform_stopping, it)) }
        platforms.connectedCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_platform_connected, it)) }
        if (isEmpty()) {
            platforms.stoppedCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_platform_stopped, it)) }
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun formatSessionSummary(sessions: SessionDiagnosticSummary): String? {
    val parts = buildList {
        sessions.failedCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_session_failed, it)) }
        sessions.runningCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_session_running, it)) }
        sessions.pausedCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_session_paused, it)) }
        sessions.waitingForAnswerCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_session_waiting, it)) }
        sessions.queuedInputCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_session_queued, it)) }
        if (isEmpty()) {
            sessions.idleCount?.takeIf { it > 0 }?.let { add(stringResource(R.string.elym_diag_session_idle, it)) }
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

@Composable
private fun formatCacheSummary(cache: CacheDiagnosticSummary): String? {
    val parts = buildList {
        cache.reclaimableBytes?.takeIf { it > 0L }?.let {
            add(stringResource(R.string.elym_diag_cache_reclaimable, formatTransferBytes(it)))
        }
        cache.protectedBytes?.takeIf { it > 0L }?.let {
            add(stringResource(R.string.elym_diag_cache_protected, formatTransferBytes(it)))
        }
        cache.recentCrashCount?.takeIf { it > 0 }?.let {
            add(pluralStringResource(R.plurals.elym_diag_recent_crashes, it, it))
        }
    }
    return parts.takeIf { it.isNotEmpty() }?.joinToString(" · ")
}

private fun smartFailureMessageRes(code: SmartDiagnosticFailureCode?): Int = when (code) {
    SmartDiagnosticFailureCode.LOCAL_STATUS_UNAVAILABLE -> R.string.elym_diag_smart_err_local
    SmartDiagnosticFailureCode.MODEL_CONFIGURATION -> R.string.elym_diag_smart_err_config
    SmartDiagnosticFailureCode.NETWORK -> R.string.elym_diag_smart_err_network
    SmartDiagnosticFailureCode.AUTHENTICATION -> R.string.elym_diag_smart_err_auth
    SmartDiagnosticFailureCode.MODEL_REJECTED -> R.string.elym_diag_smart_err_rejected
    SmartDiagnosticFailureCode.INVALID_RESPONSE -> R.string.elym_diag_smart_err_invalid
    SmartDiagnosticFailureCode.EMPTY_RESPONSE -> R.string.elym_diag_smart_err_empty
    SmartDiagnosticFailureCode.UNKNOWN,
    null,
    -> R.string.elym_diag_smart_err_unknown
}

private fun buildDiagnosticZipFileName(generatedAtEpochMillis: Long?): String {
    if (generatedAtEpochMillis == null || generatedAtEpochMillis <= 0L) {
        return "elymbot-diagnostics.zip"
    }
    val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)
    return "elymbot-diagnostics-${formatter.format(Date(generatedAtEpochMillis))}.zip"
}

private fun buildDiagnosticIssueTitle(symptom: String, fallback: String): String {
    val firstLine = symptom.lineSequence()
        .map { it.trim() }
        .firstOrNull { it.isNotEmpty() }
    return firstLine ?: fallback
}
