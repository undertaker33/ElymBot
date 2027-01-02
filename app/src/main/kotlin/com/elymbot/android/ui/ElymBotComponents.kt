package com.elymbot.android.ui

import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.verticalDrag
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.ImeAction
import com.elymbot.android.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

internal val GalleryFont = FontFamily(Font(R.font.gallery_song, FontWeight.Bold))

@Composable
internal fun Glyph(id: Int, modifier: Modifier = Modifier, color: Color = Ink) {
    Icon(painterResource(id), null, modifier.size(22.dp), tint = color)
}

@Composable
internal fun RoundAction(
    icon: Int,
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    outlined: Boolean = false,
    enabled: Boolean = true,
    roundedSquare: Boolean = false,
    modifier: Modifier = Modifier,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val scale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.88f else 1f,
        animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "RoundAction press",
    )
    val shape = if (roundedSquare) RoundedCornerShape(16.dp) else CircleShape
    Box(
        modifier
            .graphicsLayer { val s = scale.value; scaleX = s; scaleY = s }
            .size(48.dp)
            .clip(shape)
            .then(if (primary) Modifier.background(Accent) else Modifier)
            .then(if (outlined) Modifier.background(SurfaceColor).border(1.dp, Line, shape) else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                onClickLabel = label,
                onClick = onClick,
            )
            .semanticsLabel(label),
        contentAlignment = Alignment.Center,
    ) {
        Glyph(icon, color = when {
            !enabled -> if (primary) AccentInk.copy(alpha = 0.5f) else Muted.copy(alpha = 0.5f)
            primary -> AccentInk
            outlined -> Accent
            else -> Ink
        })
    }
}

@Composable
internal fun Action(
    label: String,
    onClick: () -> Unit,
    primary: Boolean = false,
    danger: Boolean = false,
    enabled: Boolean = true,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val corner by animateDpAsState(
        targetValue = if (pressed && enabled && !reduced) 14.dp else 24.dp,
        animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "Action corner",
    )
    val scaleX by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.94f else 1f,
        animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Action scaleX",
    )
    val scaleY by animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.96f else 1f,
        animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(560, easing = ElymBotMotion.SpringBouncyEasing),
        label = "Action scaleY",
    )
    val shape = RoundedCornerShape(corner)
    val background = when {
        danger -> Danger
        primary -> Accent
        else -> Soft
    }
    Box(
        Modifier
            .graphicsLayer { this.scaleX = scaleX; this.scaleY = scaleY }
            .heightIn(min = 48.dp)
            .clip(shape)
            .background(background.copy(alpha = if (enabled) 1f else 0.55f))
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 18.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        val color = when {
            danger -> ElymColors.onDanger
            primary -> AccentInk
            else -> Accent
        }
        Text(label, color = color, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@Composable
internal fun Group(content: @Composable ColumnScope.() -> Unit) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        Modifier.fillMaxWidth().clip(shape).background(SurfaceColor).border(1.dp, Line.copy(alpha = 0.85f), shape),
        content = content,
    )
}

