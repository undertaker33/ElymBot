package com.elymbot.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R

internal const val MaxComposerDraftLength = 1800
internal val FloatingComposerHorizontalMargin = 12.dp
internal val FloatingComposerInnerPadding = 5.dp
internal val FloatingComposerSingleLineHeight = 48.dp + FloatingComposerInnerPadding * 2

private enum class ChatLayer { Composer, Timeline }

@Composable
internal fun FloatingComposerLayout(
    modifier: Modifier,
    timeline: @Composable (bottomPadding: Dp) -> Unit,
    composer: @Composable () -> Unit,
) {
    SubcomposeLayout(modifier) { constraints ->
        val footer = subcompose(ChatLayer.Composer, composer).single().measure(constraints.copy(minHeight = 0))
        val list = subcompose(ChatLayer.Timeline) { timeline(footer.height.toDp()) }.single().measure(constraints)
        layout(list.width, list.height) {
            list.placeRelative(0, 0)
            footer.placeRelative(0, list.height - footer.height)
        }
    }
}

@Composable
internal fun ChatComposer(
    draft: TextFieldValue,
    onDraftChange: (TextFieldValue) -> Unit,
    commandNames: Map<ChatCommand, String>,
    main: Boolean,
    enabled: Boolean,
    draftSegments: List<ChatDraftSegment>,
    onRemoveSegment: (Long) -> Unit,
    onPullBackTextSegment: (Long) -> Unit,
    onPickImages: () -> Unit,
    onPickAudio: () -> Unit,
    onPickVideo: () -> Unit,
    onPickFiles: () -> Unit,
    onSend: () -> Unit,
    attachmentsEnabled: Boolean = true,
    canMutateAttachments: Boolean = attachmentsEnabled,
    sendAction: @Composable () -> Unit,
) {
    var expanded by remember(enabled, attachmentsEnabled) { mutableStateOf(false) }
    var composerHasFocus by remember { mutableStateOf(false) }
    var dismissed by remember { mutableStateOf(false) }
    val focusRequester = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val density = LocalDensity.current
    val popupOffsetY = remember(density) { with(density) { (-54).dp.roundToPx() } }
    val hint = stringResource(R.string.elym_type_message)
    val availableCommands = commandNames.filterKeys { main || it != ChatCommand.Persona }
    val match = SlashCommandTrigger.match(draft)
    val candidates = if (enabled && composerHasFocus && !dismissed && !expanded && match != null) {
        availableCommands.filterValues { it.startsWith(match.query, ignoreCase = true) }
    } else {
        emptyMap()
    }
    val commandDraft = SlashCommandTrigger.prompt(draft.text, availableCommands.values)
    BackHandler(candidates.isNotEmpty()) { dismissed = true }
    val visibleSegments = if (attachmentsEnabled) draftSegments else emptyList()
    Column(
        Modifier.fillMaxWidth().onFocusChanged { composerHasFocus = it.hasFocus }.focusGroup(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (visibleSegments.isNotEmpty() || candidates.isNotEmpty()) {
            Column(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (visibleSegments.isNotEmpty()) {
                    ChatDraftPreviewStrip(
                        segments = visibleSegments,
                        enabled = enabled && canMutateAttachments,
                        onRemoveSegment = onRemoveSegment,
                        onPullBackTextSegment = onPullBackTextSegment,
                    )
                }
                if (match != null && candidates.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(20.dp),
                        color = SurfaceColor,
                        border = BorderStroke(1.dp, Line),
                        shadowElevation = 5.dp,
                    ) {
                        Column(Modifier.fillMaxWidth().heightIn(max = 200.dp).verticalScroll(rememberScrollState())) {
                            candidates.forEach { (command, name) ->
                                val literal = "/$name"
                                val takesArgument = command == ChatCommand.Persona || command == ChatCommand.Checkpoint
                                val selectedDraft = match.replace(draft.text, literal, takesArgument)
                                DropdownMenuItem(
                                    text = { Text(literal, fontSize = 14.sp, color = Ink) },
                                    enabled = selectedDraft.text.length <= MaxComposerDraftLength,
                                    onClick = {
                                        dismissed = true
                                        onDraftChange(selectedDraft)
                                        focusRequester.requestFocus()
                                    },
                                )
                            }
                        }
                    }
                }
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(28.dp),
            color = SurfaceColor,
            border = BorderStroke(1.dp, Line),
            shadowElevation = 4.dp,
        ) {
            Row(
                Modifier.fillMaxWidth().padding(FloatingComposerInnerPadding),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Box {
                    RoundAction(
                        R.drawable.elym_plus, stringResource(R.string.elym_composer_add), { expanded = !expanded }, enabled = enabled,
                    )
                    FlClashAnchoredMenu(
                        expanded = expanded,
                        onDismissRequest = { expanded = false },
                        alignment = Alignment.BottomStart,
                        offset = IntOffset(0, popupOffsetY),
                        upward = true,
                    ) {
                        var menuIndex = 0
                        if (attachmentsEnabled) {
                            FlClashMenuItem(
                                label = stringResource(R.string.elym_add_image),
                                icon = R.drawable.elym_photo,
                                index = menuIndex++,
                                enabled = enabled && canMutateAttachments,
                                upward = true,
                            ) {
                                expanded = false
                                dismissed = true
                                onPickImages()
                            }
                            ChatInputMenuItem(
                                label = stringResource(R.string.chat_input_add_audio),
                                icon = { tint -> ChatInputMediaGlyph(ChatMediaKind.AUDIO, tint, size = 18.dp) },
                                index = menuIndex++,
                                enabled = enabled && canMutateAttachments,
                                upward = true,
                            ) {
                                expanded = false
                                dismissed = true
                                onPickAudio()
                            }
                            ChatInputMenuItem(
                                label = stringResource(R.string.chat_input_add_video),
                                icon = { tint -> ChatInputMediaGlyph(ChatMediaKind.VIDEO, tint, size = 18.dp) },
                                index = menuIndex++,
                                enabled = enabled && canMutateAttachments,
                                upward = true,
                            ) {
                                expanded = false
                                dismissed = true
                                onPickVideo()
                            }
                            ChatInputMenuItem(
                                label = stringResource(R.string.chat_input_add_file),
                                icon = { tint -> ChatInputMediaGlyph(ChatMediaKind.FILE, tint, size = 18.dp) },
                                index = menuIndex++,
                                enabled = enabled && canMutateAttachments,
                                upward = true,
                            ) {
                                expanded = false
                                dismissed = true
                                onPickFiles()
                            }
                        }
                        FlClashMenuItem(
                            label = stringResource(R.string.elym_composer_commands),
                            icon = R.drawable.elym_chat,
                            index = menuIndex,
                            enabled = commandDraft.text.length <= MaxComposerDraftLength,
                            upward = true,
                        ) {
                            expanded = false
                            dismissed = false
                            onDraftChange(commandDraft)
                            focusRequester.requestFocus()
                            keyboard?.show()
                        }
                    }
                }
                BasicTextField(
                    value = draft,
                    onValueChange = { value ->
                        if (value.text != draft.text || value.selection != draft.selection) dismissed = false
                        if (value.text.length <= MaxComposerDraftLength) {
                            onDraftChange(value)
                        } else {
                            onDraftChange(TextFieldValue(value.text.take(MaxComposerDraftLength), value.selection))
                        }
                    },
                    maxLines = 5,
                    textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 21.sp),
                    cursorBrush = SolidColor(Accent),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                    keyboardActions = KeyboardActions(onSend = {
                        dismissed = true
                        onSend()
                    }),
                    modifier = Modifier.weight(1f).focusRequester(focusRequester).semanticsLabel(hint),
                    decorationBox = { field ->
                        Box(Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 4.dp)) {
                            if (draft.text.isEmpty()) Text(hint, color = Muted, fontSize = 16.sp)
                            field()
                        }
                    },
                )
                sendAction()
            }
        }
    }
}

