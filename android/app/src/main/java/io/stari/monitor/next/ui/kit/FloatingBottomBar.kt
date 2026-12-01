// Ported from KernelSU Style UI Kit (7467e97), GPL-3.0. See THIRD_PARTY_NOTICES.txt.
// Adapted from compose-miuix-ui example (IosLiquidGlassNavigationBar) — Apache 2.0.

package io.stari.monitor.next.ui.kit

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.EaseOut
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.dropShadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.shadow.Shadow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastRoundToInt
import androidx.compose.ui.util.lerp
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.launch
import io.stari.monitor.next.ui.kit.liquid.InnerShadow
import io.stari.monitor.next.ui.kit.liquid.innerShadow
import io.stari.monitor.next.ui.kit.liquid.lens
import io.stari.monitor.next.ui.kit.liquid.rememberCombinedBackdrop
import io.stari.monitor.next.ui.kit.liquid.vibrancy
import io.stari.monitor.next.ui.kit.miuix.animation.DampedDragAnimation
import io.stari.monitor.next.ui.kit.miuix.animation.InteractiveHighlight
import io.stari.monitor.next.ui.LocalAppDark
import top.yukonga.miuix.kmp.blur.Backdrop
import top.yukonga.miuix.kmp.blur.blur
import top.yukonga.miuix.kmp.blur.drawBackdrop
import top.yukonga.miuix.kmp.blur.highlight.BloomStroke
import top.yukonga.miuix.kmp.blur.highlight.Highlight
import top.yukonga.miuix.kmp.blur.highlight.LightPosition
import top.yukonga.miuix.kmp.blur.highlight.LightSource
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.sensor.rememberDeviceTilt
import top.yukonga.miuix.kmp.theme.MiuixTheme
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sign
import kotlin.math.sin

private val LocalGlassTabScale = staticCompositionLocalOf<(() -> Float)?> { null }
internal val FloatingBarInset = 4.dp
internal val FloatingBarItemSpacing = 1.dp

private val iosIndicatorSpecular: Highlight = Highlight(
    width = 1.dp,
    alpha = 1f,
    style = BloomStroke(
        color = Color.White.copy(alpha = 0.12f),
        innerBlurRadius = 2.0.dp,
        primaryLight = LightSource(
            position = LightPosition(0.5f, -0.3f, -0.05f),
            color = Color.White,
            intensity = 1f,
        ),
        secondaryLight = LightSource(
            position = LightPosition(0.5f, 0.8f, -0.5f),
            color = Color.White,
            intensity = 0.4f,
        ),
        dualPeak = true,
    ),
)

// Mirrors miuix-blur HighlightStyle's LIGHT_REF — keep in sync.
private const val LIGHT_REF_X = 0.5f
private const val LIGHT_REF_Y = 0.7f
private const val DEFAULT_LIGHT_ANGLE = -PI / 2.0
private const val GRAVITY_DIR_THRESHOLD_SQ = 0.01f // |g_xy| > 0.1, ≈ 6° tilt
private const val LIGHT_DIRECTION_STEP = PI / 90.0 // 2°

@Composable
private fun rememberGravityRotatedHighlight(
    direction: State<Double>?,
    extraDegrees: Float,
): State<Highlight> = remember(direction, extraDegrees) {
    val offset = extraDegrees * PI / 180.0
    val style = iosIndicatorSpecular.style as BloomStroke
    derivedStateOf(structuralEqualityPolicy()) {
        val angle = (direction?.value ?: DEFAULT_LIGHT_ANGLE) + offset
        val primary = style.primaryLight
        val position = LightPosition(
            x = LIGHT_REF_X + cos(angle).toFloat(),
            y = LIGHT_REF_Y + sin(angle).toFloat(),
            z = primary.position.z,
        )
        iosIndicatorSpecular.copy(style = style.copy(primaryLight = primary.copy(position = position)))
    }
}