@Composable
internal fun Section(
    title: String,
    scopeBadge: (@Composable () -> Unit)? = null,
    helpAction: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(Modifier.padding(bottom = 19.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
        Row(
            Modifier.padding(start = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(title, color = Muted, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            scopeBadge?.invoke()
            if (helpAction != null) HelpIconButton(title, helpAction)
        }
        Group(content)
    }
}

@Composable
internal fun ListRow(
    title: String,
    icon: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    badge: String? = null,
    selected: Boolean = false,
    badgeDot: Boolean = false,
    badgeDotDescription: String? = null,
    helpAction: (() -> Unit)? = null,
    trailing: Boolean = true,
    enabled: Boolean = true,
) {
    val reduced = LocalReducedMotion.current
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val pressScale = animateFloatAsState(
        targetValue = if (pressed && enabled && !reduced) 0.988f else 1f,
        animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(430, easing = ElymBotMotion.SpringSnappyEasing),
        label = "ListRow press",
    )
    if (helpAction != null) {
        Row(
            modifier.fillMaxWidth().heightIn(min = 63.dp).padding(end = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .weight(1f)
                    .heightIn(min = 63.dp)
                    .graphicsLayer { val s = pressScale.value; scaleX = s; scaleY = s }
                    .clickable(
                        interactionSource = interaction,
                        indication = ripple(bounded = true),
                        enabled = enabled,
                        onClick = onClick,
                    )
                    .padding(start = 12.dp, top = 10.dp, end = 4.dp, bottom = 10.dp),
                horizontalArrangement = Arrangement.spacedBy(11.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
                    Icon(painterResource(icon), null, Modifier.size(18.dp), tint = Accent)
                }
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                    Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (!subtitle.isNullOrEmpty()) Text(subtitle, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (badge != null) Badge(badge, selected)
            }
            HelpIconButton(title, helpAction)
            if (trailing) {
                Box(
                    Modifier
                        .size(width = 28.dp, height = 44.dp)
                        .clickable(enabled = enabled, onClick = onClick),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(painterResource(R.drawable.elym_chevron), null, Modifier.size(15.dp), tint = Muted)
                }
            }
        }
        return
    }
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 63.dp)
            .graphicsLayer { val s = pressScale.value; scaleX = s; scaleY = s }
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 12.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(11.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(34.dp).background(Soft, RoundedCornerShape(11.dp)), contentAlignment = Alignment.Center) {
            Icon(painterResource(icon), null, Modifier.size(18.dp), tint = Accent)
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(title, fontSize = 14.sp, fontWeight = FontWeight.Bold, color = Ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (!subtitle.isNullOrEmpty()) Text(subtitle, fontSize = 12.sp, color = Muted, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        if (badgeDot) UpdateDot(contentDescription = badgeDotDescription, pulse = false)
        if (badge != null) Badge(badge, selected)
        if (trailing) Icon(painterResource(R.drawable.elym_chevron), null, Modifier.size(15.dp), tint = Muted)
    }
}

@Composable
internal fun Badge(label: String, success: Boolean = false) {
    Text(
        label, fontSize = 10.sp, fontWeight = FontWeight.Bold,
        color = if (success) ElymColors.success else Accent,
        modifier = Modifier.background(if (success) ElymColors.successBackground else Soft, CircleShape)
            .padding(horizontal = 7.dp, vertical = 4.dp),
    )
}

@Composable
internal fun EmptyMessage(label: String, icon: Int, content: @Composable (() -> Unit)? = null) {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 28.dp, horizontal = 9.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Icon(painterResource(icon), null, Modifier.size(28.dp), tint = Accent)
        Text(label, color = Muted, fontSize = 13.sp)
        content?.invoke()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun Sheet(
    title: String,
    onDismiss: () -> Unit,
    maxContentHeightFraction: Float = 1f,
    deliberateSwipe: Boolean = false,
    canDismiss: Boolean = true,
    opaque: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val reduced = LocalReducedMotion.current
    val sheetState = rememberElymSheetState(deliberateSwipe, reduced, canDismiss)
    val dismiss = { if (canDismiss) onDismiss() }
    val headerDrag = if (deliberateSwipe) Modifier.ignoreUpwardDragWhenExpanded(sheetState) else Modifier
    val scrollBoundary = if (deliberateSwipe) Modifier.nestedScroll(SheetContentFlingBoundary) else Modifier
    val enterScaleX = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0.97f) }
    val enterScaleY = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0.94f) }
    val enterOffsetY = remember { androidx.compose.animation.core.Animatable(if (reduced) 0f else 48f) }
    val enterAlpha = remember { androidx.compose.animation.core.Animatable(if (reduced) 1f else 0f) }
    LaunchedEffect(reduced) {
        if (reduced) {
            enterScaleX.snapTo(1f)
            enterScaleY.snapTo(1f)
            enterOffsetY.snapTo(0f)
            enterAlpha.snapTo(1f)
        } else if (enterScaleY.value != 1f) {
            val decel = androidx.compose.animation.core.CubicBezierEasing(0.18f, 0.96f, 0.32f, 1f)
            val mid = androidx.compose.animation.core.FastOutSlowInEasing
            val end = androidx.compose.animation.core.LinearOutSlowInEasing
            kotlinx.coroutines.coroutineScope {
                launch {
                    enterScaleX.animateTo(
                        1f,
                        androidx.compose.animation.core.keyframes {
                            durationMillis = ElymBotMotion.SheetEnterMillis
                            0.97f at 0 using decel
                            1.004f at 372 using mid
                            0.999f at 520 using end
                            1f at ElymBotMotion.SheetEnterMillis
                        },
                    )
                }
                launch {
                    enterScaleY.animateTo(
                        1f,
                        androidx.compose.animation.core.keyframes {
                            durationMillis = ElymBotMotion.SheetEnterMillis
                            0.94f at 0 using decel
                            1.012f at 372 using mid
                            0.997f at 520 using end
                            1f at ElymBotMotion.SheetEnterMillis
                        },
                    )
                }
                launch {
                    enterOffsetY.animateTo(0f, androidx.compose.animation.core.tween(372, easing = decel))
                }
                launch {
                    enterAlpha.animateTo(1f, androidx.compose.animation.core.tween(280, easing = decel))
                }
            }
        }
    }
    SheetMotion(reduced) {
        ModalBottomSheet(
            onDismissRequest = dismiss, containerColor = if (opaque) SurfaceColor else ElymColors.glassSurface,
            contentColor = Ink, scrimColor = ElymColors.scrim,
            shape = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp),
            sheetState = sheetState,
            dragHandle = {
                val dragging = sheetState.isAnimationRunning && sheetState.targetValue == SheetValue.Hidden
                val handleWidth by animateDpAsState(
                    targetValue = if (dragging && !reduced) 52.dp else 38.dp,
                    animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(430, easing = ElymBotMotion.SpringSnappyEasing),
                    label = "Sheet drag handle width",
                )
                val handleColor by androidx.compose.animation.animateColorAsState(
                    targetValue = if (dragging) Accent else Muted.copy(alpha = 0.34f),
                    animationSpec = if (reduced) snap() else androidx.compose.animation.core.tween(240),
                    label = "Sheet drag handle color",
                )
                Box(headerDrag.padding(top = 12.dp).size(handleWidth, 4.5.dp).background(handleColor, CircleShape))
            },
        ) {
            BackHandler(enabled = reduced, onBack = dismiss)
            val view = LocalView.current
            val lightBars = SurfaceColor.luminance() > 0.5f
            // Material applies its system-bar flags when it creates the sheet's window.
            SideEffect {
                val window = (view.parent as? DialogWindowProvider)?.window
                if (window != null) {
                    val controller = WindowCompat.getInsetsController(window, window.decorView)
                    controller.isAppearanceLightStatusBars = lightBars
                    controller.isAppearanceLightNavigationBars = lightBars
                }
            }
            Column(
                Modifier
                    .graphicsLayer {
                        transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0.5f, 1f)
                        scaleX = if (reduced) 1f else enterScaleX.value
                        scaleY = if (reduced) 1f else enterScaleY.value
                        translationY = if (reduced) 0f else enterOffsetY.value
                        alpha = if (reduced) 1f else enterAlpha.value
                    }
                    .limitSheetContentHeight(maxContentHeightFraction)
                    .padding(horizontal = 18.dp).padding(bottom = 18.dp).imePadding(),
        ) {
                Row(Modifier.fillMaxWidth().then(headerDrag), verticalAlignment = Alignment.CenterVertically) {
                    Text(title, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
                    RoundAction(R.drawable.elym_close, stringResource(R.string.elym_close), dismiss, enabled = canDismiss)
                }
                Column(
                    Modifier.weight(1f, fill = false).then(scrollBoundary).verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content,
                )
            }
        }
    }
}

@Composable
internal fun SheetMotion(reduced: Boolean, content: @Composable () -> Unit) {
    val scope = rememberCoroutineScope()
    val parentScale = scope.coroutineContext[MotionDurationScale]
    val reduceMotion by rememberUpdatedState(reduced)
    val motion = remember(parentScale) {
        object : MotionDurationScale {
            override val scaleFactor: Float
                get() = if (reduceMotion) 0f else parentScale?.scaleFactor ?: 1f
        }
    }
    val recomposer = remember(motion) { Recomposer(scope.coroutineContext + motion) }
    val locals by rememberUpdatedState(currentCompositionLocalContext)
    val latestContent by rememberUpdatedState(content)
    LaunchedEffect(recomposer) { recomposer.runRecomposeAndApplyChanges() }
    DisposableEffect(recomposer) {
        // The modal owns its window and UI nodes. Only its effects need a local motion scale.
        val composition = Composition(ModalEffectApplier(), recomposer)
        composition.setContent { CompositionLocalProvider(locals) { latestContent() } }
        onDispose {
            composition.dispose()
            recomposer.cancel()
        }
    }
}

private class ModalEffectApplier : AbstractApplier<Unit>(Unit) {
    override fun insertTopDown(index: Int, instance: Unit) = Unit
    override fun insertBottomUp(index: Int, instance: Unit) = Unit
    override fun remove(index: Int, count: Int) = Unit
    override fun move(from: Int, to: Int, count: Int) = Unit
    override fun onClear() = Unit
}

private object SheetContentFlingBoundary : NestedScrollConnection {
    override suspend fun onPostFling(consumed: Velocity, available: Velocity): Velocity {
        // Material's settling spring can overshoot the expanded anchor with a child's leftover upward velocity.
        return Velocity(0f, available.y.coerceAtMost(0f))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
private fun Modifier.ignoreUpwardDragWhenExpanded(sheetState: SheetState): Modifier = pointerInput(sheetState) {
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

private fun Modifier.limitSheetContentHeight(fraction: Float): Modifier {
    if (fraction == 1f) return this
    // The height limit belongs inside the sheet. Material positions its swipe anchors using the full window.
    return layout { measurable, constraints ->
        val maxHeight = if (constraints.hasBoundedHeight) {
            (constraints.maxHeight * fraction).toInt().coerceAtLeast(constraints.minHeight)
        } else {
            constraints.maxHeight
        }
        val content = measurable.measure(constraints.copy(maxHeight = maxHeight))
        layout(content.width, content.height) { content.placeRelative(0, 0) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun rememberElymSheetState(deliberateSwipe: Boolean, reduced: Boolean, canDismiss: Boolean): SheetState {
    val startsExpanded = remember { reduced }
    val allowDismiss by rememberUpdatedState(canDismiss)
    val confirmValueChange: (SheetValue) -> Boolean = remember {
        { value -> value != SheetValue.Hidden || allowDismiss }
    }
    if (!deliberateSwipe && !startsExpanded) {
        return rememberModalBottomSheetState(
            skipPartiallyExpanded = true,
            confirmValueChange = confirmValueChange,
        )
    }
    val density = LocalDensity.current
    val positionalThreshold = { with(density) { (if (deliberateSwipe) 112.dp else 56.dp).toPx() } }
    val velocityThreshold = { with(density) { (if (deliberateSwipe) 900.dp else 125.dp).toPx() } }
    return rememberSaveable(
        density,
        deliberateSwipe,
        saver = SheetState.Saver(
            skipPartiallyExpanded = true,
            positionalThreshold = positionalThreshold,
            velocityThreshold = velocityThreshold,
            confirmValueChange = confirmValueChange,
            skipHiddenState = false,
        ),
    ) {
        SheetState(
            skipPartiallyExpanded = true,
            positionalThreshold = positionalThreshold,
            velocityThreshold = velocityThreshold,
            initialValue = if (startsExpanded) SheetValue.Expanded else SheetValue.Hidden,
            confirmValueChange = confirmValueChange,
        )
    }
}

@Composable
internal fun Field(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    hint: String = "",
    multiline: Boolean = false,
    password: Boolean = false,
) {
    Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
        Text(label, color = Ink, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
        Input(value, onChange, hint, Modifier.fillMaxWidth(), multiline, password, label)
    }
}

@Composable
internal fun Input(
    value: String,
    onChange: (String) -> Unit,
    hint: String,
    modifier: Modifier = Modifier,
    multiline: Boolean = false,
    password: Boolean = false,
    label: String = hint,
    compact: Boolean = false,
    send: (() -> Unit)? = null,
) {
    val shape = RoundedCornerShape(if (compact) 17.dp else 11.dp)
    BasicTextField(
        value = value, onValueChange = onChange, singleLine = !multiline, maxLines = if (compact) 5 else Int.MAX_VALUE,
        textStyle = TextStyle(color = Ink, fontSize = 16.sp, lineHeight = 21.sp),
        visualTransformation = if (password) PasswordVisualTransformation() else VisualTransformation.None,
        cursorBrush = SolidColor(Accent),
        keyboardOptions = if (send != null) KeyboardOptions(imeAction = ImeAction.Send) else KeyboardOptions.Default,
        keyboardActions = if (send != null) KeyboardActions(onSend = { send() }) else KeyboardActions.Default,
        modifier = modifier.semanticsLabel(label),
        decorationBox = { field ->
            Box(
                Modifier.fillMaxWidth().heightIn(min = if (multiline && !compact) 75.dp else 48.dp)
                    .background(PaperTop, shape).border(1.dp, Line, shape).padding(11.dp),
                contentAlignment = if (multiline) Alignment.TopStart else Alignment.CenterStart,
            ) {
                if (value.isEmpty()) Text(hint, color = Muted, fontSize = 16.sp)
                field()
            }
        },
    )
}

@Composable
internal fun PersonaImage(
    persona: PersonaCard,
    modifier: Modifier,
    avatar: Boolean = false,
) = PersonaImage(
    rememberBitmap(persona.cover, maxDimension = if (avatar) 256 else 960),
    if (avatar) persona.avatarPosition else persona.coverPosition,
    modifier,
)

@Composable
internal fun PersonaImage(
    custom: ImageBitmap?,
    position: ImagePosition,
    modifier: Modifier,
    onPositionChange: ((ImagePosition) -> Unit)? = null,
) {
    if (custom == null) {
        Box(
            modifier.background(Brush.verticalGradient(listOf(Soft, ElymColors.portraitBase))),
            contentAlignment = Alignment.Center,
        ) {
            Glyph(R.drawable.elym_person, color = ElymColors.onPortrait)
        }
        return
    }
    val sourceSize = IntSize(custom.width, custom.height)
    val latestPosition by rememberUpdatedState(position)
    val latestChange by rememberUpdatedState(onPositionChange)
    val drag = if (onPositionChange == null) Modifier else {
        var frame by remember { mutableStateOf(IntSize.Zero) }
        val fitted = fittedImageSize(sourceSize, Size(frame.width.toFloat(), frame.height.toFloat()))
        val overflowX = if (frame == IntSize.Zero) 0 else fitted.width - frame.width
        val overflowY = if (frame == IntSize.Zero) 0 else fitted.height - frame.height
        val left = stringResource(R.string.elym_crop_move_left)
        val right = stringResource(R.string.elym_crop_move_right)
        val up = stringResource(R.string.elym_crop_move_up)
        val down = stringResource(R.string.elym_crop_move_down)
        fun moveBy(x: Float, y: Float): Boolean {
            val before = latestPosition
            val after = before.moveCrop(x, y)
            if (before == after) return false
            latestChange?.invoke(after)
            return true
        }
        Modifier.onSizeChanged { frame = it }.semantics {
            customActions = buildList {
                if (overflowX > 0) {
                    add(CustomAccessibilityAction(left) { moveBy(0.1f, 0f) })
                    add(CustomAccessibilityAction(right) { moveBy(-0.1f, 0f) })
                }
                if (overflowY > 0) {
                    add(CustomAccessibilityAction(up) { moveBy(0f, 0.1f) })
                    add(CustomAccessibilityAction(down) { moveBy(0f, -0.1f) })
                }
            }
        }.then(if (overflowX > 0 || overflowY > 0) Modifier.pointerInput(overflowX, overflowY) {
            var dragged = latestPosition
            detectDragGestures(onDragStart = { dragged = latestPosition }) { change, amount ->
                change.consume()
                dragged = dragged.moveCrop(
                    if (overflowX > 0) -amount.x / overflowX else 0f,
                    if (overflowY > 0) -amount.y / overflowY else 0f,
                )
                latestChange?.invoke(dragged)
            }
        } else Modifier)
    }
    Canvas(modifier.then(drag).background(Soft)) {
        val fitted = fittedImageSize(sourceSize, size)
        drawImage(
            custom, srcSize = sourceSize,
            dstOffset = IntOffset(
                ((size.width - fitted.width) * position.x).roundToInt(),
                ((size.height - fitted.height) * position.y).roundToInt(),
            ),
            dstSize = fitted,
        )
    }
}

private fun ImagePosition.moveCrop(x: Float, y: Float) =
    ImagePosition((this.x + x).coerceIn(0f, 1f), (this.y + y).coerceIn(0f, 1f))

private fun fittedImageSize(source: IntSize, frame: Size): IntSize {
    val scale = maxOf(frame.width / source.width, frame.height / source.height)
    return IntSize(
        (source.width * scale).roundToInt().coerceAtLeast(1),
        (source.height * scale).roundToInt().coerceAtLeast(1),
    )
}

@Composable
internal fun Photo(uri: Uri, modifier: Modifier = Modifier) {
    val bitmap = rememberBitmap(uri)
    if (bitmap != null) Image(bitmap, stringResource(R.string.elym_attachment), modifier, contentScale = ContentScale.Fit)
}

private object BitmapMemoryCache {
    private val cache: LruCache<String, ImageBitmap> = object : LruCache<String, ImageBitmap>(
        (Runtime.getRuntime().maxMemory() / 8L).coerceIn(16L * 1024L * 1024L, 48L * 1024L * 1024L).toInt(),
    ) {
        override fun sizeOf(key: String, value: ImageBitmap): Int =
            (value.width.toLong() * value.height.toLong() * 4L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }

    fun get(key: String): ImageBitmap? = cache.get(key)

    fun put(key: String, bitmap: ImageBitmap) {
        cache.put(key, bitmap)
    }
}

@Composable
internal fun rememberBitmap(uri: Uri?, maxDimension: Int = 1600): ImageBitmap? {
    if (uri == null) return null
    val context = LocalContext.current
    val cacheKey = remember(uri, maxDimension) { "$uri@$maxDimension" }
    val cached = remember(cacheKey) { BitmapMemoryCache.get(cacheKey) }
    if (cached != null) return cached
    return key(cacheKey, context) {
        val bitmap by produceState<ImageBitmap?>(null) {
            value = withContext(Dispatchers.IO) {
                BitmapMemoryCache.get(cacheKey)?.let { return@withContext it }
                try {
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    context.contentResolver.openInputStream(uri)?.use { stream -> BitmapFactory.decodeStream(stream, null, bounds) }
                    val options = BitmapFactory.Options().apply {
                        while (maxOf(bounds.outWidth, bounds.outHeight) / inSampleSize.coerceAtLeast(1) > maxDimension) {
                            inSampleSize = inSampleSize.coerceAtLeast(1) * 2
                        }
                    }
                    context.contentResolver.openInputStream(uri)?.use { stream ->
                        BitmapFactory.decodeStream(stream, null, options)?.asImageBitmap()?.also { decoded ->
                            decoded.prepareToDraw()
                            BitmapMemoryCache.put(cacheKey, decoded)
                        }
                    }
                } catch (_: java.io.IOException) {
                    null
                } catch (_: SecurityException) {
                    null
                }
            }
        }
        bitmap
    }
}

internal fun issueLabel(issue: UiIssue): Int = when (issue) {
    UiIssue.MainModelMissing -> R.string.elym_main_missing
    UiIssue.VisionModelMissing -> R.string.elym_vision_missing
    UiIssue.VisionCapabilityUnknown -> R.string.elym_vision_unknown
    UiIssue.Authentication -> R.string.elym_auth_error
    UiIssue.Connection -> R.string.elym_connection_error
    UiIssue.ServiceResponse -> R.string.elym_service_response_error
    UiIssue.ServiceRejected -> R.string.elym_service_rejected
    UiIssue.ServiceProtocol -> R.string.elym_service_protocol_error
    UiIssue.TimedOut -> R.string.elym_timed_out
    UiIssue.Busy -> R.string.elym_busy
    UiIssue.OwnedSessions -> R.string.elym_owned_sessions
    UiIssue.InvalidInput -> R.string.elym_invalid_input
    UiIssue.OutputLimit -> R.string.elym_output_limit
    UiIssue.ExecutionLimit -> R.string.elym_execution_limit
    UiIssue.NoCheckpointBoundary -> R.string.elym_command_no_mark_boundary
    UiIssue.ReadOnlyConversation -> R.string.elym_qq_read_only
    UiIssue.Failed -> R.string.elym_failed
}

internal fun Modifier.semanticsLabel(label: String): Modifier = semantics { contentDescription = label }