internal enum class ChatTurnMode {
    Idle,
    Running,
    Paused,
    WaitingAnswer,
    Compacting,
}

internal enum class ChatComposerActionKind {
    SendMessage,
    SendAskUserAnswer,
    SendStatusCommand,
    StopTurn,
    StopDelivery,
    PauseTurn,
    ResumeTurn,
    SteerTurn,
    ResumeAndSteerTurn,
    CancelCompaction,
}

internal data class ChatComposerAction(
    val kind: ChatComposerActionKind,
    val enabled: Boolean,
    val primary: Boolean,
    val soft: Boolean = false,
)

internal data class ChatComposerControlState(
    val mode: ChatTurnMode,
    val attachmentsEnabled: Boolean,
    val leftAction: ChatComposerAction?,
    val rightAction: ChatComposerAction?,
    val imeSubmitAction: ChatComposerActionKind?,
) {
    val activeTurn: Boolean
        get() = mode == ChatTurnMode.Running || mode == ChatTurnMode.Paused || mode == ChatTurnMode.WaitingAnswer

    val blocksSessionMutation: Boolean
        get() = activeTurn || mode == ChatTurnMode.Compacting
}

internal fun isExactStatusSlashCommand(
    trimmedText: String,
    commandNames: Map<ChatCommand, String>,
): Boolean {
    val statusName = commandNames[ChatCommand.Status]?.takeIf { it.isNotBlank() } ?: return false
    return trimmedText == "/$statusName"
}

