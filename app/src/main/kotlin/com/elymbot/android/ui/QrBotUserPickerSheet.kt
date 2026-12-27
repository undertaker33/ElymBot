package com.elymbot.android.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import com.elymbot.android.R
import com.elymbot.core.contract.PlatformDirectoryEntry
import kotlinx.coroutines.launch

internal const val QrBotPickerSurfaceTag = "qr_bot_picker_surface"

internal data class QrBotPickerCandidate(
    val id: String,
    val displayName: String,
    val secondaryName: String? = null,
    val absent: Boolean = false,
)

internal fun buildQrBotPickerCandidates(
    directoryEntries: List<PlatformDirectoryEntry>,
    selectedIds: Set<String>,
): List<QrBotPickerCandidate> {
    val seen = LinkedHashSet<String>()
    val result = ArrayList<QrBotPickerCandidate>(directoryEntries.size + selectedIds.size)
    for (entry in directoryEntries) {
        if (!seen.add(entry.id)) continue
        val display = entry.title.trim().ifEmpty { entry.id }
        val secondary = entry.username?.trim()?.takeIf { it.isNotEmpty() && it != display }
        result.add(QrBotPickerCandidate(id = entry.id, displayName = display, secondaryName = secondary))
    }
    for (id in selectedIds.sorted()) {
        if (seen.add(id)) {
            result.add(QrBotPickerCandidate(id = id, displayName = id, absent = true))
        }
    }
    return result
}

