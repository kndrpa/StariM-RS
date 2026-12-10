package io.stari.monitor.next.ui

import android.app.Activity
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.SideEffect
import androidx.core.view.WindowCompat
import androidx.core.content.edit
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerDefaults
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.saveable.listSaver
import top.yukonga.miuix.kmp.basic.Scaffold
import top.yukonga.miuix.kmp.nav.core.LocalNavTransitionScope
import top.yukonga.miuix.kmp.nav.core.NavDisplay
import top.yukonga.miuix.kmp.nav.core.NavDisplayEffects
import top.yukonga.miuix.kmp.nav.core.NavKey
import top.yukonga.miuix.kmp.nav.core.navBackStackOf
import top.yukonga.miuix.kmp.nav.core.rememberNavSystemCornerRadius
import top.yukonga.miuix.kmp.nav.transition.NavSwipeDirection
import top.yukonga.miuix.kmp.nav.transition.NavTransitions
import top.yukonga.miuix.kmp.utils.PagerGestureNestedScrollConnection
import top.yukonga.miuix.kmp.utils.PagerNavigationSpringSpec
import top.yukonga.miuix.kmp.utils.springAnimateToPage
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import android.view.HapticFeedbackConstants
import android.content.SharedPreferences
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.job

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.view.SoundEffectConstants
import android.content.res.Configuration
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold as MaterialScaffold
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.movableContentOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import io.stari.monitor.next.data.ConnectionStatus
import io.stari.monitor.next.diagnostics.SystemUiModuleStatus
import io.stari.monitor.next.protocol.Monitor
import io.stari.monitor.next.layout.customTextColor
import io.stari.monitor.next.layout.DisplayProfiles
import io.stari.monitor.next.layout.DisplaySlot
import io.stari.monitor.next.systemui.AppPreviewStrip
import kotlinx.coroutines.launch
import top.yukonga.miuix.kmp.theme.MiuixTheme

