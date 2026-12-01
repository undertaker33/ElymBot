package com.elymbot.android.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.keyframes
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.withSaveLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import android.os.Build
import android.view.HapticFeedbackConstants
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.launch
import kotlin.math.abs

private val DockHeight = 66.dp
private val DockVerticalMargin = 10.dp
internal val FloatingNavigationClearance = DockHeight + DockVerticalMargin * 2

internal data class DockDestination(
    val label: Int,
    val icon: Int,
    val badgeDot: Boolean = false,
    val badgeDotDescription: Int? = null,
)

@Composable
internal fun FloatingNavigationDock(
    destinations: List<DockDestination>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    val count = destinations.size
    val reduced = LocalReducedMotion.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val view = LocalView.current
    val select by rememberUpdatedState(onSelect)
    val currentIndex by rememberUpdatedState(selectedIndex)
    var dragPosition by remember { mutableStateOf<Float?>(null) }
    var stretch by remember { mutableFloatStateOf(0f) }
    val dragging = dragPosition != null
    val tabIndex = if (rtl) count - 1 - selectedIndex else selectedIndex
    val restingCenter = (tabIndex + 0.5f) / count
    val center = animateFloatAsState(
        dragPosition ?: restingCenter,
        if (dragging || reduced) snap() else tween(ElymBotMotion.DockSlideMillis, easing = ElymBotMotion.DockSlideEasing),
        label = "Navigation lens position",
    )
    val lift = animateFloatAsState(
        if (dragging) 1f else 0f,
        if (reduced) snap() else tween(320, easing = ElymBotMotion.EaseEffects),
        label = "Navigation lens lift",
    )
    val shape = RoundedCornerShape(32.dp)
    val lensFill = Soft
    val lensRim = ElymColors.glassBorder
    val accent = Accent
    Box(
        modifier
            .padding(horizontal = 12.dp, vertical = DockVerticalMargin)
            .fillMaxWidth()
            .height(DockHeight)
            .shadow(12.dp, shape)
            .clip(shape)
            .background(ElymColors.glassSurface)
            .border(1.dp, lensRim, shape)
            .padding(horizontal = 6.dp, vertical = 5.dp),
    ) {
        Row(
            Modifier
                .fillMaxSize()
                .pointerInput(count, rtl) {
                    val tracker = VelocityTracker()
                    fun positionAt(x: Float): Float = (x / size.width).coerceIn(0.5f / count, 1f - 0.5f / count)
                    fun logicalIndexAt(position: Float): Int {
                        val visualIndex = (position * count).toInt().coerceIn(0, count - 1)
                        return if (rtl) count - 1 - visualIndex else visualIndex
                    }
                    fun tickHaptic() {
                        val code = if (Build.VERSION.SDK_INT >= 34) {
                            HapticFeedbackConstants.SEGMENT_FREQUENT_TICK
                        } else {
                            HapticFeedbackConstants.CLOCK_TICK
                        }
                        view.performHapticFeedback(code)
                    }
                    var lastSnappedIndex = -1
                    detectHorizontalDragGestures(
                        onDragStart = { start ->
                            tracker.resetTracking()
                            val pos = positionAt(start.x)
                            dragPosition = pos
                            stretch = 0f
                            lastSnappedIndex = logicalIndexAt(pos)
                        },
                        onHorizontalDrag = { change, _ ->
                            val pos = positionAt(change.position.x)
                            dragPosition = pos
                            val hoveredIndex = logicalIndexAt(pos)
                            if (hoveredIndex != lastSnappedIndex) {
                                lastSnappedIndex = hoveredIndex
                                tickHaptic()
                            }
                            tracker.addPosition(change.uptimeMillis, change.position)
                            val slotSpeed = abs(tracker.calculateVelocity().x) / (size.width.toFloat() / count)
                            stretch += ((slotSpeed / 25f).coerceAtMost(0.14f) - stretch) * 0.4f
                        },
                        onDragCancel = {
                            dragPosition = null
                            lastSnappedIndex = -1
                        },
                        onDragEnd = {
                            dragPosition?.let { position ->
                                val logicalIndex = logicalIndexAt(position)
                                if (logicalIndex != currentIndex) {
                                    val confirmCode = if (Build.VERSION.SDK_INT >= 30) {
                                        HapticFeedbackConstants.CONFIRM
                                    } else {
                                        HapticFeedbackConstants.CONTEXT_CLICK
                                    }
                                    view.performHapticFeedback(confirmCode)
                                    select(logicalIndex)
                                }
                            }
                            dragPosition = null
                            lastSnappedIndex = -1
                        },
                    )
                }
                .selectableGroup()
                .drawWithCache {
                    val tint = Paint().apply { colorFilter = ColorFilter.tint(accent, BlendMode.SrcIn) }
                    val clip = Path()
                    val tabWidth = size.width / count
                    val spacing = 8.dp.toPx()
                    val lensHeight = (size.height - 6.dp.toPx()).coerceAtLeast(0f)
                    val rimWidth = 1.dp.toPx()
                    onDrawWithContent {
                        val lifted = lift.value
                        val currentCenter = center.value
                        val targetCenter = dragPosition ?: restingCenter
                        val travelStretch = if (dragging || reduced) 0f else (abs(targetCenter - currentCenter) * 0.55f).coerceAtMost(0.16f)
                        val deformation = stretch * lifted + travelStretch
                        val width = ((tabWidth - spacing) * (1 + deformation) + 10.dp.toPx() * lifted)
                            .coerceIn(0f, size.width)
                        val height = (lensHeight + 6.dp.toPx() * lifted - lensHeight * deformation * 0.30f)
                            .coerceIn(0f, size.height)
                        val middle = (currentCenter * size.width).coerceIn(width / 2, size.width - width / 2)
                        val topLeft = Offset(middle - width / 2, (size.height - height) / 2)
                        val bounds = Rect(topLeft, Size(width, height))
                        val radius = CornerRadius(height * 0.48f)
                        drawRoundRect(
                            color = lensFill.copy(alpha = 0.84f - lifted * 0.12f),
                            topLeft = topLeft, size = bounds.size, cornerRadius = radius,
                        )
                        if (lifted > 0f) {
                            drawRoundRect(
                                color = lensRim.copy(alpha = lifted * 0.85f),
                                topLeft = topLeft, size = bounds.size, cornerRadius = radius,
                                style = Stroke(rimWidth),
                            )
                        }
                        drawContent()
                        // Tint only the parts of the existing icon and label pixels inside the lens.
                        clip.rewind()
                        clip.addRoundRect(RoundRect(bounds, radius))
                        clipPath(clip) {
                            drawContext.canvas.withSaveLayer(bounds, tint) { this@onDrawWithContent.drawContent() }
                        }
                    }
                },
        ) {
            destinations.forEachIndexed { index, destination ->
                val isSelected = selectedIndex == index
                val interaction = remember { MutableInteractionSource() }
                val pressed by interaction.collectIsPressedAsState()
                val pressScale = animateFloatAsState(
                    targetValue = if (pressed && !reduced) 0.93f else 1f,
                    animationSpec = if (reduced) snap() else tween(430, easing = ElymBotMotion.SpringSnappyEasing),
                    label = "Dock item press",
                )
                var wasSelected by remember { mutableStateOf(isSelected) }
                val jellyX = remember { Animatable(1f) }
                val jellyY = remember { Animatable(1f) }
                val jellyOffsetY = remember { Animatable(0f) }
                LaunchedEffect(isSelected, reduced) {
                    val newlySelected = isSelected && !wasSelected
                    wasSelected = isSelected
                    if (newlySelected && !reduced) {
                        val decel = CubicBezierEasing(0.22f, 0.88f, 0.36f, 1f)
                        launch {
                            jellyX.animateTo(
                                1f,
                                keyframes {
                                    durationMillis = ElymBotMotion.DockJellyMillis
                                    1f at 0 using decel
                                    1.14f at 186 using FastOutSlowInEasing
                                    0.96f at 372 using FastOutSlowInEasing
                                    1.018f at 508 using LinearOutSlowInEasing
                                    1f at ElymBotMotion.DockJellyMillis
                                },
                            )
                        }
                        launch {
                            jellyY.animateTo(
                                1f,
                                keyframes {
                                    durationMillis = ElymBotMotion.DockJellyMillis
                                    1f at 0 using decel
                                    0.89f at 186 using FastOutSlowInEasing
                                    1.07f at 372 using FastOutSlowInEasing
                                    0.992f at 508 using LinearOutSlowInEasing
                                    1f at ElymBotMotion.DockJellyMillis
                                },
                            )
                        }
                        launch {
                            jellyOffsetY.animateTo(
                                0f,
                                keyframes {
                                    durationMillis = ElymBotMotion.DockJellyMillis
                                    0f at 0 using decel
                                    0f at 186 using FastOutSlowInEasing
                                    -5f at 372 using FastOutSlowInEasing
                                    0f at 508
                                },
                            )
                        }
                    } else {
                        jellyX.snapTo(1f)
                        jellyY.snapTo(1f)
                        jellyOffsetY.snapTo(0f)
                    }
                }
                Box(
                    Modifier
                        .weight(1f)
                        .fillMaxHeight()
                        .graphicsLayer { val s = pressScale.value; scaleX = s; scaleY = s }
                        .selectable(
                            selected = isSelected,
                            interactionSource = interaction,
                            indication = null,
                            role = Role.Tab,
                        ) { if (index != selectedIndex) onSelect(index) },
                    contentAlignment = Alignment.Center,
                ) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterVertically),
                    ) {
                        Glyph(
                            destination.icon,
                            modifier = Modifier.graphicsLayer {
                                scaleX = jellyX.value
                                scaleY = jellyY.value
                                translationY = jellyOffsetY.value
                            },
                            color = Ink,
                        )
                        Text(
                            stringResource(destination.label),
                            color = Ink,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.SemiBold,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (destinations.any { it.badgeDot }) {
            Row(Modifier.fillMaxSize()) {
                destinations.forEach { destination ->
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        if (destination.badgeDot) {
                            UpdateDot(
                                contentDescription = destination.badgeDotDescription?.let { stringResource(it) },
                                modifier = Modifier.align(Alignment.TopCenter).offset(x = 12.dp, y = 5.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}
