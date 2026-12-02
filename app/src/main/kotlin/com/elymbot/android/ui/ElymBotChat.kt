package com.elymbot.android.ui

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.R
import com.elymbot.core.contract.ScheduledTaskActionResult
import com.elymbot.core.contract.ScheduledTaskRejection
import com.elymbot.core.contract.ScheduledTaskUiStateResult
import kotlinx.coroutines.flow.flowOf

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
    val writable = current && observedConversation?.readOnly == false
    val showComposerChrome = main || observedConversation?.readOnly == false
    val sessionList by remember(persona.id, main) {
        if (main) kotlinx.coroutines.flow.flowOf(emptyList()) else service.sessions(persona.id)
    }.collectAsStateWithLifecycle(emptyList())
    val displayTitle = sessionList.firstOrNull { it.id == id }?.title ?: title
    val commandNames by service.commandNames.collectAsStateWithLifecycle(emptyMap())
    var menu by remember { mutableStateOf(false) }
    var chooseSessions by remember { mutableStateOf(false) }
    var rename by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    var showCheckpoints by remember { mutableStateOf(false) }
    var draft by rememberSaveable(stateSaver = TextFieldValue.Saver) { mutableStateOf(TextFieldValue()) }
    var image by rememberSaveable { mutableStateOf<String?>(null) }
    var submitting by remember { mutableStateOf(false) }
    var stopping by remember(id) { mutableStateOf(false) }
    var showMissingMainModel by remember { mutableStateOf(false) }
    var scheduledTaskDetailId by remember(id, current) { mutableStateOf<String?>(null) }
    var confirmationId by rememberSaveable(id) { mutableStateOf<String?>(null) }
    var confirmingTask by remember(id) { mutableStateOf(false) }
    var taskIssue by remember(id) { mutableStateOf<ScheduledTaskRejection?>(null) }
    LaunchedEffect(current) {
        if (!current) menu = false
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
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) image = uri.toString()
    }
    val last = conversation.messages.lastOrNull()
    var follow by remember(id) { mutableStateOf(true) }
    var pendingSendScroll by remember(id) { mutableStateOf<SentDraft?>(null) }
    val pending = conversation.pendingDeliveries
    val unreleasedReceipts = pending.filterNot { it.status.inFlight }
    val receipts = conversation.detachedDeliveryReceipts
    val hasActiveDelivery = pending.any { it.status.inFlight } || conversation.messages.any { message ->
        message.deliveryTargets.any { it.status.inFlight }
    }
    val waitingForChatMessage = pending.any { it.releasesChatMessage && it.status.inFlight }
    val showTyping = (conversation.generating && pendingTask == null) || waitingForChatMessage
    val showEmpty = loaded && conversation.messages.isEmpty() && unreleasedReceipts.isEmpty() && receipts.isEmpty() && pendingTask == null &&
        !conversation.generating && !hasActiveDelivery && conversation.issue == null
    val itemCount = conversation.messages.size + unreleasedReceipts.size + receipts.size +
        listOf(showEmpty, pendingTask != null, conversation.issue != null).count { it }
    val replyFade = if (reduced) snap<Float>() else tween<Float>(ElymBotMotion.BubbleInMillis, easing = ElymBotMotion.SmoothDecelEasing)
    val revealedSend = pendingSendScroll?.takeIf { it.hasNewEcho(conversation.messages) }
    val seenMessageIds = remember(id) { mutableStateOf<Set<String>?>(null) }
    val popInIds = remember(id) { mutableStateListOf<String>() }
    LaunchedEffect(observedConversation?.messages) {
        val currentMessages = observedConversation?.messages ?: return@LaunchedEffect
        val ids = currentMessages.mapTo(mutableSetOf()) { it.id }
        val known = seenMessageIds.value
        if (known == null) {
            seenMessageIds.value = ids
        } else {
            val newlyAdded = ids - known
            if (newlyAdded.isNotEmpty()) {
                popInIds.addAll(newlyAdded)
                seenMessageIds.value = known + newlyAdded
            }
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
        if (!writable || stopping) return
        stopping = true
        model.perform {
            try {
                service.stop(id)
            } finally {
                stopping = false
            }
        }
    }
    fun retryDelivery(messageId: String, deliveryId: String) {
        if (writable) model.perform { service.retryDelivery(messageId, deliveryId) }
    }
    fun submit(text: String, attachment: Uri?) {
        if (!writable || submitting || stopping) return
        val sentDraft = SentDraft(text, attachment != null).watchNewEcho(conversation.messages, pendingSendScroll)
        submitting = true
        model.perform {
            try {
                service.send(id, text, attachment)
                pendingSendScroll = sentDraft
                if (text == draft.text.trim() && attachment?.toString() == image) {
                    draft = TextFieldValue()
                    image = null
                }
            } catch (failure: UiServiceException) {
                if (failure.issue != UiIssue.MainModelMissing) throw failure
                showMissingMainModel = true
            } finally {
                submitting = false
            }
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
                        if (main) {
                            FlClashMenuItem(stringResource(R.string.elym_sessions), R.drawable.elym_chat, itemIndex++) {
                                menu = false
                                onSessions(persona.id)
                            }
                            if (onOpenTasks != null) {
                                FlClashMenuItem(stringResource(R.string.elym_scheduled_tasks), R.drawable.elym_clock, itemIndex++) {
                                    menu = false
                                    onOpenTasks()
                                }
                            }
                            if (conversation.generating) {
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
                            enabled = !conversation.generating && !submitting,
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
        FloatingComposerLayout(Modifier.weight(1f).fillMaxWidth().then(LocalPageBodyMotion.current), timeline = { bottomPadding ->
            if (!loaded) {
                Box(Modifier.fillMaxSize())
            } else {
                val list = rememberLazyListState(
                    initialFirstVisibleItemIndex = itemCount.coerceAtLeast(0),
                )
                LaunchedEffect(list) {
                    snapshotFlow { list.isScrollInProgress to !list.canScrollForward }.collect { (scrolling, atEnd) ->
                        if (scrolling) follow = atEnd
                    }
                }
                LaunchedEffect(current, last?.id, last?.text, itemCount, revealedSend, bottomPadding) {
                    if (!current) return@LaunchedEffect
                    if (revealedSend != null && pendingSendScroll == revealedSend) {
                        pendingSendScroll = null
                        follow = true
                        list.requestScrollToItem(itemCount)
                    } else if (follow && itemCount > 0) {
                        list.requestScrollToItem(itemCount)
                    }
                }
                LazyColumn(
                    Modifier.fillMaxSize(), state = list,
                    contentPadding = PaddingValues(start = 17.dp, end = 17.dp, top = 19.dp, bottom = bottomPadding),
                    verticalArrangement = Arrangement.spacedBy(15.dp),
                ) {
                    if (showEmpty) item {
                        EmptyMessage(stringResource(R.string.elym_no_messages), R.drawable.elym_chat)
                    }
                    items(conversation.messages, key = { it.id }) { message ->
                        val taskId = message.scheduledTaskId
                        if (taskId != null) {
                            ScheduledTaskChatEntry(message.text, enabled = current) { scheduledTaskDetailId = taskId }
                        } else if (message.localReceipt) LocalChatReceipt(message.text)
                        else MessageBubble(
                            message, persona.name,
                            modifier = if (!reduced && message.assistant && message.deliveryTargets.isNotEmpty()) {
                                Modifier.animateItem(fadeInSpec = replyFade, placementSpec = null, fadeOutSpec = null)
                            } else Modifier,
                            onRetryDelivery = if (writable) ({ deliveryId -> retryDelivery(message.id, deliveryId) }) else null,
                            readOnlyExternal = conversation.readOnly,
                            popIn = message.id in popInIds,
                        )
                    }
                    items(receipts, key = { "detached:${it.id}" }) { receipt ->
                        val status = if (receipt.status == ChatDeliveryStatus.Sending) ChatDeliveryStatus.Unknown else receipt.status
                        ReplyDeliveryStatusLine(receipt.channelId, receipt.conversationId, status)
                    }
                    items(unreleasedReceipts, key = { "unreleased:${it.id}" }) { delivery ->
                        ReplyDeliveryStatusLine(
                            delivery.channelId, delivery.conversationId, delivery.status,
                            onRetry = if (writable && delivery.status == ChatDeliveryStatus.Failed) {
                                { retryDelivery(delivery.messageId, delivery.id) }
                            } else null,
                        )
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
                                if (writable && conversation.canRetry) Action(stringResource(R.string.elym_retry), { model.perform { service.retry(id) } })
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
                            color = ElymColors.glassSurface,
                            border = BorderStroke(1.dp, ElymColors.glassBorder),
                            shadowElevation = 6.dp,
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
                    val running = conversation.generating
                    val canSend = writable && !running && !submitting && !stopping &&
                        (draft.text.isNotBlank() || image != null)
                    val sendScale by animateFloatAsState(
                        targetValue = if (canSend) 1f else 0.92f,
                        animationSpec = if (reduced) snap() else ElymBotMotion.bouncySpring(),
                        label = "Send scale",
                    )
                    val sendDraft = { if (canSend) submit(draft.text.trim(), image?.let(Uri::parse)) }
                    ChatComposer(
                        draft = draft,
                        onDraftChange = { draft = it },
                        commandNames = commandNames,
                        main = main,
                        enabled = writable,
                        image = image,
                        onRemoveImage = { image = null },
                        onPickImage = { picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                        onSend = sendDraft,
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(4.dp), verticalAlignment = Alignment.CenterVertically) {
                            if (running || hasActiveDelivery) {
                                RoundAction(
                                    R.drawable.elym_stop,
                                    stringResource(if (running) R.string.elym_stop else R.string.elym_stop_delivery),
                                    ::stopReply,
                                    primary = running,
                                    enabled = current && !stopping,
                                )
                            }
                            if (!running) {
                                RoundAction(
                                    R.drawable.elym_arrow_up,
                                    stringResource(R.string.elym_send),
                                    sendDraft,
                                    primary = true,
                                    enabled = canSend,
                                    modifier = Modifier.graphicsLayer { scaleX = sendScale; scaleY = sendScale },
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (writable && showMissingMainModel) AlertDialog(
        onDismissRequest = { showMissingMainModel = false },
        text = { Text(stringResource(R.string.elym_main_missing)) },
        confirmButton = {
            TextButton(onClick = { showMissingMainModel = false }) { Text(stringResource(R.string.elym_close)) }
        },
    )

    scheduledTaskDetailId?.takeIf { current }?.let { taskId ->
        key(id, taskId) {
            ScheduledTaskChatDetail(service, id, taskId) { scheduledTaskDetailId = null }
        }
    }

    pendingTask?.takeIf { current && it.confirmationId == confirmationId }?.let { pending ->
        ScheduledTaskConfirmation(pending, confirmingTask) { approved ->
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
        AlertDialog(
            onDismissRequest = { taskIssue = null },
            text = { Text(stringResource(rejection.label)) },
            confirmButton = { TextButton(onClick = { taskIssue = null }) { Text(stringResource(R.string.elym_close)) } },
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
        CheckpointsSheet(model, id, conversation.generating, { showCheckpoints = false })
    }
    if (writable && delete) ConfirmSessionDelete(
        conversation.generating, stringResource(R.string.elym_confirm_session, displayTitle), { delete = false },
    ) { model.perform { service.deleteSessions(persona.id, setOf(id)); delete = false; back() } }
}

internal fun externalChannelLabelRes(channelId: String?, kind: ExternalConversationKind?): Int = when {
    channelId.equals("qq", ignoreCase = true) && kind == ExternalConversationKind.GROUP -> R.string.elym_channel_qq_group
    channelId.equals("qq", ignoreCase = true) && kind == ExternalConversationKind.PRIVATE -> R.string.elym_channel_qq_private
    else -> R.string.elym_external_conversation
}

private val ChatDeliveryStatus.inFlight: Boolean
    get() = this == ChatDeliveryStatus.Pending || this == ChatDeliveryStatus.Sending

private data class SentDraft(
    val text: String,
    val hasAttachment: Boolean,
    val knownEchoIds: Set<String> = emptySet(),
    val expectedEchoes: Int = 1,
) {
    fun watchNewEcho(messages: List<ChatMessage>, pending: SentDraft?): SentDraft {
        val known = messages.asSequence().filter(::matches).map(ChatMessage::id).toSet()
        val unseen = if (pending != null && text == pending.text && hasAttachment == pending.hasAttachment) {
            (pending.expectedEchoes - known.count { it !in pending.knownEchoIds }).coerceAtLeast(0)
        } else {
            0
        }
        return copy(knownEchoIds = known, expectedEchoes = unseen + 1)
    }

    fun hasNewEcho(messages: List<ChatMessage>): Boolean =
        messages.count { matches(it) && it.id !in knownEchoIds } >= expectedEchoes

    private fun matches(message: ChatMessage): Boolean =
        !message.assistant && message.text == text && (message.image != null) == hasAttachment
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
