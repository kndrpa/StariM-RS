package io.stari.monitor.next.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.add
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.mandatorySystemGestures
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.filled.MenuOpen
import androidx.compose.material.icons.automirrored.filled.ArrowBack as FilledBack
import androidx.compose.material.icons.filled.Menu
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material.icons.rounded.Cottage
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.FlexibleBottomAppBar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.TopAppBar as MaterialTopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.WideNavigationRail
import androidx.compose.material3.WideNavigationRailDefaults
import androidx.compose.material3.WideNavigationRailItem
import androidx.compose.material3.WideNavigationRailValue
import androidx.compose.material3.rememberTopAppBarState
import androidx.compose.material3.rememberWideNavigationRailState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import top.yukonga.miuix.kmp.basic.MiuixScrollBehavior
import top.yukonga.miuix.kmp.basic.Icon as MiuixIcon
import top.yukonga.miuix.kmp.basic.NavigationBar as MiuixNavigationBar
import top.yukonga.miuix.kmp.basic.NavigationBarDisplayMode
import top.yukonga.miuix.kmp.basic.NavigationBarItem as MiuixNavigationBarItem
import top.yukonga.miuix.kmp.basic.NavigationRail
import top.yukonga.miuix.kmp.basic.NavigationRailItem
import top.yukonga.miuix.kmp.basic.NavigationRailValue
import top.yukonga.miuix.kmp.basic.rememberNavigationRailState
import top.yukonga.miuix.kmp.basic.IconButton as MiuixIconButton
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.basic.SmallTopAppBar
import top.yukonga.miuix.kmp.basic.TopAppBar
import top.yukonga.miuix.kmp.blur.LayerBackdrop
import top.yukonga.miuix.kmp.blur.BlendColorEntry
import top.yukonga.miuix.kmp.blur.BlurColors
import top.yukonga.miuix.kmp.blur.layerBackdrop
import top.yukonga.miuix.kmp.blur.rememberLayerBackdrop
import top.yukonga.miuix.kmp.blur.textureBlur
import top.yukonga.miuix.kmp.shader.isRenderEffectSupported
import top.yukonga.miuix.kmp.theme.MiuixTheme
import top.yukonga.miuix.kmp.utils.overScrollVertical
import top.yukonga.miuix.kmp.utils.scrollEndHaptic
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import top.yukonga.miuix.kmp.icon.MiuixIcons
import top.yukonga.miuix.kmp.icon.extended.Back
import io.stari.monitor.next.ui.kit.FloatingBottomBar
import io.stari.monitor.next.ui.kit.FloatingBottomBarItem

internal val LocalAppPagePadding = staticCompositionLocalOf { PaddingValues(0.dp) }
internal val LocalAppBottomPadding = staticCompositionLocalOf { 0.dp }
internal val LocalPageSwipeLock = staticCompositionLocalOf<((Boolean) -> Unit)?> { null }
private val LocalAppScroll = staticCompositionLocalOf<Modifier> { Modifier }
internal val AppTabs = listOf("主页", "状态栏", "设置")

@Composable
internal fun appBottomInsets(gap: Dp = 0.dp): WindowInsets {
    val navigation = WindowInsets.navigationBars
    val gestures = WindowInsets.mandatorySystemGestures
    val bottomGap = WindowInsets(bottom = gap)
    // Some ROMs report only the gesture inset for the bottom system area.
    val insets = if (gap > 0.dp && navigation.getBottom(LocalDensity.current) == 0) {
        gestures.add(bottomGap)
    } else {
        navigation.add(bottomGap).union(gestures)
    }
    return insets.only(WindowInsetsSides.Bottom)
}

internal fun Modifier.lockPageSwipe(lock: ((Boolean) -> Unit)?): Modifier = if (lock == null) this else pointerInput(lock) {
    awaitEachGesture {
        awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        lock(true)
        try {
            do { val event = awaitPointerEvent(PointerEventPass.Final) } while (event.changes.any { it.pressed })
        } finally {
            lock(false)
        }
    }
}

@Composable
internal fun Modifier.appPageScroll(): Modifier =
    if (LocalAppUiStyle.current == AppUiStyle.MIUIX) {
        then(if (LocalAppHaptics.current) Modifier.scrollEndHaptic() else Modifier)
            .overScrollVertical()
            .then(LocalAppScroll.current)
    } else then(LocalAppScroll.current)

@Composable
internal fun appOverscrollEffect() =
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) rememberOverscrollEffect() else null

