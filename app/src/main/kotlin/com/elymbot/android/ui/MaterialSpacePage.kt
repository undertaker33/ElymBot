package com.elymbot.android.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateHolder
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.android.data.MaterialArchiveItem
import com.elymbot.android.data.MaterialAvailability
import com.elymbot.android.data.MaterialCategory
import com.elymbot.android.data.MaterialEntry
import com.elymbot.android.data.MaterialResult
import com.elymbot.android.data.MaterialSession
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch

private sealed interface MaterialSheetState {
    data object SpaceMenu : MaterialSheetState
    data object ConfirmRevoke : MaterialSheetState
    data object SortMenu : MaterialSheetState
    data class CreateMenu(val parent: MaterialEntry) : MaterialSheetState
    data class NamePrompt(
        val mode: NamePromptMode,
        val initialValue: String,
    ) : MaterialSheetState
    data class ItemMenu(val target: MaterialActionTarget) : MaterialSheetState
    data class FolderMenu(val folder: MaterialEntry) : MaterialSheetState
    data class MovePicker(val source: MoveSource) : MaterialSheetState
    data class ConfirmMove(val source: MoveSource, val destination: MaterialEntry) : MaterialSheetState
    data class ConfirmDelete(val entry: MaterialEntry) : MaterialSheetState
    data class TextEditor(
        val title: String,
        val initialText: String,
        val target: MaterialActionTarget,
        val suggestedCopyName: String,
        val allowInPlaceSave: Boolean,
    ) : MaterialSheetState
}

private sealed interface NamePromptMode {
    data class CreateFile(val parent: MaterialEntry) : NamePromptMode
    data class CreateFolder(val parent: MaterialEntry) : NamePromptMode
    data class RenameEntry(val entry: MaterialEntry) : NamePromptMode
    data class SaveAsWorkspace(val target: MaterialActionTarget, val overrideText: String? = null) : NamePromptMode
}

