package com.elymbot.android.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.elymbot.android.AppLanguageMode
import com.elymbot.android.R
import com.elymbot.android.currentAppLanguageMode
import com.elymbot.android.data.AppearanceMode
import com.elymbot.android.data.MotionMode
import com.elymbot.android.setAppLanguageMode

@Composable
internal fun SettingsPage(
    model: ElymBotViewModel,
    names: Map<ChatCommand, String>,
    current: Boolean,
    appearanceMode: AppearanceMode,
    onAppearanceModeChange: (AppearanceMode) -> Unit,
    footerClearance: Dp,
    onAbout: () -> Unit,
    onFaq: () -> Unit,
    motionMode: MotionMode = MotionMode.STANDARD,
    onMotionModeChange: (MotionMode) -> Unit = {},
    hasAppUpdate: Boolean = false,
    onBackgroundSettings: (() -> Unit)? = null,
    backgroundStatusLabel: String? = null,
    backgroundNeedsAttention: Boolean = false,
    onToolPermissions: (() -> Unit)? = null,
    onCacheSettings: (() -> Unit)? = null,
) {
    var editing by remember { mutableStateOf(false) }
    var appearanceOpen by remember { mutableStateOf(false) }
    var motionOpen by remember { mutableStateOf(false) }
    var languageOpen by remember { mutableStateOf(false) }
    val configuration = LocalConfiguration.current
    val localeTags = configuration.locales.toLanguageTags()
    var languageRefreshTick by remember { mutableIntStateOf(0) }
    var refreshLanguageOnResume by remember { mutableStateOf(false) }
    LifecycleResumeEffect(Unit) {
        if (refreshLanguageOnResume) {
            languageRefreshTick++
        }
        refreshLanguageOnResume = true
        onPauseOrDispose {}
    }
    val languageMode = remember(configuration, localeTags, languageRefreshTick) {
        currentAppLanguageMode()
    }
    val mediaSpace by remember(model.service) { model.service.mediaSpace }
        .collectAsStateWithLifecycle(initialValue = MediaSpaceUiState())
    val mediaSpaceController = rememberMediaSpaceSettingsController(
        service = model.service,
        current = current,
    )
    LaunchedEffect(mediaSpaceController, mediaSpace) {
        mediaSpaceController.onStateChanged(mediaSpace)
    }
    val browseScroll = rememberScrollState()
    PrimaryPage(
        R.string.elym_settings, current, footerClearance,
        canScrollBackward = { browseScroll.canScrollBackward },
        isScrollInProgress = { browseScroll.isScrollInProgress },
    ) { query, clearance ->
        val groups = listOf(
            listOf(
                SettingsEntry(
                    title = stringResource(R.string.elym_appearance),
                    icon = R.drawable.elym_settings,
                    onClick = { appearanceOpen = true },
                ),
                SettingsEntry(
                    title = stringResource(R.string.elym_motion),
                    icon = R.drawable.elym_motion,
                    valueLabel = stringResource(motionMode.label),
                    onClick = { motionOpen = true },
                ),
                SettingsEntry(
                    title = stringResource(R.string.elym_language),
                    icon = R.drawable.elym_chat,
                    valueLabel = stringResource(languageMode.label),
                    onClick = {
                        languageRefreshTick++
                        languageOpen = true
                    },
                ),
            ),
            buildList {
                if (onToolPermissions != null) {
                    add(
                        SettingsEntry(
                            title = stringResource(R.string.tp_title),
                            icon = R.drawable.elym_lock,
                            onClick = onToolPermissions,
                        ),
                    )
                }
                if (onCacheSettings != null) {
                    add(
                        SettingsEntry(
                            title = stringResource(R.string.cache_title),
                            icon = R.drawable.elym_box,
                            valueLabel = cacheSummaryLabel(current),
                            onClick = onCacheSettings,
                        ),
                    )
                }
                val mediaSpaceUnavailable = mediaSpace.configured && !mediaSpace.available && !mediaSpaceController.isBusy
                add(
                    SettingsEntry(
                        title = stringResource(R.string.media_space_title),
                        icon = R.drawable.elym_box,
                        valueLabel = mediaSpaceSummaryLabel(mediaSpace, mediaSpaceController.isBusy),
                        badgeDot = mediaSpaceUnavailable,
                        badgeDotDescription = if (mediaSpaceUnavailable) {
                            stringResource(R.string.media_space_unavailable_badge)
                        } else {
                            null
                        },
                        enabled = current && !mediaSpaceController.isBusy,
                        onClick = { mediaSpaceController.onEntryClick(mediaSpace, current) },
                    ),
                )
                if (onBackgroundSettings != null) {
                    add(
                        SettingsEntry(
                            title = stringResource(R.string.elym_bg_settings_title),
                            icon = R.drawable.elym_lock,
                            valueLabel = backgroundStatusLabel,
                            badgeDot = backgroundNeedsAttention,
                            badgeDotDescription = if (backgroundNeedsAttention) {
                                stringResource(R.string.elym_bg_settings_attention_badge)
                            } else {
                                null
                            },
                            onClick = onBackgroundSettings,
                        ),
                    )
                }
                add(
                    SettingsEntry(
                        title = stringResource(R.string.elym_command_names),
                        icon = R.drawable.elym_sliders,
                        onClick = { editing = true },
                    ),
                )
            },
            listOf(
                SettingsEntry(
                    title = stringResource(R.string.elym_faq),
                    icon = R.drawable.elym_info,
                    onClick = onFaq,
                ),
                SettingsEntry(
                    title = stringResource(R.string.elym_about),
                    icon = R.drawable.elym_info,
                    badgeDot = hasAppUpdate,
                    badgeDotDescription = if (hasAppUpdate) stringResource(R.string.elym_update_badge) else null,
                    onClick = onAbout,
                ),
            ),
        ).map { entries -> entries.filter { query.matchesPageSearch(it.title) } }.filter { it.isNotEmpty() }
        val scroll = if (query == null) browseScroll else key(query) { rememberScrollState() }
        if (groups.isEmpty()) {
            Box(Modifier.padding(clearance)) {
                EmptyMessage(stringResource(R.string.elym_no_search_results), R.drawable.elym_search)
            }
        } else Column(
            Modifier.fillMaxWidth().verticalScroll(scroll).padding(horizontal = 18.dp)
                .padding(top = clearance.calculateTopPadding() + 7.dp, bottom = clearance.calculateBottomPadding() + 12.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            groups.forEach { SettingsGroup(it) }
        }
    }
    if (current && appearanceOpen) {
        Sheet(stringResource(R.string.elym_appearance), { appearanceOpen = false }) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                for (mode in AppearanceMode.entries) {
                    val selected = mode == appearanceMode
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, role = Role.RadioButton, onClick = { onAppearanceModeChange(mode) })
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(stringResource(mode.label), color = Ink, fontSize = 15.sp)
                    }
                }
            }
        }
    }
    if (current && motionOpen) {
        Sheet(stringResource(R.string.elym_motion), { motionOpen = false }) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                for (mode in listOf(MotionMode.STANDARD, MotionMode.REDUCED)) {
                    val selected = mode == motionMode
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(selected, role = Role.RadioButton, onClick = { onMotionModeChange(mode) })
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(stringResource(mode.label), color = Ink, fontSize = 15.sp)
                    }
                }
            }
        }
    }
    if (current && languageOpen) {
        Sheet(stringResource(R.string.elym_language), { languageOpen = false }) {
            Column(Modifier.fillMaxWidth().selectableGroup()) {
                for (mode in AppLanguageMode.entries) {
                    val selected = mode == languageMode
                    Row(
                        Modifier.fillMaxWidth().heightIn(min = 48.dp)
                            .selectable(
                                selected = selected,
                                role = Role.RadioButton,
                                onClick = {
                                    languageOpen = false
                                    if (mode != languageMode) {
                                        setAppLanguageMode(mode)
                                        languageRefreshTick++
                                    }
                                },
                            )
                            .padding(horizontal = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(selected = selected, onClick = null)
                        Text(stringResource(mode.label), color = Ink, fontSize = 15.sp)
                    }
                }
            }
        }
    }
    if (current && editing) {
        val edited = remember(names) { mutableStateMapOf<ChatCommand, String>().apply { ChatCommand.entries.forEach { put(it, names[it] ?: it.defaultName) } } }
        Sheet(
            stringResource(R.string.elym_command_names),
            { editing = false },
            maxContentHeightFraction = 0.8f,
            deliberateSwipe = true,
        ) {
            ChatCommand.entries.forEach { command ->
                val label = when (command) {
                    ChatCommand.Help -> R.string.elym_command_help
                    ChatCommand.Persona -> R.string.elym_switch_persona
                    ChatCommand.Checkpoint -> R.string.elym_checkpoints
                    ChatCommand.Reset -> R.string.elym_command_reset
                    ChatCommand.Mark -> R.string.elym_command_mark
                    ChatCommand.Status -> R.string.elym_command_status
                    ChatCommand.Compact -> R.string.elym_command_compact
                }
                Field(stringResource(label), edited.getValue(command), { edited[command] = it })
            }
            Action(stringResource(R.string.elym_save), {
                model.perform {
                    model.service.saveCommandNames(edited.mapValues { it.value.trim().removePrefix("/") })
                    editing = false
                }
            }, primary = true, enabled = edited.values.all { it.isNotBlank() })
        }
    }
    MediaSpaceSettingsOverlays(
        state = mediaSpace,
        controller = mediaSpaceController,
        current = current,
    )
}