@Composable
internal fun appListPadding(horizontal: Dp, vertical: Dp): PaddingValues {
    val pagePadding = LocalAppPagePadding.current
    val bottom = LocalAppBottomPadding.current
    // The Scaffold updates its top inset during layout as the app bar collapses.
    return remember(pagePadding, horizontal, vertical, bottom) {
        object : PaddingValues {
            override fun calculateLeftPadding(layoutDirection: LayoutDirection) = horizontal
            override fun calculateRightPadding(layoutDirection: LayoutDirection) = horizontal
            override fun calculateTopPadding() = pagePadding.calculateTopPadding() + vertical
            override fun calculateBottomPadding() = bottom + vertical
        }
    }
}

@Composable
internal fun rememberAppBackdrop(enabled: Boolean, surface: Color): LayerBackdrop? {
    if (!enabled || !isRenderEffectSupported()) return null
    return rememberLayerBackdrop {
        drawRect(surface)
        drawContent()
    }
}

internal fun Modifier.captureBackdrop(backdrop: LayerBackdrop?) =
    if (backdrop == null) this else layerBackdrop(backdrop)

// Adapted from KernelSU Style UI Kit's BlurExt.kt. See THIRD_PARTY_NOTICES.txt.
@Composable
private fun Modifier.kitBarSurface(
    backdrop: LayerBackdrop?,
    color: Color,
): Modifier =
    if (backdrop == null) background(color)
    else textureBlur(backdrop = backdrop, shape = RectangleShape, blurRadius = 25f,
        colors = BlurColors(blendColors = listOf(BlendColorEntry(color = color.copy(alpha = .87f)))))

