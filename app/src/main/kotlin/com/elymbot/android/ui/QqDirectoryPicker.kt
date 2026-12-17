package com.elymbot.android.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import kotlinx.coroutines.CancellationException
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.elymbot.android.R
import com.elymbot.core.contract.QqDirectoryEntry
import com.elymbot.core.contract.QqDirectoryFailure
import com.elymbot.core.contract.QqDirectoryResult
import com.elymbot.core.contract.QqGroupMember

internal val QqDirectoryFailure.label: Int
    get() = when (this) {
        QqDirectoryFailure.NOT_CONNECTED -> R.string.elym_qq_dir_not_connected
        QqDirectoryFailure.UNSUPPORTED -> R.string.elym_qq_dir_unsupported
        QqDirectoryFailure.QUERY_FAILED -> R.string.elym_qq_dir_query_failed
    }

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QqDirectoryIdPickerSheet(
    title: String,
    initialSelected: Set<String>,
    manualPlaceholder: Int,
    loadCandidates: suspend () -> QqDirectoryResult,
    onDismiss: () -> Unit,
    onConfirm: (Set<String>) -> Unit,
) {
    var selected by remember(initialSelected) { mutableStateOf(initialSelected) }
    var inputText by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<QqDirectoryResult?>(null) }

    LaunchedEffect(refreshKey) {
        loading = true
        result = try {
            loadCandidates()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            QqDirectoryResult.Failed(QqDirectoryFailure.QUERY_FAILED)
        } finally {
            loading = false
        }
    }

    val entries = (result as? QqDirectoryResult.Available)?.entries.orEmpty()
    val entryById = remember(entries) { entries.associateBy { it.id } }
    val manualOnlySelected = remember(selected, entryById) { selected.filter { it !in entryById }.sorted() }
    val filteredEntries = remember(entries, inputText) {
        val needle = inputText.trim()
        if (needle.isEmpty()) entries
        else entries.filter {
            it.id.contains(needle, ignoreCase = true) ||
                it.name.orEmpty().contains(needle, ignoreCase = true)
        }
    }
    val manualCandidateId = inputText.trim().takeIf { it.length in 1..32 && it.all(Char::isDigit) }

    Sheet(
        opaque = true,
        title = title,
        onDismiss = onDismiss,
        maxContentHeightFraction = 0.88f,
        deliberateSwipe = true,
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DirectoryInput(
                value = inputText,
                onChange = { inputText = it },
                hint = stringResource(manualPlaceholder),
                modifier = Modifier.weight(1f),
            )
            Action(
                label = stringResource(R.string.elym_qq_dir_add),
                onClick = {
                    val id = manualCandidateId ?: return@Action
                    selected = selected + id
                    inputText = ""
                },
                enabled = manualCandidateId != null,
            )
            RoundAction(
                icon = R.drawable.elym_refresh,
                label = stringResource(R.string.elym_qq_dir_refresh),
                onClick = { refreshKey += 1 },
                enabled = !loading,
            )
        }

        if (manualOnlySelected.isNotEmpty()) {
            Group {
                manualOnlySelected.forEachIndexed { index, id ->
                    if (index > 0) HorizontalDivider(color = Line)
                    DirectoryCandidateRow(stringResource(R.string.qr_manual), id, true) { selected = selected - id }
                }
            }
        }

        when {
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            result is QqDirectoryResult.Failed -> {
                val failure = (result as QqDirectoryResult.Failed).reason
                DirectoryStatusBanner(stringResource(failure.label))
            }
            entries.isEmpty() -> DirectoryStatusBanner(stringResource(R.string.elym_qq_dir_empty))
            filteredEntries.isEmpty() -> DirectoryStatusBanner(stringResource(R.string.elym_no_search_results))
            else -> Group {
                filteredEntries.forEachIndexed { index, entry ->
                    if (index > 0) HorizontalDivider(color = Line)
                    val checked = entry.id in selected
                    val displayName = entry.name?.takeIf { it.isNotBlank() } ?: entry.id
                    val subtitle = entry.id.takeIf { displayName != entry.id }
                    DirectoryCandidateRow(
                        primary = displayName,
                        secondary = subtitle,
                        checked = checked,
                        onToggle = {
                            selected = if (checked) selected - entry.id else selected + entry.id
                        },
                    )
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(stringResource(R.string.qr_save), { onConfirm(selected) }, primary = true)
            Action(stringResource(R.string.elym_cancel), onDismiss)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun QqDirectoryGroupMemberPickerSheet(
    title: String,
    initialSelected: Set<QqGroupMember>,
    loadGroups: suspend () -> QqDirectoryResult,
    loadGroupMembers: suspend (String) -> QqDirectoryResult,
    onDismiss: () -> Unit,
    onConfirm: (Set<QqGroupMember>) -> Unit,
) {
    var selected by remember(initialSelected) { mutableStateOf(initialSelected) }
    var activeGroup by remember { mutableStateOf<QqDirectoryEntry?>(null) }
    var inputText by remember { mutableStateOf("") }
    var refreshKey by remember { mutableIntStateOf(0) }
    var loading by remember { mutableStateOf(true) }
    var result by remember { mutableStateOf<QqDirectoryResult?>(null) }

    LaunchedEffect(activeGroup?.id, refreshKey) {
        loading = true
        val currentGroup = activeGroup
        result = try {
            if (currentGroup == null) loadGroups() else loadGroupMembers(currentGroup.id)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            QqDirectoryResult.Failed(QqDirectoryFailure.QUERY_FAILED)
        } finally {
            loading = false
        }
    }

    val entries = (result as? QqDirectoryResult.Available)?.entries.orEmpty()
    val filteredEntries = remember(entries, inputText) {
        val needle = inputText.trim()
        if (needle.isEmpty()) entries
        else entries.filter {
            it.id.contains(needle, ignoreCase = true) ||
                it.name.orEmpty().contains(needle, ignoreCase = true)
        }
    }
    val trimmedInput = inputText.trim()
    val directPair = remember(trimmedInput) {
        val parts = trimmedInput.replace('，', ',').replace('/', ',').split(',')
        if (parts.size == 2) {
            val g = parts[0].trim()
            val u = parts[1].trim()
            if (g.length in 1..32 && u.length in 1..32 && g.all(Char::isDigit) && u.all(Char::isDigit)) {
                QqGroupMember(userId = u, groupId = g)
            } else null
        } else null
    }
    val manualNumericId = trimmedInput.takeIf { it.length in 1..32 && it.all(Char::isDigit) }

    Sheet(
        opaque = true,
        title = title,
        onDismiss = onDismiss,
        maxContentHeightFraction = 0.88f,
        deliberateSwipe = true,
    ) {
        if (activeGroup != null) {
            val groupTitle = activeGroup?.name?.takeIf { it.isNotBlank() } ?: activeGroup!!.id
            Row(
                Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Action(stringResource(R.string.elym_qq_dir_back_groups), {
                    activeGroup = null
                    inputText = ""
                })
                Text(
                    groupTitle,
                    Modifier.weight(1f),
                    color = Ink,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }

        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            DirectoryInput(
                value = inputText,
                onChange = { inputText = it },
                hint = stringResource(
                    if (activeGroup == null) R.string.qr_member
                    else R.string.elym_qq_dir_search_or_add_user,
                ),
                modifier = Modifier.weight(1f),
            )
            if (activeGroup == null) {
                Action(
                    label = stringResource(
                        if (directPair != null) R.string.elym_qq_dir_add else R.string.elym_qq_dir_open_group,
                    ),
                    onClick = {
                        when {
                            directPair != null -> {
                                selected = selected + directPair
                                inputText = ""
                            }
                            manualNumericId != null -> {
                                activeGroup = entries.firstOrNull { it.id == manualNumericId }
                                    ?: QqDirectoryEntry(id = manualNumericId, name = null)
                                inputText = ""
                            }
                        }
                    },
                    enabled = directPair != null || manualNumericId != null,
                )
            } else {
                val currentGroupId = activeGroup!!.id
                Action(
                    label = stringResource(R.string.elym_qq_dir_add),
                    onClick = {
                        val userId = manualNumericId ?: return@Action
                        selected = selected + QqGroupMember(userId = userId, groupId = currentGroupId)
                        inputText = ""
                    },
                    enabled = manualNumericId != null,
                )
            }
            RoundAction(
                icon = R.drawable.elym_refresh,
                label = stringResource(R.string.elym_qq_dir_refresh),
                onClick = { refreshKey += 1 },
                enabled = !loading,
            )
        }

        if (selected.isNotEmpty()) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                selected.sortedWith(compareBy({ it.groupId }, { it.userId })).forEach { item ->
                    RemovableSelectionChip(label = "${item.groupId} / ${item.userId}") {
                        selected = selected - item
                    }
                }
            }
        }

        when {
            loading -> LinearProgressIndicator(Modifier.fillMaxWidth())
            result is QqDirectoryResult.Failed -> {
                val failure = (result as QqDirectoryResult.Failed).reason
                DirectoryStatusBanner(stringResource(failure.label))
            }
            entries.isEmpty() -> DirectoryStatusBanner(stringResource(R.string.elym_qq_dir_empty))
            filteredEntries.isEmpty() -> DirectoryStatusBanner(stringResource(R.string.elym_no_search_results))
            activeGroup == null -> Group {
                filteredEntries.forEachIndexed { index, group ->
                    if (index > 0) HorizontalDivider(color = Line)
                    val displayName = group.name?.takeIf { it.isNotBlank() } ?: group.id
                    val subtitle = group.id.takeIf { displayName != group.id }
                    val countInGroup = selected.count { it.groupId == group.id }
                    ListRow(
                        title = displayName,
                        icon = R.drawable.elym_platform,
                        onClick = {
                            activeGroup = group
                            inputText = ""
                        },
                        subtitle = subtitle,
                        badge = countInGroup.takeIf { it > 0 }?.let { stringResource(R.string.elym_qq_dir_selected_count, it) },
                    )
                }
            }
            else -> {
                val groupId = activeGroup!!.id
                Group {
                    filteredEntries.forEachIndexed { index, member ->
                        if (index > 0) HorizontalDivider(color = Line)
                        val candidate = QqGroupMember(userId = member.id, groupId = groupId)
                        val checked = candidate in selected
                        val displayName = member.name?.takeIf { it.isNotBlank() } ?: member.id
                        val subtitle = member.id.takeIf { displayName != member.id }
                        DirectoryCandidateRow(
                            primary = displayName,
                            secondary = subtitle,
                            checked = checked,
                            onToggle = {
                                selected = if (checked) selected - candidate else selected + candidate
                            },
                        )
                    }
                }
            }
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action(stringResource(R.string.qr_save), { onConfirm(selected) }, primary = true)
            Action(stringResource(R.string.elym_cancel), onDismiss)
        }
    }
}

@Composable
internal fun DirectoryCandidateRow(
    primary: String,
    secondary: String?,
    checked: Boolean,
    onToggle: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 63.dp)
            .background(if (checked) Soft.copy(alpha = 0.65f) else SurfaceColor)
            .toggleable(value = checked, role = Role.Checkbox) { onToggle() }
            .padding(horizontal = 12.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(primary, color = Ink, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (secondary != null) {
                Text(secondary, color = Muted, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Checkbox(
            checked = checked, onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = Accent, uncheckedColor = Muted, checkmarkColor = AccentInk),
        )
    }
}

@Composable
internal fun DirectoryStatusBanner(message: String) {
    Box(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
            .background(ElymColors.surfaceHigh)
            .border(1.dp, Line, RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 12.dp),
    ) {
        Text(message, color = Muted, fontSize = 13.sp)
    }
}

@Composable
internal fun RemovableSelectionChip(
    label: String,
    onRemove: () -> Unit,
) {
    Surface(
        shape = CircleShape,
        color = Soft,
        border = BorderStroke(1.dp, Accent.copy(alpha = 0.2f)),
    ) {
        Row(
            Modifier.padding(start = 12.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(label, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Box(
                Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(role = Role.Button, onClick = onRemove)
                    .semanticsLabel(stringResource(R.string.elym_qq_remove_item)),
                contentAlignment = Alignment.Center,
            ) {
                Glyph(R.drawable.elym_close, Modifier.size(14.dp), Muted)
            }
        }
    }
}

@Composable
private fun DirectoryInput(value: String, onChange: (String) -> Unit, hint: String, modifier: Modifier) {
    val shape = RoundedCornerShape(17.dp)
    BasicTextField(
        value = value,
        onValueChange = onChange,
        singleLine = true,
        textStyle = TextStyle(color = Ink, fontSize = 14.sp),
        cursorBrush = SolidColor(Accent),
        modifier = modifier.semanticsLabel(hint),
        decorationBox = { field ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 50.dp).border(1.dp, Line, shape).padding(horizontal = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(R.drawable.elym_search), null, Modifier.size(18.dp), tint = Ink)
                Box(Modifier.weight(1f)) {
                    if (value.isEmpty()) Text(hint, color = Muted, fontSize = 13.sp)
                    field()
                }
            }
        },
    )
}
