package com.elymbot.android.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupProperties
import com.elymbot.android.R
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

internal val LocalReducedMotion = compositionLocalOf { false }

internal object ElymBotMotion {
    const val PageForwardMillis = 620
    const val PageContainerMillis = 680
    const val PageTabMillis = 520
    const val PageBackInMillis = 540
    const val PageBackOutMillis = 380
    const val DockVisibilityMillis = 640
    const val PopupOpenMillis = 580
    const val PopupCloseMillis = 340
    const val PopupItemMillis = 460
    const val PopupItemDelayBaseMillis = 45L
    const val PopupItemStaggerMillis = 40L
    const val DockSlideMillis = 580
    const val DockJellyMillis = 620
    const val SegmentSlideMillis = 540
    const val BubbleInMillis = 560
    const val ChipMorphMillis = 480
    const val SheetEnterMillis = 620
    const val DialogOpenMillis = 500
    const val SwitchSlideMillis = 520
    const val ChevronFlipMillis = 540

    // Exact curves from Neon prototype CSS
    val SpringSpatialEasing = CubicBezierEasing(0.18f, 1.14f, 0.30f, 1f)
    val SpringForwardEasing = CubicBezierEasing(0.18f, 1.12f, 0.30f, 1f)
    val SpringTabEasing = CubicBezierEasing(0.20f, 1.12f, 0.32f, 1f)
    val SpringBackInEasing = CubicBezierEasing(0.18f, 1.10f, 0.30f, 1f)
    val SpringBackOutEasing = CubicBezierEasing(0.30f, 0.04f, 0.22f, 1f)
    val SpringBouncyEasing = CubicBezierEasing(0.20f, 1.24f, 0.32f, 1f)
    val SpringSnappyEasing = CubicBezierEasing(0.18f, 1.18f, 0.34f, 1f)
    val DockSlideEasing = CubicBezierEasing(0.20f, 1.22f, 0.32f, 1f)
    val ChevronSpringEasing = CubicBezierEasing(0.20f, 1.20f, 0.32f, 1f)
    val PopupItemEasing = CubicBezierEasing(0.18f, 1.16f, 0.32f, 1f)
    val EaseEffects = CubicBezierEasing(0.22f, 0f, 0.16f, 1f)
    val SmoothExitEasing = CubicBezierEasing(0.32f, 0f, 0.58f, 1f)
    val SmoothDecelEasing = CubicBezierEasing(0.18f, 0.96f, 0.30f, 1f)

    fun <T> plushSpring() = spring<T>(
        dampingRatio = 0.72f,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> bouncySpring() = spring<T>(
        dampingRatio = 0.62f,
        stiffness = Spring.StiffnessMediumLow,
    )

    fun <T> snappySpring() = spring<T>(
        dampingRatio = 0.70f,
        stiffness = Spring.StiffnessMedium,
    )
}

@Composable
internal fun GuideStrip(
    title: String,
    actionLabel: String,
    onAction: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reduced) 0.984f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Guide strip press",
    )
    val shape = RoundedCornerShape(20.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(shape)
            .background(Soft.copy(alpha = 0.62f))
            .padding(start = 16.dp, top = 4.dp, end = 6.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 44.dp)
                .clip(RoundedCornerShape(16.dp))
                .clickable(
                    interactionSource = interaction,
                    indication = null,
                    role = Role.Button,
                    onClick = onAction,
                )
                .padding(end = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                color = Ink,
                fontSize = 15.sp,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = actionLabel,
                    color = Accent,
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                )
                Icon(
                    painter = painterResource(R.drawable.elym_chevron),
                    contentDescription = null,
                    modifier = Modifier.size(16.dp),
                    tint = Accent,
                )
            }
        }
        Box(
            modifier = Modifier
                .size(40.dp)
                .clip(CircleShape)
                .clickable(role = Role.Button, onClick = onDismiss)
                .semanticsLabel(stringResource(R.string.elym_guide_later)),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                painter = painterResource(R.drawable.elym_close),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
                tint = Muted,
            )
        }
    }
}