// Use the same width and aspect ratio thresholds as KernelSU Style UI Kit.
@Composable
internal fun useAppNavigationRail(options: AppAppearance): Boolean {
    val size = LocalWindowInfo.current.containerSize
    val density = LocalResources.current.displayMetrics.density
    val width = size.width / density
    val height = size.height / density
    return (width >= 840f || (width >= 600f && height / width < 1.2f)) && !options.floatingBottomBar
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppNavigationRail(
    material: Boolean,
    selected: Int,
    onSelect: (Int) -> Unit,
    initiallyExpanded: Boolean,
    onExpandedChanged: (Boolean) -> Unit,
) {
    val playClick = LocalClickSound.current
    val insets = WindowInsets.safeDrawing.union(WindowInsets.mandatorySystemGestures)
        .only(WindowInsetsSides.Start + WindowInsetsSides.Vertical)
    fun select(index: Int) {
        if (index != selected) {
            playClick()
            onSelect(index)
        }
    }
    if (material) {
        val state = rememberWideNavigationRailState(
            initialValue = if (initiallyExpanded) WideNavigationRailValue.Expanded else WideNavigationRailValue.Collapsed,
        )
        val scope = rememberCoroutineScope()
        val expanded = state.targetValue == WideNavigationRailValue.Expanded
        LaunchedEffect(expanded) { onExpandedChanged(expanded) }
        WideNavigationRail(
            modifier = Modifier.fillMaxHeight(),
            state = state,
            colors = WideNavigationRailDefaults.colors().copy(
                containerColor = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
            windowInsets = insets,
            contentPadding = PaddingValues(vertical = 20.dp),
            header = {
                IconButton(onClick = {
                    playClick()
                    scope.launch { if (expanded) state.collapse() else state.expand() }
                }, modifier = Modifier.padding(start = 24.dp)) {
                    Icon(if (expanded) Icons.AutoMirrored.Filled.MenuOpen else Icons.Filled.Menu,
                        if (expanded) "收起导航栏" else "展开导航栏")
                }
            },
        ) {
            AppTabs.forEachIndexed { index, title ->
                WideNavigationRailItem(
                    railExpanded = expanded, selected = selected == index, onClick = { select(index) },
                    icon = { Icon(tabIcon(index, true, selected == index), title) },
                    label = { Text(title) },
                )
            }
        }
    } else {
        val state = rememberNavigationRailState(
            initialValue = if (initiallyExpanded) NavigationRailValue.Expanded else NavigationRailValue.Collapsed,
        )
        LaunchedEffect(state.currentValue) { onExpandedChanged(state.isExpanded) }
        NavigationRail(
            modifier = Modifier.windowInsetsPadding(insets),
            state = state,
            color = MiuixTheme.colorScheme.surface,
            expandContentDescription = "展开导航栏",
            collapseContentDescription = "收起导航栏",
        ) {
            AppTabs.forEachIndexed { index, title ->
                NavigationRailItem(
                    selected = selected == index, onClick = { select(index) },
                    icon = tabIcon(index, material = false), label = title,
                )
            }
        }
    }
}

// Bottom bars follow KernelSU Style UI Kit. The monitor adds its third destination and drag option.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun AppBottomBar(
    options: AppAppearance,
    selected: Int,
    onSelect: (Int) -> Unit,
    backdrop: LayerBackdrop?,
    animate: Boolean,
    modifier: Modifier = Modifier,
) {
    val material = options.uiStyle == AppUiStyle.MATERIAL
    val floating = options.floatingBottomBar
    val colors = MiuixTheme.colorScheme
    val playClick = LocalClickSound.current
    val click by rememberUpdatedState<(Int) -> Unit> { index ->
        if (index in AppTabs.indices && index != selected) {
            playClick()
            onSelect(index)
        }
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var draggedTab by remember { mutableIntStateOf(-1) }
    val drag = if (options.dragBar && !floating) Modifier.pointerInput(rtl) {
        fun tabAt(x: Float): Int {
            val fraction = x / size.width
            val progress = if (rtl) 1f - fraction else fraction
            return (progress * AppTabs.size).toInt().coerceIn(AppTabs.indices)
        }
        detectHorizontalDragGestures(
            onDragStart = { draggedTab = tabAt(it.x) },
            onDragCancel = { draggedTab = -1 },
            onDragEnd = {
                click(draggedTab)
                draggedTab = -1
            },
        ) { change, _ -> draggedTab = tabAt(change.position.x) }
    } else Modifier
    val indicated = if (draggedTab in AppTabs.indices) draggedTab else selected
    val barModifier = when {
        material -> Modifier
        floating -> Modifier.windowInsetsPadding(appBottomInsets(options.bottomGap.dp))
        else -> Modifier.kitBarSurface(backdrop, colors.surface).windowInsetsPadding(appBottomInsets())
    }
    Box(
        modifier.fillMaxWidth().then(barModifier),
        contentAlignment = Alignment.Center,
    ) {
        when {
            floating -> FloatingBottomBar(
                modifier = Modifier.padding(horizontal = 12.dp).width(options.bottomWidthDp.dp),
                selectedIndex = { selected },
                onSelected = click,
                backdrop = backdrop,
                tabsCount = AppTabs.size,
                height = options.bottomHeightDp.dp,
                dragEnabled = options.dragBar,
                animate = animate,
            ) {
                AppTabs.forEachIndexed { index, title ->
                    val active = selected == index
                    val showLabel = active || !options.activeLabelOnly
                    FloatingBottomBarItem(selected = active, onClick = { click(index) }) {
                        MiuixIcon(
                            tabIcon(index, material = false),
                            if (showLabel) null else title,
                            modifier = Modifier.size(24.dp),
                            tint = colors.onSurface,
                        )
                        if (showLabel) {
                            Text(
                                title,
                                color = colors.onSurface,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
            }
            material -> FlexibleBottomAppBar(
                modifier = Modifier.fillMaxWidth().then(drag),
                windowInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout)
                    .union(WindowInsets.mandatorySystemGestures.only(WindowInsetsSides.Bottom))
                    .only(WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom),
            ) {
                AppTabs.forEachIndexed { index, title ->
                    NavigationBarItem(
                        selected = indicated == index,
                        onClick = { click(index) },
                        icon = { Icon(tabIcon(index, true, indicated == index), title) },
                        label = { Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        alwaysShowLabel = !options.activeLabelOnly,
                    )
                }
            }
            else -> MiuixNavigationBar(
                modifier = Modifier.fillMaxWidth().then(drag),
                color = Color.Transparent,
                defaultWindowInsetsPadding = false,
                mode = if (options.activeLabelOnly) NavigationBarDisplayMode.IconWithSelectedLabel
                    else NavigationBarDisplayMode.IconAndText,
            ) {
                AppTabs.forEachIndexed { index, title ->
                    MiuixNavigationBarItem(
                        modifier = Modifier.weight(1f),
                        icon = tabIcon(index, material = false),
                        label = title,
                        selected = indicated == index,
                        onClick = { click(index) },
                    )
                }
            }
        }
    }
}

internal fun tabIcon(index: Int, material: Boolean, selected: Boolean = true): ImageVector = when (index) {
    0 -> when {
        !material -> Icons.Rounded.Cottage
        selected -> Icons.Filled.Home
        else -> Icons.Outlined.Home
    }
    1 -> if (!material || selected) Icons.Rounded.Speed else Icons.Outlined.Speed
    else -> when {
        !material -> Icons.Rounded.Settings
        selected -> Icons.Filled.Settings
        else -> Icons.Outlined.Settings
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AppPage(
    title: String,
    options: AppAppearance,
    onBack: (() -> Unit)? = null,
    largeTitle: Boolean = onBack == null,
    startCollapsed: Boolean = false,
    content: @Composable () -> Unit,
) {
    val material = options.uiStyle == AppUiStyle.MATERIAL
    val collapsible = options.collapseTop && largeTitle
    val miuixScroll = if (collapsible && !material) MiuixScrollBehavior() else null
    val materialScroll = if (collapsible && material) TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState()) else null
    if (startCollapsed && materialScroll != null) {
        var initialized by rememberSaveable { mutableStateOf(false) }
        LaunchedEffect(materialScroll) {
            if (!initialized) {
                val state = materialScroll.state
                state.heightOffset = snapshotFlow { state.heightOffsetLimit }.first { it != -Float.MAX_VALUE }
                initialized = true
            }
        }
    }
    val scrollConnection = materialScroll?.nestedScrollConnection ?: miuixScroll?.nestedScrollConnection
    val scroll = remember(scrollConnection) {
        if (scrollConnection == null) Modifier else Modifier.nestedScroll(scrollConnection)
    }
    val colors = MiuixTheme.colorScheme
    val backdrop = rememberAppBackdrop(options.blurTop && !material, colors.surface)
    val background = if (material) MaterialTheme.colorScheme.background else colors.surface
    val playClick = LocalClickSound.current
    val backButton: @Composable () -> Unit = {
        if (onBack != null) {
            val click = { playClick(); onBack() }
            if (material) IconButton(
                onClick = click,
                modifier = if (startCollapsed) Modifier else Modifier.padding(horizontal = 10.dp),
                colors = if (startCollapsed) IconButtonDefaults.iconButtonColors() else IconButtonDefaults.iconButtonColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ),
            ) {
                Icon(if (startCollapsed) Icons.AutoMirrored.Filled.FilledBack else Icons.AutoMirrored.Rounded.ArrowBack, "返回")
            } else MiuixIconButton(onClick = click) {
                val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
                top.yukonga.miuix.kmp.basic.Icon(MiuixIcons.Back, "返回", tint = colors.onBackground,
                    modifier = Modifier.graphicsLayer { if (rtl) scaleX = -1f })
            }
        }
    }
    val body: @Composable (PaddingValues) -> Unit = { padding ->
        Box(Modifier.fillMaxSize().captureBackdrop(backdrop)) {
            CompositionLocalProvider(
                LocalAppPagePadding provides padding,
                LocalAppScroll provides scroll,
                content = content,
            )
        }
    }
    val insets = WindowInsets(0, 0, 0, 0)
    val topInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
    val modifier = Modifier.fillMaxSize()
    if (material) {
        androidx.compose.material3.Scaffold(
            modifier = modifier, containerColor = background, contentWindowInsets = insets,
            topBar = {
                val barColor = if (startCollapsed) MaterialTheme.colorScheme.surface else background
                val barColors = TopAppBarDefaults.topAppBarColors(
                    containerColor = barColor,
                    scrolledContainerColor = barColor,
                )
                if (materialScroll != null) LargeFlexibleTopAppBar(
                    title = { Text(title) }, navigationIcon = backButton, colors = barColors,
                    windowInsets = topInsets, scrollBehavior = materialScroll,
                ) else MaterialTopAppBar(
                    title = { Text(title) }, navigationIcon = backButton, colors = barColors, windowInsets = topInsets,
                )
            },
            content = body,
        )
    } else {
        Scaffold(
            modifier = modifier, containerColor = background, contentWindowInsets = insets, popupHost = {},
            topBar = {
                Box(Modifier.fillMaxWidth().kitBarSurface(backdrop, background).windowInsetsPadding(topInsets)) {
                    if (miuixScroll != null) TopAppBar(
                        title = title, color = Color.Transparent, scrollBehavior = miuixScroll,
                        defaultWindowInsetsPadding = false, navigationIcon = backButton,
                    ) else SmallTopAppBar(
                        title = title, color = Color.Transparent, defaultWindowInsetsPadding = false,
                        navigationIcon = backButton,
                    )
                }
            },
            content = body,
        )
    }
}