private sealed interface MoveSource {
    data class Ordinary(val entry: MaterialEntry) : MoveSource
    data class Attachment(val item: MaterialArchiveItem) : MoveSource
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MaterialSpacePage(
    model: ElymBotViewModel,
    current: Boolean,
    back: () -> Unit,
    onOpenSessionMessage: suspend (sessionId: String, messageId: String?, recordId: String?) -> Boolean,
    onLaunchShare: ((Intent) -> Boolean)? = null,
    onLaunchView: ((Intent) -> Boolean)? = null,
    visibleMediaSpace: StateFlow<MediaSpaceUiState?>? = null,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val service = model.service
    val observedSpace by (visibleMediaSpace?.collectAsStateWithLifecycle()
        ?: remember(service) { service.mediaSpace }.collectAsStateWithLifecycle(initialValue = null))
    val latestOnLaunchShare by rememberUpdatedState(onLaunchShare)
    val latestOnLaunchView by rememberUpdatedState(onLaunchView)
    val exportLaunchHolder = remember { mutableStateOf<((ExportDocumentRequest) -> Unit)?>(null) }
    val pendingPicker = rememberSaveable(saver = MaterialPendingPicker.Saver) { MaterialPendingPicker() }

    val controller = remember(service, scope, context) {
        MaterialSpaceController(
            context = context,
            service = service,
            scope = scope,
            pendingPicker = pendingPicker,
            launchExportPicker = { request ->
                val launch = exportLaunchHolder.value ?: throw IllegalStateException("Export picker unavailable")
                launch(request)
            },
            launchShareIntent = { intent ->
                val override = latestOnLaunchShare
                if (override != null) {
                    override(intent)
                } else {
                    try {
                        context.startActivity(intent)
                        true
                    } catch (_: ActivityNotFoundException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                }
            },
            canLaunchViewIntent = { intent -> latestOnLaunchView != null || hasMaterialVideoHandler(context, intent) },
            launchViewIntent = { intent ->
                val override = latestOnLaunchView
                if (override != null) {
                    override(intent)
                } else {
                    try {
                        context.startActivity(intent)
                        true
                    } catch (_: ActivityNotFoundException) {
                        false
                    } catch (_: SecurityException) {
                        false
                    }
                }
            },
        )
    }

    pendingPicker.treeRequestId?.let { requestId ->
        key(requestId) {
            val launcher = rememberLauncherForActivityResult(OpenMediaSpaceTreeContract()) { result ->
                controller.onTreePickerResult(requestId, result)
            }
            LaunchedEffect(requestId) {
                if (!pendingPicker.treeLaunched) {
                    pendingPicker.treeLaunched = true
                    try {
                        launcher.launch(Unit)
                    } catch (_: ActivityNotFoundException) {
                        controller.onTreePickerLaunchFailed(requestId)
                    } catch (_: SecurityException) {
                        controller.onTreePickerLaunchFailed(requestId)
                    } catch (_: IllegalStateException) {
                        controller.onTreePickerLaunchFailed(requestId)
                    }
                }
            }
        }
    }
    val exportPickerLauncher = rememberLauncherForActivityResult(
        contract = CreateMaterialDocumentContract(),
        onResult = controller::onExportPickerResult,
    )
    exportLaunchHolder.value = { exportPickerLauncher.launch(it) }

    DisposableEffect(controller) {
        onDispose { controller.dispose() }
    }

    // ElymBotApp refreshes the grant on resume. Wait for the service's first real snapshot.
    var resumeCount by remember(controller) { mutableStateOf(0) }
    LifecycleResumeEffect(controller) {
        resumeCount++
        onPauseOrDispose {}
    }
    val mediaSpace = observedSpace
    LaunchedEffect(controller, mediaSpace, resumeCount, current) {
        if (current && mediaSpace != null && resumeCount > 0) controller.refreshAll()
    }

    var activeSheet by remember { mutableStateOf<MaterialSheetState?>(null) }
    var operationGeneration by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    val shareChooserTitle = stringResource(R.string.ms_share_chooser_title)
    val videoOpenChooserTitle = stringResource(R.string.ms_video_open_chooser_title)
    val latestOpenSessionMessage by rememberUpdatedState(onOpenSessionMessage)

    fun jumpToOriginalSession(sessionId: String, messageId: String?, recordId: String?) {
        scope.launch {
            val opened = try {
                latestOpenSessionMessage(sessionId, messageId, recordId)
            } catch (c: CancellationException) {
                throw c
            } catch (_: Exception) {
                false
            }
            if (!opened) {
                controller.showError(R.string.ms_original_session_unavailable)
            }
        }
    }

    fun openTextEditor(target: MaterialActionTarget, title: String, suggestedCopyName: String, allowInPlaceSave: Boolean) {
        if (controller.busy) return
        val origin = activeSheet
        val generation = ++operationGeneration
        scope.launch {
            var editorTarget = target
            val textResult: MaterialResult<String> = when (target) {
                is MaterialActionTarget.OrdinaryFile -> {
                    val mf = controller.files ?: run {
                        controller.showError(R.string.ms_err_no_directory)
                        return@launch
                    }
                    val inspected = when (val res = mf.inspect(target.entry.ref, MATERIAL_EDIT_MAX_BYTES)) {
                        is MaterialResult.Success -> res.value
                        else -> {
                            controller.showError(materialResultMessageRes(res))
                            return@launch
                        }
                    }
                    editorTarget = MaterialActionTarget.OrdinaryFile(inspected)
                    mf.read(inspected.ref, MATERIAL_EDIT_MAX_BYTES, { true }) { input ->
                        readBoundedText(input, MATERIAL_EDIT_MAX_BYTES).first
                    }
                }
                is MaterialActionTarget.ArchiveItem -> {
                    val arc = controller.archive ?: run {
                        controller.showError(R.string.ms_err_unavailable)
                        return@launch
                    }
                    arc.read(target.item.key, MATERIAL_EDIT_MAX_BYTES, { true }) { input ->
                        readBoundedText(input, MATERIAL_EDIT_MAX_BYTES).first
                    }
                }
                is MaterialActionTarget.SessionJsonl -> {
                    val arc = controller.archive ?: run {
                        controller.showError(R.string.ms_err_unavailable)
                        return@launch
                    }
                    arc.readSession(target.session.id, target.category, MATERIAL_EDIT_MAX_BYTES, { true }) { input ->
                        readBoundedText(input, MATERIAL_EDIT_MAX_BYTES).first
                    }
                }
            }
            if (operationGeneration != generation || activeSheet !== origin) return@launch
            when (textResult) {
                is MaterialResult.Success -> {
                    activeSheet = MaterialSheetState.TextEditor(
                        title = title,
                        initialText = textResult.value,
                        target = editorTarget,
                        suggestedCopyName = suggestedCopyName,
                        allowInPlaceSave = allowInPlaceSave,
                    )
                }
                else -> controller.showError(materialResultMessageRes(textResult))
            }
        }
    }

    fun inspectEntry(entry: MaterialEntry, onReady: (MaterialEntry) -> Unit) {
        if (controller.busy) return
        val origin = activeSheet
        val generation = ++operationGeneration
        scope.launch {
            val files = controller.files ?: run {
                controller.showError(R.string.ms_err_no_directory)
                return@launch
            }
            val result = files.inspect(entry.ref, MATERIAL_EXPORT_SHARE_MAX_BYTES)
            if (operationGeneration != generation || activeSheet !== origin) return@launch
            when (result) {
                is MaterialResult.Success -> onReady(result.value)
                else -> controller.showError(materialResultMessageRes(result))
            }
        }
    }

    fun inspectAttachment(item: MaterialArchiveItem, onReady: (MaterialArchiveItem) -> Unit) {
        val origin = activeSheet
        val generation = ++operationGeneration
        scope.launch {
            val archive = controller.archive ?: run {
                controller.showError(R.string.ms_err_unavailable)
                return@launch
            }
            val result = archive.inspect(item.key)
            if (operationGeneration != generation || activeSheet !== origin) return@launch
            when (result) {
                is MaterialResult.Success -> if (result.value.availability != MaterialAvailability.UNAVAILABLE) {
                    onReady(result.value)
                } else controller.showError(R.string.ms_err_unavailable)
                else -> controller.showError(materialResultMessageRes(result))
            }
        }
    }

    LaunchedEffect(controller.toastTick, controller.toastMessageRes) {
        if (controller.toastMessageRes != null) {
            delay(2000L)
            controller.clearToast()
        }
    }

    val handleBack: () -> Unit = {
        when {
            activeSheet != null -> activeSheet = null
            controller.pop() -> Unit
            else -> back()
        }
    }

    BackHandler(enabled = current && (activeSheet != null || controller.routeStack.size > 1), onBack = handleBack)

    val reduced = LocalReducedMotion.current

    Box(Modifier.fillMaxSize().testTag("ms_page_root")) {
        MaterialNavigation(controller, current) { destination, active ->
            val route = destination.route
            var query by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
            var searchSubmitTick by rememberSaveable { mutableStateOf(0) }
            MaterialSpaceHeader(
                active = active,
                route = route,
                searchQuery = query,
                onSearchQueryChange = { query = it },
                onSearchSubmit = { searchSubmitTick++ },
                onBack = handleBack,
                onOpenSearch = { controller.push(MaterialRoute.Search) },
                onClearOrCloseSearch = {
                    if (query.text.isNotEmpty()) {
                        query = TextFieldValue()
                    } else {
                        controller.pop()
                    }
                },
                onOpenSpaceMenu = { activeSheet = MaterialSheetState.SpaceMenu },
                onOpenItemMenu = { target -> activeSheet = MaterialSheetState.ItemMenu(target) },
            )

            Box(Modifier.weight(1f).fillMaxWidth().then(LocalPageBodyMotion.current)) {
                if (delayedMaterialLoading(route == MaterialRoute.Home && mediaSpace == null)) {
                    Text(stringResource(R.string.ms_loading), color = Muted, modifier = Modifier.align(Alignment.Center))
                }
                when (route) {
                    MaterialRoute.Home -> if (mediaSpace != null) MaterialHomeContent(
                        tab = destination.tab,
                        mediaSpace = mediaSpace,
                        controller = controller,
                        onOpenSpaceMenu = { activeSheet = MaterialSheetState.SpaceMenu },
                        onOpenSortMenu = { activeSheet = MaterialSheetState.SortMenu },
                        onOpenCreateMenu = { parent -> activeSheet = MaterialSheetState.CreateMenu(parent) },
                        onOpenFolderMenu = { folder -> activeSheet = MaterialSheetState.FolderMenu(folder) },
                        onOpenFileMenu = { file -> activeSheet = MaterialSheetState.ItemMenu(MaterialActionTarget.OrdinaryFile(file)) },
                        onSelectDirectory = { controller.requestPickRootDirectory() },
                    )
                    MaterialRoute.Search -> MaterialSearchContent(
                        controller = controller,
                        active = active,
                        query = query.text,
                        searchSubmitTick = searchSubmitTick,
                        onOpenSortMenu = { activeSheet = MaterialSheetState.SortMenu },
                        onOpenNodeMenu = { node ->
                            nodeToActionTarget(node, controller.sessions)?.let {
                                activeSheet = MaterialSheetState.ItemMenu(it)
                            }
                        },
                    )
                    is MaterialRoute.DocumentFolder -> MaterialDocumentFolderContent(
                        folder = route.entry,
                        controller = controller,
                        onOpenSortMenu = { activeSheet = MaterialSheetState.SortMenu },
                        onOpenCreateMenu = { activeSheet = MaterialSheetState.CreateMenu(route.entry) },
                        onOpenFolderMenu = { child -> activeSheet = MaterialSheetState.FolderMenu(child) },
                        onOpenFileMenu = { child -> activeSheet = MaterialSheetState.ItemMenu(MaterialActionTarget.OrdinaryFile(child)) },
                    )
                    is MaterialRoute.ArchiveCategory -> MaterialArchiveCategoryContent(
                        category = route.category,
                        controller = controller,
                        onOpenSortMenu = { activeSheet = MaterialSheetState.SortMenu },
                        onOpenNodeMenu = { node ->
                            nodeToActionTarget(node, controller.sessions)?.let {
                                activeSheet = MaterialSheetState.ItemMenu(it)
                            }
                        },
                    )
                    is MaterialRoute.SessionDetail -> MaterialSessionDetailContent(
                        session = route.session,
                        controller = controller,
                        onOpenItemMenu = { target -> activeSheet = MaterialSheetState.ItemMenu(target) },
                    )
                    is MaterialRoute.TypeList -> MaterialTypeListContent(
                        active = active,
                        filter = route.filter,
                        controller = controller,
                        onOpenSortMenu = { activeSheet = MaterialSheetState.SortMenu },
                        onOpenNodeMenu = { node ->
                            nodeToActionTarget(node, controller.sessions)?.let {
                                activeSheet = MaterialSheetState.ItemMenu(it)
                            }
                        },
                    )
                    is MaterialRoute.FilePreview -> MaterialFilePreviewScreen(
                        entry = route.entry,
                        controller = controller,
                        onNavigateParent = { controller.pop() },
                        onRequestSaveAs = { target, name ->
                            activeSheet = MaterialSheetState.NamePrompt(
                                mode = NamePromptMode.SaveAsWorkspace(target),
                                initialValue = name,
                            )
                        },
                        onRequestShare = { target -> controller.shareTarget(target, shareChooserTitle) },
                        onOpenExternalVideo = { target -> controller.openVideoExternally(target, videoOpenChooserTitle) },
                    )
                    is MaterialRoute.ArchivePreview -> MaterialArchivePreviewScreen(
                        item = route.item,
                        session = route.session,
                        controller = controller,
                        onViewOriginalMessage = { session, msgId, recId ->
                            controller.openSessionChat(session, initialRaw = false, anchorMessageId = msgId, anchorRecordId = recId)
                        },
                        onOpenOriginalSession = { sessionId, msgId, recId ->
                            jumpToOriginalSession(sessionId, msgId, recId)
                        },
                        onNavigateCategory = { cat -> controller.push(MaterialRoute.ArchiveCategory(cat)) },
                        onRequestSaveAs = { target, name ->
                            activeSheet = MaterialSheetState.NamePrompt(
                                mode = NamePromptMode.SaveAsWorkspace(target),
                                initialValue = name,
                            )
                        },
                        onRequestShare = { target -> controller.shareTarget(target, shareChooserTitle) },
                        onOpenExternalVideo = { target -> controller.openVideoExternally(target, videoOpenChooserTitle) },
                    )
                    is MaterialRoute.SessionChatPreview -> MaterialSessionChatPreviewScreen(
                        session = route.session,
                        initialRaw = route.initialRaw,
                        anchorMessageId = route.anchorMessageId,
                        anchorRecordId = route.anchorRecordId,
                        controller = controller,
                        onOpenAttachment = { item -> controller.openListedArchive(item, videoOpenChooserTitle) },
                        onOpenOriginalSession = { sessionId, msgId, recId ->
                            jumpToOriginalSession(sessionId, msgId, recId)
                        },
                        onRequestSaveAs = { target, name ->
                            activeSheet = MaterialSheetState.NamePrompt(
                                mode = NamePromptMode.SaveAsWorkspace(target),
                                initialValue = name,
                            )
                        },
                        onRequestShare = { target -> controller.shareTarget(target, shareChooserTitle) },
                    )
                }
            }
        }

        // Floating toast feedback
        AnimatedVisibility(
            visible = controller.toastMessageRes != null,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 20.dp, vertical = 72.dp),
            enter = if (reduced) EnterTransition.None else fadeIn(),
            exit = if (reduced) ExitTransition.None else fadeOut(),
        ) {
            controller.toastMessageRes?.let { res ->
                Surface(
                    modifier = Modifier
                        .clip(CircleShape)
                        .clickable { controller.clearToast() }
                        .testTag("ms_toast"),
                    shape = CircleShape,
                    color = Ink,
                    shadowElevation = 6.dp,
                ) {
                    Text(
                        text = stringResource(res),
                        color = SurfaceColor,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
                    )
                }
            }
        }
    }

    // Active Sheet Overlays
    if (current && mediaSpace != null) {
        when (val sheet = activeSheet) {
            MaterialSheetState.SpaceMenu -> {
                val rootLabel = mediaSpace.directoryName?.takeIf { it.isNotBlank() }
                    ?: controller.rootEntry?.name
                    ?: stringResource(R.string.media_space_title)
                Sheet(title = rootLabel, onDismiss = { activeSheet = null }, canDismiss = !controller.busy) {
                    if (mediaSpace.configured) {
                        Row(
                            Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(rootLabel, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, modifier = Modifier.weight(1f))
                            Badge(
                                label = stringResource(
                                    if (mediaSpace.available) R.string.media_space_status_available
                                    else R.string.media_space_status_unavailable,
                                ),
                                success = mediaSpace.available,
                            )
                        }
                    }
                    SheetActionItem(
                        label = stringResource(
                            if (mediaSpace.configured) R.string.media_space_change_directory else R.string.ms_select_directory,
                        ),
                        glyph = MaterialGlyphKind.FOLDER,
                        enabled = !controller.busy && !controller.pickingTree,
                        onClick = {
                            activeSheet = null
                            controller.requestPickRootDirectory()
                        },
                    )
                    if (mediaSpace.configured) {
                        SheetActionItem(
                            label = stringResource(R.string.media_space_revoke_access),
                            glyph = MaterialGlyphKind.DELETE,
                            danger = true,
                            enabled = !controller.busy && !controller.pickingTree,
                            onClick = { activeSheet = MaterialSheetState.ConfirmRevoke },
                        )
                    }
                }
            }
            MaterialSheetState.ConfirmRevoke -> {
                Sheet(title = stringResource(R.string.ms_confirm_revoke_title), onDismiss = { activeSheet = null }, canDismiss = !controller.busy) {
                    Text(stringResource(R.string.ms_confirm_revoke_message), color = Muted, fontSize = 14.sp, lineHeight = 21.sp)
                    SheetFooterButtons(
                        cancelLabel = stringResource(R.string.elym_cancel),
                        confirmLabel = stringResource(R.string.ms_confirm),
                        confirmDanger = true,
                        enabled = !controller.busy,
                        onCancel = { activeSheet = null },
                        onConfirm = {
                            activeSheet = null
                            controller.revokeRootAccess()
                        },
                    )
                }
            }
            MaterialSheetState.SortMenu -> {
                Sheet(title = stringResource(R.string.ms_sort), onDismiss = { activeSheet = null }) {
                    MaterialSortOrder.entries.forEach { order ->
                        val selected = controller.sortOrder == order
                        SheetActionItem(
                            label = stringResource(order.labelRes),
                            glyph = MaterialGlyphKind.SORT,
                            selected = selected,
                            onClick = {
                                controller.sortOrder = order
                                activeSheet = null
                            },
                        )
                    }
                }
            }
            is MaterialSheetState.CreateMenu -> {
                Sheet(title = stringResource(R.string.ms_create), onDismiss = { activeSheet = null }) {
                    SheetActionItem(
                        label = stringResource(R.string.ms_create_text_file),
                        glyph = MaterialGlyphKind.DOCUMENT,
                        onClick = {
                            activeSheet = MaterialSheetState.NamePrompt(
                                mode = NamePromptMode.CreateFile(sheet.parent),
                                initialValue = "",
                            )
                        },
                    )
                    SheetActionItem(
                        label = stringResource(R.string.ms_create_folder),
                        glyph = MaterialGlyphKind.FOLDER,
                        onClick = {
                            activeSheet = MaterialSheetState.NamePrompt(
                                mode = NamePromptMode.CreateFolder(sheet.parent),
                                initialValue = "",
                            )
                        },
                    )
                }
            }
            is MaterialSheetState.NamePrompt -> {
                var value by remember(sheet) { mutableStateOf(sheet.initialValue) }
                val title = when (sheet.mode) {
                    is NamePromptMode.CreateFile -> stringResource(R.string.ms_new_file_title)
                    is NamePromptMode.CreateFolder -> stringResource(R.string.ms_new_folder_title)
                    is NamePromptMode.RenameEntry -> stringResource(R.string.elym_rename)
                    is NamePromptMode.SaveAsWorkspace -> stringResource(
                        if (sheet.mode.overrideText != null) R.string.ms_save_modified_as else R.string.ms_save_as,
                    )
                }
                Sheet(title = title, onDismiss = { activeSheet = null }, canDismiss = !controller.busy) {
                    Input(
                        value = value,
                        onChange = { value = it },
                        hint = stringResource(R.string.ms_name_hint),
                        modifier = Modifier.fillMaxWidth().testTag("ms_name_input"),
                        label = title,
                    )
                    SheetFooterButtons(
                        cancelLabel = stringResource(R.string.elym_cancel),
                        confirmLabel = stringResource(R.string.ms_confirm),
                        enabled = !controller.busy && value.isNotBlank(),
                        onCancel = { activeSheet = null },
                        onConfirm = {
                            val name = value.trim()
                            when (val mode = sheet.mode) {
                                is NamePromptMode.CreateFile -> {
                                    activeSheet = null
                                    controller.createTextFile(mode.parent, name)
                                }
                                is NamePromptMode.CreateFolder -> {
                                    activeSheet = null
                                    controller.createDirectory(mode.parent, name)
                                }
                                is NamePromptMode.RenameEntry -> {
                                    activeSheet = null
                                    controller.renameEntry(mode.entry, name)
                                }
                                is NamePromptMode.SaveAsWorkspace -> {
                                    activeSheet = null
                                    controller.saveTargetToWorkspace(mode.target, name, overrideTextContent = mode.overrideText)
                                }
                            }
                        },
                    )
                }
            }
            is MaterialSheetState.FolderMenu -> {
                val folder = sheet.folder
                val editableFolder = !folder.category.managed && folder.category != MaterialCategory.WORKSPACE &&
                    folder.ref.documentIds.size >= 2
                Sheet(title = folder.name, onDismiss = { activeSheet = null }) {
                    if (editableFolder) {
                        SheetActionItem(
                            label = stringResource(R.string.elym_rename),
                            glyph = MaterialGlyphKind.RENAME,
                            onClick = {
                                inspectEntry(folder) { inspected ->
                                    activeSheet = MaterialSheetState.NamePrompt(
                                        mode = NamePromptMode.RenameEntry(inspected),
                                        initialValue = inspected.name,
                                    )
                                }
                            },
                        )
                        SheetActionItem(
                            label = stringResource(R.string.ms_move),
                            glyph = MaterialGlyphKind.MOVE,
                            onClick = { inspectEntry(folder) { activeSheet = MaterialSheetState.MovePicker(MoveSource.Ordinary(it)) } },
                        )
                        SheetActionItem(
                            label = stringResource(R.string.ms_delete),
                            glyph = MaterialGlyphKind.DELETE,
                            danger = true,
                            onClick = { inspectEntry(folder) { activeSheet = MaterialSheetState.ConfirmDelete(it) } },
                        )
                    }
                }
            }
            is MaterialSheetState.ItemMenu -> {
                val target = sheet.target
                val title = actionTargetTitle(target)
                val mimeType = actionTargetMimeType(target)
                val suggestedName = actionTargetSuggestedName(target)
                val unavailable = target is MaterialActionTarget.ArchiveItem &&
                    (controller.availabilityByKey[target.item.key] ?: target.item.availability) == MaterialAvailability.UNAVAILABLE
                Sheet(title = title, onDismiss = { activeSheet = null }) {
                    if (target is MaterialActionTarget.ArchiveItem) {
                        val session = target.session
                            ?: controller.sessions.firstOrNull { it.id == target.item.key.sessionId }
                            ?: MaterialSession(target.item.key.sessionId, null, "DEDICATED", 0L)
                        SheetActionItem(
                            label = stringResource(R.string.ms_view_original_message),
                            glyph = MaterialGlyphKind.CHAT,
                            onClick = {
                                activeSheet = null
                                controller.openSessionChat(
                                    session = session,
                                    initialRaw = false,
                                    anchorMessageId = target.item.key.messageId,
                                    anchorRecordId = target.item.key.recordId,
                                )
                            },
                        )
                        SheetActionItem(
                            label = stringResource(R.string.ms_open_original_session),
                            glyph = MaterialGlyphKind.SESSION,
                            onClick = {
                                activeSheet = null
                                jumpToOriginalSession(target.item.key.sessionId, target.item.key.messageId, target.item.key.recordId)
                            },
                        )
                    }
                    if (!unavailable) {
                        if (target.isVideo()) {
                            if (controller.currentRoute !is MaterialRoute.FilePreview &&
                                controller.currentRoute !is MaterialRoute.ArchivePreview
                            ) {
                                SheetActionItem(
                                    label = stringResource(R.string.ms_video_details),
                                    glyph = MaterialGlyphKind.SUMMARY,
                                    onClick = {
                                        activeSheet = null
                                        when (target) {
                                            is MaterialActionTarget.OrdinaryFile -> controller.openFile(target.entry)
                                            is MaterialActionTarget.ArchiveItem -> controller.openArchiveItem(target.item)
                                            is MaterialActionTarget.SessionJsonl -> Unit
                                        }
                                    },
                                )
                            }
                            SheetActionItem(
                                label = stringResource(R.string.ms_video_open_with),
                                glyph = MaterialGlyphKind.VIDEO,
                                onClick = {
                                    activeSheet = null
                                    controller.openVideoExternally(target, videoOpenChooserTitle)
                                },
                            )
                        }
                        SheetActionItem(
                            label = stringResource(R.string.ms_save_as),
                            glyph = MaterialGlyphKind.EXPORT,
                            onClick = {
                                activeSheet = MaterialSheetState.NamePrompt(
                                    mode = NamePromptMode.SaveAsWorkspace(target),
                                    initialValue = suggestedName,
                                )
                            },
                        )
                        if (target is MaterialActionTarget.OrdinaryFile && isEditableTextFile(target.entry.mimeType, target.entry.name)) {
                            SheetActionItem(
                                label = stringResource(R.string.ms_edit_content),
                                glyph = MaterialGlyphKind.SUMMARY,
                                onClick = {
                                    openTextEditor(target, title, suggestedName, allowInPlaceSave = true)
                                },
                            )
                        } else if (target is MaterialActionTarget.ArchiveItem &&
                            (target.item.key.category != MaterialCategory.ATTACHMENT || isEditableTextFile(target.item.mimeType, suggestedName))
                        ) {
                            SheetActionItem(
                                label = stringResource(R.string.ms_save_modified_as),
                                glyph = MaterialGlyphKind.SUMMARY,
                                onClick = {
                                    openTextEditor(target, title, suggestedName, allowInPlaceSave = false)
                                },
                            )
                        }
                        SheetActionItem(
                            label = stringResource(R.string.ms_export),
                            glyph = MaterialGlyphKind.EXPORT,
                            onClick = {
                                activeSheet = null
                                controller.requestExport(target, suggestedName, mimeType)
                            },
                        )
                        SheetActionItem(
                            label = stringResource(R.string.ms_share),
                            glyph = MaterialGlyphKind.SHARE,
                            onClick = {
                                activeSheet = null
                                controller.shareTarget(target, shareChooserTitle)
                            },
                        )
                    }
                    when (target) {
                        is MaterialActionTarget.OrdinaryFile -> if (!target.entry.category.managed) {
                            SheetActionItem(
                                label = stringResource(R.string.elym_rename),
                                glyph = MaterialGlyphKind.RENAME,
                                onClick = {
                                    inspectEntry(target.entry) { inspected ->
                                        activeSheet = MaterialSheetState.NamePrompt(
                                            mode = NamePromptMode.RenameEntry(inspected),
                                            initialValue = inspected.name,
                                        )
                                    }
                                },
                            )
                            SheetActionItem(
                                label = stringResource(R.string.ms_move),
                                glyph = MaterialGlyphKind.MOVE,
                                onClick = { inspectEntry(target.entry) { activeSheet = MaterialSheetState.MovePicker(MoveSource.Ordinary(it)) } },
                            )
                            SheetActionItem(
                                label = stringResource(R.string.ms_delete),
                                glyph = MaterialGlyphKind.DELETE,
                                danger = true,
                                onClick = { inspectEntry(target.entry) { activeSheet = MaterialSheetState.ConfirmDelete(it) } },
                            )
                        }
                        is MaterialActionTarget.ArchiveItem -> if (!unavailable && target.item.key.category == MaterialCategory.ATTACHMENT && controller.rootEntry != null) {
                            SheetActionItem(
                                label = stringResource(R.string.ms_move),
                                glyph = MaterialGlyphKind.MOVE,
                                onClick = { inspectAttachment(target.item) { activeSheet = MaterialSheetState.MovePicker(MoveSource.Attachment(it)) } },
                            )
                        }
                        is MaterialActionTarget.SessionJsonl -> Unit
                    }
                }
            }
            is MaterialSheetState.MovePicker -> {
                val destinations = when (val src = sheet.source) {
                    is MoveSource.Ordinary -> controller.moveDestinations(
                        excludeDocumentId = src.entry.ref.documentIds.lastOrNull(),
                        excludeParentIds = src.entry.ref.documentIds.dropLast(1),
                    )
                    is MoveSource.Attachment -> controller.moveDestinations()
                }
                Sheet(title = stringResource(R.string.ms_move_to), onDismiss = { activeSheet = null }) {
                    if (destinations.isEmpty()) {
                        EmptyMessage(stringResource(R.string.ms_move_no_destination), R.drawable.elym_box)
                    } else {
                        destinations.forEach { dest ->
                            SheetActionItem(
                                label = dest.path.joinToString("/").ifBlank { dest.name },
                                glyph = MaterialGlyphKind.FOLDER,
                                onClick = { inspectEntry(dest) { activeSheet = MaterialSheetState.ConfirmMove(sheet.source, it) } },
                            )
                        }
                    }
                }
            }
            is MaterialSheetState.ConfirmMove -> {
                val message = when (val src = sheet.source) {
                    is MoveSource.Attachment -> stringResource(R.string.ms_confirm_move_file_message, src.item.label ?: src.item.key.recordId, sheet.destination.path.joinToString("/").ifBlank { sheet.destination.name })
                    is MoveSource.Ordinary -> stringResource(R.string.ms_confirm_move_file_message, src.entry.name, sheet.destination.path.joinToString("/").ifBlank { sheet.destination.name })
                }
                Sheet(title = stringResource(R.string.ms_confirm_move_title), onDismiss = { activeSheet = null }, canDismiss = !controller.busy) {
                    if (sheet.source is MoveSource.Attachment) {
                        val key = sheet.source.item.key
                        val session = controller.sessions.firstOrNull { it.id == key.sessionId }
                        Text(
                            stringResource(R.string.ms_move_attachment_source, if (session != null) sessionDisplayTitle(session) else key.sessionId, key.messageId.orEmpty()),
                            color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium,
                        )
                    }
                    Text(message, color = Muted, fontSize = 14.sp, lineHeight = 21.sp)
                    SheetFooterButtons(
                        cancelLabel = stringResource(R.string.elym_cancel),
                        confirmLabel = stringResource(R.string.ms_confirm),
                        enabled = !controller.busy,
                        onCancel = { activeSheet = null },
                        onConfirm = {
                            val src = sheet.source
                            val dest = sheet.destination
                            activeSheet = null
                            when (src) {
                                is MoveSource.Ordinary -> controller.moveEntry(src.entry, dest)
                                is MoveSource.Attachment -> controller.moveAttachment(src.item, dest)
                            }
                        },
                    )
                }
            }
            is MaterialSheetState.ConfirmDelete -> {
                val entry = sheet.entry
                Sheet(
                    title = stringResource(if (entry.directory) R.string.ms_confirm_delete_folder_title else R.string.ms_confirm_delete_title),
                    onDismiss = { activeSheet = null },
                    canDismiss = !controller.busy,
                ) {
                    Text(entry.name, color = Ink, fontSize = 15.sp, fontWeight = FontWeight.Medium)
                    SheetFooterButtons(
                        cancelLabel = stringResource(R.string.elym_cancel),
                        confirmLabel = stringResource(R.string.ms_delete),
                        confirmDanger = true,
                        enabled = !controller.busy,
                        onCancel = { activeSheet = null },
                        onConfirm = {
                            activeSheet = null
                            controller.deleteEntry(entry)
                        },
                    )
                }
            }
            is MaterialSheetState.TextEditor -> {
                var edited by remember(sheet) { mutableStateOf(sheet.initialText) }
                Sheet(
                    title = sheet.title,
                    onDismiss = { activeSheet = null },
                    maxContentHeightFraction = 0.85f,
                    deliberateSwipe = true,
                    canDismiss = !controller.busy,
                ) {
                    Input(
                        value = edited,
                        onChange = { edited = it },
                        hint = stringResource(R.string.ms_editor_hint),
                        modifier = Modifier.fillMaxWidth().heightIn(min = 180.dp, max = 360.dp).testTag("ms_text_editor_input"),
                        multiline = true,
                        label = sheet.title,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Action(
                            label = stringResource(R.string.elym_cancel),
                            onClick = { activeSheet = null },
                            enabled = !controller.busy,
                        )
                        Action(
                            label = stringResource(R.string.ms_save_modified_as),
                            onClick = {
                                activeSheet = MaterialSheetState.NamePrompt(
                                    mode = NamePromptMode.SaveAsWorkspace(sheet.target, overrideText = edited),
                                    initialValue = sheet.suggestedCopyName,
                                )
                            },
                            primary = !sheet.allowInPlaceSave,
                            enabled = !controller.busy,
                        )
                        if (sheet.allowInPlaceSave && sheet.target is MaterialActionTarget.OrdinaryFile) {
                            Action(
                                label = stringResource(R.string.elym_save),
                                onClick = {
                                    val file = sheet.target.entry
                                    controller.modifyTextFile(file, edited) { activeSheet = null }
                                },
                                primary = true,
                                enabled = !controller.busy,
                            )
                        }
                    }
                }
            }
            null -> Unit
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
}

internal fun materialTransitionKind(fromDepth: Int, toDepth: Int): NavTransitionKind = when {
    toDepth < fromDepth -> NavTransitionKind.Back
    toDepth > fromDepth -> NavTransitionKind.Forward
    else -> NavTransitionKind.Tab
}

private data class MaterialDestination(
    val route: MaterialRoute,
    val depth: Int,
    val tab: MaterialSpaceTab,
    val state: SaveableStateHolder,
)

@Composable
private fun MaterialNavigation(
    controller: MaterialSpaceController,
    current: Boolean,
    content: @Composable ColumnScope.(MaterialDestination, Boolean) -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val paper = pageBackgroundBrush()
    // Keep list/preview offsets in memory only. Each stack entry owns a holder until popped.
    key(controller, controller.navigationGeneration) {
        CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
            val stack = controller.routeStack
            val holders = stack.mapIndexed { index, route ->
                key(index, route) { rememberSaveableStateHolder() }
            }
            val target = MaterialDestination(stack.last(), stack.lastIndex, controller.tab, holders.last())
            AnimatedContent(
                targetState = target,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val kind = materialTransitionKind(initialState.depth, targetState.depth)
                    materialPageTransition(kind, reduced, reverseTab = targetState.tab < initialState.tab)
                },
                label = "Material navigation",
            ) { page ->
                val active = current && page == target
                val interaction = if (active) Modifier else Modifier
                    .clearAndSetSemantics {}
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
                            }
                        }
                    }
                page.state.SaveableStateProvider(page.tab.name) {
                    Column(Modifier.fillMaxSize().background(paper).then(interaction)) {
                        content(page, active)
                    }
                }
            }
        }
    }
}