internal fun resolveChatComposerControlState(
    conversation: Conversation,
    isWritableConversation: Boolean,
    writable: Boolean,
    hasActiveDelivery: Boolean,
    draftText: String,
    hasDraftSegments: Boolean,
    commandNames: Map<ChatCommand, String>,
    submitting: Boolean,
    controlling: Boolean,
    stopping: Boolean,
): ChatComposerControlState {
    val trimmedText = draftText.trim()
    val hasText = trimmedText.isNotEmpty()
    val statusCommand = hasText && isExactStatusSlashCommand(trimmedText, commandNames)
    val canMutateControl = writable && !submitting && !controlling && !stopping
    val canStop = writable && !stopping

    if (!isWritableConversation) {
        return ChatComposerControlState(
            mode = ChatTurnMode.Idle,
            attachmentsEnabled = true,
            leftAction = null,
            rightAction = ChatComposerAction(
                kind = ChatComposerActionKind.SendMessage,
                enabled = false,
                primary = true,
            ),
            imeSubmitAction = null,
        )
    }

    if (conversation.compacting) {
        return ChatComposerControlState(
            mode = ChatTurnMode.Compacting,
            attachmentsEnabled = false,
            leftAction = null,
            rightAction = ChatComposerAction(
                kind = ChatComposerActionKind.CancelCompaction,
                enabled = canStop && conversation.canStopCompaction,
                primary = false,
                soft = true,
            ),
            imeSubmitAction = null,
        )
    }

    if (conversation.canAnswerAskUser) {
        val canSendAnswer = canMutateControl && hasText
        return ChatComposerControlState(
            mode = ChatTurnMode.WaitingAnswer,
            attachmentsEnabled = false,
            leftAction = ChatComposerAction(
                kind = ChatComposerActionKind.StopTurn,
                enabled = canStop,
                primary = false,
                soft = true,
            ),
            rightAction = ChatComposerAction(
                kind = ChatComposerActionKind.SendAskUserAnswer,
                enabled = canSendAnswer,
                primary = true,
            ),
            imeSubmitAction = if (canSendAnswer) ChatComposerActionKind.SendAskUserAnswer else null,
        )
    }

    if (conversation.canResumeTurn) {
        val rightKind = when {
            statusCommand -> ChatComposerActionKind.SendStatusCommand
            hasText && conversation.canSteerTurn -> ChatComposerActionKind.ResumeAndSteerTurn
            else -> ChatComposerActionKind.ResumeTurn
        }
        val imeAction = when (rightKind) {
            ChatComposerActionKind.SendStatusCommand,
            ChatComposerActionKind.ResumeAndSteerTurn,
            -> if (canMutateControl) rightKind else null
            else -> null
        }
        return ChatComposerControlState(
            mode = ChatTurnMode.Paused,
            attachmentsEnabled = false,
            leftAction = ChatComposerAction(
                kind = ChatComposerActionKind.StopTurn,
                enabled = canStop,
                primary = false,
                soft = true,
            ),
            rightAction = ChatComposerAction(
                kind = rightKind,
                enabled = canMutateControl,
                primary = true,
            ),
            imeSubmitAction = imeAction,
        )
    }

    if (conversation.generating || conversation.canPauseTurn || conversation.canSteerTurn) {
        val rightKind = when {
            statusCommand -> ChatComposerActionKind.SendStatusCommand
            hasText && conversation.canSteerTurn -> ChatComposerActionKind.SteerTurn
            conversation.canPauseTurn -> ChatComposerActionKind.PauseTurn
            else -> null
        }
        val imeAction = when (rightKind) {
            ChatComposerActionKind.SendStatusCommand,
            ChatComposerActionKind.SteerTurn,
            -> if (canMutateControl) rightKind else null
            else -> null
        }
        return ChatComposerControlState(
            mode = ChatTurnMode.Running,
            attachmentsEnabled = false,
            leftAction = ChatComposerAction(
                kind = ChatComposerActionKind.StopTurn,
                enabled = canStop,
                primary = rightKind == null,
                soft = rightKind != null,
            ),
            rightAction = rightKind?.let { kind ->
                ChatComposerAction(
                    kind = kind,
                    enabled = canMutateControl,
                    primary = true,
                )
            },
            imeSubmitAction = imeAction,
        )
    }

    val canSendIdle = canMutateControl && (hasText || hasDraftSegments)
    return ChatComposerControlState(
        mode = ChatTurnMode.Idle,
        attachmentsEnabled = true,
        leftAction = if (hasActiveDelivery) {
            ChatComposerAction(
                kind = ChatComposerActionKind.StopDelivery,
                enabled = canStop,
                primary = false,
                soft = true,
            )
        } else {
            null
        },
        rightAction = ChatComposerAction(
            kind = ChatComposerActionKind.SendMessage,
            enabled = canSendIdle,
            primary = true,
        ),
        imeSubmitAction = if (canSendIdle) ChatComposerActionKind.SendMessage else null,
    )
}