private val AppearanceMode.label: Int
    get() = when (this) {
        AppearanceMode.SYSTEM -> R.string.elym_appearance_system
        AppearanceMode.LIGHT -> R.string.elym_appearance_light
        AppearanceMode.DARK -> R.string.elym_appearance_dark
    }

private val MotionMode.label: Int
    get() = when (this) {
        MotionMode.STANDARD -> R.string.elym_motion_standard
        MotionMode.REDUCED -> R.string.elym_motion_reduced
    }

private val AppLanguageMode.label: Int
    get() = when (this) {
        AppLanguageMode.SYSTEM -> R.string.elym_language_system
        AppLanguageMode.SIMPLIFIED_CHINESE -> R.string.elym_language_zh_cn
        AppLanguageMode.ENGLISH -> R.string.elym_language_en
    }

private data class SettingsEntry(
    val title: String,
    val icon: Int,
    val valueLabel: String? = null,
    val badgeDot: Boolean = false,
    val badgeDotDescription: String? = null,
    val enabled: Boolean = true,
    val onClick: () -> Unit,
)

@Composable
private fun SettingsGroup(entries: List<SettingsEntry>) {
    val reduced = LocalReducedMotion.current
    Group {
        entries.forEachIndexed { index, entry ->
            if (index > 0) HorizontalDivider(Modifier.padding(start = 56.dp, end = 16.dp), color = Line)
            val interaction = remember { MutableInteractionSource() }
            val pressed by interaction.collectIsPressedAsState()
            val scale = animateFloatAsState(
                targetValue = if (pressed && entry.enabled && !reduced) 0.988f else 1f,
                animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
                label = "Settings row press",
            )
            Row(
                Modifier.fillMaxWidth().height(58.dp)
                    .graphicsLayer { val s = scale.value; scaleX = s; scaleY = s }
                    .clickable(
                        interactionSource = interaction,
                        indication = ripple(bounded = true),
                        enabled = entry.enabled,
                        role = Role.Button,
                        onClick = entry.onClick,
                    )
                    .padding(horizontal = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(painterResource(entry.icon), null, Modifier.size(24.dp), tint = Accent)
                if (entry.valueLabel != null) {
                    Text(
                        entry.title,
                        color = Ink,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Box(Modifier.weight(1f), contentAlignment = Alignment.CenterEnd) {
                        Text(
                            entry.valueLabel,
                            color = Muted,
                            fontSize = 13.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                } else {
                    Text(
                        entry.title,
                        Modifier.weight(1f),
                        color = Ink,
                        fontSize = 16.sp,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                if (entry.badgeDot) {
                    UpdateDot(contentDescription = entry.badgeDotDescription)
                }
                Icon(painterResource(R.drawable.elym_chevron), null, Modifier.size(16.dp), tint = Muted)
            }
        }
    }
}