@Composable
private fun MaterialSpaceHeader(
    active: Boolean,
    route: MaterialRoute,
    searchQuery: TextFieldValue,
    onSearchQueryChange: (TextFieldValue) -> Unit,
    onSearchSubmit: () -> Unit = {},
    onBack: () -> Unit,
    onOpenSearch: () -> Unit,
    onClearOrCloseSearch: () -> Unit,
    onOpenSpaceMenu: () -> Unit,
    onOpenItemMenu: (MaterialActionTarget) -> Unit,
) {
    if (route is MaterialRoute.Search) {
        val focusRequester = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        var restoreFocus by rememberSaveable { mutableStateOf(true) }
        LaunchedEffect(active) {
            if (!active || !restoreFocus) return@LaunchedEffect
            focusRequester.requestFocus()
            keyboard?.show()
        }
        val hint = stringResource(R.string.ms_search_hint)
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 64.dp)
                .padding(start = 5.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), onBack)
            Box(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 44.dp)
                    .clip(CircleShape)
                    .background(ElymColors.surfaceHigh)
                    .border(1.dp, Line, CircleShape)
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                contentAlignment = Alignment.CenterStart,
            ) {
                BasicTextField(
                    value = searchQuery,
                    onValueChange = {
                        if (active) {
                            restoreFocus = true
                            onSearchQueryChange(it)
                        }
                    },
                    singleLine = true,
                    textStyle = TextStyle(color = Ink, fontSize = 15.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    keyboardActions = KeyboardActions(onSearch = {
                        restoreFocus = false
                        keyboard?.hide()
                        onSearchSubmit()
                    }),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focusRequester)
                        .semanticsLabel(hint)
                        .testTag("ms_search_input"),
                    decorationBox = { field ->
                        Box {
                            if (searchQuery.text.isEmpty()) {
                                Text(hint, color = Muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            field()
                        }
                    },
                )
            }
            RoundAction(R.drawable.elym_close, stringResource(R.string.elym_close), onClearOrCloseSearch)
        }
        return
    }

    val title = when (route) {
        MaterialRoute.Home -> stringResource(R.string.media_space_title)
        is MaterialRoute.DocumentFolder -> route.entry.name
        is MaterialRoute.ArchiveCategory -> stringResource(materialCategoryLabelRes(route.category))
        is MaterialRoute.SessionDetail -> sessionDisplayTitle(route.session)
        is MaterialRoute.TypeList -> stringResource(route.filter.labelRes)
        is MaterialRoute.FilePreview -> route.entry.name
        is MaterialRoute.ArchivePreview -> route.item.label?.takeIf { it.isNotBlank() }
            ?: if (route.item.key.category == MaterialCategory.CHECKPOINT && route.item.ordinal != null) {
                stringResource(R.string.ms_checkpoint_number, route.item.ordinal)
            } else {
                stringResource(materialCategoryLabelRes(route.item.key.category))
            }
        is MaterialRoute.SessionChatPreview -> sessionDisplayTitle(route.session)
        MaterialRoute.Search -> stringResource(R.string.elym_search)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 64.dp)
            .padding(start = 5.dp, end = 8.dp, top = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), onBack)
        Text(
            text = title,
            color = Ink,
            fontSize = 20.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
        )
        when (route) {
            is MaterialRoute.FilePreview -> RoundAction(
                R.drawable.elym_more,
                stringResource(R.string.ms_more_actions),
                { onOpenItemMenu(MaterialActionTarget.OrdinaryFile(route.entry)) },
            )
            is MaterialRoute.ArchivePreview -> RoundAction(
                R.drawable.elym_more,
                stringResource(R.string.ms_more_actions),
                { onOpenItemMenu(MaterialActionTarget.ArchiveItem(route.item, route.session)) },
            )
            is MaterialRoute.SessionChatPreview -> RoundAction(
                R.drawable.elym_more,
                stringResource(R.string.ms_more_actions),
                { onOpenItemMenu(MaterialActionTarget.SessionJsonl(route.session, MaterialCategory.CHAT)) },
            )
            else -> {
                RoundAction(R.drawable.elym_search, stringResource(R.string.elym_search), onOpenSearch)
                RoundAction(R.drawable.elym_more, stringResource(R.string.ms_directory_menu), onOpenSpaceMenu)
            }
        }
    }
}