@Composable
internal fun UpdateDot(
    contentDescription: String? = null,
    size: Dp = 8.dp,
    pulse: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val haloScaleState = if (pulse && !reduced) {
        val transition = rememberInfiniteTransition(label = "Update dot pulse")
        transition.animateFloat(
            initialValue = 1f,
            targetValue = 2.1f,
            animationSpec = infiniteRepeatable(
                animation = tween(2800, easing = LinearOutSlowInEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "Update dot halo",
        )
    } else null
    Box(
        modifier = modifier
            .size(size)
            .then(
                if (contentDescription != null) Modifier.semantics { this.contentDescription = contentDescription }
                else Modifier,
            ),
        contentAlignment = Alignment.Center,
    ) {
        if (haloScaleState != null) {
            Box(
                Modifier
                    .size(size)
                    .graphicsLayer {
                        val s = haloScaleState.value
                        scaleX = s
                        scaleY = s
                        alpha = ((2.1f - s) / 1.1f).coerceIn(0f, 0.50f)
                    }
                    .background(Danger, CircleShape),
            )
        }
        Box(
            Modifier
                .size(size)
                .border(1.5.dp, SurfaceColor, CircleShape)
                .background(Danger, CircleShape),
        )
    }
}

@Composable
internal fun RightAlignedSwitch(
    checked: Boolean,
    onCheckedChange: ((Boolean) -> Unit)?,
    contentDescription: String? = null,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val morphSpec = if (reduced) snap<Dp>() else tween(380, easing = ElymBotMotion.SpringSnappyEasing)
    val slideSpec = if (reduced) snap<Dp>() else tween(ElymBotMotion.SwitchSlideMillis, easing = ElymBotMotion.SpringBouncyEasing)
    val colorSpec = if (reduced) snap<Color>() else tween(320, easing = ElymBotMotion.EaseEffects)

    val trackColor by animateColorAsState(
        targetValue = if (checked) Accent else ElymColors.surfaceHigh,
        animationSpec = colorSpec,
        label = "Switch track",
    )
    val borderColor by animateColorAsState(
        targetValue = if (checked) Accent else Muted.copy(alpha = 0.55f),
        animationSpec = colorSpec,
        label = "Switch border",
    )
    val thumbColor by animateColorAsState(
        targetValue = if (checked) AccentInk else Muted,
        animationSpec = colorSpec,
        label = "Switch thumb color",
    )
    val thumbWidth by animateDpAsState(
        targetValue = when {
            pressed && enabled && checked -> 26.dp
            pressed && enabled -> 24.dp
            checked -> 22.dp
            else -> 16.dp
        },
        animationSpec = morphSpec,
        label = "Switch thumb width",
    )
    val thumbHeight by animateDpAsState(
        targetValue = when {
            checked -> 22.dp
            pressed && enabled -> 18.dp
            else -> 16.dp
        },
        animationSpec = morphSpec,
        label = "Switch thumb height",
    )
    val thumbOffsetX by animateDpAsState(
        targetValue = when {
            checked && pressed && enabled -> 20.dp
            checked -> 24.dp
            else -> 7.dp
        },
        animationSpec = slideSpec,
        label = "Switch thumb offset",
    )

    val baseModifier = modifier
        .then(if (contentDescription != null) Modifier.semanticsLabel(contentDescription) else Modifier)
        .then(
            if (onCheckedChange != null) {
                Modifier.toggleable(
                    value = checked,
                    interactionSource = interaction,
                    indication = null,
                    enabled = enabled,
                    role = Role.Switch,
                    onValueChange = onCheckedChange,
                )
            } else {
                Modifier
            },
        )

    Box(
        modifier = baseModifier
            .size(width = 50.dp, height = 30.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.45f }
            .clip(CircleShape)
            .background(trackColor)
            .border(2.dp, borderColor, CircleShape),
        contentAlignment = Alignment.CenterStart,
    ) {
        Box(
            Modifier
                .offset(x = thumbOffsetX)
                .size(width = thumbWidth, height = thumbHeight)
                .shadow(if (checked) 3.dp else 0.dp, CircleShape)
                .clip(CircleShape)
                .background(thumbColor),
        )
    }
}

@Composable
internal fun RuleScopeBadge(
    qqOnly: Boolean,
    full: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val label = stringResource(
        when {
            qqOnly && full -> R.string.elym_rule_scope_qq_full
            qqOnly -> R.string.elym_rule_scope_qq
            full -> R.string.elym_rule_scope_general_full
            else -> R.string.elym_rule_scope_general
        },
    )
    val bg = if (qqOnly) Soft else ElymColors.surfaceHigh
    val fg = if (qqOnly) Accent else Muted
    val stroke = if (qqOnly) Accent.copy(alpha = 0.24f) else Line
    Text(
        text = label,
        color = fg,
        fontSize = 11.sp,
        fontWeight = FontWeight.Bold,
        modifier = modifier
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, stroke, CircleShape)
            .padding(horizontal = 8.dp, vertical = 3.dp),
    )
}

@Composable
internal fun HelpIconButton(
    topicTitle: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (pressed && !reduced) 0.86f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Help icon press",
    )
    Box(
        modifier = modifier
            .size(34.dp)
            .graphicsLayer { scaleX = scale; scaleY = scale }
            .clip(CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semanticsLabel(stringResource(R.string.elym_help_open, topicTitle)),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.elym_help),
            contentDescription = null,
            modifier = Modifier.size(17.dp),
            tint = if (pressed) Accent else Muted,
        )
    }
}

