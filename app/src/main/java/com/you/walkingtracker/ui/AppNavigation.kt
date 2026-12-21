package com.you.walkingtracker.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.tracking.LiveSnapshot
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.tracking.TrackingStateHolder
import com.you.walkingtracker.ui.coverage.CoverageScreen
import com.you.walkingtracker.ui.data.DataStorageScreen
import com.you.walkingtracker.ui.detail.WalkDetailScreen
import com.you.walkingtracker.ui.diagnostics.DiagnosticsScreen
import com.you.walkingtracker.ui.heatmap.HeatmapScreen
import com.you.walkingtracker.ui.history.HistoryScreen
import com.you.walkingtracker.ui.live.LiveWalkScreen
import com.you.walkingtracker.ui.live.LiveWalkViewModel
import com.you.walkingtracker.ui.map.MapHubScreen
import com.you.walkingtracker.ui.more.AboutScreen
import com.you.walkingtracker.ui.more.MoreScreen
import com.you.walkingtracker.ui.permissions.PermissionFlowScreen
import com.you.walkingtracker.ui.places.PlacesScreen
import com.you.walkingtracker.ui.settings.HyperOsHelperScreen
import com.you.walkingtracker.ui.settings.SettingsScreen
import com.you.walkingtracker.ui.stats.ReportRecapScreen
import com.you.walkingtracker.ui.stats.StatsScreen
import com.you.walkingtracker.ui.summary.WalkSummaryScreen
import com.you.walkingtracker.ui.theme.LocalAnimationsEnabled
import com.you.walkingtracker.ui.theme.LocalGlowEnabled
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.ui.today.TodayScreen
import com.you.walkingtracker.ui.today.TodayViewModel
import com.you.walkingtracker.util.Formatters
import kotlinx.coroutines.launch

object Routes {
    const val PERMISSIONS = "permissions"
    const val TODAY = "today"
    const val HISTORY = "history"
    const val MAP = "map"
    const val STATS = "stats"
    const val MORE = "more"

    const val LIVE = "live"
    const val SUMMARY = "summary/{walkId}"
    const val DETAIL = "detail/{walkId}"
    const val COVERAGE = "coverage"
    const val HEATMAP = "heatmap"
    const val PLACES = "places"
    const val SETTINGS = "settings"
    const val DIAGNOSTICS = "diagnostics"
    const val DATA_STORAGE = "data_storage"
    const val HYPEROS = "hyperos"
    const val ABOUT = "about"
    const val REPORT = "report"

    fun detail(walkId: Long) = "detail/$walkId"
    fun summary(walkId: Long) = "summary/$walkId"
}

private data class NavTabItem(
    val route: String,
    val label: String,
    val filledIcon: ImageVector,
    val outlinedIcon: ImageVector,
)

private val FIVE_TABS = listOf(
    NavTabItem(Routes.TODAY, "Today", WtIcons.HomeFilled, WtIcons.HomeOutlined),
    NavTabItem(Routes.HISTORY, "History", WtIcons.HistoryFilled, WtIcons.HistoryOutlined),
    NavTabItem(Routes.MAP, "Map", WtIcons.MapFilled, WtIcons.MapOutlined),
    NavTabItem(Routes.STATS, "Stats", WtIcons.StatsFilled, WtIcons.StatsOutlined),
    NavTabItem(Routes.MORE, "More", WtIcons.MoreFilled, WtIcons.MoreOutlined),
)

/**
 * STAGE 2 + v5 Part 3 (10): 5-item floating Clay pill navigation bar with soft glow on the selected tab.
 */