@Composable
private fun rememberGravityDirection(): State<Double> {
    val tilt = rememberDeviceTilt()
    val direction = remember(tilt) { mutableDoubleStateOf(DEFAULT_LIGHT_ANGLE) }
    LaunchedEffect(tilt) {
        snapshotFlow {
            val gravity = tilt.value
            val x = gravity.gravityX.toDouble()
            val y = gravity.gravityY.toDouble()
            if (x * x + y * y > GRAVITY_DIR_THRESHOLD_SQ) atan2(y, x) else DEFAULT_LIGHT_ANGLE
        }.collect { angle ->
            // Keep sensor noise from invalidating the glass draw while the phone is still.
            val difference = abs(angle - direction.doubleValue)
            if (minOf(difference, 2 * PI - difference) >= LIGHT_DIRECTION_STEP) {
                direction.doubleValue = angle
            }
        }
    }
    return direction
}

@Composable
internal fun RowScope.FloatingBottomBarItem(
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit
) {
    val glassScale = LocalGlassTabScale.current
    // The second row only supplies pixels for the selected pill's lens.
    val tabModifier = if (glassScale == null) {
        Modifier.clip(CircleShape).selectable(
            selected = selected,
            interactionSource = null,
            indication = null,
            role = Role.Tab,
            onClick = onClick,
        )
    } else {
        Modifier.clip(CircleShape).graphicsLayer {
            val scale = glassScale()
            scaleX = scale
            scaleY = scale
        }
    }
    Column(
        modifier.fillMaxHeight().weight(1f).then(tabModifier),
        verticalArrangement = Arrangement.spacedBy(FloatingBarItemSpacing, Alignment.CenterVertically),
        horizontalAlignment = Alignment.CenterHorizontally,
        content = content
    )
}

