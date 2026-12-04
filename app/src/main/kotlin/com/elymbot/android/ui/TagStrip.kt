package com.elymbot.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch

internal val TagStripHeight = 48.dp

@Composable
internal fun TagStrip(
    scroll: ScrollState,
    content: @Composable RowScope.() -> Unit,
) {
    val needsEdgeFade = scroll.canScrollBackward || scroll.canScrollForward
    Row(
        Modifier.fillMaxWidth()
            .then(
                if (needsEdgeFade) {
                    Modifier
                        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
                        .drawWithContent {
                            drawContent()
                            val fade = 18.dp.toPx().coerceAtMost(size.width / 4f)
                            if (scroll.canScrollBackward && fade > 0f) {
                                drawRect(
                                    Brush.horizontalGradient(listOf(Color.Transparent, Color.Black), 0f, fade),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                            if (scroll.canScrollForward && fade > 0f) {
                                drawRect(
                                    Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), size.width - fade, size.width),
                                    blendMode = BlendMode.DstIn,
                                )
                            }
                        }
                } else {
                    Modifier
                },
            )
            .horizontalScroll(scroll)
            .padding(horizontal = 18.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
        content = content,
    )
}

@Composable
internal fun TagChip(
    label: String,
    selected: Boolean = false,
    onLongClickLabel: String? = null,
    onLongClick: (() -> Unit)? = null,
    badgeDot: Boolean = false,
    badgeDotDescription: String? = null,
    onClick: () -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    var wasSelected by remember { mutableStateOf(selected) }
    val bounceX = remember { Animatable(1f) }
    val bounceY = remember { Animatable(1f) }
    LaunchedEffect(selected, reduced) {
        val newlySelected = selected && !wasSelected
        wasSelected = selected
        if (newlySelected && !reduced) {
            val decel = CubicBezierEasing(0.22f, 0.96f, 0.36f, 1f)
            launch {
                bounceX.animateTo(
                    1f,
                    keyframes {
                        durationMillis = ElymBotMotion.ChipMorphMillis
                        0.93f at 0 using decel
                        1.05f at 230 using FastOutSlowInEasing
                        0.992f at 374 using LinearOutSlowInEasing
                        1f at ElymBotMotion.ChipMorphMillis
                    },
                )
            }
            launch {
                bounceY.animateTo(
                    1f,
                    keyframes {
                        durationMillis = ElymBotMotion.ChipMorphMillis
                        0.93f at 0 using decel
                        0.968f at 230 using FastOutSlowInEasing
                        1.012f at 374 using LinearOutSlowInEasing
                        1f at ElymBotMotion.ChipMorphMillis
                    },
                )
            }
        } else {
            bounceX.snapTo(1f)
            bounceY.snapTo(1f)
        }
    }
    val selectProgress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "TagChip select",
    )
    val pressScale = animateFloatAsState(
        targetValue = if (pressed && !reduced) 0.92f else 1f,
        animationSpec = if (reduced) snap() else tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "TagChip press",
    )
    val t = selectProgress.coerceIn(0f, 1f)
    val corner = (22f - 9f * t).dp
    val bg = androidx.compose.ui.graphics.lerp(SurfaceColor, Accent, t)
    val fg = androidx.compose.ui.graphics.lerp(Muted, AccentInk, t)
    val border = androidx.compose.ui.graphics.lerp(Line, Accent, t)
    val shape = RoundedCornerShape(corner)
    Box(
        Modifier
            .heightIn(min = 48.dp)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClickLabel = onLongClickLabel,
                onLongClick = onLongClick,
            )
            .semantics {
                this.selected = selected
                role = Role.Button
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier
                .height(34.dp)
                .graphicsLayer {
                    val s = pressScale.value
                    scaleX = s * bounceX.value
                    scaleY = s * bounceY.value
                }
                .clip(shape)
                .background(bg, shape)
                .border(1.dp, border, shape)
                .indication(interaction, ripple(bounded = true))
                .padding(horizontal = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Text(label, color = fg, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
            if (badgeDot) {
                UpdateDot(contentDescription = badgeDotDescription, size = 7.dp, pulse = false)
            }
        }
    }
}