@Composable
internal fun ComposerTurnActionButton(
    action: ChatComposerAction,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(
        when (action.kind) {
            ChatComposerActionKind.SendMessage,
            ChatComposerActionKind.SendAskUserAnswer,
            ChatComposerActionKind.SendStatusCommand,
            -> R.string.elym_send
            ChatComposerActionKind.StopTurn -> R.string.elym_stop
            ChatComposerActionKind.StopDelivery -> R.string.elym_stop_delivery
            ChatComposerActionKind.PauseTurn -> R.string.elym_pause_turn
            ChatComposerActionKind.ResumeTurn -> R.string.elym_resume_turn
            ChatComposerActionKind.SteerTurn -> R.string.elym_steer_send
            ChatComposerActionKind.ResumeAndSteerTurn -> R.string.elym_steer_resume_send
            ChatComposerActionKind.CancelCompaction -> R.string.elym_cancel_compaction
        },
    )
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && action.enabled && !reduced) 0.88f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "ComposerAction press",
    )
    val tint = when {
        !action.enabled -> if (action.primary) AccentInk.copy(alpha = 0.5f) else Muted.copy(alpha = 0.5f)
        action.primary -> AccentInk
        action.soft -> Accent
        else -> Ink
    }
    Box(
        modifier
            .graphicsLayer { val s = scale.value; scaleX = s; scaleY = s }
            .size(48.dp)
            .clip(CircleShape)
            .then(
                when {
                    action.primary -> Modifier.background(Accent)
                    action.soft -> Modifier.background(Soft)
                    else -> Modifier
                },
            )
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = action.enabled,
                onClickLabel = label,
                onClick = onClick,
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        when (action.kind) {
            ChatComposerActionKind.PauseTurn -> PauseGlyph(color = tint)
            ChatComposerActionKind.ResumeTurn -> Glyph(R.drawable.elym_play, color = tint)
            ChatComposerActionKind.StopTurn,
            ChatComposerActionKind.StopDelivery,
            -> Glyph(R.drawable.elym_stop, color = tint)
            ChatComposerActionKind.CancelCompaction -> Glyph(R.drawable.elym_close, color = tint)
            ChatComposerActionKind.SendMessage,
            ChatComposerActionKind.SendAskUserAnswer,
            ChatComposerActionKind.SendStatusCommand,
            ChatComposerActionKind.SteerTurn,
            ChatComposerActionKind.ResumeAndSteerTurn,
            -> Glyph(R.drawable.elym_arrow_up, color = tint)
        }
    }
}

@Composable
private fun PauseGlyph(color: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.size(22.dp)) {
        val scaleX = size.width / 24f
        val scaleY = size.height / 24f
        val cornerRadius = CornerRadius(1.2f * scaleX, 1.2f * scaleY)
        val barSize = Size(3.5f * scaleX, 12f * scaleY)
        drawRoundRect(
            color = color,
            topLeft = Offset(7f * scaleX, 6f * scaleY),
            size = barSize,
            cornerRadius = cornerRadius,
        )
        drawRoundRect(
            color = color,
            topLeft = Offset(13.5f * scaleX, 6f * scaleY),
            size = barSize,
            cornerRadius = cornerRadius,
        )
    }
}
