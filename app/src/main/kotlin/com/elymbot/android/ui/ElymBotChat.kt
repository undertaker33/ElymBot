package com.elymbot.android.ui

import android.content.ActivityNotFoundException
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import java.time.ZoneId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

internal enum class ChatAnchorStatus {
    IDLE,
    LOCATING,
    FOUND,
    NOT_FOUND,
}

@Composable
internal fun ChatPage(
    model: ElymBotViewModel,
    persona: PersonaCard,
    id: String,
    title: String,
    main: Boolean,
    personas: List<PersonaCard>,
    back: () -> Unit,
    current: Boolean,
    onSessions: (String) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onRename: (String) -> Unit,
    onOpenTasks: (() -> Unit)? = null,
    anchorMessageId: String? = null,
    anchorRecordId: String? = null,
    anchorAvailable: Boolean? = null,
    onClearAnchor: () -> Unit = {},
    onTaskCenter: (() -> Unit)? = null,
    onReadingPermissions: (() -> Unit)? = null,
) {
    val service = model.service
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val menuOffsetY = remember(density) { with(density) { 48.dp.roundToPx() } }
    val observedConversation by key(id) {
        remember { service.conversation(id) }.collectAsStateWithLifecycle(initialValue = null)
    }
    val loaded = observedConversation != null
    val conversation = observedConversation ?: Conversation()
    val isWritableConversation = observedConversation?.readOnly == false
    val writable = current && isWritableConversation
    val showComposerChrome = isWritableConversation || (main && !loaded)
    val sessionList by remember(persona.id, main) {
        if (main) kotlinx.coroutines.flow.flowOf(emptyList()) else service.sessions(persona.id)
    }.collectAsStateWithLifecycle(emptyList())
    val displayTitle = sessionList.firstOrNull { it.id == id }?.title ?: title
    val commandNames by service.commandNames.collectAsStateWithLifecycle(emptyMap())
    val context = LocalContext.current
    val coroutineScope = rememberCoroutineScope()
    var loadingLatest by remember(id) { mutableStateOf(false) }
    var latestFailed by remember(id) { mutableStateOf(false) }
    var menu by remember { mutableStateOf(false) }
    var chooseSessions by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var showCheckpoints by remember { mutableStateOf(false) }
    val draftStore = rememberSaveable(saver = ChatSessionDraftStore.Saver) { ChatSessionDraftStore() }
    val sessionDraft = draftStore.get(id)
    val draft = sessionDraft.textFieldValue
    val draftState = sessionDraft.draftState
    var submittingSessions by remember { mutableStateOf(emptySet<String>()) }
    var controllingSessions by remember { mutableStateOf(emptySet<String>()) }
    var stoppingSessions by remember { mutableStateOf(emptySet<String>()) }
    var inspectingSessions by remember { mutableStateOf(emptySet<String>()) }
    val submitting = id in submittingSessions
    val controlling = id in controllingSessions
    val stopping = id in stoppingSessions
    val inspectingMedia = id in inspectingSessions
    var showMissingMainModel by remember(id) { mutableStateOf(false) }
    var mediaInputFeedback by remember(id) { mutableStateOf<ChatMediaInputFeedback?>(null) }
    var manualReply by remember(id, current) { mutableStateOf<ManualReplySelection?>(null) }
    var readNow by remember(id, current) { mutableStateOf(false) }
    val readingOptions by remember(service, id) {
        service.scheduledReadingOptions(id)
    }.collectAsStateWithLifecycle(emptyList())
    var scheduledTaskDetailId by remember(id, current) { mutableStateOf<String?>(null) }
    var confirmationId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var confirmingTask by remember(id) { mutableStateOf(false) }
    var taskIssue by remember(id) { mutableStateOf<ScheduledTaskRejection?>(null) }
    LaunchedEffect(current) {
        if (!current) {
            menu = false
            mediaInputFeedback = null
        }
    }
    val canUseTasks = writable && main && onOpenTasks != null
    val taskState by key(id, canUseTasks) {
        val updates = remember {
            if (canUseTasks) service.scheduledTaskUiState(id)
            else flowOf<ScheduledTaskUiStateResult?>(null)
        }
        updates.collectAsStateWithLifecycle(initialValue = null)
    }
    val pendingConfirmations = (taskState as? ScheduledTaskUiStateResult.Visible)?.state?.pendingConfirmations.orEmpty()
    val pendingTask = pendingConfirmations.firstOrNull { it.confirmationId == confirmationId } ?: pendingConfirmations.firstOrNull()
    val last = conversation.messages.lastOrNull()
    var timeRefreshTick by remember { mutableIntStateOf(0) }
    var timeZoneId by remember { mutableStateOf(ZoneId.systemDefault()) }
    LifecycleStartEffect(Unit) {
        timeRefreshTick += 1
        timeZoneId = ZoneId.systemDefault()
        onStopOrDispose {}
    }
    val timeHeaders = remember(conversation.messages, timeZoneId, timeRefreshTick) {
        computeChatTimeGroupHeaders(
            messages = conversation.messages,
            nowEpochMillis = System.currentTimeMillis(),
            zoneId = timeZoneId,
        )
    }
    var follow by remember(id, anchorMessageId) { mutableStateOf(anchorMessageId == null) }
    var anchorStatus by remember(id, anchorMessageId, anchorRecordId) {
        mutableStateOf(if (anchorMessageId != null) ChatAnchorStatus.LOCATING else ChatAnchorStatus.IDLE)
    }
    var highlightedMessageId by remember(id, anchorMessageId, anchorRecordId) { mutableStateOf<String?>(null) }
    var anchorWindowReady by remember(id, anchorMessageId, anchorRecordId) { mutableStateOf(false) }
    LaunchedEffect(current, id, anchorMessageId, anchorRecordId, anchorAvailable) {
        if (!current || anchorMessageId == null) return@LaunchedEffect
        when (anchorAvailable) {
            true -> {
                anchorStatus = ChatAnchorStatus.LOCATING
                anchorWindowReady = true
            }
            false -> {
                anchorWindowReady = false
                anchorStatus = ChatAnchorStatus.NOT_FOUND
            }
            null -> {
                anchorWindowReady = false
                anchorStatus = ChatAnchorStatus.LOCATING
            }
        }
    }
    var pendingSendScrollBySession by remember { mutableStateOf<Map<String, SentDraft>>(emptyMap()) }
    val pendingSendScroll = pendingSendScrollBySession[id]
    val pending = conversation.pendingDeliveries
    val unreleasedReceipts = pending.filterNot { it.status.inFlight }
    val receipts = conversation.detachedDeliveryReceipts
    val hasActiveDelivery = pending.any { it.status.inFlight } || conversation.messages.any { message ->
        message.deliveryTargets.any { it.status.inFlight }
    }
    val waitingForChatMessage = pending.any { it.releasesChatMessage && it.status.inFlight }
    val controls = resolveChatComposerControlState(
        conversation = conversation,
        isWritableConversation = isWritableConversation,
        writable = writable,
        hasActiveDelivery = hasActiveDelivery,
        draftText = draft.text,
        hasDraftSegments = draftState.hasAnyContent,
        commandNames = commandNames,
        submitting = submitting || inspectingMedia,
        controlling = controlling,
        stopping = stopping,
    )
    val latestSessionId by rememberUpdatedState(id)
    val latestWritable by rememberUpdatedState(writable)
    val latestAttachmentsEnabled by rememberUpdatedState(controls.attachmentsEnabled)
    var pendingPickerSessionId by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingPickerKindName by rememberSaveable { mutableStateOf<String?>(null) }
    fun handlePickedUris(expectedKind: ChatMediaKind, uris: List<Uri>) {
        val targetSessionId = pendingPickerSessionId
        val targetKind = pendingPickerKindName?.let { name -> runCatching { ChatMediaKind.valueOf(name) }.getOrNull() }
        pendingPickerSessionId = null
        pendingPickerKindName = null
        if (targetSessionId == null || targetKind != expectedKind || uris.isEmpty()) return
        if (targetSessionId != latestSessionId || !latestWritable || !latestAttachmentsEnabled) return
        if (targetSessionId in submittingSessions || targetSessionId in inspectingSessions) return
        inspectingSessions = inspectingSessions + targetSessionId
        coroutineScope.launch {
            try {
                val candidates = inspectPickedMediaCandidates(context, uris, expectedKind)
                if (targetSessionId != latestSessionId || !latestWritable || !latestAttachmentsEnabled) return@launch
                if (targetSessionId in submittingSessions) return@launch
                val currentEntry = draftStore.get(targetSessionId)
                val result = appendPickedMedia(
                    currentState = currentEntry.draftState,
                    currentDraftText = currentEntry.textFieldValue.text,
                    candidates = candidates,
                )
                if (result.addedCount > 0) {
                    val updatedText = if (result.draftCleared) TextFieldValue() else currentEntry.textFieldValue
                    draftStore.update(
                        targetSessionId,
                        ChatSessionDraftEntry(
                            textFieldValue = updatedText,
                            draftState = result.state,
                        ),
                    )
                }
                if (result.rejectedCount > 0 && result.primaryRejection != null) {
                    mediaInputFeedback = ChatMediaInputFeedback(
                        rejection = result.primaryRejection,
                        skippedCount = if (result.addedCount > 0) result.rejectedCount else 0,
                    )
                }
            } finally {
                inspectingSessions = inspectingSessions - targetSessionId
            }
        }
    }
    val imagePickerContract = remember {
        ActivityResultContracts.PickMultipleVisualMedia(ChatMediaInputLimits.MaxPartsPerTurn)
    }
    val documentPickerContract = remember { OpenMultipleChatDocumentsContract() }
    val imagePicker = rememberLauncherForActivityResult(imagePickerContract) { uris ->
        handlePickedUris(ChatMediaKind.IMAGE, uris)
    }
    val audioPicker = rememberLauncherForActivityResult(documentPickerContract) { uris ->
        handlePickedUris(ChatMediaKind.AUDIO, uris)
    }
    val videoPicker = rememberLauncherForActivityResult(documentPickerContract) { uris ->
        handlePickedUris(ChatMediaKind.VIDEO, uris)
    }
    val filePicker = rememberLauncherForActivityResult(documentPickerContract) { uris ->
        handlePickedUris(ChatMediaKind.FILE, uris)
    }
    fun launchMediaPicker(kind: ChatMediaKind) {
        if (!writable || !controls.attachmentsEnabled || submitting || inspectingMedia) return
        pendingPickerSessionId = id
        pendingPickerKindName = kind.name
        try {
            when (kind) {
                ChatMediaKind.IMAGE -> imagePicker.launch(
                    PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly),
                )
                ChatMediaKind.AUDIO -> audioPicker.launch(arrayOf("audio/*"))
                ChatMediaKind.VIDEO -> videoPicker.launch(arrayOf("video/*"))
                ChatMediaKind.FILE -> filePicker.launch(arrayOf("*/*"))
                ChatMediaKind.VOICE -> {
                    pendingPickerSessionId = null
                    pendingPickerKindName = null
                }
            }
        } catch (_: ActivityNotFoundException) {
            pendingPickerSessionId = null
            pendingPickerKindName = null
            mediaInputFeedback = ChatMediaInputFeedback(pickerUnavailable = true)
        } catch (_: SecurityException) {
            pendingPickerSessionId = null
            pendingPickerKindName = null
            mediaInputFeedback = ChatMediaInputFeedback(pickerUnavailable = true)
        } catch (_: IllegalStateException) {
            pendingPickerSessionId = null
            pendingPickerKindName = null
            mediaInputFeedback = ChatMediaInputFeedback(pickerUnavailable = true)
        }
    }
    val activeTurn = controls.activeTurn
    val sessionBusy = controls.blocksSessionMutation
    val showTyping = (controls.mode == ChatTurnMode.Running && pendingTask == null) ||
        (waitingForChatMessage && controls.mode != ChatTurnMode.Paused && controls.mode != ChatTurnMode.Compacting)
    val showEmpty = loaded && conversation.messages.isEmpty() && unreleasedReceipts.isEmpty() && receipts.isEmpty() && pendingTask == null &&
        !sessionBusy && !hasActiveDelivery && conversation.issue == null
    val tailItemCount = unreleasedReceipts.size + receipts.size +
        listOf(pendingTask != null, conversation.issue != null).count { it }
    val itemCount = conversation.messages.size + tailItemCount + if (showEmpty) 1 else 0
    val replyFade = if (reduced) snap<Float>() else tween<Float>(ElymBotMotion.BubbleInMillis, easing = ElymBotMotion.SmoothDecelEasing)
    val revealedSend = pendingSendScroll?.takeIf { it.hasNewEcho(conversation.messages) }
    val seenMessageIds = remember(id) { mutableStateOf<Set<String>?>(null) }
    val popInPreviousIds = remember(id) { mutableStateOf<List<String>?>(null) }
    val popInIds = remember(id) { mutableStateListOf<String>() }
    LaunchedEffect(observedConversation?.messages) {
        val currentMessages = observedConversation?.messages ?: return@LaunchedEffect
        val currentIds = currentMessages.map(ChatMessage::id)
        val ids = currentIds.toSet()
        val known = seenMessageIds.value
        val update = classifyChatTimelineUpdate(popInPreviousIds.value, currentIds)
        popInPreviousIds.value = currentIds
        if (known == null) {
            seenMessageIds.value = ids
        } else {
            val newlyAdded = when (update) {
                is ChatTimelineUpdate.Prepended -> if (update.tailAppendedCount > 0) {
                    currentIds.takeLast(update.tailAppendedCount).filterTo(mutableSetOf()) { it !in known }
                } else {
                    emptySet()
                }
                else -> ids - known
            }
            if (newlyAdded.isNotEmpty()) {
                popInIds.addAll(newlyAdded)
            }
            seenMessageIds.value = known + ids
        }
    }
    val menuIconRotation by animateFloatAsState(
        targetValue = if (current && menu && !reduced) 90f else 0f,
        animationSpec = if (reduced) snap() else tween(ElymBotMotion.ChevronFlipMillis, easing = ElymBotMotion.ChevronSpringEasing),
        label = "Chat menu rotation",
    )
    val menuButtonScale by animateFloatAsState(
        targetValue = if (current && menu && !reduced) 0.93f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Chat menu scale",
    )

    fun stopReply() {
        val targetSessionId = id
        if (!writable || targetSessionId in stoppingSessions) return
        stoppingSessions = stoppingSessions + targetSessionId
        model.perform {
            try {
                service.stop(targetSessionId)
            } finally {
                stoppingSessions = stoppingSessions - targetSessionId
            }
        }
    }
    fun pauseReply() {
        val targetSessionId = id
        if (
            !writable ||
            targetSessionId in controllingSessions ||
            targetSessionId in submittingSessions ||
            targetSessionId in stoppingSessions ||
            !conversation.canPauseTurn
        ) return
        controllingSessions = controllingSessions + targetSessionId
        model.perform {
            try {
                service.pauseTurn(targetSessionId)
            } finally {
                controllingSessions = controllingSessions - targetSessionId
            }
        }
    }
    fun resumeReply() {
        val targetSessionId = id
        if (
            !writable ||
            targetSessionId in controllingSessions ||
            targetSessionId in submittingSessions ||
            targetSessionId in stoppingSessions ||
            !conversation.canResumeTurn
        ) return
        controllingSessions = controllingSessions + targetSessionId
        model.perform {
            try {
                service.resumeTurn(targetSessionId)
            } finally {
                controllingSessions = controllingSessions - targetSessionId
            }
        }
    }
    fun steerReply(text: String) {
        val targetSessionId = id
        if (
            !writable ||
            targetSessionId in controllingSessions ||
            targetSessionId in submittingSessions ||
            targetSessionId in stoppingSessions ||
            !conversation.canSteerTurn
        ) return
        if (text.isBlank()) return
        val sentDraft = SentDraft.fromText(text).watchNewEcho(
            conversation.messages,
            pendingSendScrollBySession[targetSessionId],
        )
        controllingSessions = controllingSessions + targetSessionId
        model.perform {
            try {
                service.steerTurn(targetSessionId, text)
                pendingSendScrollBySession = pendingSendScrollBySession + (targetSessionId to sentDraft)
                draftStore.clearTextOnlyIfMatches(targetSessionId, text)
            } finally {
                controllingSessions = controllingSessions - targetSessionId
            }
        }
    }
    fun retryDelivery(messageId: String, deliveryId: String) {
        val manual = conversation.messages.firstOrNull { it.id == messageId }?.deliveryTargets?.any {
            it.id == deliveryId && it.manual && it.retryable && it.status == ChatDeliveryStatus.Failed
        } == true
        if (current && (writable || manual)) model.perform { service.retryDelivery(messageId, deliveryId) }
    }
    fun submitTextOnly(text: String, fromComposer: Boolean = true) {
        val targetSessionId = id
        if (
            !writable ||
            targetSessionId in submittingSessions ||
            targetSessionId in controllingSessions ||
            targetSessionId in stoppingSessions
        ) return
        if (text.isBlank()) return
        val sentDraft = SentDraft.fromText(text).watchNewEcho(
            conversation.messages,
            pendingSendScrollBySession[targetSessionId],
        )
        submittingSessions = submittingSessions + targetSessionId
        model.perform {
            try {
                service.send(targetSessionId, text, null)
                pendingSendScrollBySession = pendingSendScrollBySession + (targetSessionId to sentDraft)
                if (fromComposer) draftStore.clearTextOnlyIfMatches(targetSessionId, text)
            } catch (failure: UiServiceException) {
                if (failure.issue != UiIssue.MainModelMissing) throw failure
                if (latestSessionId == targetSessionId) showMissingMainModel = true
            } finally {
                submittingSessions = submittingSessions - targetSessionId
            }
        }
    }
    fun submitFullDraft() {
        val targetSessionId = id
        if (
            !writable ||
            targetSessionId in submittingSessions ||
            targetSessionId in controllingSessions ||
            targetSessionId in stoppingSessions ||
            targetSessionId in inspectingSessions
        ) return
        val snapshot = draftStore.get(targetSessionId)
        val trimmedText = snapshot.textFieldValue.text.trim()
        val validation = validateDraftForSubmission(snapshot.draftState, snapshot.textFieldValue.text)
        val submissionParts = when (validation) {
            ChatDraftValidationResult.Empty -> return
            is ChatDraftValidationResult.Rejected -> {
                mediaInputFeedback = ChatMediaInputFeedback(rejection = validation.reason)
                return
            }
            is ChatDraftValidationResult.Valid -> validation.parts
        }
        val sentDraft = SentDraft.fromSubmissionParts(submissionParts).watchNewEcho(
            conversation.messages,
            pendingSendScrollBySession[targetSessionId],
        )
        val expectedSegments = snapshot.draftState.segments
        submittingSessions = submittingSessions + targetSessionId
        model.perform {
            try {
                if (canUseLegacySingleSend(submissionParts, replyToMessageId = null)) {
                    service.send(targetSessionId, (submissionParts.single() as ChatDraftSubmissionPart.Text).text, null)
                } else {
                    service.sendParts(targetSessionId, toChatInputParts(submissionParts), replyToMessageId = null)
                }
                pendingSendScrollBySession = pendingSendScrollBySession + (targetSessionId to sentDraft)
                draftStore.clearIfMatches(targetSessionId, trimmedText, expectedSegments)
            } catch (failure: ChatMediaLimitException) {
                if (latestSessionId == targetSessionId) {
                    mediaInputFeedback = ChatMediaInputFeedback(rejection = failure.reason)
                }
            } catch (failure: UiServiceException) {
                if (failure.issue != UiIssue.MainModelMissing) throw failure
                if (latestSessionId == targetSessionId) showMissingMainModel = true
            } finally {
                submittingSessions = submittingSessions - targetSessionId
            }
        }
    }
    fun dispatchComposerAction(kind: ChatComposerActionKind) {
        when (kind) {
            ChatComposerActionKind.SendMessage -> submitFullDraft()
            ChatComposerActionKind.SendAskUserAnswer,
            ChatComposerActionKind.SendStatusCommand,
            -> submitTextOnly(draft.text.trim())
            ChatComposerActionKind.StopTurn,
            ChatComposerActionKind.StopDelivery,
            ChatComposerActionKind.CancelCompaction,
            -> stopReply()
            ChatComposerActionKind.PauseTurn -> pauseReply()
            ChatComposerActionKind.ResumeTurn -> resumeReply()
            ChatComposerActionKind.SteerTurn,
            ChatComposerActionKind.ResumeAndSteerTurn,
            -> steerReply(draft.text.trim())
        }
    }

    Column(Modifier.fillMaxSize()) {
        Surface(color = ElymColors.glassSurface) {
            Row(
                Modifier.fillMaxWidth().padding(start = 5.dp, end = 10.dp, top = 4.dp, bottom = 9.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RoundAction(R.drawable.elym_back, stringResource(R.string.elym_back), back)
                Box(
                    Modifier.size(48.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    PersonaImage(persona, Modifier.size(42.dp).clip(RoundedCornerShape(16.dp)), avatar = true)
                }
                Column(Modifier.weight(1f).padding(start = 4.dp)) {
                    Text(
                        if (main) persona.name else displayTitle.ifEmpty { stringResource(R.string.elym_new_chat_title) },
                        color = Ink, fontSize = 19.sp, fontWeight = FontWeight.Bold,
                        maxLines = 1, overflow = TextOverflow.Ellipsis,
                    )
                    when {
                        conversation.readOnly -> {
                            val channelLabel = stringResource(
                                externalChannelLabelRes(conversation.platformChannelId, conversation.externalConversationKind),
                            )
                            Text(
                                stringResource(R.string.elym_read_only_header, channelLabel, stringResource(R.string.elym_qq_read_only)),
                                color = Muted,
                                fontSize = 12.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                        current && controls.mode == ChatTurnMode.Compacting -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            ) {
                                TypingDots(dotSize = 4.dp, spacing = 3.dp)
                                Text(
                                    stringResource(R.string.elym_chat_compacting),
                                    color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                        current && controls.mode == ChatTurnMode.Paused -> {
                            ChatHeaderStatusBadge(stringResource(R.string.elym_chat_paused))
                        }
                        current && controls.mode == ChatTurnMode.WaitingAnswer && !waitingForChatMessage -> {
                            ChatHeaderStatusBadge(stringResource(R.string.elym_chat_waiting_answer))
                        }
                        current && showTyping -> {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            ) {
                                TypingDots(dotSize = 4.dp, spacing = 3.dp)
                                Text(
                                    stringResource(R.string.elym_chat_typing),
                                    color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
                if (showComposerChrome) Box {
                    RoundAction(
                        R.drawable.elym_more,
                        stringResource(R.string.elym_chat_menu),
                        { menu = !menu },
                        enabled = writable,
                        modifier = Modifier.graphicsLayer {
                            rotationZ = menuIconRotation
                            scaleX = menuButtonScale
                            scaleY = menuButtonScale
                        },
                    )
                    FlClashAnchoredMenu(
                        expanded = current && menu,
                        onDismissRequest = { menu = false },
                        alignment = Alignment.TopEnd,
                        offset = IntOffset(0, menuOffsetY),
                    ) {
                        var itemIndex = 0
                        if (readingOptions.isNotEmpty() || LocalCommunityAccounts.current.isNotEmpty()) {
                            FlClashMenuItem(stringResource(R.string.tc_read), R.drawable.elym_search, itemIndex++) {
                                menu = false
                                readNow = true
                            }
                        }
                        if (main) {
                            FlClashMenuItem(stringResource(R.string.elym_sessions), R.drawable.elym_chat, itemIndex++) {
                                menu = false
                                onSessions(persona.id)
                            }
                            if (onTaskCenter != null) {
                                FlClashMenuItem(stringResource(R.string.tc_center), R.drawable.elym_clock, itemIndex++) {
                                    menu = false
                                    onTaskCenter()
                                }
                            }
                            if (onOpenTasks != null) {
                                FlClashMenuItem(stringResource(R.string.elym_scheduled_tasks), R.drawable.elym_clock, itemIndex++) {
                                    menu = false
                                    onOpenTasks()
                                }
                            }
                            if (activeTurn) {
                                FlClashMenuItem(stringResource(R.string.elym_other_sessions), R.drawable.elym_person, itemIndex++) {
                                    menu = false
                                    chooseSessions = true
                                }
                            }
                            FlClashMenuItem(stringResource(R.string.elym_edit_persona), R.drawable.elym_sliders, itemIndex++) {
                                menu = false
                                onEdit()
                            }
                        } else if (displayTitle.isNotBlank()) {
                            FlClashMenuItem(stringResource(R.string.elym_rename), R.drawable.elym_sliders, itemIndex++) {
                                menu = false
                                rename = true
                            }
                        }
                        FlClashMenuItem(
                            stringResource(R.string.elym_checkpoints),
                            R.drawable.elym_clock,
                            itemIndex++,
                            enabled = !sessionBusy && !submitting && !controlling,
                        ) {
                            menu = false
                            showCheckpoints = true
                        }
                        if (main) {
                            FlClashMenuItem(stringResource(R.string.elym_delete_persona), R.drawable.elym_close, itemIndex, danger = true) {
                                menu = false
                                onDelete()
                            }
                        } else if (displayTitle.isNotBlank()) {
                            FlClashMenuItem(stringResource(R.string.elym_delete_session), R.drawable.elym_close, itemIndex, danger = true) {
                                menu = false
                                delete = true
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = Line.copy(alpha = 0.7f))
        if (conversation.hasNewerMessages) {
            Action(
                label = stringResource(if (latestFailed) R.string.elym_retry else R.string.ms_latest),
                enabled = !loadingLatest && anchorStatus != ChatAnchorStatus.LOCATING,
                onClick = {
                    coroutineScope.launch {
                        loadingLatest = true
                        latestFailed = false
                        try {
                            service.loadLatestMessages(id)
                            follow = true
                            onClearAnchor()
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            latestFailed = true
                        } finally {
                            loadingLatest = false
                        }
                    }
                },
            )
        }
        if (anchorStatus == ChatAnchorStatus.LOCATING || anchorStatus == ChatAnchorStatus.NOT_FOUND) {
            val notFound = anchorStatus == ChatAnchorStatus.NOT_FOUND
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 6.dp)
                    .testTag(if (notFound) "chat_anchor_not_found_banner" else "chat_anchor_locating_banner"),
                shape = RoundedCornerShape(14.dp),
                color = if (notFound) ElymColors.warningBackground else Soft,
                border = BorderStroke(1.dp, if (notFound) ElymColors.warning.copy(alpha = 0.35f) else Line),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(start = 14.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(
                            if (notFound) R.string.ms_chat_anchor_not_found else R.string.ms_chat_anchor_loading,
                        ),
                        color = if (notFound) ElymColors.warning else Accent,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.weight(1f),
                    )
                    if (notFound) {
                        RoundAction(
                            icon = R.drawable.elym_close,
                            label = stringResource(R.string.elym_close),
                            onClick = { anchorStatus = ChatAnchorStatus.IDLE },
                        )
                    }
                }
            }
        }
        FloatingComposerLayout(Modifier.weight(1f).fillMaxWidth().then(LocalPageBodyMotion.current), timeline = { bottomPadding ->
            if (!loaded) {
                Box(Modifier.fillMaxSize())
            } else {
                val list = rememberLazyListState(
                    initialFirstVisibleItemIndex = if (anchorMessageId != null) 0 else itemCount.coerceAtLeast(0),
                )
                val currentMessageIds = remember(conversation.messages) { conversation.messages.map(ChatMessage::id) }
                val scrollState = remember(id) { ChatScrollAnchorState() }
                val paginationState = remember(id) { ChatHistoryPaginationState() }
                var userDragging by remember(id) { mutableStateOf(false) }
                var anchorRestorePending by remember(id) { mutableStateOf(false) }
                var loadingOlderMessages by remember(id) { mutableStateOf(false) }
                var loadingNewerMessages by remember(id) { mutableStateOf(false) }
                var newerLoadFailed by remember(id) { mutableStateOf(false) }
                var newerRetry by remember(id) { mutableIntStateOf(0) }
                var topOverscrollSignal by remember(id) { mutableIntStateOf(0) }
                val currentState = rememberUpdatedState(current)
                val hasOlderMessagesState = rememberUpdatedState(conversation.hasOlderMessages)
                val oldestMessageIdState = rememberUpdatedState(currentMessageIds.firstOrNull())
                val hasPendingSendScrollState = rememberUpdatedState(pendingSendScroll != null)
                val topOverscrollConnection = remember(id) {
                    object : NestedScrollConnection {
                        override fun onPostScroll(
                            consumed: Offset,
                            available: Offset,
                            source: NestedScrollSource,
                        ): Offset {
                            if (
                                source == NestedScrollSource.UserInput &&
                                available.y > 0f &&
                                currentState.value &&
                                hasOlderMessagesState.value &&
                                !loadingOlderMessages
                            ) {
                                topOverscrollSignal += 1
                            }
                            return Offset.Zero
                        }
                    }
                }
                SideEffect {
                    scrollState.onMessagesCommitted(
                        currentIds = currentMessageIds,
                        captureVisibleAnchor = { previousIds ->
                            Snapshot.withoutReadObservation {
                                captureVisibleMessageAnchor(list, previousIds)
                            }
                        },
                    )
                    anchorRestorePending = scrollState.pendingAnchor != null
                }
                LaunchedEffect(list) {
                    snapshotFlow { list.isScrollInProgress to !list.canScrollForward }.collect { (scrolling, atEnd) ->
                        if (scrolling) follow = atEnd && !conversation.hasNewerMessages
                    }
                }
                LaunchedEffect(list, conversation.hasNewerMessages, current, anchorStatus) {
                    if (!current || !conversation.hasNewerMessages || anchorStatus == ChatAnchorStatus.LOCATING) return@LaunchedEffect
                    follow = false
                    var handledRetry = newerRetry
                    snapshotFlow { (list.isScrollInProgress && !list.canScrollForward) to newerRetry }.collect { (atEnd, retry) ->
                        val requestedRetry = retry != handledRetry
                        if ((!atEnd && !requestedRetry) || loadingNewerMessages || loadingOlderMessages) return@collect
                        handledRetry = retry
                        loadingNewerMessages = true
                        newerLoadFailed = false
                        try {
                            service.loadNewerMessages(id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            newerLoadFailed = true
                        } finally {
                            loadingNewerMessages = false
                        }
                    }
                }
                LaunchedEffect(list, scrollState) {
                    val activeDrags = mutableSetOf<DragInteraction.Start>()
                    try {
                        list.interactionSource.interactions.collect { interaction ->
                            when (interaction) {
                                is DragInteraction.Start -> {
                                    activeDrags += interaction
                                    scrollState.onUserDragStarted()
                                    userDragging = true
                                    anchorRestorePending = false
                                }
                                is DragInteraction.Stop -> {
                                    activeDrags -= interaction.start
                                    if (activeDrags.isEmpty()) {
                                        scrollState.onUserDragEnded()
                                        userDragging = false
                                    }
                                }
                                is DragInteraction.Cancel -> {
                                    activeDrags -= interaction.start
                                    if (activeDrags.isEmpty()) {
                                        scrollState.onUserDragEnded()
                                        userDragging = false
                                    }
                                }
                            }
                        }
                    } finally {
                        scrollState.onUserDragEnded()
                        userDragging = false
                    }
                }
                LaunchedEffect(current, currentMessageIds, last?.id, last?.text, last?.parts, last?.reference, tailItemCount, revealedSend, bottomPadding, anchorStatus) {
                    if (!current || anchorStatus == ChatAnchorStatus.LOCATING) return@LaunchedEffect
                    val hasRevealedSend = revealedSend != null && pendingSendScroll == revealedSend
                    try {
                        executeChatScrollAction(
                            scrollState = scrollState,
                            currentIds = currentMessageIds,
                            itemCount = itemCount,
                            follow = follow,
                            hasRevealedSend = hasRevealedSend,
                            onConsumeRevealedSend = {
                                pendingSendScrollBySession = pendingSendScrollBySession - id
                            },
                            onFollowChanged = { follow = it },
                            scrollToAnchor = { index, offset ->
                                list.scrollToItem(index, offset)
                                list.canScrollForward
                            },
                            requestScrollToBottom = { index ->
                                list.requestScrollToItem(index)
                            },
                        )
                    } finally {
                        anchorRestorePending = scrollState.pendingAnchor != null
                    }
                }
                val latestMessageIds = rememberUpdatedState(currentMessageIds)
                val latestMessages = rememberUpdatedState(conversation.messages)
                LaunchedEffect(current, loaded, anchorMessageId, anchorStatus, anchorWindowReady) {
                    val targetId = anchorMessageId ?: return@LaunchedEffect
                    if (!current || !loaded || !anchorWindowReady || anchorStatus != ChatAnchorStatus.LOCATING) return@LaunchedEffect
                    val ids = withTimeoutOrNull(5_000L) {
                        snapshotFlow { latestMessageIds.value }.first { targetId in it }
                    }
                    val targetIndex = ids?.indexOf(targetId) ?: -1
                    val recordExists = anchorRecordId == null || anchorRecordId == targetId ||
                        latestMessages.value.getOrNull(targetIndex)?.parts?.any {
                            it is ChatDisplayPart.Attachment && it.recordId == anchorRecordId
                        } == true
                    if (targetIndex >= 0 && recordExists) {
                        follow = false
                        scrollState.clearPendingAnchor()
                        highlightedMessageId = targetId
                        anchorStatus = ChatAnchorStatus.FOUND
                        list.scrollToItem(targetIndex)
                    } else {
                        anchorStatus = ChatAnchorStatus.NOT_FOUND
                    }
                }
                LaunchedEffect(id, list, paginationState) {
                    snapshotFlow {
                        ChatPaginationObservation(
                            current = currentState.value && anchorStatus != ChatAnchorStatus.LOCATING,
                            hasOlderMessages = hasOlderMessagesState.value,
                            oldestMessageId = oldestMessageIdState.value,
                            firstLaidOutVisibleIndex = list.layoutInfo.visibleItemsInfo.firstOrNull()?.index,
                            canScrollBackward = list.canScrollBackward,
                            isScrollInProgress = list.isScrollInProgress,
                            isUserDragging = userDragging,
                            hasPendingAnchor = anchorRestorePending,
                            hasPendingSendScroll = hasPendingSendScrollState.value,
                            isLoading = loadingOlderMessages || loadingNewerMessages,
                            topOverscrollSignal = topOverscrollSignal,
                        )
                    }.collect { observation ->
                        if (!paginationState.shouldTriggerLoadOlder(observation)) return@collect
                        loadingOlderMessages = true
                        try {
                            service.loadOlderMessages(id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Keep pagination idle until the user scrolls or pulls at top again.
                        } finally {
                            loadingOlderMessages = false
                        }
                    }
                }
                LazyColumn(
                    Modifier.fillMaxSize().nestedScroll(topOverscrollConnection), state = list,
                    contentPadding = PaddingValues(start = 17.dp, end = 17.dp, top = 19.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    if (showEmpty) item {
                        EmptyMessage(stringResource(R.string.elym_no_messages), R.drawable.elym_chat)
                    }
                    items(conversation.messages, key = { it.id }) { message ->
                        val timeLabel = timeHeaders[message.id]
                        val taskId = message.scheduledTaskId
                        val itemModifier = if (
                            !reduced &&
                            taskId == null &&
                            !message.localReceipt &&
                            message.assistant &&
                            message.deliveryTargets.isNotEmpty()
                        ) {
                            Modifier.fillMaxWidth().animateItem(fadeInSpec = replyFade, placementSpec = null, fadeOutSpec = null)
                        } else {
                            Modifier.fillMaxWidth()
                        }
                        Column(itemModifier) {
                            if (timeLabel != null) {
                                ChatTimeGroupHeader(timeLabel)
                            }
                            val trace = message.toolTrace
                            if (trace != null) {
                                ChatToolTraceCard(id, message.id, trace, service::readToolArtifactPreview)
                            } else if (taskId != null) {
                                val task = (taskState as? ScheduledTaskUiStateResult.Visible)?.state?.snapshot
                                    ?.tasks?.firstOrNull { it.id == taskId }
                                ScheduledTaskChatEntry(message.text, enabled = current, task = task) { scheduledTaskDetailId = taskId }
                            } else if (message.localReceipt) {
                                val statusReceipt = message.statusReceipt
                                if (statusReceipt != null && !conversation.readOnly) {
                                    ChatStatusCard(message.id, statusReceipt)
                                } else {
                                    LocalChatReceipt(message.text)
                                }
                            } else {
                                val target = if (current && !message.assistant && (main || conversation.readOnly)) {
                                    remember(service, id, message.id) {
                                        service.manualReplyTarget(id, message.id)
                                    }.collectAsStateWithLifecycle(null).value
                                } else null
                                MessageBubble(
                                    message,
                                    persona.name,
                                    onRetryDelivery = if (writable || current && message.deliveryTargets.all { it.manual && it.retryable }) {
                                        { deliveryId -> retryDelivery(message.id, deliveryId) }
                                    } else null,
                                    readOnlyExternal = conversation.readOnly,
                                    popIn = message.id in popInIds,
                                    highlighted = message.id == highlightedMessageId,
                                    highlightedRecordId = anchorRecordId.takeIf { message.id == highlightedMessageId },
                                )
                                if (target != null) {
                                    ManualReplyEntry(target, message.id) { selection ->
                                        val excerpt = resolveChatDisplayParts(message)
                                            .filterIsInstance<ChatDisplayPart.Text>()
                                            .firstOrNull { it.text.isNotBlank() }?.text?.take(240)
                                        manualReply = selection.copy(preview = sanitizeInlineExcerpt(excerpt).orEmpty())
                                    }
                                }
                            }
                        }
                    }
                    if (newerLoadFailed) item(key = "retry-newer") {
                        Action(label = stringResource(R.string.elym_retry), onClick = { newerRetry++ })
                    }
                    items(receipts, key = { "detached:${it.id}" }) { receipt ->
                        val status = if (receipt.status == ChatDeliveryStatus.Sending) ChatDeliveryStatus.Unknown else receipt.status
                        ReplyDeliveryStatusLine(receipt.pluginId, status)
                    }
                    items(unreleasedReceipts, key = { "unreleased:${it.id}" }) { delivery ->
                        val failed = current && delivery.status == ChatDeliveryStatus.Failed
                        val canRetry = if (delivery.manual) delivery.retryable else writable
                        Column(Modifier.semantics { isTraversalGroup = true }) {
                            if (delivery.manual && delivery.status == ChatDeliveryStatus.Failed) {
                                delivery.manualPreview?.takeIf { it.isNotBlank() }?.let { preview ->
                                    Text(
                                        preview, modifier = Modifier.padding(horizontal = 4.dp),
                                        color = Ink, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                            ReplyDeliveryStatusLine(
                                delivery.channelId, delivery.status, scene = delivery.scene,
                                onRetry = if (failed && canRetry) {
                                    { model.perform { service.retryDelivery(delivery.messageId, delivery.id) } }
                                } else null,
                                onRemove = if (failed && delivery.manual) {
                                    { model.perform { service.dismissFailedDelivery(id, delivery.messageId, delivery.id) } }
                                } else null,
                            )
                        }
                    }
                    if (pendingTask != null) item(key = "scheduled-task-confirmation") {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(stringResource(R.string.elym_task_waiting_confirmation), color = Muted)
                            Action(stringResource(R.string.elym_task_view_confirmation), {
                                if (current) confirmationId = pendingTask.confirmationId
                            })
                        }
                    }
                    conversation.issue?.let { issue ->
                        item {
                            Column(
                                Modifier.fillMaxWidth().background(Soft, RoundedCornerShape(14.dp)).padding(12.dp),
                                verticalArrangement = Arrangement.spacedBy(5.dp),
                            ) {
                                Text(stringResource(R.string.elym_reply_failed), color = Accent, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                                Text(stringResource(issueLabel(issue)), color = Accent, fontSize = 13.sp)
                                if (writable && conversation.canRetry && !sessionBusy) Action(stringResource(R.string.elym_retry), { model.perform { service.retry(id) } })
                            }
                        }
                    }
                    item { Spacer(Modifier.height(1.dp)) }
                }
            }
        }) {
            if (!showComposerChrome) {
                Box(
                    Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    if (conversation.readOnly) {
                        Surface(
                            shape = CircleShape,
                            color = SurfaceColor,
                            border = BorderStroke(1.dp, Line),
                            shadowElevation = 4.dp,
                        ) {
                            Row(
                                Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(7.dp),
                            ) {
                                Glyph(R.drawable.elym_lock, Modifier.size(15.dp), Muted)
                                Text(
                                    stringResource(R.string.elym_qq_read_only),
                                    color = Muted,
                                    fontSize = 13.sp,
                                    fontWeight = FontWeight.Medium,
                                )
                            }
                        }
                    } else if (!loaded) {
                        Spacer(Modifier.height(FloatingComposerSingleLineHeight))
                    }
                }
            } else {
                Box(Modifier.fillMaxWidth().padding(horizontal = FloatingComposerHorizontalMargin, vertical = 8.dp)) {
                    val rightScale by animateFloatAsState(
                        targetValue = if (controls.rightAction?.enabled == true) 1f else 0.92f,
                        animationSpec = if (reduced) snap() else ElymBotMotion.bouncySpring(),
                        label = "Composer right action scale",
                    )
                    ChatComposer(
                        draft = draft,
                        onDraftChange = { draftStore.updateText(id, it) },
                        commandNames = commandNames,
                        main = main,
                        enabled = writable,
                        draftSegments = draftState.segments,
                        onRemoveSegment = { segmentId ->
                            if (controls.attachmentsEnabled && !submitting && !inspectingMedia) {
                                val currentEntry = draftStore.get(id)
                                val result = removeDraftSegment(
                                    currentState = currentEntry.draftState,
                                    currentDraftText = currentEntry.textFieldValue.text,
                                    segmentId = segmentId,
                                )
                                val updatedText = result.restoredDraftText?.let { restored ->
                                    TextFieldValue(restored, TextRange(restored.length))
                                } ?: currentEntry.textFieldValue
                                draftStore.update(id, ChatSessionDraftEntry(updatedText, result.state))
                            }
                        },
                        onPullBackTextSegment = { segmentId ->
                            if (controls.attachmentsEnabled && !submitting && !inspectingMedia) {
                                val currentEntry = draftStore.get(id)
                                val result = pullBackTrailingTextSegment(
                                    currentState = currentEntry.draftState,
                                    currentDraftText = currentEntry.textFieldValue.text,
                                    segmentId = segmentId,
                                )
                                val updatedText = result.restoredDraftText?.let { restored ->
                                    TextFieldValue(restored, TextRange(restored.length))
                                } ?: currentEntry.textFieldValue
                                draftStore.update(id, ChatSessionDraftEntry(updatedText, result.state))
                            }
                        },
                        onPickImages = { launchMediaPicker(ChatMediaKind.IMAGE) },
                        onPickAudio = { launchMediaPicker(ChatMediaKind.AUDIO) },
                        onPickVideo = { launchMediaPicker(ChatMediaKind.VIDEO) },
                        onPickFiles = { launchMediaPicker(ChatMediaKind.FILE) },
                        onSend = { controls.imeSubmitAction?.let(::dispatchComposerAction) },
                        attachmentsEnabled = controls.attachmentsEnabled,
                        canMutateAttachments = controls.attachmentsEnabled && !submitting && !inspectingMedia,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            controls.leftAction?.let { action ->
                                ComposerTurnActionButton(
                                    action = action,
                                    onClick = { dispatchComposerAction(action.kind) },
                                )
                            }
                            controls.rightAction?.let { action ->
                                ComposerTurnActionButton(
                                    action = action,
                                    onClick = { dispatchComposerAction(action.kind) },
                                    modifier = Modifier.graphicsLayer { scaleX = rightScale; scaleY = rightScale },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (writable && manualReply == null && scheduledTaskDetailId == null && confirmationId == null &&
        !menu && !chooseSessions && !rename && !delete && !showCheckpoints && !showMissingMainModel &&
        taskIssue == null && mediaInputFeedback == null
    ) {
        val pendingFileOps by remember(service) { service.fileOperationConfirmations }.collectAsStateWithLifecycle()
        if (pendingFileOps.any { it.sessionId == id }) {
            FileOperationPrompt(model, id)
        } else {
            PlatformActionPrompt(model, id)
        }
    }

    if (writable && showMissingMainModel) ElymDialog(
        onDismissRequest = { showMissingMainModel = false },
        message = stringResource(R.string.elym_main_missing),
        confirmLabel = stringResource(R.string.elym_close),
        onConfirm = { showMissingMainModel = false },
    )

    mediaInputFeedback?.takeIf { writable }?.let { feedback ->
        ElymDialog(
            onDismissRequest = { mediaInputFeedback = null },
            message = formatChatMediaInputFeedback(feedback),
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = { mediaInputFeedback = null },
        )
    }

    manualReply?.let { selection ->
        ManualReplySheet(model, id, selection) { if (manualReply == selection) manualReply = null }
    }
    if (readNow && current) {
        ImmediateReadingSheet(service, id, readingOptions,
            canSend = writable && controls.mode == ChatTurnMode.Idle &&
                id !in submittingSessions && id !in controllingSessions && id !in stoppingSessions,
            dismiss = { readNow = false },
            onPermissions = onReadingPermissions,
        ) { request ->
            readNow = false
            submitTextOnly(request, fromComposer = false)
        }
    }
    scheduledTaskDetailId?.takeIf { current }?.let { taskId ->
        key(id, taskId) {
            ScheduledTaskChatDetail(service, id, taskId) { scheduledTaskDetailId = null }
        }
    }

    pendingTask?.takeIf { current && it.confirmationId == confirmationId }?.let { pending ->
        ScheduledTaskConfirmation(service, id, pending, confirmingTask) { approved ->
            if (!confirmingTask) {
                confirmingTask = true
                model.perform {
                    try {
                        val result = service.confirmScheduledTaskAction(id, pending.confirmationId, pending.initiatingExecutionId, approved)
                        if (result is ScheduledTaskActionResult.Rejected && result.reason != ScheduledTaskRejection.CONFIRMATION_DECLINED) {
                            taskIssue = result.reason
                        }
                        confirmationId = null
                    } finally {
                        confirmingTask = false
                    }
                }
            }
        }
    }
    taskIssue?.takeIf { current }?.let { rejection ->
        ElymDialog(
            onDismissRequest = { taskIssue = null },
            message = stringResource(rejection.label),
            confirmLabel = stringResource(R.string.elym_close),
            onConfirm = { taskIssue = null },
        )
    }

    if (writable && chooseSessions) Sheet(stringResource(R.string.elym_choose_persona), { chooseSessions = false }) {
        Group {
            personas.filter { it.id != persona.id }.forEachIndexed { index, item ->
                if (index > 0) HorizontalDivider(color = Line)
                ListRow(item.name, R.drawable.elym_person, { chooseSessions = false; onSessions(item.id) })
            }
        }
    }
    if (writable && rename) RenameSession(displayTitle, { rename = false }) { edited ->
        model.perform { service.renameSession(id, edited); onRename(edited); rename = false }
    }
    if (writable && showCheckpoints) {
        CheckpointsSheet(model, id, sessionBusy, { showCheckpoints = false })
    }
    if (writable && delete) ConfirmSessionDelete(
        sessionBusy, stringResource(R.string.elym_confirm_session, displayTitle), { delete = false },
    ) { model.perform { service.deleteSessions(persona.id, setOf(id)); delete = false; back() } }
}

@Composable
private fun ChatHeaderStatusBadge(label: String) {
    Text(
        text = label,
        color = ElymColors.warning,
        fontSize = 11.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .padding(top = 2.dp)
            .background(ElymColors.warningBackground, CircleShape)
            .padding(horizontal = 7.dp, vertical = 2.dp)
            .semantics { liveRegion = LiveRegionMode.Polite },
    )
}

internal fun externalChannelLabelRes(channelId: String?, kind: ExternalConversationKind?): Int = when {
    channelId.equals(WechatPluginId, ignoreCase = true) -> R.string.wx_name
    channelId.equals("qq", ignoreCase = true) && kind == ExternalConversationKind.GROUP -> R.string.elym_channel_qq_group
    channelId.equals("qq", ignoreCase = true) && kind == ExternalConversationKind.PRIVATE -> R.string.elym_channel_qq_private
    else -> R.string.elym_external_conversation
}

private val ChatDeliveryStatus.inFlight: Boolean
    get() = this == ChatDeliveryStatus.Pending || this == ChatDeliveryStatus.Sending

internal data class CapturedMessageAnchor(
    val messageId: String,
    val scrollOffset: Int,
)

internal data class PendingChatScrollAnchor(
    val messageId: String,
    val scrollOffset: Int,
    val purePrepend: Boolean,
)

internal sealed interface ChatScrollAction {
    data object None : ChatScrollAction

    data object ScrollToSentEcho : ChatScrollAction

    data class RestoreAnchor(
        val anchor: PendingChatScrollAnchor,
        val targetIndex: Int,
        val timelineVersion: Long,
    ) : ChatScrollAction

    data object FollowBottom : ChatScrollAction
}

internal class ChatScrollAnchorState {
    var previousMessageIds: List<String>? = null
        private set
    var timelineVersion: Long = 0L
        private set
    var pendingAnchor: PendingChatScrollAnchor? = null
        private set
    var isUserDragging: Boolean = false
        private set

    fun onUserDragStarted() {
        isUserDragging = true
        pendingAnchor = null
    }

    fun onUserDragEnded() {
        isUserDragging = false
    }

    fun clearPendingAnchor() {
        pendingAnchor = null
    }

    fun consumePendingAnchor(expected: PendingChatScrollAnchor, expectedVersion: Long) {
        if (pendingAnchor == expected && timelineVersion == expectedVersion) {
            pendingAnchor = null
        }
    }

    fun onMessagesCommitted(
        currentIds: List<String>,
        captureVisibleAnchor: (previousIds: List<String>) -> CapturedMessageAnchor?,
    ) {
        val previous = previousMessageIds
        if (previous === currentIds || previous == currentIds) return
        val update = classifyChatTimelineUpdate(previous, currentIds)
        previousMessageIds = currentIds
        timelineVersion += 1L
        if (isUserDragging) {
            pendingAnchor = null
            return
        }
        val existing = pendingAnchor
        pendingAnchor = when (update) {
            ChatTimelineUpdate.Initial -> null
            is ChatTimelineUpdate.Prepended -> {
                val purePrepend = update.tailAppendedCount == 0
                if (existing != null && existing.messageId in currentIds) {
                    existing.copy(purePrepend = existing.purePrepend && purePrepend)
                } else {
                    val captured = previous?.let(captureVisibleAnchor)
                    if (captured != null && captured.messageId in currentIds) {
                        PendingChatScrollAnchor(
                            messageId = captured.messageId,
                            scrollOffset = captured.scrollOffset.coerceAtLeast(0),
                            purePrepend = purePrepend,
                        )
                    } else {
                        null
                    }
                }
            }
            is ChatTimelineUpdate.Appended -> {
                if (existing != null && existing.messageId in currentIds) {
                    existing.copy(purePrepend = false)
                } else {
                    null
                }
            }
            ChatTimelineUpdate.Other -> null
        }
    }

    fun decideScrollAction(
        currentIds: List<String>,
        itemCount: Int,
        follow: Boolean,
        hasRevealedSend: Boolean,
    ): ChatScrollAction {
        if (hasRevealedSend) {
            return ChatScrollAction.ScrollToSentEcho
        }
        if (isUserDragging) {
            return ChatScrollAction.None
        }
        val anchor = pendingAnchor
        if (anchor != null) {
            val targetIndex = currentIds.indexOf(anchor.messageId)
            if (targetIndex < 0) {
                pendingAnchor = null
            } else if (anchor.purePrepend || !follow) {
                return ChatScrollAction.RestoreAnchor(
                    anchor = anchor,
                    targetIndex = targetIndex,
                    timelineVersion = timelineVersion,
                )
            }
        }
        if (follow && itemCount > 0) {
            return ChatScrollAction.FollowBottom
        }
        return ChatScrollAction.None
    }
}

internal suspend fun executeChatScrollAction(
    scrollState: ChatScrollAnchorState,
    currentIds: List<String>,
    itemCount: Int,
    follow: Boolean,
    hasRevealedSend: Boolean,
    onConsumeRevealedSend: () -> Unit,
    onFollowChanged: (Boolean) -> Unit,
    scrollToAnchor: suspend (index: Int, scrollOffset: Int) -> Boolean,
    requestScrollToBottom: (index: Int) -> Unit,
) {
    when (val action = scrollState.decideScrollAction(currentIds, itemCount, follow, hasRevealedSend)) {
        ChatScrollAction.None -> Unit
        ChatScrollAction.ScrollToSentEcho -> {
            scrollState.clearPendingAnchor()
            onConsumeRevealedSend()
            onFollowChanged(true)
            requestScrollToBottom(itemCount)
        }
        is ChatScrollAction.RestoreAnchor -> {
            val canScrollForwardAfterRestore = try {
                scrollToAnchor(action.targetIndex, action.anchor.scrollOffset)
            } catch (cancelled: CancellationException) {
                currentCoroutineContext().ensureActive()
                scrollState.consumePendingAnchor(action.anchor, action.timelineVersion)
                return
            }
            scrollState.consumePendingAnchor(action.anchor, action.timelineVersion)
            if (canScrollForwardAfterRestore) onFollowChanged(false)
        }
        ChatScrollAction.FollowBottom -> {
            scrollState.clearPendingAnchor()
            requestScrollToBottom(itemCount)
        }
    }
}

private fun captureVisibleMessageAnchor(
    list: LazyListState,
    previousIds: List<String>,
): CapturedMessageAnchor? {
    if (previousIds.isEmpty()) return null
    val firstIndex = list.firstVisibleItemIndex
    val firstOffset = list.firstVisibleItemScrollOffset.coerceAtLeast(0)
    val visibleKey = list.layoutInfo.visibleItemsInfo
        .firstOrNull { it.index == firstIndex }
        ?.key as? String
    if (visibleKey != null && (previousIds.getOrNull(firstIndex) == visibleKey || visibleKey in previousIds)) {
        return CapturedMessageAnchor(
            messageId = visibleKey,
            scrollOffset = firstOffset,
        )
    }
    val indexedId = previousIds.getOrNull(firstIndex)
    if (indexedId != null) {
        return CapturedMessageAnchor(
            messageId = indexedId,
            scrollOffset = firstOffset,
        )
    }
    return CapturedMessageAnchor(
        messageId = previousIds.last(),
        scrollOffset = 0,
    )
}

internal sealed interface ChatTimelineUpdate {
    data object Initial : ChatTimelineUpdate

    data class Prepended(val prependedCount: Int, val tailAppendedCount: Int) : ChatTimelineUpdate

    data class Appended(val tailAppendedCount: Int) : ChatTimelineUpdate

    data object Other : ChatTimelineUpdate
}

internal fun classifyChatTimelineUpdate(
    previousIds: List<String>?,
    currentIds: List<String>,
): ChatTimelineUpdate {
    if (previousIds == null) return ChatTimelineUpdate.Initial
    if (previousIds.isEmpty() || currentIds.size <= previousIds.size) return ChatTimelineUpdate.Other
    val anchorIndex = currentIds.indexOf(previousIds.first())
    if (anchorIndex < 0) return ChatTimelineUpdate.Other
    val endIndex = anchorIndex + previousIds.size
    if (endIndex > currentIds.size) return ChatTimelineUpdate.Other
    for (i in previousIds.indices) {
        if (currentIds[anchorIndex + i] != previousIds[i]) return ChatTimelineUpdate.Other
    }
    val tailAppendedCount = currentIds.size - endIndex
    return if (anchorIndex > 0) {
        ChatTimelineUpdate.Prepended(
            prependedCount = anchorIndex,
            tailAppendedCount = tailAppendedCount,
        )
    } else {
        ChatTimelineUpdate.Appended(tailAppendedCount = tailAppendedCount)
    }
}

internal data class ChatPaginationObservation(
    val current: Boolean,
    val hasOlderMessages: Boolean,
    val oldestMessageId: String?,
    val firstLaidOutVisibleIndex: Int?,
    val canScrollBackward: Boolean,
    val isScrollInProgress: Boolean,
    val isUserDragging: Boolean,
    val hasPendingAnchor: Boolean,
    val hasPendingSendScroll: Boolean,
    val isLoading: Boolean,
    val topOverscrollSignal: Int,
)

internal class ChatHistoryPaginationState {
    var seenIndexAboveZero: Boolean = false
        private set
    var seenScrollableBackward: Boolean = false
        private set
    var hasPendingTopPull: Boolean = false
        private set
    var blockedOldestMessageId: String? = null
        private set
    private var lastConsumedTopOverscrollSignal: Int = 0

    fun shouldTriggerLoadOlder(observation: ChatPaginationObservation): Boolean {
        if (observation.topOverscrollSignal != lastConsumedTopOverscrollSignal) {
            lastConsumedTopOverscrollSignal = observation.topOverscrollSignal
            hasPendingTopPull = true
            blockedOldestMessageId = null
        }

        if (!observation.hasOlderMessages || observation.oldestMessageId == null) {
            seenIndexAboveZero = false
            seenScrollableBackward = false
            hasPendingTopPull = false
            blockedOldestMessageId = null
            return false
        }

        if (blockedOldestMessageId != null && observation.oldestMessageId != blockedOldestMessageId) {
            blockedOldestMessageId = null
        }

        val firstVisibleIndex = observation.firstLaidOutVisibleIndex ?: return false
        if (firstVisibleIndex > 0) {
            seenIndexAboveZero = true
            seenScrollableBackward = true
            hasPendingTopPull = false
            blockedOldestMessageId = null
            return false
        }

        if (observation.canScrollBackward) {
            seenScrollableBackward = true
        }

        if (
            !observation.current ||
            observation.isLoading ||
            observation.isUserDragging ||
            observation.isScrollInProgress ||
            observation.hasPendingAnchor ||
            observation.hasPendingSendScroll
        ) {
            return false
        }

        if (blockedOldestMessageId == observation.oldestMessageId) {
            return false
        }

        val reachedTop = seenIndexAboveZero ||
            (seenScrollableBackward && !observation.canScrollBackward) ||
            (hasPendingTopPull && !observation.canScrollBackward)
        if (!reachedTop) {
            return false
        }

        seenIndexAboveZero = false
        seenScrollableBackward = false
        hasPendingTopPull = false
        blockedOldestMessageId = observation.oldestMessageId
        return true
    }
}

@Composable
internal fun ChatMenuItem(label: Int, icon: Int, danger: Boolean = false, enabled: Boolean = true, onClick: () -> Unit) {
    val tint = if (danger) Danger else Ink
    DropdownMenuItem(
        text = { Text(stringResource(label), color = tint, fontSize = 14.sp) },
        leadingIcon = { Glyph(icon, color = tint) },
        onClick = onClick,
        enabled = enabled,
    )
}