@Composable
private fun MaterialHomeContent(
    tab: MaterialSpaceTab,
    mediaSpace: MediaSpaceUiState,
    controller: MaterialSpaceController,
    onOpenSpaceMenu: () -> Unit,
    onOpenSortMenu: () -> Unit,
    onOpenCreateMenu: (MaterialEntry) -> Unit,
    onOpenFolderMenu: (MaterialEntry) -> Unit,
    onOpenFileMenu: (MaterialEntry) -> Unit,
    onSelectDirectory: () -> Unit,
) {
    val videoOpenChooserTitle = stringResource(R.string.ms_video_open_chooser_title)
    val context = LocalContext.current
    val rootEntry = controller.rootEntry
    val children = rootEntry?.let { controller.directoryChildren[it.ref.documentIds] }
    val rootFolders = remember(children, controller.sortOrder) { controller.ordinaryRootFolders() }
    val rootFiles = remember(children, controller.sortOrder) { controller.ordinaryRootFiles() }
    val showLoading = delayedMaterialLoading(
        mediaSpace.configured && mediaSpace.available && rootEntry == null && controller.rootAccessError == null,
    )
    val recents = controller.recentCards
    val sessions = controller.sessions

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("ms_home_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = if (tab == MaterialSpaceTab.DIRECTORY) Arrangement.Top else Arrangement.spacedBy(10.dp),
    ) {
        item(key = "home-tabs") {
            AnimatedSegmentBar(
                items = MaterialSpaceTab.entries,
                selected = tab,
                labelOf = { stringResource(it.labelRes) },
                onSelect = controller::selectTab,
                modifier = Modifier.padding(bottom = if (tab == MaterialSpaceTab.DIRECTORY) 14.dp else 4.dp).testTag("ms_home_tabs"),
            )
        }

        when (tab) {
            MaterialSpaceTab.DIRECTORY -> {
                if (recents.isNotEmpty()) {
                    item(key = "recent-header") {
                        PreviewSectionLabel(stringResource(R.string.ms_recent_opened))
                        Spacer(Modifier.height(10.dp))
                    }
                    item(key = "recent-grid") {
                        MaterialRecentGrid(
                            cards = recents.take(3),
                            controller = controller,
                            onOpen = { card ->
                                when {
                                    card.entry != null -> controller.openListedFile(card.entry, videoOpenChooserTitle)
                                    card.archiveItem != null -> controller.openListedArchive(card.archiveItem, videoOpenChooserTitle)
                                    card.session != null -> controller.openSessionChat(card.session)
                                }
                            },
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                }

                if (mediaSpace.configured && mediaSpace.available) {
                    item(key = "root-bar") {
                        val rootName = mediaSpace.directoryName?.takeIf { it.isNotBlank() }
                            ?: rootEntry?.name
                            ?: stringResource(R.string.media_space_selected_directory)
                        Row(
                            modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier
                                    .weight(1f)
                                    .heightIn(min = 44.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .clickable(role = Role.Button, onClick = onOpenSpaceMenu)
                                    .padding(horizontal = 6.dp)
                                    .testTag("ms_root_selector_button"),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                MaterialGlyph(MaterialGlyphKind.FOLDER, Muted, size = 18.dp)
                                Text(
                                    text = rootName,
                                    color = Muted,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Glyph(R.drawable.elym_chevron_down, Modifier.size(16.dp), Muted)
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                MaterialSmallActionIcon(
                                    glyph = MaterialGlyphKind.SORT,
                                    label = stringResource(R.string.ms_sort),
                                    onClick = onOpenSortMenu,
                                )
                                if (showLoading) {
                                    Text(stringResource(R.string.ms_loading), color = Muted, fontSize = 13.sp)
                                }
                                if (rootEntry != null) {
                                    RoundAction(
                                        icon = R.drawable.elym_plus,
                                        label = stringResource(R.string.ms_create),
                                        onClick = { onOpenCreateMenu(rootEntry) },
                                        modifier = Modifier.testTag("ms_create_button"),
                                    )
                                }
                            }
                        }
                    }
                } else {
                    item(key = "root-status-card") {
                        Group {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(start = 10.dp, end = 14.dp, top = 8.dp, bottom = 8.dp),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Row(
                                    modifier = Modifier
                                        .weight(1f)
                                        .heightIn(min = 48.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .clickable(role = Role.Button, onClick = onOpenSpaceMenu)
                                        .padding(horizontal = 4.dp, vertical = 4.dp)
                                        .testTag("ms_root_selector_button"),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    MaterialIconBadge(
                                        kind = MaterialGlyphKind.FOLDER,
                                        tint = materialCategoryTint(MaterialCategory.USER_FILE, lost = mediaSpace.configured && !mediaSpace.available),
                                    )
                                    Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = if (mediaSpace.configured) {
                                                mediaSpace.directoryName?.takeIf { it.isNotBlank() }
                                                    ?: stringResource(R.string.media_space_selected_directory)
                                            } else {
                                                stringResource(R.string.ms_directory_not_selected)
                                            },
                                            color = Ink,
                                            fontSize = 14.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        if (mediaSpace.configured) {
                                            Text(
                                                text = stringResource(R.string.media_space_status_unavailable),
                                                color = ElymColors.warning,
                                                fontSize = 12.sp,
                                                fontWeight = FontWeight.Medium,
                                            )
                                        }
                                    }
                                    Glyph(R.drawable.elym_chevron_down, Modifier.size(16.dp), Muted)
                                }
                                Action(
                                    label = stringResource(
                                        if (mediaSpace.configured) R.string.media_space_change_directory else R.string.ms_select_directory,
                                    ),
                                    onClick = onSelectDirectory,
                                    primary = true,
                                    enabled = !controller.busy && !controller.pickingTree,
                                )
                            }
                        }
                    }
                }

                val categoryCount = MaterialArchiveCategories.size
                val folderCount = categoryCount + rootFolders.size
                itemsIndexed(MaterialArchiveCategories, key = { _, category -> "category:$category" }) { index, cat ->
                    MaterialGroupedCardItem(index, folderCount, Modifier.padding(top = if (index == 0) 10.dp else 0.dp)) {
                        MaterialEntryRow(
                            title = stringResource(materialCategoryLabelRes(cat)),
                            subtitle = null,
                            badge = { MaterialIconBadge(materialGlyphForCategory(cat), materialCategoryTint(cat)) },
                            onClick = { controller.push(MaterialRoute.ArchiveCategory(cat)) },
                            modifier = Modifier.testTag("ms_cat_${cat.name.lowercase(Locale.ROOT)}"),
                        )
                    }
                }
                itemsIndexed(rootFolders, key = { _, folder -> "folder:${folder.ref.documentIds.last()}" }) { index, folder ->
                    MaterialGroupedCardItem(categoryCount + index, folderCount) {
                        val cachedCount = controller.directoryChildren[folder.ref.documentIds]?.size
                        val subtitle = cachedCount?.let { pluralStringResource(R.plurals.ms_item_count, it, it) }
                            ?: formatMaterialTime(folder.modifiedEpochMillis).ifEmpty { null }
                        val isUserFolder = folder.category == MaterialCategory.USER_FILE
                        MaterialEntryRow(
                            title = folder.name,
                            subtitle = subtitle,
                            badge = { MaterialIconBadge(MaterialGlyphKind.FOLDER, materialCategoryTint(folder.category)) },
                            onClick = { controller.openFile(folder) },
                            onMore = if (isUserFolder) ({ onOpenFolderMenu(folder) }) else null,
                        )
                    }
                }
                itemsIndexed(rootFiles, key = { _, file -> "file:${file.ref.documentIds.last()}" }) { index, file ->
                    val gap = if (index == 0) 10.dp else 0.dp
                    MaterialGroupedCardItem(index, rootFiles.size, Modifier.padding(top = gap)) {
                        OrdinaryFileRow(
                            entry = file,
                            controller = controller,
                            context = context,
                            onClick = { controller.openListedFile(file, videoOpenChooserTitle) },
                            onMore = { onOpenFileMenu(file) },
                        )
                    }
                }
            }

            MaterialSpaceTab.SESSION -> {
                item(key = "sessions-label") {
                    PreviewSectionLabel(stringResource(R.string.ms_tab_session))
                }
                if (sessions.isEmpty()) {
                    item(key = "sessions-empty") {
                        EmptyMessage(stringResource(R.string.ms_empty_sessions), R.drawable.elym_chat)
                    }
                } else {
                    item(key = "sessions-card") {
                        Group {
                            sessions.forEachIndexed { idx, session ->
                                if (idx > 0) HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), color = Line.copy(alpha = 0.7f))
                                val kind = sessionKindLabel(session.kind)
                                val subtitle = kind
                                MaterialEntryRow(
                                    title = sessionDisplayTitle(session),
                                    subtitle = subtitle,
                                    badge = {
                                        MaterialIconBadge(
                                            MaterialGlyphKind.SESSION,
                                            materialCategoryTint(MaterialArchiveCategories[idx % MaterialArchiveCategories.size]),
                                        )
                                    },
                                    onClick = { controller.push(MaterialRoute.SessionDetail(session)) },
                                    modifier = Modifier.testTag("ms_session_${session.id}"),
                                )
                            }
                        }
                    }
                }
            }

            MaterialSpaceTab.TYPE -> {
                item(key = "types-label") {
                    PreviewSectionLabel(stringResource(R.string.ms_type_title))
                }
                item(key = "types-card") {
                    Group {
                        MaterialTypeFilter.entries.forEachIndexed { idx, filter ->
                            if (idx > 0) HorizontalDivider(Modifier.padding(start = 66.dp, end = 16.dp), color = Line.copy(alpha = 0.7f))
                            MaterialEntryRow(
                                title = stringResource(filter.labelRes),
                                subtitle = null,
                                badge = { MaterialIconBadge(materialGlyphForType(filter), materialTypeTint(filter)) },
                                onClick = { controller.push(MaterialRoute.TypeList(filter)) },
                                modifier = Modifier.testTag("ms_type_${filter.name.lowercase(Locale.ROOT)}"),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun MaterialRecentGrid(
    cards: List<MaterialRecentCard>,
    controller: MaterialSpaceController,
    onOpen: (MaterialRecentCard) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().testTag("ms_recent_grid"),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
    ) {
        for (i in 0 until 3) {
            val card = cards.getOrNull(i)
            if (card == null) {
                Spacer(Modifier.weight(1f))
            } else {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .clip(RoundedCornerShape(16.dp))
                        .clickable(role = Role.Button) { onOpen(card) },
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    MaterialRecentPreviewBox(
                        card = card,
                        controller = controller,
                    )
                    Text(
                        text = card.title,
                        color = if (card.unavailable) Muted else Ink,
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 2.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun delayedMaterialLoading(waiting: Boolean): Boolean {
    var visible by remember(waiting) { mutableStateOf(false) }
    LaunchedEffect(waiting) {
        if (waiting) {
            delay(300L)
            visible = true
        }
    }
    return visible
}

@Composable
private fun MaterialDocumentFolderContent(
    folder: MaterialEntry,
    controller: MaterialSpaceController,
    onOpenSortMenu: () -> Unit,
    onOpenCreateMenu: () -> Unit,
    onOpenFolderMenu: (MaterialEntry) -> Unit,
    onOpenFileMenu: (MaterialEntry) -> Unit,
) {
    val videoOpenChooserTitle = stringResource(R.string.ms_video_open_chooser_title)
    val context = LocalContext.current
    val rawChildren = controller.directoryChildren[folder.ref.documentIds]
    val isLoading = controller.loadingDirectories[folder.ref.documentIds] == true
    val showStatus = delayedMaterialLoading(rawChildren == null)
    LaunchedEffect(folder.ref, rawChildren == null) {
        if (controller.currentRoute == MaterialRoute.DocumentFolder(folder) && rawChildren == null && !isLoading) {
            controller.loadDirectory(folder.ref)
        }
    }
    val sorted = remember(rawChildren, controller.sortOrder) {
        sortMaterialEntries(rawChildren.orEmpty(), controller.sortOrder)
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        item(key = "folder-toolbar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = when {
                        rawChildren != null -> pluralStringResource(R.plurals.ms_item_count, sorted.size, sorted.size)
                        !showStatus -> ""
                        isLoading -> stringResource(R.string.ms_loading)
                        else -> stringResource(R.string.ms_err_unavailable)
                    },
                    color = Muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = 4.dp),
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    MaterialSmallActionIcon(MaterialGlyphKind.SORT, stringResource(R.string.ms_sort), onOpenSortMenu)
                    if (!folder.category.managed) {
                        RoundAction(
                            icon = R.drawable.elym_plus,
                            label = stringResource(R.string.ms_create),
                            onClick = onOpenCreateMenu,
                            modifier = Modifier.testTag("ms_folder_create_button"),
                        )
                    }
                }
            }
        }
        when {
            rawChildren == null -> Unit
            sorted.isEmpty() -> item(key = "empty") {
                EmptyMessage(stringResource(R.string.ms_empty_files), R.drawable.elym_box)
            }
            else -> itemsIndexed(sorted, key = { _, entry -> "folder:${entry.ref.documentIds.joinToString("/")}" }) { idx, entry ->
                MaterialGroupedCardItem(index = idx, count = sorted.size) {
                    if (entry.directory) {
                        MaterialEntryRow(
                            title = entry.name,
                            subtitle = formatMaterialTime(entry.modifiedEpochMillis).ifEmpty { null },
                            badge = { MaterialIconBadge(MaterialGlyphKind.FOLDER, materialCategoryTint(entry.category)) },
                            onClick = { controller.openListedFile(entry, videoOpenChooserTitle) },
                            onMore = if (!entry.category.managed) ({ onOpenFolderMenu(entry) }) else null,
                        )
                    } else {
                        OrdinaryFileRow(
                            entry = entry,
                            controller = controller,
                            context = context,
                            onClick = { controller.openListedFile(entry, videoOpenChooserTitle) },
                            onMore = { onOpenFileMenu(entry) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun MaterialArchiveCategoryContent(
    category: MaterialCategory,
    controller: MaterialSpaceController,
    onOpenSortMenu: () -> Unit,
    onOpenNodeMenu: (MaterialNode) -> Unit,
) {
    val scope = rememberCoroutineScope()
    LaunchedEffect(category, controller.sessions, controller.dataRevision) {
        if (controller.currentRoute == MaterialRoute.ArchiveCategory(category)) controller.loadArchiveCategories(listOf(category))
    }
    val nodes = remember(controller.nodeRevision, controller.dataRevision, controller.sortOrder, category) {
        controller.nodesForArchiveCategory(category)
    }
    MaterialNodeListBody(
        nodes = nodes,
        controller = controller,
        emptyRes = R.string.ms_empty_files,
        onOpenSortMenu = onOpenSortMenu,
        onOpenNodeMenu = onOpenNodeMenu,
        loadMore = controller.hasMoreArchive(listOf(category)),
        onLoadMore = { scope.launch { controller.loadArchiveBatch(listOf(category)) } },
    )
}

@Composable
private fun MaterialTypeListContent(
    active: Boolean,
    filter: MaterialTypeFilter,
    controller: MaterialSpaceController,
    onOpenSortMenu: () -> Unit,
    onOpenNodeMenu: (MaterialNode) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val category = when (filter) {
        MaterialTypeFilter.CHAT -> MaterialCategory.CHAT
        MaterialTypeFilter.SUMMARY -> MaterialCategory.SUMMARY
        MaterialTypeFilter.CHECKPOINT -> MaterialCategory.CHECKPOINT
        MaterialTypeFilter.TOOL_RESULT -> MaterialCategory.TOOL_RESULT
        else -> MaterialCategory.ATTACHMENT
    }
    val scansDirectories = filter in setOf(
        MaterialTypeFilter.IMAGE,
        MaterialTypeFilter.AUDIO,
        MaterialTypeFilter.VIDEO,
        MaterialTypeFilter.DOCUMENT,
    )
    val initialScanPending = materialScanPending(controller, active, scansDirectories, 0)
    LaunchedEffect(active, filter, controller.sessions, controller.dataRevision) {
        if (active) controller.loadArchiveCategories(listOf(category))
    }
    val nodes = remember(controller.nodeRevision, controller.dataRevision, controller.sortOrder, filter) {
        controller.nodesForType(filter)
    }
    MaterialNodeListBody(
        nodes = nodes,
        visibilityRoute = MaterialRoute.TypeList(filter),
        controller = controller,
        emptyRes = R.string.ms_empty_files,
        onOpenSortMenu = onOpenSortMenu,
        onOpenNodeMenu = onOpenNodeMenu,
        extraLoading = initialScanPending,
        loadMore = (scansDirectories && controller.hasMoreDirectories()) || controller.hasMoreArchive(listOf(category)),
        onLoadMore = { scope.launch {
            if (scansDirectories && controller.hasMoreDirectories()) controller.scanNextDirectories()
            if (controller.hasMoreArchive(listOf(category))) controller.loadArchiveBatch(listOf(category))
        } },
    )
}

@Composable
private fun materialScanPending(
    controller: MaterialSpaceController,
    active: Boolean,
    enabled: Boolean,
    submit: Int,
): Boolean {
    val revision = controller.dataRevision
    var scannedRevision by rememberSaveable { mutableStateOf<Int?>(null) }
    var scannedSubmit by rememberSaveable { mutableStateOf<Int?>(null) }
    val pending = enabled && controller.rootEntry != null &&
        (scannedRevision != revision || scannedSubmit != submit)
    LaunchedEffect(active, enabled, pending, revision, submit) {
        if (!active) return@LaunchedEffect
        if (!enabled) {
            scannedRevision = null
        } else if (pending) {
            controller.prepareAndScanDirectories(refreshFromRoot = true)
            scannedRevision = revision
            scannedSubmit = submit
        }
    }
    return pending
}

@Composable
private fun MaterialSearchContent(
    active: Boolean,
    controller: MaterialSpaceController,
    query: String,
    searchSubmitTick: Int,
    onOpenSortMenu: () -> Unit,
    onOpenNodeMenu: (MaterialNode) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val hasQuery = query.isNotBlank()
    val initialScanPending = materialScanPending(controller, active, hasQuery, searchSubmitTick)
    LaunchedEffect(active, hasQuery, controller.sessions, controller.dataRevision) {
        if (active && hasQuery) controller.loadArchiveCategories(MaterialArchiveCategories)
    }
    val allNodes = remember(controller.nodeRevision, controller.dataRevision, controller.sortOrder) { controller.allUnifiedNodes() }
    val filtered = remember(allNodes, query) {
        filterMaterialNodes(allNodes, query)
    }
    MaterialNodeListBody(
        nodes = filtered,
        visibilityRoute = MaterialRoute.Search,
        controller = controller,
        emptyRes = R.string.ms_search_empty,
        onOpenSortMenu = onOpenSortMenu,
        onOpenNodeMenu = onOpenNodeMenu,
        extraLoading = initialScanPending,
        loadMore = controller.hasMoreDirectories() || controller.hasMoreArchive(MaterialArchiveCategories),
        onLoadMore = { scope.launch {
            if (controller.hasMoreDirectories()) controller.scanNextDirectories()
            if (controller.hasMoreArchive(MaterialArchiveCategories)) controller.loadArchiveBatch(MaterialArchiveCategories)
        } },
    )
}

@Composable
private fun MaterialSessionDetailContent(
    session: MaterialSession,
    controller: MaterialSpaceController,
    onOpenItemMenu: (MaterialActionTarget) -> Unit,
) {
    val videoOpenChooserTitle = stringResource(R.string.ms_video_open_chooser_title)
    LaunchedEffect(session.id, controller.dataRevision) {
        if (controller.currentRoute == MaterialRoute.SessionDetail(session)) {
            controller.loadArchiveCategories(MaterialArchiveCategories, session.id)
        }
    }
    val context = LocalContext.current
    val chatItems = controller.archiveItems[session.id to MaterialCategory.CHAT].orEmpty()
    val summaries = controller.archiveItems[session.id to MaterialCategory.SUMMARY].orEmpty()
    val checkpoints = controller.archiveItems[session.id to MaterialCategory.CHECKPOINT].orEmpty()
    val toolResults = controller.archiveItems[session.id to MaterialCategory.TOOL_RESULT].orEmpty()
    val records = summaries + checkpoints + toolResults
    val attachments = controller.archiveItems[session.id to MaterialCategory.ATTACHMENT].orEmpty()
    val totalCount = controller.sessionTotalItems(session.id)

    val scope = rememberCoroutineScope()

    LazyColumn(
        modifier = Modifier.fillMaxSize().testTag("ms_session_detail_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        item(key = "session-meta") {
            Box(Modifier.padding(bottom = 8.dp)) {
                PreviewSectionLabel(
                    stringResource(
                        R.string.ms_meta_pair,
                        sessionKindLabel(session.kind),
                        pluralStringResource(R.plurals.ms_item_count, totalCount, totalCount),
                    ),
                )
            }
        }
        if (chatItems.isNotEmpty()) {
            item(key = "session-chat") {
                Box(Modifier.padding(bottom = if (records.isNotEmpty()) 10.dp else 0.dp)) {
                    Group {
                        val latestTime = formatMaterialTime(chatItems.maxOfOrNull { it.modifiedEpochMillis ?: 0L })
                        val count = controller.archiveCount(session.id, MaterialCategory.CHAT) ?: chatItems.size
                        val countText = pluralStringResource(R.plurals.ms_message_count, count, count)
                        MaterialEntryRow(
                            title = stringResource(R.string.ms_cat_chat),
                            subtitle = listOf(countText, latestTime).filter { it.isNotEmpty() }.joinToString(" · "),
                            badge = { MaterialIconBadge(MaterialGlyphKind.CHAT, materialCategoryTint(MaterialCategory.CHAT)) },
                            onClick = { controller.openSessionChat(session) },
                            onMore = { onOpenItemMenu(MaterialActionTarget.SessionJsonl(session, MaterialCategory.CHAT)) },
                            modifier = Modifier.testTag("ms_session_chat_row"),
                        )
                    }
                }
            }
        }
        itemsIndexed(records, key = { _, item -> "record:${item.key}" }) { idx, item ->
            MaterialGroupedCardItem(index = idx, count = records.size) {
                val title = item.label?.takeIf { it.isNotBlank() }
                    ?: if (item.key.category == MaterialCategory.CHECKPOINT && item.ordinal != null) {
                        stringResource(R.string.ms_checkpoint_number, item.ordinal)
                    } else {
                        stringResource(materialCategoryLabelRes(item.key.category))
                    }
                val sub = listOf(
                    stringResource(materialCategoryLabelRes(item.key.category)),
                    formatMaterialTime(item.modifiedEpochMillis),
                ).filter { it.isNotEmpty() }.joinToString(" · ")
                MaterialEntryRow(
                    title = title,
                    subtitle = sub,
                    badge = {
                        MaterialIconBadge(
                            materialGlyphForCategory(item.key.category),
                            materialCategoryTint(item.key.category),
                        )
                    },
                    onClick = { controller.openListedArchive(item, videoOpenChooserTitle) },
                    onMore = { onOpenItemMenu(MaterialActionTarget.ArchiveItem(item, session)) },
                )
            }
        }
        if (chatItems.isEmpty() && records.isEmpty()) {
            item(key = "session-records-empty") { EmptyMessage(stringResource(R.string.ms_empty_records), R.drawable.elym_chat) }
        }
        item(key = "session-attachments-header") {
            Box(Modifier.padding(top = 14.dp, bottom = 8.dp)) {
                PreviewSectionLabel(stringResource(R.string.ms_cat_attachment))
            }
        }
        if (attachments.isEmpty()) {
            item(key = "session-attachments-empty") {
                Group {
                    Text(
                        text = stringResource(R.string.ms_empty_attachments),
                        color = Muted,
                        fontSize = 14.sp,
                        modifier = Modifier.padding(18.dp),
                    )
                }
            }
        } else {
            itemsIndexed(attachments, key = { _, att -> "attachment:${att.key}" }) { idx, att ->
                LaunchedEffect(att.key, controller.previewGeneration) { controller.inspectAttachment(att) }
                MaterialGroupedCardItem(index = idx, count = attachments.size) {
                    val availability = controller.availabilityByKey[att.key] ?: att.availability
                    val lost = availability == MaterialAvailability.UNAVAILABLE
                    val name = att.label?.takeIf { it.isNotBlank() } ?: att.key.recordId
                    val pdf = !lost && isPdfFile(att.mimeType, name)
                    val typeFilter = classifyMaterialType(att.mimeType, name, MaterialCategory.ATTACHMENT)
                    val primarySub = if (lost) stringResource(R.string.ms_original_unavailable) else formatMaterialTime(att.modifiedEpochMillis)
                    val sizeText = att.size?.let { Formatter.formatFileSize(context, it) }.orEmpty()
                    MaterialEntryRow(
                        title = name,
                        subtitle = listOf(primarySub, sizeText).filter { it.isNotEmpty() }.joinToString(" · "),
                        badge = {
                            MaterialThumbnailBadge(
                                controller = controller,
                                archiveItem = att,
                                lost = lost,
                                pdf = pdf,
                                fallbackKind = if (lost) MaterialGlyphKind.ATTACHMENT else materialGlyphForType(typeFilter),
                                fallbackTint = materialCategoryTint(MaterialCategory.ATTACHMENT, lost = lost, pdf = pdf),
                            )
                        },
                        onClick = { controller.openListedArchive(att, videoOpenChooserTitle) },
                        onMore = { onOpenItemMenu(MaterialActionTarget.ArchiveItem(att, session)) },
                        modifier = Modifier.testTag("ms_attachment_${att.key.recordId}"),
                    )
                }
            }
        }
        if (controller.hasMoreArchive(MaterialArchiveCategories, session.id)) item(key = "more-session-records") {
            Box(Modifier.padding(top = 12.dp)) {
                Action(label = stringResource(R.string.ms_load_more), enabled = !controller.archiveLoading, onClick = {
                    scope.launch { controller.loadArchiveBatch(MaterialArchiveCategories, session.id) }
                })
            }
        }
    }
}

@Composable
private fun MaterialNodeListBody(
    nodes: List<MaterialNode>,
    controller: MaterialSpaceController,
    emptyRes: Int,
    onOpenSortMenu: () -> Unit,
    onOpenNodeMenu: (MaterialNode) -> Unit,
    visibilityRoute: MaterialRoute? = null,
    extraLoading: Boolean = false,
    loadMore: Boolean = false,
    onLoadMore: () -> Unit = {},
) {
    val videoOpenChooserTitle = stringResource(R.string.ms_video_open_chooser_title)
    val context = LocalContext.current
    val isLoadingMore = extraLoading || controller.scanning || controller.archiveLoading
    val listState = rememberLazyListState()
    if (visibilityRoute != null) {
        val latestNodes by rememberUpdatedState(nodes)
        DisposableEffect(controller, visibilityRoute, listState) {
            val owner = Any()
            controller.setVisibleMaterialNodesProvider(visibilityRoute, owner) {
                // One toolbar precedes the data rows. Layout can lag a sort or filter by a frame.
                val snapshot = latestNodes
                listState.layoutInfo.visibleItemsInfo.mapNotNull { item ->
                    val key = item.key
                    if (key == "list-toolbar" || key == "list-empty" || key == "load-more-directories") return@mapNotNull null
                    snapshot.getOrNull(item.index - 1)?.takeIf { it.stableKey == key }
                        ?: snapshot.firstOrNull { it.stableKey == key }
                }
            }
            onDispose { controller.clearVisibleMaterialNodesProvider(visibilityRoute, owner) }
        }
    }
    LazyColumn(
        state = listState,
        modifier = Modifier.fillMaxSize().testTag("ms_node_list"),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 28.dp),
        verticalArrangement = Arrangement.Top,
    ) {
        item(key = "list-toolbar") {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 44.dp)
                    .padding(bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (nodes.isEmpty() && isLoadingMore) {
                        stringResource(R.string.ms_searching)
                    } else {
                        pluralStringResource(R.plurals.ms_item_count, nodes.size, nodes.size)
                    },
                    color = Muted,
                    fontSize = 13.sp,
                    modifier = Modifier.padding(start = 4.dp),
                )
                MaterialSmallActionIcon(MaterialGlyphKind.SORT, stringResource(R.string.ms_sort), onOpenSortMenu)
            }
        }
        if (nodes.isEmpty()) {
            item(key = "list-empty") {
                when {
                    isLoadingMore -> Box(
                        Modifier.fillMaxWidth().padding(32.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(stringResource(R.string.ms_searching), color = Muted, fontSize = 14.sp)
                    }
                    loadMore -> EmptyMessage(stringResource(R.string.ms_partial_empty), R.drawable.elym_search)
                    else -> EmptyMessage(stringResource(emptyRes), R.drawable.elym_box)
                }
            }
        } else {
            itemsIndexed(nodes, key = { _, node -> node.stableKey }) { idx, node ->
                MaterialGroupedCardItem(index = idx, count = nodes.size) {
                    when (node) {
                        is MaterialNode.File -> OrdinaryFileRow(
                            entry = node.entry,
                            controller = controller,
                            context = context,
                            onClick = { controller.openListedFile(node.entry, videoOpenChooserTitle) },
                            onMore = { onOpenNodeMenu(node) },
                        )
                        is MaterialNode.SessionTranscript -> {
                            val countText = pluralStringResource(R.plurals.ms_message_count, node.messageCount, node.messageCount)
                            val timeText = formatMaterialTime(node.modifiedEpochMillis)
                            MaterialEntryRow(
                                title = sessionDisplayTitle(node.session),
                                subtitle = listOf(countText, timeText).filter { it.isNotEmpty() }.joinToString(" · "),
                                badge = { MaterialIconBadge(MaterialGlyphKind.CHAT, materialCategoryTint(MaterialCategory.CHAT)) },
                                onClick = { controller.openSessionChat(node.session) },
                                onMore = { onOpenNodeMenu(node) },
                            )
                        }
                        is MaterialNode.ArchiveRecord -> {
                            LaunchedEffect(node.item.key, controller.previewGeneration) { controller.inspectAttachment(node.item) }
                            val lost = node.resolvedAvailability == MaterialAvailability.UNAVAILABLE
                            val name = node.item.label?.takeIf { it.isNotBlank() }
                                ?: if (node.item.key.category == MaterialCategory.CHECKPOINT && node.item.ordinal != null) {
                                    stringResource(R.string.ms_checkpoint_number, node.item.ordinal)
                                } else {
                                    node.item.key.recordId
                                }
                            val pdf = !lost && isPdfFile(node.item.mimeType, name)
                            val typeFilter = classifyMaterialType(node.item.mimeType, name, node.category)
                            val sessionLabel = node.sessionTitle?.takeIf { it.isNotBlank() }
                                ?: node.sessionKind?.let { sessionKindLabel(it) }
                            val primary = when {
                                lost -> stringResource(R.string.ms_original_unavailable)
                                sessionLabel != null -> sessionLabel
                                else -> formatMaterialTime(node.modifiedEpochMillis)
                            }
                            val secondary = node.sizeBytes?.let { Formatter.formatFileSize(context, it) }
                                ?: formatMaterialTime(node.modifiedEpochMillis).takeIf { primary != it }
                            MaterialEntryRow(
                                title = name,
                                subtitle = listOfNotNull(primary.takeIf { it.isNotEmpty() }, secondary?.takeIf { it.isNotEmpty() })
                                    .joinToString(" · "),
                                badge = {
                                    MaterialThumbnailBadge(
                                        controller = controller,
                                        archiveItem = node.item,
                                        lost = lost,
                                        pdf = pdf,
                                        fallbackKind = if (lost) MaterialGlyphKind.ATTACHMENT else materialGlyphForType(typeFilter),
                                        fallbackTint = materialCategoryTint(node.category, lost = lost, pdf = pdf),
                                    )
                                },
                                onClick = { controller.openListedArchive(node.item, videoOpenChooserTitle) },
                                onMore = { onOpenNodeMenu(node) },
                            )
                        }
                    }
                }
            }
        }
        if (loadMore) {
            item(key = "load-more-directories") {
                Box(Modifier.padding(top = 12.dp)) {
                    Action(label = stringResource(R.string.ms_load_more), onClick = onLoadMore, enabled = !isLoadingMore)
                }
            }
        }
    }
}

@Composable
private fun OrdinaryFileRow(
    entry: MaterialEntry,
    controller: MaterialSpaceController,
    context: android.content.Context,
    onClick: () -> Unit,
    onMore: () -> Unit,
) {
    val typeFilter = classifyMaterialType(entry.mimeType, entry.name, entry.category)
    val pdf = isPdfFile(entry.mimeType, entry.name)
    val timeText = formatMaterialTime(entry.modifiedEpochMillis)
    val sizeText = entry.size?.let { Formatter.formatFileSize(context, it) }.orEmpty()
    MaterialEntryRow(
        title = entry.name,
        subtitle = listOf(timeText, sizeText).filter { it.isNotEmpty() }.joinToString(" · ").ifEmpty { null },
        badge = {
            MaterialThumbnailBadge(
                controller = controller,
                entry = entry,
                pdf = pdf,
                fallbackKind = materialGlyphForType(typeFilter),
                fallbackTint = materialCategoryTint(entry.category, pdf = pdf),
            )
        },
        onClick = onClick,
        onMore = onMore,
    )
}

@Composable
private fun MaterialSmallActionIcon(
    glyph: MaterialGlyphKind,
    label: String,
    onClick: () -> Unit,
) {
    Box(
        modifier = Modifier
            .size(44.dp)
            .clip(CircleShape)
            .clickable(role = Role.Button, onClick = onClick)
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        MaterialGlyph(kind = glyph, color = Muted, size = 19.dp)
    }
}

@Composable
private fun SheetActionItem(
    label: String,
    glyph: MaterialGlyphKind,
    danger: Boolean = false,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val tint = when {
        !enabled -> Muted.copy(alpha = 0.45f)
        danger -> Danger
        selected -> Accent
        else -> Ink
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MaterialGlyph(kind = glyph, color = tint, size = 20.dp)
        Text(
            text = label,
            color = tint,
            fontSize = 15.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (selected) {
            Glyph(R.drawable.elym_check, Modifier.size(18.dp), Accent)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SheetFooterButtons(
    cancelLabel: String,
    confirmLabel: String,
    confirmDanger: Boolean = false,
    enabled: Boolean = true,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    FlowRow(
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Action(label = cancelLabel, onClick = onCancel, enabled = enabled)
        Action(
            label = confirmLabel,
            onClick = onConfirm,
            primary = !confirmDanger,
            danger = confirmDanger,
            enabled = enabled,
        )
    }
}

private fun MaterialActionTarget.isVideo(): Boolean = when (this) {
    is MaterialActionTarget.OrdinaryFile -> !entry.directory && !entry.category.managed &&
        isVideoFile(entry.mimeType, entry.name)
    is MaterialActionTarget.ArchiveItem -> item.key.category == MaterialCategory.ATTACHMENT &&
        isVideoFile(item.mimeType, item.label.orEmpty())
    is MaterialActionTarget.SessionJsonl -> false
}

private fun MaterialSpaceController.openListedFile(entry: MaterialEntry, chooserTitle: String) {
    val target = MaterialActionTarget.OrdinaryFile(entry)
    if (target.isVideo()) openVideoExternally(target, chooserTitle) else openFile(entry)
}

private fun MaterialSpaceController.openListedArchive(item: MaterialArchiveItem, chooserTitle: String) {
    val target = MaterialActionTarget.ArchiveItem(item, sessions.firstOrNull { it.id == item.key.sessionId })
    if (target.isVideo() && (availabilityByKey[item.key] ?: item.availability) != MaterialAvailability.UNAVAILABLE) {
        openVideoExternally(target, chooserTitle)
    } else {
        openArchiveItem(item)
    }
}

private fun nodeToActionTarget(node: MaterialNode, sessions: List<MaterialSession>): MaterialActionTarget? = when (node) {
    is MaterialNode.File -> MaterialActionTarget.OrdinaryFile(node.entry)
    is MaterialNode.ArchiveRecord -> MaterialActionTarget.ArchiveItem(
        node.item,
        sessions.firstOrNull { it.id == node.item.key.sessionId },
    )
    is MaterialNode.SessionTranscript -> MaterialActionTarget.SessionJsonl(node.session, MaterialCategory.CHAT)
}

@Composable
private fun actionTargetTitle(target: MaterialActionTarget): String = when (target) {
    is MaterialActionTarget.OrdinaryFile -> target.entry.name
    is MaterialActionTarget.ArchiveItem -> target.item.label?.takeIf { it.isNotBlank() }
        ?: if (target.item.key.category == MaterialCategory.CHECKPOINT && target.item.ordinal != null) {
            stringResource(R.string.ms_checkpoint_number, target.item.ordinal)
        } else {
            stringResource(materialCategoryLabelRes(target.item.key.category))
        }
    is MaterialActionTarget.SessionJsonl -> sessionDisplayTitle(target.session)
}

private fun actionTargetMimeType(target: MaterialActionTarget): String = when (target) {
    is MaterialActionTarget.OrdinaryFile -> target.entry.mimeType
    is MaterialActionTarget.ArchiveItem -> target.item.mimeType
    is MaterialActionTarget.SessionJsonl -> "application/x-ndjson"
}

@Composable
private fun actionTargetSuggestedName(target: MaterialActionTarget): String = when (target) {
    is MaterialActionTarget.OrdinaryFile -> target.entry.name
    is MaterialActionTarget.ArchiveItem -> if (target.item.key.category == MaterialCategory.ATTACHMENT) {
        target.item.label?.takeIf { it.isNotBlank() } ?: "${target.item.key.recordId}.bin"
    } else {
        "${target.item.key.category.name.lowercase(Locale.ROOT)}-${target.item.key.recordId.take(12)}.json"
    }
    is MaterialActionTarget.SessionJsonl -> "${sessionDisplayTitle(target.session)}.jsonl"
}