internal fun filterQrBotPickerCandidates(
    candidates: List<QrBotPickerCandidate>,
    selectedIds: Set<String>,
    onlySelected: Boolean,
    query: String,
): List<QrBotPickerCandidate> {
    val needle = query.trim()
    return candidates.filter { candidate ->
        (!onlySelected || candidate.id in selectedIds) && (
            needle.isEmpty() ||
                candidate.displayName.contains(needle, ignoreCase = true) ||
                candidate.secondaryName?.contains(needle, ignoreCase = true) == true
            )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QrBotUserPickerSheet(
    title: String,
    candidates: List<QrBotPickerCandidate>,
    selectedIds: Set<String>,
    singleSelect: Boolean,
    isGroupMember: Boolean,
    enabled: Boolean,
    errorMessage: String? = null,
    onDismiss: () -> Unit,
    onSelectSingle: (String) -> Unit = {},
    onUnbindSingle: () -> Unit = {},
    onToggleMulti: (String) -> Unit = {},
) {
    val reduced = LocalReducedMotion.current
    val sheetState = rememberPickerSheetState(reduced)
    val scope = rememberCoroutineScope()
    var filterExpanded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var onlySelected by remember { mutableStateOf(false) }
    val listState = rememberLazyListState()

    val filtered = remember(candidates, selectedIds, onlySelected, query) {
        filterQrBotPickerCandidates(candidates, selectedIds, onlySelected, query)
    }

    fun dismissSmoothly() {
        if (reduced) {
            onDismiss()
        } else {
            scope.launch {
                runCatching { sheetState.hide() }
                onDismiss()
            }
        }
    }

    val headerDrag = Modifier.ignorePickerUpwardDragWhenExpanded(sheetState)
    val hint = stringResource(
        if (isGroupMember) R.string.qr_bot_picker_filter_group_hint
        else R.string.qr_bot_picker_filter_private_hint,
    )
    val countText = pluralStringResource(R.plurals.qr_bot_selected_count, selectedIds.size, selectedIds.size)

    SheetMotion(reduced) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        containerColor = PaperTop,
        contentColor = Ink,
        scrimColor = ElymColors.scrim,
        shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
        sheetState = sheetState,
        dragHandle = null,
        contentWindowInsets = { WindowInsets(0) },
    ) {
        BackHandler(enabled = filterExpanded) {
            filterExpanded = false
            query = ""
        }
        BackHandler(enabled = reduced && !filterExpanded) {
            onDismiss()
        }
        val view = LocalView.current
        val lightBars = SurfaceColor.luminance() > 0.5f
        SideEffect {
            val window = (view.parent as? DialogWindowProvider)?.window
            if (window != null) {
                val controller = WindowCompat.getInsetsController(window, window.decorView)
                controller.isAppearanceLightStatusBars = lightBars
                controller.isAppearanceLightNavigationBars = lightBars
            }
        }

        val dragging = sheetState.isAnimationRunning && sheetState.targetValue == SheetValue.Hidden
        val handleWidth by animateDpAsState(
            targetValue = if (dragging && !reduced) 48.dp else 36.dp,
            animationSpec = if (reduced) snap() else tween(320, easing = ElymBotMotion.SpringSnappyEasing),
            label = "Picker drag handle width",
        )
        val handleColor by animateColorAsState(
            targetValue = if (dragging) Accent else Muted.copy(alpha = 0.38f),
            animationSpec = if (reduced) snap() else tween(200),
            label = "Picker drag handle color",
        )

        // Entire warm sheet surface (handle + header + tabs + list + padding + insets) capped at 75%.
        Column(
            Modifier
                .fillMaxWidth()
                .testTag(QrBotPickerSurfaceTag)
                .limitPickerSheetHeight(0.75f)
                .navigationBarsPadding()
                .imePadding()
                .padding(horizontal = 14.dp)
                .padding(bottom = 20.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .then(headerDrag)
                    .padding(top = 10.dp, bottom = 2.dp),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(handleWidth, 4.dp)
                        .background(handleColor, CircleShape),
                )
            }
            // Fixed header bar: title + live selected count + search toggle + close.
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(headerDrag)
                    .padding(start = 5.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = title,
                    color = Ink,
                    fontSize = 18.sp,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = countText,
                    color = Muted,
                    fontSize = 12.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 5.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
                PickerHeaderIconButton(
                    icon = R.drawable.elym_search,
                    label = stringResource(R.string.qr_bot_picker_filter_desc),
                    active = filterExpanded,
                    onClick = {
                        filterExpanded = !filterExpanded
                        if (!filterExpanded) query = ""
                    },
                )
                PickerHeaderIconButton(
                    icon = R.drawable.elym_close,
                    label = stringResource(R.string.elym_close),
                    active = false,
                    onClick = ::dismissSmoothly,
                )
            }

            // Expandable search input mounted inside the modal; focus requested only after node attachment.
            if (filterExpanded) {
                val searchFocus = remember { FocusRequester() }
                var searchMounted by remember { mutableStateOf(false) }
                LaunchedEffect(searchMounted) {
                    if (searchMounted) {
                        searchFocus.requestFocus()
                    }
                }
                val inputShape = RoundedCornerShape(22.dp)
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 20.sp),
                    cursorBrush = SolidColor(Accent),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(searchFocus)
                        .onGloballyPositioned { coordinates ->
                            if (coordinates.isAttached && !searchMounted) {
                                searchMounted = true
                            }
                        }
                        .semanticsLabel(hint),
                    decorationBox = { inner ->
                        Box(
                            Modifier
                                .fillMaxWidth()
                                .height(44.dp)
                                .clip(inputShape)
                                .background(SurfaceColor)
                                .border(1.dp, Line, inputShape)
                                .padding(horizontal = 16.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (query.isEmpty()) {
                                Text(hint, color = Muted, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            inner()
                        }
                    },
                )
            }

            // Fixed tab row: All / Selected + Unlink when single-select owner is bound.
            Row(
                Modifier
                    .fillMaxWidth()
                    .then(headerDrag)
                    .padding(horizontal = 2.dp, vertical = 1.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                PickerTabPill(
                    label = stringResource(R.string.qr_bot_picker_all),
                    selected = !onlySelected,
                    onClick = { onlySelected = false },
                )
                PickerTabPill(
                    label = stringResource(R.string.qr_bot_picker_selected),
                    selected = onlySelected,
                    onClick = { onlySelected = true },
                )
                if (singleSelect && selectedIds.isNotEmpty()) {
                    Spacer(Modifier.weight(1f))
                    Box(
                        Modifier
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(24.dp))
                            .clickable(
                                enabled = enabled,
                                indication = ripple(bounded = true),
                                interactionSource = remember { MutableInteractionSource() },
                                role = Role.Button,
                                onClick = {
                                    onUnbindSingle()
                                    dismissSmoothly()
                                },
                            )
                            .padding(horizontal = 10.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.qr_bot_picker_unbind),
                            color = Danger.copy(alpha = if (enabled) 1f else 0.5f),
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }

            // Recoverable error feedback directly visible inside the sheet when a write fails and rolls back.
            if (!errorMessage.isNullOrBlank()) {
                Text(
                    text = errorMessage,
                    color = Danger,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            // Candidate list only scrolls; short list wraps height naturally.
            val listShape = RoundedCornerShape(20.dp)
            Box(
                Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = false)
                    .clip(listShape)
                    .background(SurfaceColor)
                    .border(1.dp, Line, listShape),
            ) {
                if (filtered.isEmpty()) {
                    val emptyText = stringResource(
                        when {
                            query.isNotBlank() -> R.string.qr_bot_picker_empty_match
                            onlySelected -> R.string.qr_bot_picker_empty_selected
                            isGroupMember -> R.string.qr_bot_picker_empty_group
                            else -> R.string.qr_bot_picker_empty_private
                        },
                    )
                    Box(
                        Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 28.dp)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(emptyText, color = Muted, fontSize = 14.sp)
                    }
                } else {
                    LazyColumn(
                        state = listState,
                        modifier = Modifier
                            .fillMaxWidth()
                            .nestedScroll(PickerFlingBoundary),
                    ) {
                        itemsIndexed(filtered, key = { _, item -> item.id }) { index, candidate ->
                            if (index > 0) {
                                HorizontalDivider(color = Line.copy(alpha = 0.58f))
                            }
                            val checked = candidate.id in selectedIds
                            val hueIndex = (candidate.id.hashCode() and Int.MAX_VALUE) % 4
                            PickerCandidateRow(
                                candidate = candidate,
                                hueIndex = hueIndex,
                                checked = checked,
                                singleSelect = singleSelect,
                                enabled = enabled,
                                onClick = {
                                    if (singleSelect) {
                                        onSelectSingle(candidate.id)
                                        dismissSmoothly()
                                    } else {
                                        onToggleMulti(candidate.id)
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }
    }
}

@Composable
private fun PickerHeaderIconButton(
    icon: Int,
    label: String,
    active: Boolean,
    onClick: () -> Unit,
) {
    Box(
        Modifier
            .size(44.dp)
            .clip(CircleShape)
            .then(if (active) Modifier.background(Soft) else Modifier)
            .clickable(
                indication = ripple(bounded = true),
                interactionSource = remember { MutableInteractionSource() },
                role = Role.Button,
                onClickLabel = label,
                onClick = onClick,
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Icon(painterResource(icon), null, Modifier.size(21.dp), tint = Accent)
    }
}

@Composable
private fun PickerTabPill(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(24.dp)
    Box(
        Modifier
            .heightIn(min = 44.dp)
            .clip(shape)
            .then(if (selected) Modifier.background(Soft) else Modifier)
            .clickable(
                indication = ripple(bounded = true),
                interactionSource = remember { MutableInteractionSource() },
                role = Role.Tab,
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            color = if (selected) Accent else Muted,
            fontSize = 14.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun PickerCandidateRow(
    candidate: QrBotPickerCandidate,
    hueIndex: Int,
    checked: Boolean,
    singleSelect: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val dark = Paper.luminance() < 0.5f
    val (avatarBg, avatarFg) = pickerAvatarColors(hueIndex, dark)
    val meta = when {
        candidate.secondaryName != null -> "${candidate.secondaryName} · ${candidate.id}"
        candidate.displayName != candidate.id -> candidate.id
        else -> null
    }
    val initial = candidate.displayName.lastOrNull()?.toString() ?: "?"
    val rowModifier = if (singleSelect) {
        Modifier.selectable(
            selected = checked,
            enabled = enabled,
            role = Role.RadioButton,
            onClick = onClick,
        )
    } else {
        Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Checkbox,
            onValueChange = { onClick() },
        )
    }

    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 61.dp)
            .then(rowModifier)
            .padding(horizontal = 13.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Box(
            Modifier
                .size(36.dp)
                .clip(CircleShape)
                .background(avatarBg),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = initial,
                color = avatarFg,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
            )
        }
        Column(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = candidate.displayName,
                color = Ink,
                fontSize = 14.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!meta.isNullOrEmpty()) {
                Text(
                    text = meta,
                    color = Muted,
                    fontSize = 11.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        val indicatorShape = if (singleSelect) CircleShape else RoundedCornerShape(7.dp)
        Box(
            Modifier
                .size(21.dp)
                .clip(indicatorShape)
                .background(if (checked) Accent else Color.Transparent)
                .border(1.7.dp, if (checked) Accent else Muted, indicatorShape),
            contentAlignment = Alignment.Center,
        ) {
            if (checked) {
                Icon(
                    painter = painterResource(R.drawable.elym_check),
                    contentDescription = null,
                    modifier = Modifier.size(14.dp),
                    tint = SurfaceColor,
                )
            }
        }
    }
}

@Composable
private fun pickerAvatarColors(hueIndex: Int, dark: Boolean): Pair<Color, Color> = when (hueIndex) {
    1 -> if (dark) Color(0xFF324939) to Color(0xFFD0E7C7) else Color(0xFFE1EADA) to Color(0xFF49604B)
    2 -> if (dark) Color(0xFF523E2C) to Color(0xFFEDC29A) else Color(0xFFF6E5C6) to Color(0xFF855235)
    3 -> if (dark) Color(0xFF33444D) to Color(0xFFC0D6E0) else Color(0xFFE1E7EB) to Color(0xFF4B5B68)
    else -> Soft to Accent
}

private object PickerFlingBoundary : NestedScrollConnection {
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity =
        Velocity(0f, available.y.coerceAtMost(0f))
}

@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.ignorePickerUpwardDragWhenExpanded(sheetState: SheetState): Modifier = pointerInput(sheetState) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false)
        if (sheetState.currentValue == SheetValue.Expanded && !sheetState.isAnimationRunning) {
            val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, overSlop ->
                if (overSlop < 0f) change.consume()
            }
            if (drag != null) verticalDrag(drag.id) { it.consume() }
        }
    }
}

private fun Modifier.limitPickerSheetHeight(fraction: Float): Modifier = layout { measurable, constraints ->
    val maxHeight = if (constraints.hasBoundedHeight) {
        (constraints.maxHeight * fraction).toInt().coerceAtLeast(constraints.minHeight)
    } else {
        constraints.maxHeight
    }
    val content = measurable.measure(constraints.copy(maxHeight = maxHeight))
    layout(content.width, content.height) { content.placeRelative(0, 0) }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberPickerSheetState(reduced: Boolean): SheetState {
    val startsExpanded = remember { reduced }
    val density = LocalDensity.current
    val positionalThreshold = { with(density) { 86.dp.toPx() } }
    val velocityThreshold = { with(density) { 680.dp.toPx() } }
    return rememberSaveable(
        density,
        saver = SheetState.Saver(
            skipPartiallyExpanded = true,
            positionalThreshold = positionalThreshold,
            velocityThreshold = velocityThreshold,
            confirmValueChange = { true },
            skipHiddenState = false,
        ),
    ) {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = positionalThreshold,
            velocityThreshold = velocityThreshold,
            initialValue = if (startsExpanded) SheetValue.Expanded else SheetValue.Hidden,
            confirmValueChange = { true },
        )
    }
}