@Composable
fun NextApp(model: MonitorViewModel) {
    val context = LocalContext.current
    val view = LocalView.current
    val preferences = remember(context) { context.getSharedPreferences("appearance", Context.MODE_PRIVATE) }
    val localSettings by model.localSettings.collectAsStateWithLifecycle()
    val (appearance, homeLayout) = localSettings
    val openBackup = rememberBackupDocuments(model)
    DiagnosticDeliveryHost(model)
    val playClick: () -> Unit = remember(view, appearance.sounds, appearance.haptics) {
        {
            if (appearance.sounds) view.playSoundEffect(SoundEffectConstants.CLICK)
            if (appearance.haptics) view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
        }
    }
    val dark = when (appearance.theme) {
        AppThemeMode.SYSTEM -> isSystemInDarkTheme()
        AppThemeMode.LIGHT -> false
        AppThemeMode.DARK -> true
    }
    val options = appearance
    val density = LocalDensity.current
    val scaledDensity = remember(density, options.scale) {
        Density(density.density * options.scale / 100f, density.fontScale)
    }
    var systemMotion by remember { mutableStateOf(true) }
    androidx.compose.runtime.DisposableEffect(context) {
        val uri = android.provider.Settings.Global.getUriFor(android.provider.Settings.Global.ANIMATOR_DURATION_SCALE)
        fun update() {
            systemMotion = android.provider.Settings.Global.getFloat(context.contentResolver,
                android.provider.Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }
        val observer = AnimatorScaleObserver(::update)
        context.contentResolver.registerContentObserver(uri, false, observer)
        update()
        onDispose { context.contentResolver.unregisterContentObserver(observer) }
    }
    val animatePages = when (options.motion) {
        AppMotion.SYSTEM -> systemMotion
        AppMotion.FULL -> true
        AppMotion.REDUCED -> false
    }
    SideEffect {
        view.isSoundEffectsEnabled = options.sounds
        view.isHapticFeedbackEnabled = options.haptics
        (context as? Activity)?.window?.let { window ->
            WindowCompat.getInsetsController(window, window.decorView).apply {
                isAppearanceLightStatusBars = !dark
                isAppearanceLightNavigationBars = !dark
            }
        }
    }
    CompositionLocalProvider(
        LocalClickSound provides playClick,
        LocalDensity provides scaledDensity,
        LocalAppUiStyle provides options.uiStyle,
        LocalAppDark provides dark,
        LocalAppHaptics provides options.haptics,
    ) {
        StariTheme(options, dark) {
            val currentContent by rememberUpdatedState<@Composable () -> Unit>({
                MonitorApplication(model, options, homeLayout, dark, animatePages, preferences, openBackup)
            })
            // Keep the current tab and navigation stack when switching Scaffold implementations.
            val appContent = remember { movableContentOf { currentContent() } }
            val insets = WindowInsets(0, 0, 0, 0)
            if (options.uiStyle == AppUiStyle.MATERIAL) {
                MaterialScaffold(contentWindowInsets = insets, containerColor = MaterialTheme.colorScheme.background) { padding ->
                    Box(Modifier.padding(padding)) { appContent() }
                }
            } else {
                Scaffold(contentWindowInsets = insets) { appContent() }
            }
        }
    }
}

@Composable
private fun MonitorApplication(
    model: MonitorViewModel,
    options: AppAppearance,
    homeLayout: HomeLayout,
    dark: Boolean,
    animatePages: Boolean,
    preferences: SharedPreferences,
    openBackup: () -> Unit,
) {
    val saveAppearance: (AppAppearance) -> Unit = { model.saveLocal(it, null) }
    val saveHome: (HomeLayout) -> Unit = { model.saveLocal(null, it) }
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    fun openFeedback() {
        try {
            uriHandler.openUri("$GITHUB_REPOSITORY_URL/issues")
        } catch (_: IllegalArgumentException) {
            model.showError("无法打开 GitHub 反馈页面")
        }
    }
    val state = model.state.collectAsStateWithLifecycle()
    val connection by model.connection.collectAsStateWithLifecycle()
    var checkUpdates by remember(preferences) { mutableStateOf(preferences.getBoolean(CHECK_UPDATES_PREF, true)) }
    val releaseUpdate by model.releaseUpdate.collectAsStateWithLifecycle()
    LaunchedEffect(checkUpdates) {
        if (checkUpdates) model.checkForUpdate()
    }
    val preview by model.preview.collectAsStateWithLifecycle()
    val layoutPreview by model.layoutPreview.collectAsStateWithLifecycle()
    val editedSlot by model.editedDisplaySlot.collectAsStateWithLifecycle()
    var previewCharging by rememberSaveable { mutableStateOf(false) }
    val savedConfig by remember(state) {
        derivedStateOf(structuralEqualityPolicy()) { state.value.snapshot?.config }
    }
    val hasCheckpoint by remember(state) {
        derivedStateOf { state.value.snapshot?.configCheckpointAvailable == true }
    }
    val config = preview ?: savedConfig
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    val simulating = preview != null
    val initialPage = remember { if (options.rememberPage) preferences.getInt("last_page", 0).coerceIn(0, AppTabs.lastIndex) else 0 }
    val pager = rememberPagerState(initialPage = initialPage) { AppTabs.size }
    val tab = pager.settledPage
    val previewSlot = if (tab == 1) editedSlot ?: DisplaySlot(landscape) else DisplaySlot(landscape)
    val stripConfig = preview?.takeIf { it.enabled && (if (previewSlot.landscape) it.showLandscape else it.showPortrait) }
    val stripProfile = remember(stripConfig, layoutPreview, previewSlot, previewCharging) {
        stripConfig?.takeUnless { DisplayProfiles.panel(it, previewSlot).mode == Monitor.PanelMode.HIDDEN }?.let { config ->
            val profile = layoutPreview?.takeIf { it.hasProfile() && previewSlot.matches(it) }?.profile
                ?: DisplayProfiles.stored(config, previewSlot)
            DisplayProfiles.resolveCharging(config, profile, previewCharging)
                .takeIf { DisplayProfiles.hasVisibleItems(config, it) }
        }
    }
    val backStack = rememberSaveable(saver = listSaver(
        save = { stack -> stack.map { (it as AppRoute).name } },
        restore = { saved ->
            val routes = AppRoute.entries.associateBy { it.name }
            val restored = saved.mapNotNull(routes::get).ifEmpty { listOf(AppRoute.MAIN) }
            navBackStackOf(*restored.toTypedArray())
        },
    )) { navBackStackOf(AppRoute.MAIN) }
    fun open(route: AppRoute) {
        if (route !in backStack) backStack.add(route)
    }
    fun goBack() {
        if (backStack.size > 1) backStack.removeAt(backStack.lastIndex)
    }
    val atMain = backStack.size == 1
    var bottomBarHeight by remember { mutableIntStateOf(0) }
    var showingSnackbar by remember { mutableStateOf(false) }
    val snackbarBackdrop = rememberAppBackdrop(
        showingSnackbar && options.uiStyle == AppUiStyle.MIUIX,
        MiuixTheme.colorScheme.surface,
    )
    var restartConfirmation by rememberSaveable { mutableStateOf<SystemUiRestart?>(null) }
    var showHomeSystemUiAction by rememberSaveable { mutableStateOf(false) }
    var pendingHomeAction by remember { mutableStateOf<HomeSystemUiAction?>(null) }
    var dismissedHomeAction by remember { mutableStateOf(HomeSystemUiAction.RESTART) }
    val reloadingMonitor by model.reloadingMonitor.collectAsStateWithLifecycle()
    val restartingSystemUi by model.restartingSystemUi.collectAsStateWithLifecycle()
    val module by model.systemUiModule.collectAsStateWithLifecycle()
    val recovery by model.reloadRecovery.collectAsStateWithLifecycle()
    val requestSystemUiRestart = {
        if (!reloadingMonitor && !module.reloading && !restartingSystemUi) restartConfirmation = SystemUiRestart.MANUAL
    }
    var swipeLocks by remember { mutableIntStateOf(0) }
    val lockPageSwipe: (Boolean) -> Unit = remember { { blocked -> swipeLocks += if (blocked) 1 else -1 } }
    val canPage: () -> Boolean = remember { { swipeLocks == 0 } }
    var pageAnimation by remember { mutableStateOf<Job?>(null) }
    var selectedTab by remember { mutableStateOf<Int?>(null) }
    val mainPages = rememberSaveableStateHolder()
    val homeVisible = atMain && tab == 0
    val diagnosticsVisible = backStack.lastOrNull() == AppRoute.DIAGNOSTICS
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val pollModule = diagnosticsVisible || restartingSystemUi || (!simulating &&
        (showHomeSystemUiAction || module.canReload || module.restartSuggested || module.reloading ||
            reloadingMonitor || recovery != null))
    var moduleRefresh by remember { mutableIntStateOf(0) }
    LaunchedEffect(lifecycle, simulating, pollModule, moduleRefresh, connection.connected) {
        if (!simulating || pollModule) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                model.observeSystemUiModule(pollModule, autoReload = !simulating)
            }
        }
    }
    var diagnosticReadingsExpanded by remember(diagnosticsVisible) { mutableStateOf(false) }
    val visibleHomeMetrics = remember(homeVisible, homeLayout) {
        if (homeVisible) homeLayout.visibleMetrics() else emptySet()
    }
    val simulated = previewSamples(preview, stripProfile, visibleHomeMetrics, previewCharging)
    val scope = rememberCoroutineScope()
    val useRail = useAppNavigationRail(options)
    var railExpanded by remember(preferences) { mutableStateOf(preferences.getBoolean("rail_expanded", false)) }
    fun selectTab(index: Int) {
        if (index == (selectedTab ?: pager.currentPage)) return
        pageAnimation?.cancel()
        selectedTab = index
        val animation = scope.launch(start = CoroutineStart.LAZY) {
            try {
                if (animatePages && !useRail) pager.springAnimateToPage(index)
                else pager.scrollToPage(index)
            } finally {
                if (pageAnimation === coroutineContext.job) {
                    selectedTab = null
                    pageAnimation = null
                }
            }
        }
        pageAnimation = animation
        animation.start()
    }
    LaunchedEffect(visibleHomeMetrics, diagnosticsVisible, diagnosticReadingsExpanded, simulating) {
        model.setVisibleReadings(if (simulating) emptySet() else visibleHomeMetrics,
            diagnosticsVisible && diagnosticReadingsExpanded && !simulating)
    }
    LaunchedEffect(tab, options.rememberPage) {
        if (options.rememberPage) preferences.edit { putInt("last_page", tab) }
    }

    val navPadding = appBottomInsets().asPaddingValues().calculateBottomPadding()
    val hasPreviewStrip = stripConfig != null && stripProfile != null
    val topInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Top)
    val swipeBack = when {
        !options.swipeDismiss -> NavSwipeDirection.None
        LocalLayoutDirection.current == LayoutDirection.Rtl -> NavSwipeDirection.RightToLeft
        else -> NavSwipeDirection.LeftToRight
    }
    val appTitle = androidx.compose.ui.res.stringResource(io.stari.monitor.next.R.string.app_name)
    val material = options.uiStyle == AppUiStyle.MATERIAL
    val background = if (material) MaterialTheme.colorScheme.background else MiuixTheme.colorScheme.surface
    val onBackground = if (material) MaterialTheme.colorScheme.onBackground else MiuixTheme.colorScheme.onBackground
    val stripTint = stripConfig?.customTextColor(dark) ?: onBackground.toArgb()
    val horizontalInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)
    val hasFreePreview = remember(stripConfig, stripProfile) {
        stripConfig != null && stripProfile != null && DisplayProfiles.freeItems(stripConfig, stripProfile).isNotEmpty()
    }
    Box(Modifier.fillMaxSize().background(background)) {
        Column(Modifier.fillMaxSize().windowInsetsPadding(horizontalInsets)) {
            if (stripConfig != null && stripProfile != null) {
                AppPreviewStrip(stripConfig, stripProfile, stripTint, dark, simulated, Modifier.windowInsetsPadding(topInsets).fillMaxWidth())
            }
            Box(Modifier.weight(1f).fillMaxWidth().clipToBounds()
                .then(if (hasPreviewStrip) Modifier.consumeWindowInsets(topInsets) else Modifier)) {
                NavDisplay(
                    backStack = backStack,
                    modifier = Modifier.fillMaxSize().captureBackdrop(snackbarBackdrop),
                    onBack = ::goBack,
                    transition = if (animatePages) NavTransitions.MiuixDefault else NavTransitions.None,
                    effects = NavDisplayEffects(cornerClipRadius = rememberNavSystemCornerRadius()),
                ) {
                    // Match KernelSU Style UI Kit's NavDisplay and main-page back dispatch.
                    entry<AppRoute>(contentKey = { it.name }, swipeDismiss = swipeBack) { route ->
                        if (route == AppRoute.MAIN) {
                            NavigationBackHandler(
                                state = rememberNavigationEventState(NavigationEventInfo.None),
                                isBackEnabled = atMain && (selectedTab ?: pager.currentPage) != 0,
                                onBackCompleted = { selectTab(0) },
                            )
                            var contentReady by remember { mutableStateOf(false) }
                            if (!contentReady) {
                                val transitionRunning = LocalNavTransitionScope.current.isRunning
                                LaunchedEffect(transitionRunning) {
                                    if (!transitionRunning) {
                                        withFrameNanos { }
                                        contentReady = true
                                    }
                                }
                            }
                            val backdrop = rememberAppBackdrop(!useRail && !material && when (options.bottomBar) {
                                BottomBarStyle.DOCKED -> options.blurTop
                                BottomBarStyle.FLOATING -> false
                                BottomBarStyle.FROSTED -> true
                            }, background)
                            val previewBadge: @Composable () -> Unit = {
                                if (simulating) Text("模拟数据", fontSize = 11.sp, color = appSecondaryTextColor(),
                                    modifier = Modifier.padding(end = 16.dp, bottom = 4.dp)
                                        .background(background, RoundedCornerShape(6.dp))
                                        .padding(horizontal = 5.dp, vertical = 2.dp))
                            }
                            val bottomBar: @Composable () -> Unit = {
                                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                    if (simulating) Box(Modifier.align(Alignment.End)) { previewBadge() }
                                    AppBottomBar(options,
                                        selectedTab ?: pager.currentPage, ::selectTab, backdrop, animatePages,
                                        modifier = Modifier.onSizeChanged { bottomBarHeight = it.height })
                                }
                            }
                            val pagerContent: @Composable (PaddingValues) -> Unit = { padding ->
                                val pagerMode = options.pageGesture.takeIf { atMain && it != PageGesture.OFF }
                                    ?.let { if (it == PageGesture.CROSS_AXIS && !animatePages) PageGesture.NATIVE else it }
                                val crossAxis = pagerMode == PageGesture.CROSS_AXIS
                                CompositionLocalProvider(
                                    LocalAppBottomPadding provides padding.calculateBottomPadding(),
                                    LocalPageSwipeLock provides lockPageSwipe.takeIf { pagerMode != null },
                                ) {
                                    HorizontalPager(
                                        state = pager,
                                        modifier = Modifier.fillMaxSize().kitPageGestures(pager, pagerMode, canPage)
                                            .captureBackdrop(backdrop),
                                        userScrollEnabled = pagerMode != null && !crossAxis,
                                        pageNestedScrollConnection = if (crossAxis) PagerGestureNestedScrollConnection
                                            else PagerDefaults.pageNestedScrollConnection(pager, Orientation.Horizontal),
                                        flingBehavior = PagerDefaults.flingBehavior(
                                            state = pager,
                                            snapAnimationSpec = if (animatePages) PagerNavigationSpringSpec
                                                else androidx.compose.animation.core.snap(),
                                        ),
                                        beyondViewportPageCount = if (contentReady) 1 else 0,
                                        overscrollEffect = null,
                                    ) { page ->
                                        mainPages.SaveableStateProvider(page) {
                                            if (page == tab || contentReady || pager.isScrollInProgress) AppPage(
                                                if (page == 0) appTitle else AppTabs[page], options,
                                            ) {
                                                when {
                                                    page == 2 -> SettingsPage(
                                                        config = config,
                                                        connection = connection,
                                                        model = model,
                                                        style = options.uiStyle,
                                                        onStyleChange = { saveAppearance(options.copy(uiStyle = it)) },
                                                        onRestartSystemUi = requestSystemUiRestart,
                                                        onOpenAppearance = { open(AppRoute.APPEARANCE) },
                                                        onOpenHomeLayout = { open(AppRoute.HOME_LAYOUT) },
                                                        onOpenDataSources = { open(AppRoute.DATA_SOURCES) },
                                                        onOpenBackup = { open(AppRoute.BACKUP) },
                                                        onOpenDiagnostics = {
                                                            open(AppRoute.DIAGNOSTICS)
                                                            if (connection.connected && !simulating) model.refresh()
                                                        },
                                                        onOpenAbout = { open(AppRoute.ABOUT) },
                                                        checkUpdates = checkUpdates,
                                                        onCheckUpdatesChange = {
                                                            checkUpdates = it
                                                            preferences.edit { putBoolean(CHECK_UPDATES_PREF, it) }
                                                        },
                                                        preview = simulating,
                                                        previewCharging = previewCharging,
                                                        onPreviewChargingChange = { previewCharging = it },
                                                    )
                                                    config == null -> SetupPage(connection, model::retry,
                                                        model::setPreview.takeIf { model.supportsPreview },
                                                        onRestartSystemUi = if (page == 0) requestSystemUiRestart else null,
                                                        onOpenPermissions = if (page == 0) ({ open(AppRoute.PERMISSIONS) }) else null,
                                                    )
                                                    page == 0 -> Dashboard(
                                                        config, state, connection, homeVisible, simulated,
                                                        module = module, reloadNeedsRecovery = recovery != null,
                                                        reloading = reloadingMonitor || module.reloading, restarting = restartingSystemUi,
                                                        previewShowing = preview?.let { stripProfile != null },
                                                        onOpenSystemUiAction = { showHomeSystemUiAction = true },
                                                        dark = dark, layout = homeLayout,
                                                        onOpenPermissions = { open(AppRoute.PERMISSIONS) },
                                                    )
                                                    else -> DisplayPage(config, connection.connected || simulating, model)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                            val insets = WindowInsets(0, 0, 0, 0)
                            if (useRail) {
                                Row(Modifier.fillMaxSize()) {
                                    AppNavigationRail(material, selectedTab ?: pager.currentPage, ::selectTab, railExpanded) {
                                        if (railExpanded != it) {
                                            railExpanded = it
                                            preferences.edit { putBoolean("rail_expanded", it) }
                                        }
                                    }
                                    Column(Modifier.weight(1f).fillMaxSize()) {
                                        Box(Modifier.weight(1f)) {
                                            pagerContent(PaddingValues(bottom = if (simulating) 0.dp else navPadding))
                                        }
                                        if (simulating) Box(Modifier.align(Alignment.End).padding(bottom = navPadding)) {
                                            previewBadge()
                                        }
                                    }
                                }
                            } else if (material) {
                                MaterialScaffold(
                                    bottomBar = bottomBar, contentWindowInsets = insets, content = pagerContent,
                                )
                            } else {
                                Scaffold(bottomBar = bottomBar, contentWindowInsets = insets,
                                    popupHost = {}, content = pagerContent)
                            }
                        } else {
                            NavigationBackHandler(
                                state = rememberNavigationEventState(NavigationEventInfo.None),
                                isBackEnabled = !options.predictiveBack && backStack.lastOrNull() == route,
                                onBackCompleted = ::goBack,
                            )
                            CompositionLocalProvider(LocalAppBottomPadding provides navPadding) {
                                AppPage(route.title, options, onBack = ::goBack,
                                    largeTitle = route == AppRoute.APPEARANCE,
                                    startCollapsed = material && route == AppRoute.APPEARANCE) {
                                    when (route) {
                                        AppRoute.MAIN -> Unit
                                        AppRoute.ABOUT -> AboutPage(
                                            model,
                                            onOpenFeedback = ::openFeedback,
                                            onOpenLicenses = { open(AppRoute.LICENSES) },
                                        )
                                        AppRoute.APPEARANCE -> AppearancePage(options, dark, saveAppearance)
                                        AppRoute.HOME_LAYOUT -> HomeLayoutPage(homeLayout, saveHome)
                                        AppRoute.DATA_SOURCES -> DataSourcesPage(config, connection.connected || simulating, model)
                                        AppRoute.BACKUP -> BackupPage(
                                            model, canBackUpMonitor = connection.connected && !simulating,
                                            canResetMonitor = connection.connected || simulating,
                                            hasCheckpoint = hasCheckpoint, onImport = openBackup,
                                        )
                                        AppRoute.PERMISSIONS -> PermissionsPage(
                                            connection, state, simulating, onRetry = model::retry,
                                            onRestartSystemUi = requestSystemUiRestart,
                                        )
                                        AppRoute.LICENSES -> LicenseListPage(
                                            onOpenProjectLicense = { open(AppRoute.PROJECT_LICENSE) },
                                            onOpenNotices = { open(AppRoute.NOTICES) })
                                        AppRoute.PROJECT_LICENSE, AppRoute.NOTICES ->
                                            LicenseTextPage(thirdParty = route == AppRoute.NOTICES)
                                        AppRoute.DIAGNOSTICS -> {
                                            val diagnosticBusy by model.diagnosticBusy.collectAsStateWithLifecycle()
                                            val captureBusy by model.fpsCaptureBusy.collectAsStateWithLifecycle()
                                            val settings by model.recordingSettings.collectAsStateWithLifecycle()
                                            val incidentAt by model.incidentAt.collectAsStateWithLifecycle()
                                            DiagnosticsPage(
                                                snapshot = rememberDiagnosticSnapshot(state.value, connection, simulating),
                                                module = module, reloading = reloadingMonitor || module.reloading,
                                                restarting = restartingSystemUi,
                                                reloadNeedsRecovery = recovery != null,
                                                readingsExpanded = diagnosticReadingsExpanded,
                                                onReadingsExpanded = { diagnosticReadingsExpanded = it },
                                                loadFpsSummary = model::loadFpsSummary,
                                                settings = settings, incidentAt = incidentAt,
                                                collecting = diagnosticBusy, captureBusy = captureBusy,
                                                onCapture = model::setFpsCapture, onMarkIncident = model::markIncident,
                                                onCopy = {
                                                    model.copyDiagnosticSummary { summary ->
                                                        context.getSystemService(ClipboardManager::class.java)
                                                            .setPrimaryClip(ClipData.newPlainText("Stari 诊断", summary))
                                                    }
                                                },
                                                onExport = { model.diagnostics(share = false) },
                                                onShare = { model.diagnostics(share = true) },
                                                onOpenFeedback = ::openFeedback,
                                                onRestartSystemUi = { restartConfirmation = SystemUiRestart.RECOVERY },
                                                onUseAutomaticFps = { model.change { clearFpsSource() } },
                                                onRefresh = {
                                                    moduleRefresh++
                                                    if (connection.connected) model.refresh()
                                                },
                                                onRetry = model::retry,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
        if (hasFreePreview && stripConfig != null && stripProfile != null) {
            AppPreviewStrip(stripConfig, stripProfile, stripTint, dark, simulated, Modifier.fillMaxWidth(), freePositioned = true)
        }
        OperationSnackbarHost(
            model.operationMessages,
            bottomBarHeight = if (atMain && !useRail) bottomBarHeight else 0,
            backdrop = snackbarBackdrop,
            onVisibilityChanged = { showingSnackbar = it },
            modifier = Modifier.align(Alignment.BottomCenter).windowInsetsPadding(horizontalInsets),
        )
    }
    WindowDialog(
        show = restartConfirmation != null,
        title = "重启 SystemUI",
        summary = "状态栏和导航栏会短暂消失。",
        onDismissRequest = { restartConfirmation = null },
        confirmText = "重启",
        onConfirm = {
            restartConfirmation?.let { model.restartSystemUi(onlyIfRequired = it == SystemUiRestart.RECOVERY) }
            restartConfirmation = null
        },
    )
    val homeAction = homeSystemUiAction(
        simulating, connection.connected, module, recovery != null,
        reloadingMonitor, restartingSystemUi,
    )
    LaunchedEffect(pendingHomeAction) {
        val requestedAction = pendingHomeAction ?: return@LaunchedEffect
        try {
            model.refreshSystemUiModule()
            if (pendingHomeAction != requestedAction) return@LaunchedEffect
            val currentAction = homeSystemUiAction(
                simulating = model.preview.value != null,
                rootConnected = model.connection.value.connected,
                module = model.systemUiModule.value,
                reloadNeedsRecovery = model.reloadRecovery.value != null,
                reloading = model.reloadingMonitor.value,
                restarting = model.restartingSystemUi.value,
            )
            if (requestedAction != currentAction) return@LaunchedEffect
            dismissedHomeAction = requestedAction
            showHomeSystemUiAction = false
            model.restartSystemUi()
        } finally {
            if (pendingHomeAction == requestedAction) pendingHomeAction = null
        }
    }
    val shownHomeAction = if (showHomeSystemUiAction) homeAction else dismissedHomeAction
    WindowDialog(
        show = showHomeSystemUiAction,
        title = shownHomeAction.title,
        summary = shownHomeAction.summary,
        onDismissRequest = {
            dismissedHomeAction = shownHomeAction
            showHomeSystemUiAction = false
            pendingHomeAction = null
        },
        confirmText = shownHomeAction.confirmText,
        confirmEnabled = pendingHomeAction == null,
        dismissText = if (shownHomeAction.confirmText == null) "关闭" else "取消",
        onConfirm = {
            if (showHomeSystemUiAction && homeAction.confirmText != null && pendingHomeAction == null) {
                pendingHomeAction = homeAction
            }
        },
    )
    ReleaseUpdateDialog(
        releaseUpdate.takeUnless { restartConfirmation != null || showHomeSystemUiAction },
        model::dismissReleaseUpdate,
        model::showError,
    )
}

private enum class SystemUiRestart { MANUAL, RECOVERY }

private enum class HomeSystemUiAction(val title: String, val summary: String, val confirmText: String? = null) {
    RESTART("重启 SystemUI", "状态栏和导航栏会短暂消失。", "重启"),
    RESTART_REQUIRED("重启 SystemUI", "框架报告当前模块需要重启。状态栏和导航栏会短暂消失。", "重启"),
    RESTART_RECOVERY("重启 SystemUI", "上次重新加载未完成，可重启系统界面恢复。状态栏和导航栏会短暂消失。", "重启"),
    WAITING_RELOAD("等待自动重载", "监视器就绪后会自动重新加载。"),
    ROOT_UNAVAILABLE("Root 未连接", "连接 Root 后可操作 SystemUI。"),
    RELOADING("正在重新加载监视器", "请等待重新加载完成。"),
    RESTARTING("正在重启 SystemUI", "请等待系统界面恢复。"),
    PREVIEW("应用内预览", "退出预览后可操作 SystemUI。"),
}

private fun homeSystemUiAction(
    simulating: Boolean,
    rootConnected: Boolean,
    module: SystemUiModuleStatus,
    reloadNeedsRecovery: Boolean,
    reloading: Boolean,
    restarting: Boolean,
): HomeSystemUiAction = when {
    simulating -> HomeSystemUiAction.PREVIEW
    reloading || module.reloading -> HomeSystemUiAction.RELOADING
    restarting -> HomeSystemUiAction.RESTARTING
    !rootConnected -> HomeSystemUiAction.ROOT_UNAVAILABLE
    reloadNeedsRecovery -> HomeSystemUiAction.RESTART_RECOVERY
    module.restartSuggested -> HomeSystemUiAction.RESTART_REQUIRED
    module.canReload -> HomeSystemUiAction.WAITING_RELOAD
    else -> HomeSystemUiAction.RESTART
}

private enum class AppRoute(val title: String) : NavKey {
    MAIN(""),
    APPEARANCE("主题设置"), HOME_LAYOUT("首页布局"), DATA_SOURCES("数据来源与校准"),
    BACKUP("备份与恢复"), DIAGNOSTICS("诊断信息"), PERMISSIONS("权限与设备"),
    ABOUT("关于"),
    LICENSES("开源许可"), PROJECT_LICENSE("项目许可证"), NOTICES("第三方许可全文"),
}

private class AnimatorScaleObserver(
    private val update: () -> Unit,
) : android.database.ContentObserver(android.os.Handler(android.os.Looper.getMainLooper())) {
    override fun onChange(selfChange: Boolean) = update()
}

@Composable
internal fun Panel(title: String? = null, content: @Composable ColumnScope.() -> Unit) {
    Card(modifier = Modifier.fillMaxWidth(), insideMargin = PaddingValues(18.dp)) {
        if (title != null) { Text(title, fontSize = 17.sp, fontWeight = FontWeight.SemiBold); Spacer(Modifier.height(10.dp)) }
        content()
    }
}

@Composable
internal fun Hint(text: String) {
    if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) {
        androidx.compose.material3.Text(text, style = MaterialTheme.typography.bodySmall, color = appSecondaryTextColor())
    } else {
        Text(text, fontSize = 13.sp, color = appSecondaryTextColor())
    }
}

@Composable
private fun SetupPage(
    connection: ConnectionStatus,
    retry: () -> Unit,
    onPreviewChange: ((Boolean) -> Unit)?,
    onRestartSystemUi: (() -> Unit)?,
    onOpenPermissions: (() -> Unit)?,
) {
    val horizontalPadding = if (LocalAppUiStyle.current == AppUiStyle.MATERIAL) 16.dp else 20.dp
    LazyColumn(
        modifier = Modifier.appPageScroll(),
        contentPadding = appListPadding(horizontalPadding, 20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        overscrollEffect = appOverscrollEffect(),
    ) {
        if (onOpenPermissions != null) item {
            PreferenceGroup { arrow("权限与设备", onClick = onOpenPermissions) }
        }
        item {
            Panel {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Root 连接", fontSize = 17.sp, fontWeight = FontWeight.SemiBold)
                    Hint(connection.message)
                }
                Spacer(Modifier.height(12.dp))
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    itemVerticalAlignment = Alignment.CenterVertically,
                ) {
                    if (onRestartSystemUi != null) TextButton("重启 SystemUI", onRestartSystemUi)
                    ConnectionActionButton("重试连接", retry, connecting = connection.connecting)
                }
            }
        }
        if (onPreviewChange != null) {
            item {
                PreferenceGroup {
                    switch("应用内预览", checked = false, onCheckedChange = onPreviewChange)
                }
            }
        }
    }
}