@Composable
fun AppNavigation(
    container: AppContainer,
    openLiveFromShortcut: Boolean = false,
    openWeeklyReport: Boolean = false,
    onConsumedWeeklyReport: () -> Unit = {},
) {
    val tokens = LocalWtColors.current
    val animationsOn = LocalAnimationsEnabled.current
    val settings: Settings? by container.settings.settings.collectAsStateWithLifecycle(initialValue = null)
    val live by TrackingStateHolder.snapshot.collectAsStateWithLifecycle()
    val loaded = settings
    if (loaded == null) {
        Box(Modifier.fillMaxSize().background(tokens.background), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(color = tokens.primary)
        }
        return
    }
    val nav = rememberNavController()
    val scope = rememberCoroutineScope()
    val snackbarHostState = remember { SnackbarHostState() }
    val start = remember { if (loaded.onboardingDone) Routes.TODAY else Routes.PERMISSIONS }
    val backStackEntry by nav.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route
    val showBottomBar = currentRoute in FIVE_TABS.map { it.route }

    LaunchedEffect(openLiveFromShortcut) {
        if (openLiveFromShortcut) {
            nav.navigate(Routes.LIVE) { launchSingleTop = true }
        }
    }

    LaunchedEffect(openWeeklyReport) {
        if (openWeeklyReport) {
            onConsumedWeeklyReport()
            nav.navigate(Routes.REPORT) { launchSingleTop = true }
        }
    }

    LaunchedEffect(live.lastDiscardedMessage) {
        val msg = TrackingStateHolder.consumeLastDiscardedMessage()
        if (msg != null) {
            snackbarHostState.showSnackbar(msg)
        }
    }

    LaunchedEffect(live.lastCompletedWalkId, currentRoute) {
        if (currentRoute != Routes.LIVE && live.lastCompletedWalkId != null) {
            val id = TrackingStateHolder.consumeLastCompletedWalkId()
            if (id != null) {
                nav.navigate(Routes.summary(id)) { launchSingleTop = true }
            }
        }
    }

    val fadeDuration = if (animationsOn) 200 else 0

    Scaffold(
        containerColor = tokens.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.padding(bottom = if (showBottomBar) WtSpacing.ScreenBottomWithNav else WtSpacing.s16),
            )
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(tokens.background)
                .padding(innerPadding),
        ) {
            NavHost(
                navController = nav,
                startDestination = start,
                enterTransition = { fadeIn(tween(fadeDuration)) },
                exitTransition = { fadeOut(tween(fadeDuration)) },
                popEnterTransition = { fadeIn(tween(fadeDuration)) },
                popExitTransition = { fadeOut(tween(fadeDuration)) },
                modifier = Modifier.fillMaxSize(),
            ) {
                composable(Routes.PERMISSIONS) {
                    PermissionFlowScreen(
                        container = container,
                        onDone = {
                            scope.launch {
                                container.settings.setOnboardingDone()
                                container.geofenceManager.syncGeofencesAndActivityTriggers()
                            }
                            if (nav.previousBackStackEntry != null) {
                                nav.popBackStack()
                            } else {
                                nav.navigate(Routes.TODAY) { popUpTo(Routes.PERMISSIONS) { inclusive = true } }
                            }
                        },
                    )
                }
                composable(Routes.TODAY) {
                    val vm: TodayViewModel = viewModel(factory = viewModelFactory { initializer { TodayViewModel(container) } })
                    TodayScreen(
                        viewModel = vm,
                        container = container,
                        onOpenLive = { nav.navigate(Routes.LIVE) { launchSingleTop = true } },
                        onOpenPermissions = { nav.navigate(Routes.PERMISSIONS) { launchSingleTop = true } },
                        onOpenWalkDetail = { id -> nav.navigate(Routes.detail(id)) },
                    )
                }
                composable(Routes.HISTORY) {
                    HistoryScreen(
                        container = container,
                        onOpenWalkDetail = { id -> nav.navigate(Routes.detail(id)) },
                    )
                }
                composable(Routes.MAP) {
                    MapHubScreen(
                        container = container,
                        onStartSuggestedWalk = { nav.navigate(Routes.LIVE) { launchSingleTop = true } },
                    )
                }
                composable(Routes.STATS) {
                    StatsScreen(
                        container = container,
                        onOpenWeeklyReport = { nav.navigate(Routes.REPORT) },
                        onOpenWalkDetail = { id -> nav.navigate(Routes.detail(id)) },
                    )
                }
                composable(Routes.MORE) {
                    MoreScreen(
                        container = container,
                        onOpenPlaces = { nav.navigate(Routes.PLACES) },
                        onOpenSettings = { nav.navigate(Routes.SETTINGS) },
                        onOpenDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) },
                        onOpenDataStorage = { nav.navigate(Routes.DATA_STORAGE) },
                        onOpenHyperOs = { nav.navigate(Routes.HYPEROS) },
                        onOpenAbout = { nav.navigate(Routes.ABOUT) },
                        onOpenWeeklyReport = { nav.navigate(Routes.REPORT) },
                    )
                }
                composable(Routes.REPORT) {
                    ReportRecapScreen(
                        container = container,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.LIVE) {
                    val vm: LiveWalkViewModel = viewModel(factory = viewModelFactory { initializer { LiveWalkViewModel(container) } })
                    LiveWalkScreen(
                        viewModel = vm,
                        onClose = { nav.popBackStack() },
                        onWalkCompleted = { walkId ->
                            nav.navigate(Routes.summary(walkId)) {
                                popUpTo(Routes.LIVE) { inclusive = true }
                            }
                        },
                    )
                }
                composable(
                    route = Routes.SUMMARY,
                    arguments = listOf(navArgument("walkId") { type = NavType.LongType }),
                ) { entry ->
                    val walkId = entry.arguments?.getLong("walkId") ?: 0L
                    WalkSummaryScreen(
                        walkId = walkId,
                        container = container,
                        onDone = {
                            if (!nav.popBackStack()) {
                                nav.navigate(Routes.TODAY)
                            }
                        },
                    )
                }
                composable(
                    route = Routes.DETAIL,
                    arguments = listOf(navArgument("walkId") { type = NavType.LongType }),
                ) { entry ->
                    val walkId = entry.arguments?.getLong("walkId") ?: 0L
                    WalkDetailScreen(
                        walkId = walkId,
                        container = container,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.COVERAGE) {
                    CoverageScreen(
                        container = container,
                        onStartSuggestedWalk = { nav.navigate(Routes.LIVE) { launchSingleTop = true } },
                    )
                }
                composable(Routes.HEATMAP) {
                    HeatmapScreen(container = container)
                }
                composable(Routes.PLACES) {
                    PlacesScreen(
                        container = container,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.SETTINGS) {
                    SettingsScreen(
                        container = container,
                        onOpenHyperOsHelper = { nav.navigate(Routes.HYPEROS) },
                        onOpenDiagnostics = { nav.navigate(Routes.DIAGNOSTICS) },
                        onOpenDataStorage = { nav.navigate(Routes.DATA_STORAGE) },
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.DIAGNOSTICS) {
                    DiagnosticsScreen(
                        container = container,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.DATA_STORAGE) {
                    DataStorageScreen(
                        container = container,
                        onBack = { nav.popBackStack() },
                    )
                }
                composable(Routes.HYPEROS) {
                    HyperOsHelperScreen(onBack = { nav.popBackStack() })
                }
                composable(Routes.ABOUT) {
                    AboutScreen(onBack = { nav.popBackStack() })
                }
            }

            // Floating bottom overlay: persistent "Walking now" banner + floating Clay Nav Pill
            if (showBottomBar) {
                val navBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .padding(
                            start = WtSpacing.NavPillSideMargin,
                            end = WtSpacing.NavPillSideMargin,
                            bottom = navBottomInset + WtSpacing.NavPillBottomMargin,
                        ),
                    verticalArrangement = Arrangement.spacedBy(WtSpacing.s8),
                ) {
                    if (live.isActive) {
                        WalkingNowBanner(
                            live = live,
                            settings = loaded,
                            onClick = { nav.navigate(Routes.LIVE) { launchSingleTop = true } },
                        )
                    }

                    FloatingClayNavPill(
                        currentRoute = currentRoute,
                        onSelectTab = { route ->
                            if (currentRoute != route) {
                                nav.navigate(route) {
                                    popUpTo(Routes.TODAY) { saveState = true }
                                    launchSingleTop = true
                                    restoreState = true
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun WalkingNowBanner(
    live: LiveSnapshot,
    settings: Settings,
    onClick: () -> Unit,
) {
    val tokens = LocalWtColors.current
    val statusText = when (live.state) {
        TrackingState.ARMED -> "Armed · waiting for GPS"
        TrackingState.PAUSED -> if (live.isAutoPaused) "Auto-paused" else "Walk paused"
        TrackingState.FINISHING -> "Saving walk…"
        else -> "Walking now"
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(6.dp, WtShapes.Pill, ambientColor = tokens.primary, spotColor = tokens.primary)
            .clip(WtShapes.Pill)
            .background(tokens.primary, WtShapes.Pill)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = WtSpacing.s16, vertical = WtSpacing.s12),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
            Icon(
                imageVector = WtIcons.Walk,
                contentDescription = null,
                tint = tokens.onPrimary,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = statusText,
                style = WtType.BodyBold,
                color = tokens.onPrimary,
            )
        }
        Text(
            text = "${Formatters.distance(live.distanceM, settings.units)} · ${Formatters.duration(live.movingTimeS)}  ›",
            style = WtType.BodyBold,
            color = tokens.onPrimary,
        )
    }
}

@Composable
private fun FloatingClayNavPill(
    currentRoute: String?,
    onSelectTab: (String) -> Unit,
) {
    val tokens = LocalWtColors.current
    val glowOn = LocalGlowEnabled.current
    val pillShape = RoundedCornerShape(32.dp)
    val brush = remember(tokens) {
        Brush.verticalGradient(listOf(tokens.clayTop, tokens.clayBottom))
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(WtSpacing.NavPillHeight)
            .shadow(
                elevation = 10.dp,
                shape = pillShape,
                ambientColor = tokens.clayShadow,
                spotColor = tokens.clayShadow,
            )
            .clip(pillShape)
            .background(brush, pillShape)
            .border(BorderStroke(1.5.dp, tokens.clayEdgeBottom), pillShape)
            .padding(horizontal = WtSpacing.s8),
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FIVE_TABS.forEach { tab ->
            val selected = currentRoute == tab.route
            val indicatorColor = if (selected) tokens.primarySoft else Color.Transparent
            val contentColor = if (selected) tokens.primary else tokens.onSurfaceMuted
            val selectedGlowModifier = if (selected && glowOn) {
                Modifier
                    .shadow(
                        elevation = 6.dp,
                        shape = WtShapes.Pill,
                        ambientColor = tokens.primary,
                        spotColor = tokens.primary,
                    )
                    .border(BorderStroke(1.dp, tokens.primary.copy(alpha = 0.45f)), WtShapes.Pill)
            } else {
                Modifier
            }

            Row(
                modifier = Modifier
                    .height(48.dp)
                    .then(selectedGlowModifier)
                    .clip(WtShapes.Pill)
                    .background(indicatorColor, WtShapes.Pill)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        role = Role.Tab,
                        onClick = { onSelectTab(tab.route) },
                    )
                    .padding(horizontal = if (selected) WtSpacing.s16 else WtSpacing.s12)
                    .semantics { contentDescription = tab.label },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center,
            ) {
                Icon(
                    imageVector = if (selected) tab.filledIcon else tab.outlinedIcon,
                    contentDescription = tab.label,
                    tint = contentColor,
                    modifier = Modifier.size(22.dp),
                )
                AnimatedVisibility(visible = selected) {
                    Row {
                        Spacer(Modifier.width(WtSpacing.s8))
                        Text(
                            text = tab.label,
                            style = WtType.Label,
                            color = contentColor,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}