@Composable
internal fun FloatingBottomBar(
    modifier: Modifier = Modifier,
    selectedIndex: () -> Int,
    onSelected: (index: Int) -> Unit,
    backdrop: Backdrop?,
    tabsCount: Int,
    height: Dp,
    dragEnabled: Boolean,
    animate: Boolean,
    content: @Composable RowScope.() -> Unit
) {
    val isBlurEnabled = backdrop != null
    val isInDark = LocalAppDark.current
    val pillShape = CircleShape
    val colors = MiuixTheme.colorScheme
    val accentColor = colors.primary
    val surfaceContainer = colors.surfaceContainer
    val containerColor = if (isBlurEnabled) surfaceContainer.copy(0.4f) else surfaceContainer

    val tabsBackdrop = if (backdrop != null) rememberLayerBackdrop() else null
    val density = LocalDensity.current
    val insetPx = with(density) { FloatingBarInset.roundToPx() }
    val indicatorHeight = with(density) { (height.roundToPx() - 2 * insetPx).toDp() }
    val isLtr = LocalLayoutDirection.current == LayoutDirection.Ltr
    val animationScope = rememberCoroutineScope()

    var tabWidthPx by remember { mutableFloatStateOf(0f) }
    var totalWidthPx by remember { mutableFloatStateOf(0f) }

    val animateGlass = isBlurEnabled && animate
    val offsetAnimation = if (animateGlass && dragEnabled) remember { Animatable(0f) } else null
    val rubberBandPx = with(density) { 4.dp.toPx() }
    val panelOffset by remember(rubberBandPx, offsetAnimation) {
        derivedStateOf {
            if (offsetAnimation == null || totalWidthPx == 0f) {
                0f
            } else {
                val fraction = (offsetAnimation.value / totalWidthPx).fastCoerceIn(-1f, 1f)
                rubberBandPx * fraction.sign * EaseOut.transform(abs(fraction))
            }
        }
    }

    val latestSelected by rememberUpdatedState(selectedIndex)
    val latestOnSelected by rememberUpdatedState(onSelected)

    val dampedDragAnimation = remember(animationScope, tabsCount, isLtr, animate, animateGlass, offsetAnimation, insetPx) {
        DampedDragAnimation(
            animationScope = animationScope,
            initialValue = selectedIndex().toFloat(),
            valueRange = 0f..(tabsCount - 1).toFloat(),
            visibilityThreshold = 0.001f,
            pressedScale = 78f / 56f,
            animate = animate,
            animateGlass = animateGlass,
            canDrag = { offset ->
                if (tabWidthPx == 0f) return@DampedDragAnimation false

                val indicatorX = value * tabWidthPx
                val globalTouchX = if (isLtr) {
                    insetPx + indicatorX + offset.x
                } else {
                    totalWidthPx - insetPx - tabWidthPx - indicatorX + offset.x
                }
                globalTouchX in 0f..totalWidthPx
            },
            onDragStopped = { cancelled ->
                val current = latestSelected()
                val targetIndex = if (cancelled) current else targetValue.fastRoundToInt().fastCoerceIn(0, tabsCount - 1)
                if (targetIndex != current) latestOnSelected(targetIndex)
                else settle(current.toFloat())
                if (offsetAnimation != null) animationScope.launch {
                    offsetAnimation.animateTo(0f, spring(1f, 300f, 0.5f))
                }
            },
            onDrag = { dragAmount ->
                if (tabWidthPx > 0) {
                    updateValue(
                        (targetValue + dragAmount.x / tabWidthPx * if (isLtr) 1f else -1f)
                            .fastCoerceIn(0f, (tabsCount - 1).toFloat())
                    )
                    if (offsetAnimation != null) animationScope.launch {
                        offsetAnimation.snapTo(offsetAnimation.value + dragAmount.x)
                    }
                }
            }
        )
    }

    LaunchedEffect(dampedDragAnimation) {
        snapshotFlow { latestSelected() }.collect { index -> dampedDragAnimation.select(index.toFloat()) }
    }

    val interactiveHighlight = if (animateGlass) remember(dampedDragAnimation, isLtr, insetPx) {
        InteractiveHighlight(
            animationScope = animationScope,
            position = { size ->
                val center = insetPx + (dampedDragAnimation.value + 0.5f) * tabWidthPx
                Offset(
                    (if (isLtr) center else size.width - center) + panelOffset,
                    size.height / 2f
                )
            }
        )
    } else null

    val gravityDirection = if (animateGlass) rememberGravityDirection() else null
    val baseHighlight = if (isBlurEnabled) rememberGravityRotatedHighlight(gravityDirection, extraDegrees = -45f) else null
    val pillHighlight = if (animateGlass) rememberGravityRotatedHighlight(gravityDirection, extraDegrees = 90f) else null

    val combinedBackdrop = if (backdrop != null && tabsBackdrop != null) rememberCombinedBackdrop(backdrop, tabsBackdrop) else null

    Box(
        modifier = modifier,
        contentAlignment = Alignment.CenterStart
    ) {
        Row(
            Modifier.fillMaxWidth().selectableGroup()
                .onGloballyPositioned { coords ->
                    totalWidthPx = coords.size.width.toFloat()
                    val contentWidthPx = totalWidthPx - 2 * insetPx
                    tabWidthPx = (contentWidthPx / tabsCount).coerceAtLeast(0f)
                }
                .graphicsLayer { translationX = panelOffset }
                .dropShadow(
                    shape = pillShape,
                    shadow = Shadow(
                        radius = 10.dp,
                        color = Color.Black,
                        alpha = if (isInDark) 0.2f else 0.1f,
                    ),
                )
                .then(
                    if (backdrop != null) {
                        Modifier.drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                vibrancy()
                                blur(4.dp.toPx(), 4.dp.toPx())
                                lens(
                                    refractionHeight = 24.dp.toPx(),
                                    refractionAmount = 24.dp.toPx(),
                                )
                            },
                            highlight = { baseHighlight?.value?.copy(alpha = 0.75f) },
                            layerBlock = {
                                val width = size.width.coerceAtLeast(1f)
                                val s = lerp(1f, 1f + 16.dp.toPx() / width, dampedDragAnimation.pressProgress)
                                scaleX = s
                                scaleY = s
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                    } else {
                        Modifier.background(containerColor, pillShape)
                    }
                )
                .then(interactiveHighlight?.modifier ?: Modifier)
                .height(height)
                .padding(FloatingBarInset),
            verticalAlignment = Alignment.CenterVertically,
            content = content
        )

        if (backdrop != null && tabsBackdrop != null) {
            CompositionLocalProvider(
                LocalGlassTabScale provides {
                    lerp(1f, 1.2f, dampedDragAnimation.pressProgress)
                }
            ) {
                Row(
                    Modifier.fillMaxWidth()
                        .clearAndSetSemantics {}
                        .alpha(0f)
                        .layerBackdrop(tabsBackdrop)
                        .graphicsLayer { translationX = panelOffset }
                        .drawBackdrop(
                            backdrop = backdrop,
                            shape = { pillShape },
                            effects = {
                                vibrancy()
                                blur(4.dp.toPx(), 4.dp.toPx())
                                lens(
                                    refractionHeight = 24.dp.toPx(),
                                    refractionAmount = 24.dp.toPx(),
                                )
                            },
                            onDrawSurface = { drawRect(containerColor) },
                        )
                        .then(interactiveHighlight?.modifier ?: Modifier)
                        .height(indicatorHeight)
                        .padding(horizontal = FloatingBarInset)
                        .graphicsLayer(colorFilter = ColorFilter.tint(accentColor)),
                    verticalAlignment = Alignment.CenterVertically,
                    content = content
                )
            }
        }

        if (tabWidthPx > 0f) {
            val tabWidthDp = with(density) { tabWidthPx.toDp() }
            if (combinedBackdrop != null) {
                Box(
                    Modifier
                        .padding(horizontal = FloatingBarInset)
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                        }
                        .then(interactiveHighlight?.gestureModifier ?: Modifier)
                        .then(if (dragEnabled) dampedDragAnimation.modifier else Modifier)
                        .drawBackdrop(
                            backdrop = combinedBackdrop,
                            shape = { pillShape },
                            effects = {
                                val progress = dampedDragAnimation.pressProgress
                                lens(
                                    refractionHeight = 10.dp.toPx() * progress,
                                    refractionAmount = 14.dp.toPx() * progress,
                                    depthEffect = true,
                                    chromaticAberration = 0.5f,
                                )
                            },
                            highlight = {
                                val progress = dampedDragAnimation.pressProgress
                                if (progress > 0f) pillHighlight?.value?.copy(alpha = progress) else null
                            },
                            layerBlock = {
                                scaleX = dampedDragAnimation.scaleX
                                scaleY = dampedDragAnimation.scaleY
                                val velocity = dampedDragAnimation.velocity / 10f
                                scaleX /= 1f - (velocity * 0.75f).fastCoerceIn(-0.2f, 0.2f)
                                scaleY *= 1f - (velocity * 0.25f).fastCoerceIn(-0.2f, 0.2f)
                            },
                            onDrawSurface = {
                                val progress = dampedDragAnimation.pressProgress
                                drawRect(
                                    color = if (!isInDark) Color.Black.copy(alpha = 0.1f) else Color.White.copy(alpha = 0.1f),
                                    alpha = 1f - progress,
                                )
                                drawRect(Color.Black.copy(alpha = 0.03f * progress))
                            },
                        )
                        .innerShadow(shape = pillShape) {
                            val progress = dampedDragAnimation.pressProgress
                            if (progress > 0f) InnerShadow(
                                radius = 8.dp * progress,
                                color = Color.Black.copy(alpha = 0.15f),
                                alpha = progress,
                            ) else null
                        }
                        .height(indicatorHeight)
                        .width(tabWidthDp)
                )
            } else {
                Box(
                    Modifier
                        .padding(horizontal = FloatingBarInset)
                        .graphicsLayer {
                            val progressOffset = dampedDragAnimation.value * tabWidthPx
                            translationX = if (isLtr) progressOffset + panelOffset else -progressOffset + panelOffset
                        }
                        .then(if (dragEnabled) dampedDragAnimation.modifier else Modifier)
                        .clip(pillShape)
                        .background(accentColor.copy(alpha = 0.15f), pillShape)
                        .height(indicatorHeight)
                        .width(tabWidthDp)
                )
            }
        }
    }
}