@Composable
internal fun ConfigHelpDialog(
    title: String,
    qqOnly: Boolean,
    body: String,
    onDismiss: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(reduced) {
        if (!reduced) {
            progress.animateTo(1f, tween(ElymBotMotion.DialogOpenMillis, easing = ElymBotMotion.SpringForwardEasing))
        }
    }
    Dialog(onDismissRequest = onDismiss) {
        val shape = RoundedCornerShape(26.dp)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 364.dp)
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    val s = 0.88f + 0.12f * p
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 20f
                },
            shape = shape,
            color = SurfaceColor,
            border = BorderStroke(1.dp, Line),
            shadowElevation = 8.dp,
        ) {
            Column(Modifier.padding(20.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    RuleScopeBadge(qqOnly = qqOnly, full = true)
                    RoundAction(R.drawable.elym_close, stringResource(R.string.elym_close), onDismiss)
                }
                Spacer(Modifier.height(6.dp))
                Text(
                    text = title,
                    color = Ink,
                    fontSize = 19.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(10.dp))
                Column(
                    Modifier
                        .weight(1f, fill = false)
                        .heightIn(max = 280.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        text = body,
                        color = Muted,
                        fontSize = 14.sp,
                        lineHeight = 22.sp,
                    )
                }
                Spacer(Modifier.height(16.dp))
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Action(stringResource(R.string.elym_help_got_it), onDismiss, primary = true)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ElymDialog(
    onDismissRequest: () -> Unit,
    title: String? = null,
    message: String? = null,
    confirmLabel: String,
    onConfirm: () -> Unit,
    confirmDanger: Boolean = false,
    confirmEnabled: Boolean = true,
    dismissLabel: String? = null,
    onDismissAction: (() -> Unit)? = null,
    dismissEnabled: Boolean = true,
) {
    val reduced = LocalReducedMotion.current
    val progress = remember { Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(reduced) {
        if (!reduced) {
            progress.animateTo(1f, tween(ElymBotMotion.DialogOpenMillis, easing = ElymBotMotion.SpringForwardEasing))
        }
    }
    Dialog(onDismissRequest = onDismissRequest) {
        val shape = RoundedCornerShape(26.dp)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .widthIn(max = 356.dp)
                .semantics { paneTitle = title?.takeIf { it.isNotBlank() } ?: message?.takeIf { it.isNotBlank() } ?: confirmLabel }
                .graphicsLayer {
                    val p = progress.value
                    alpha = p.coerceIn(0f, 1f)
                    val s = 0.90f + 0.10f * p
                    scaleX = s
                    scaleY = s
                    translationY = (1f - p) * 18f
                },
            shape = shape,
            color = SurfaceColor,
            border = BorderStroke(1.dp, Line),
            shadowElevation = 8.dp,
        ) {
            Column(
                Modifier.padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (title != null) {
                    Text(
                        text = title,
                        color = Ink,
                        fontSize = 18.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (!message.isNullOrEmpty()) {
                        Text(
                            text = message,
                            color = Muted,
                            fontSize = 14.sp,
                            lineHeight = 21.sp,
                        )
                    }
                } else if (!message.isNullOrEmpty()) {
                    Row(
                        Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Box(
                            Modifier
                                .size(36.dp)
                                .clip(RoundedCornerShape(11.dp))
                                .background(if (confirmDanger) Danger.copy(alpha = 0.12f) else Soft),
                            contentAlignment = Alignment.Center,
                        ) {
                            Glyph(R.drawable.elym_info, Modifier.size(18.dp), if (confirmDanger) Danger else Accent)
                        }
                        Text(
                            text = message,
                            color = Ink,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Medium,
                            lineHeight = 21.sp,
                            modifier = Modifier.weight(1f),
                        )
                    }
                }
                FlowRow(
                    Modifier.fillMaxWidth().padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (dismissLabel != null) {
                        Action(
                            label = dismissLabel,
                            onClick = onDismissAction ?: onDismissRequest,
                            enabled = dismissEnabled,
                        )
                    }
                    Action(
                        label = confirmLabel,
                        onClick = onConfirm,
                        primary = !confirmDanger,
                        danger = confirmDanger,
                        enabled = confirmEnabled,
                    )
                }
            }
        }
    }
}

@Composable
internal fun <T> AnimatedSegmentBar(
    items: List<T>,
    selected: T,
    labelOf: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (items.isEmpty()) return
    val reduced = LocalReducedMotion.current
    val selectedIndex = items.indexOf(selected).coerceAtLeast(0)
    val animatedIndex by animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = if (reduced) snap() else tween(ElymBotMotion.SegmentSlideMillis, easing = ElymBotMotion.DockSlideEasing),
        label = "Segment thumb",
    )
    BoxWithConstraints(
        modifier = modifier
            .fillMaxWidth()
            .clip(CircleShape)
            .background(ElymColors.surfaceHigh)
            .border(1.dp, Line.copy(alpha = 0.75f), CircleShape)
            .padding(4.dp)
            .selectableGroup(),
    ) {
        val segmentWidth = maxWidth / items.size
        Box(
            Modifier
                .offset(x = segmentWidth * animatedIndex)
                .width(segmentWidth)
                .height(40.dp)
                .shadow(3.dp, CircleShape)
                .clip(CircleShape)
                .background(SurfaceColor),
        )
        Row(Modifier.fillMaxWidth().height(40.dp), verticalAlignment = Alignment.CenterVertically) {
            items.forEach { item ->
                val isSelected = item == selected
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val scale by animateFloatAsState(
                    targetValue = if (pressed && !reduced) 0.95f else 1f,
                    animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
                    label = "Segment button press",
                )
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .graphicsLayer { scaleX = scale; scaleY = scale }
                        .clip(CircleShape)
                        .selectable(
                            selected = isSelected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                            onClick = { onSelect(item) },
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = labelOf(item),
                        color = if (isSelected) Ink else Muted,
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun FlClashAnchoredMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    alignment: Alignment = Alignment.TopEnd,
    offset: IntOffset = IntOffset.Zero,
    upward: Boolean = false,
    minWidth: Dp = 0.dp,
    maxWidth: Dp = 248.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val density = LocalDensity.current
    val shadowInset = 14.dp
    val shadowInsetPx = remember(density) { with(density) { shadowInset.roundToPx() } }
    var mounted by remember { mutableStateOf(expanded) }
    val scaleXAnim = remember { Animatable(if (reduced) 1f else 0.22f) }
    val scaleYAnim = remember { Animatable(if (reduced) 1f else 0.14f) }
    val alphaAnim = remember { Animatable(if (reduced) 1f else 0f) }
    val translateYAnim = remember { Animatable(if (reduced) 0f else if (upward) 10f else -10f) }

    LaunchedEffect(expanded, reduced) {
        if (expanded) {
            mounted = true
            if (reduced) {
                scaleXAnim.snapTo(1f)
                scaleYAnim.snapTo(1f)
                alphaAnim.snapTo(1f)
                translateYAnim.snapTo(0f)
            } else {
                val startY = if (upward) 10f else -10f
                val overY = if (upward) -2f else 2f
                scaleXAnim.snapTo(0.22f)
                scaleYAnim.snapTo(0.14f)
                alphaAnim.snapTo(0f)
                translateYAnim.snapTo(startY)
                val decel = CubicBezierEasing(0.18f, 0.96f, 0.30f, 1f)
                val mid = FastOutSlowInEasing
                val end = LinearOutSlowInEasing
                launch {
                    scaleXAnim.animateTo(
                        1f,
                        keyframes {
                            durationMillis = ElymBotMotion.PopupOpenMillis
                            0.22f at 0 using decel
                            1.026f at 336 using mid
                            0.994f at 476 using end
                            1f at ElymBotMotion.PopupOpenMillis
                        },
                    )
                }
                launch {
                    scaleYAnim.animateTo(
                        1f,
                        keyframes {
                            durationMillis = ElymBotMotion.PopupOpenMillis
                            0.14f at 0 using decel
                            1.034f at 336 using mid
                            0.993f at 476 using end
                            1f at ElymBotMotion.PopupOpenMillis
                        },
                    )
                }
                launch {
                    alphaAnim.animateTo(1f, tween(260, easing = decel))
                }
                launch {
                    translateYAnim.animateTo(
                        0f,
                        keyframes {
                            durationMillis = ElymBotMotion.PopupOpenMillis
                            startY at 0 using decel
                            overY at 336 using mid
                            0f at 476
                        },
                    )
                }
            }
        } else if (mounted) {
            if (reduced) {
                mounted = false
            } else {
                val endY = if (upward) 10f else -10f
                val exitSpec = tween<Float>(ElymBotMotion.PopupCloseMillis, easing = ElymBotMotion.SmoothExitEasing)
                val j1 = launch { scaleXAnim.animateTo(0.24f, exitSpec) }
                val j2 = launch { scaleYAnim.animateTo(0.16f, exitSpec) }
                val j3 = launch { alphaAnim.animateTo(0f, exitSpec) }
                val j4 = launch { translateYAnim.animateTo(endY, exitSpec) }
                j1.join(); j2.join(); j3.join(); j4.join()
                mounted = false
            }
        }
    }

    if (!mounted) return

    val adjustedOffset = IntOffset(
        x = offset.x + when (alignment) {
            Alignment.TopStart, Alignment.BottomStart, Alignment.CenterStart -> -shadowInsetPx
            Alignment.TopEnd, Alignment.BottomEnd, Alignment.CenterEnd -> shadowInsetPx
            else -> 0
        },
        y = offset.y + when (alignment) {
            Alignment.TopStart, Alignment.TopCenter, Alignment.TopEnd -> -shadowInsetPx
            Alignment.BottomStart, Alignment.BottomCenter, Alignment.BottomEnd -> shadowInsetPx
            else -> 0
        },
    )

    Popup(
        alignment = alignment,
        offset = adjustedOffset,
        onDismissRequest = onDismissRequest,
        properties = PopupProperties(focusable = expanded),
    ) {
        val popupView = LocalView.current
        SideEffect {
            // Prevent OEM ROMs from painting a rectangular shadow for Compose PopupLayout's default 8dp view elevation.
            if (popupView.elevation != 0f) popupView.elevation = 0f
        }
        val pivotX = when (alignment) {
            Alignment.TopStart, Alignment.BottomStart, Alignment.CenterStart -> 0.08f
            Alignment.TopCenter, Alignment.BottomCenter, Alignment.Center -> 0.5f
            else -> 0.92f
        }
        val pivotY = if (upward) 1f else 0f
        val shape = RoundedCornerShape(20.dp)
        Box(Modifier.padding(shadowInset)) {
            Surface(
                modifier = Modifier
                    .width(IntrinsicSize.Max)
                    .widthIn(min = minWidth, max = maxWidth)
                    .graphicsLayer {
                        transformOrigin = TransformOrigin(pivotX, pivotY)
                        alpha = alphaAnim.value.coerceIn(0f, 1f)
                        scaleX = scaleXAnim.value
                        scaleY = scaleYAnim.value
                        translationY = translateYAnim.value
                    },
                shape = shape,
                color = SurfaceColor,
                border = BorderStroke(1.dp, Line),
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier.verticalScroll(rememberScrollState()).padding(6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun FlClashMenuItem(
    label: String,
    icon: Int,
    index: Int = 0,
    danger: Boolean = false,
    enabled: Boolean = true,
    upward: Boolean = false,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val enter = remember { Animatable(if (reduced) 1f else 0f) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.96f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Menu item press",
    )
    LaunchedEffect(reduced) {
        if (!reduced) {
            delay(ElymBotMotion.PopupItemDelayBaseMillis + index * ElymBotMotion.PopupItemStaggerMillis)
            enter.animateTo(1f, tween(ElymBotMotion.PopupItemMillis, easing = ElymBotMotion.PopupItemEasing))
        }
    }
    val tint = when {
        !enabled -> Muted.copy(alpha = 0.5f)
        danger -> Danger
        else -> Ink
    }
    val startShift = if (upward) 8f else -8f
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 46.dp)
            .graphicsLayer {
                val p = enter.value
                alpha = p.coerceIn(0f, 1f)
                translationY = (1f - p) * startShift
                val s = (0.94f + 0.06f * p) * pressScale.value
                scaleX = s
                scaleY = s
            }
            .clip(RoundedCornerShape(14.dp))
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(start = 12.dp, end = 18.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(
            painter = painterResource(icon),
            contentDescription = null,
            modifier = Modifier.size(18.dp),
            tint = tint,
        )
        Text(
            text = label,
            color = tint,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun PredictiveBackEdgeDroplet(
    progress: Float,
    fromRight: Boolean,
    modifier: Modifier = Modifier,
) {
    if (progress <= 0.01f) return
    val armed = progress >= 0.32f
    val reduced = LocalReducedMotion.current
    val armedScale by animateFloatAsState(
        targetValue = if (armed && !reduced) 1.16f else 1f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Edge droplet armed",
    )
    val bg by animateColorAsState(
        targetValue = if (armed) Accent else ElymColors.glassSurface,
        animationSpec = if (reduced) snap() else tween(260, easing = ElymBotMotion.EaseEffects),
        label = "Edge droplet bg",
    )
    val fg by animateColorAsState(
        targetValue = if (armed) AccentInk else Ink,
        animationSpec = if (reduced) snap() else tween(260, easing = ElymBotMotion.EaseEffects),
        label = "Edge droplet fg",
    )
    val sign = if (fromRight) -1f else 1f
    Box(
        modifier = modifier
            .size(46.dp)
            .graphicsLayer {
                alpha = (progress * 3.2f).coerceIn(0f, 1f)
                translationX = sign * (progress * 22f - 12f)
                scaleX = (0.72f + progress * 0.36f)
                scaleY = (1.02f - progress * 0.06f)
            }
            .shadow(12.dp, CircleShape)
            .clip(CircleShape)
            .background(bg)
            .border(1.dp, if (armed) Color.Transparent else ElymColors.glassBorder, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(R.drawable.elym_back),
            contentDescription = null,
            modifier = Modifier
                .size(20.dp)
                .graphicsLayer {
                    rotationZ = if (fromRight) 180f else 0f
                    scaleX = armedScale
                    scaleY = armedScale
                },
            tint = fg,
        )
    }
}
