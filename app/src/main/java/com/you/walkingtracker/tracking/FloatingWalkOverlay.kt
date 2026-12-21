package com.you.walkingtracker.tracking

import android.content.BroadcastReceiver
import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings as AndroidSettings
import android.view.Gravity
import android.view.WindowManager
import android.widget.Toast
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import androidx.lifecycle.setViewTreeViewModelStoreOwner
import androidx.savedstate.SavedStateRegistry
import androidx.savedstate.SavedStateRegistryController
import androidx.savedstate.SavedStateRegistryOwner
import androidx.savedstate.setViewTreeSavedStateRegistryOwner
import com.you.walkingtracker.MainActivity
import com.you.walkingtracker.data.OverlayMode
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.Units
import com.you.walkingtracker.ui.theme.LocalAnimationsEnabled
import com.you.walkingtracker.ui.theme.WalkingTrackerTheme
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtShapes
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Formatters
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.roundToInt

/**
 * Pure-Kotlin state machine & formatting helpers for the Floating Walk Overlay (unit-testable on JVM).
 */
enum class OverlayDisplayState {
    COMPACT,
    EXPANDED,
    TUCKED,
    HIDDEN,
}

enum class OverlayServiceCommand {
    NONE,
    PAUSE,
    RESUME,
    STOP,
}

class OverlayControllerState(initial: OverlayDisplayState = OverlayDisplayState.COMPACT) {
    var displayState: OverlayDisplayState = initial
        private set

    /** Long-press ALWAYS tucks the overlay; it NEVER stops, pauses, or discards the walk. */
    fun onLongPress(): OverlayServiceCommand {
        displayState = OverlayDisplayState.TUCKED
        return OverlayServiceCommand.NONE
    }

    /** Tapping the tucked dot/tab restores the compact pill. */
    fun onTapTucked(): OverlayServiceCommand {
        if (displayState == OverlayDisplayState.TUCKED) {
            displayState = OverlayDisplayState.COMPACT
        }
        return OverlayServiceCommand.NONE
    }

    /** Tapping the compact pill or expanded card toggles between COMPACT and EXPANDED. */
    fun onToggleExpand(): OverlayServiceCommand {
        displayState = when (displayState) {
            OverlayDisplayState.COMPACT -> OverlayDisplayState.EXPANDED
            OverlayDisplayState.EXPANDED -> OverlayDisplayState.COMPACT
            OverlayDisplayState.TUCKED -> OverlayDisplayState.COMPACT
            OverlayDisplayState.HIDDEN -> OverlayDisplayState.HIDDEN
        }
        return OverlayServiceCommand.NONE
    }

    fun onAutoCollapse() {
        if (displayState == OverlayDisplayState.EXPANDED) {
            displayState = OverlayDisplayState.COMPACT
        }
    }

    /** Drag-to-bottom hide ONLY hides the overlay for this walk; NEVER stops, pauses, or discards. */
    fun onDragToHide(): OverlayServiceCommand {
        displayState = OverlayDisplayState.HIDDEN
        return OverlayServiceCommand.NONE
    }

    /** Overlay teardown (screen off, permission lost, foregrounded) NEVER stops or pauses the walk. */
    fun onOverlayTeardown(): OverlayServiceCommand = OverlayServiceCommand.NONE

    fun onNewWalkStarted(rememberTucked: Boolean, persistedTucked: Boolean) {
        displayState = if (rememberTucked && persistedTucked) {
            OverlayDisplayState.TUCKED
        } else {
            OverlayDisplayState.COMPACT
        }
    }
}

object FloatingOverlayLogic {
    const val MIN_PACE_SPEED_MPS = 0.5
    const val MIN_PACE_WARNING_MOVING_S = 20L
    const val MAX_EXPAND_HINT_SHOWS = 3

    /**
     * Addendum #8: Compact pill and expanded card ALWAYS read from this single formatter
     * so they can never disagree. Pace displays "--:--" whenever speed < 0.5 m/s.
     */
    fun formatSpeedOrPace(
        speedMps: Double,
        units: Units,
        speedOpt: SpeedUnitOption,
        showLivePace: Boolean,
        isTreadmill: Boolean = false,
    ): String {
        if (isTreadmill && speedMps < 0.1) {
            return if (showLivePace) {
                val suffix = if (units == Units.METRIC) "/km" else "/mi"
                "--:-- $suffix"
            } else {
                "--"
            }
        }
        if (showLivePace) {
            val suffix = if (units == Units.METRIC) "/km" else "/mi"
            if (speedMps < MIN_PACE_SPEED_MPS) return "--:-- $suffix"
            return Formatters.pace(speedMps, units)
        }
        return Formatters.speed(speedMps, units, speedOpt)
    }

    /**
     * Addendum #4: Show the pace-target warning ONLY after moving for >= 20 s, speed > 0,
     * and while actively recording (not waiting, not paused). Never at 0.0 km/h or 0:00.
     */
    fun shouldShowPaceTargetWarning(live: LiveSnapshot): Boolean {
        if (!live.paceTargetEnabled) return false
        if (live.state != TrackingState.RECORDING) return false
        if (live.isWaiting || live.isAutoPaused) return false
        if (live.movingTimeS < MIN_PACE_WARNING_MOVING_S) return false
        if (live.speedMps <= 0.0) return false
        return live.isBelowPaceTarget || live.speedMps < live.paceTargetMps
    }

    /**
     * Clamps centered-horizontal `x` and top-anchored `y` so the overlay stays within screen bounds
     * and never overlaps the display cutout / status bar.
     */
    fun clampPosition(
        x: Int,
        y: Int,
        viewWidthPx: Int,
        viewHeightPx: Int,
        screenWidthPx: Int,
        screenHeightPx: Int,
        safeInsetTopPx: Int,
        safeInsetBottomPx: Int = 48,
    ): Pair<Int, Int> {
        val marginPx = 16
        val maxAbsX = ((screenWidthPx - viewWidthPx) / 2 - marginPx).coerceAtLeast(0)
        val clampedX = x.coerceIn(-maxAbsX, maxAbsX)
        val minY = safeInsetTopPx.coerceAtLeast(16)
        val maxY = (screenHeightPx - viewHeightPx - safeInsetBottomPx).coerceAtLeast(minY)
        val clampedY = y.coerceIn(minY, maxY)
        return clampedX to clampedY
    }

    fun snapBubbleX(currentX: Int, viewWidthPx: Int, screenWidthPx: Int): Int {
        val edge = ((screenWidthPx - viewWidthPx) / 2 - 12).coerceAtLeast(0)
        return if (currentX >= 0) edge else -edge
    }
}

/**
 * Custom LifecycleOwner + SavedStateRegistryOwner + ViewModelStoreOwner for the Service-hosted [ComposeView].
 */
private class OverlayComposeLifecycleOwner : LifecycleOwner, SavedStateRegistryOwner, ViewModelStoreOwner {
    private val lifecycleRegistry = LifecycleRegistry(this)
    private val savedStateController = SavedStateRegistryController.create(this)
    private val store = ViewModelStore()

    override val lifecycle: Lifecycle get() = lifecycleRegistry
    override val savedStateRegistry: SavedStateRegistry get() = savedStateController.savedStateRegistry
    override val viewModelStore: ViewModelStore get() = store

    fun onCreate() {
        savedStateController.performRestore(null)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_CREATE)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_START)
        lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_RESUME)
    }

    fun onDestroy() {
        runCatching {
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_PAUSE)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_STOP)
            lifecycleRegistry.handleLifecycleEvent(Lifecycle.Event.ON_DESTROY)
        }
        store.clear()
    }
}

/**
 * Service-owned Floating Overlay (Island / Bubble).
 *
 * - Long-press TUCKS into a tiny dim dot (Island) or edge tab (Bubble); NEVER stops or pauses the walk.
 * - Drag-to-bottom hides for the current walk with "Walk keeps recording" hint; NEVER stops or pauses the walk.
 * - Removing the overlay view, losing permission, or turning the screen off NEVER stops the service or walk.
 * - Stop requires a 600 ms hold-to-confirm inside the expanded card.
 * - Expanded card is a nearly opaque dark surface (94% alpha, complete 1 dp border, max 316 dp wide, 3 compact rows).
 */
class FloatingWalkOverlay(
    private val serviceContext: Context,
    private val onTogglePaceDisplay: () -> Unit,
    private val onPauseWalk: () -> Unit,
    private val onResumeWalk: () -> Unit = {},
    private val onStopWalk: () -> Unit,
    private val onCycleActivityOverride: () -> Unit = {},
    private val onTuckedStateChanged: (Boolean) -> Unit = {},
    private val onExpandedCardOpened: () -> Unit = {},
    private val onSavePosition: (OverlayMode, Int, Int) -> Unit = { _, _, _ -> },
) {
    private val windowManager = serviceContext.getSystemService(WindowManager::class.java)
    private val powerManager = serviceContext.getSystemService(PowerManager::class.java)
    private val mainHandler = Handler(Looper.getMainLooper())

    private var composeView: ComposeView? = null
    private var lifecycleOwner: OverlayComposeLifecycleOwner? = null
    private var layoutParams: WindowManager.LayoutParams? = null

    private val controller = OverlayControllerState()
    private var displayState by mutableStateOf(OverlayDisplayState.COMPACT)
    private var liveSnapshotState by mutableStateOf(LiveSnapshot())
    private var settingsState by mutableStateOf(Settings())
    private var walkStartRealtimeMs by mutableLongStateOf(0L)
    private var lastStateUpdateMs = 0L
    private var isScreenInteractive = true
    private var receiverRegistered = false
    private var configCallbackRegistered = false

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_SCREEN_ON -> {
                    isScreenInteractive = true
                    refreshVisibility()
                }
                Intent.ACTION_SCREEN_OFF -> {
                    isScreenInteractive = false
                    controller.onOverlayTeardown()
                    postRemoveOverlayView()
                }
            }
        }
    }

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            mainHandler.post { reanchorForCurrentScreen() }
        }

        override fun onLowMemory() = Unit
    }

    init {
        isScreenInteractive = powerManager?.isInteractive != false
        runCatching {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            serviceContext.registerReceiver(screenReceiver, filter)
            receiverRegistered = true
        }
        runCatching {
            serviceContext.registerComponentCallbacks(configCallbacks)
            configCallbackRegistered = true
        }
    }

    fun onNewWalkStarted(settings: Settings = settingsState) {
        controller.onNewWalkStarted(settings.overlayRememberTucked, settings.overlayTucked)
        displayState = controller.displayState
        walkStartRealtimeMs = System.currentTimeMillis()
    }

    /** Called from TrackingService while active; throttled to 1 Hz and skipped when overlay is not visible. */
    fun update(snapshot: LiveSnapshot, settings: Settings) {
        isScreenInteractive = powerManager?.isInteractive != false
        settingsState = settings
        val shouldShow = isScreenInteractive &&
            displayState != OverlayDisplayState.HIDDEN &&
            settings.overlayEnabled &&
            !TrackingStateHolder.isAppInForeground.value &&
            (snapshot.state == TrackingState.RECORDING || snapshot.state == TrackingState.PAUSED) &&
            AndroidSettings.canDrawOverlays(serviceContext)
        if (!shouldShow) {
            if (composeView != null) {
                controller.onOverlayTeardown()
                postRemoveOverlayView()
            }
            return
        }
        val nowMs = System.currentTimeMillis()
        if (composeView == null || nowMs - lastStateUpdateMs >= 950L || snapshot.state != liveSnapshotState.state) {
            lastStateUpdateMs = nowMs
            liveSnapshotState = snapshot
        }
        ensureOverlayAttached()
    }

    private fun shouldShowOverlay(): Boolean {
        if (displayState == OverlayDisplayState.HIDDEN) return false
        if (!isScreenInteractive) return false
        if (!settingsState.overlayEnabled) return false
        if (!AndroidSettings.canDrawOverlays(serviceContext)) return false
        if (TrackingStateHolder.isAppInForeground.value) return false
        return liveSnapshotState.state == TrackingState.RECORDING || liveSnapshotState.state == TrackingState.PAUSED
    }

    private fun refreshVisibility() {
        if (shouldShowOverlay()) {
            ensureOverlayAttached()
        } else {
            controller.onOverlayTeardown()
            postRemoveOverlayView()
        }
    }

    private fun computeCutoutSafeTopPx(): Int {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val metrics = windowManager?.currentWindowMetrics ?: return 28
            val cutout = metrics.windowInsets.displayCutout
            if (cutout != null && cutout.safeInsetTop > 0) {
                return (cutout.safeInsetTop + 8).coerceAtLeast(24)
            }
        }
        val statusResId = serviceContext.resources.getIdentifier("status_bar_height", "dimen", "android")
        val statusBarPx = if (statusResId > 0) serviceContext.resources.getDimensionPixelSize(statusResId) else 48
        return (statusBarPx + 8).coerceAtLeast(24)
    }

    private fun getScreenSizePx(): Pair<Int, Int> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val b = windowManager?.currentWindowMetrics?.bounds
            (b?.width() ?: 1080) to (b?.height() ?: 2400)
        } else {
            val dm = serviceContext.resources.displayMetrics
            dm.widthPixels to dm.heightPixels
        }
    }

    private fun reanchorForCurrentScreen() {
        val view = composeView ?: return
        val lp = layoutParams ?: return
        val wm = windowManager ?: return
        val (sw, sh) = getScreenSizePx()
        val safeTop = computeCutoutSafeTopPx()
        val (cx, cy) = FloatingOverlayLogic.clampPosition(
            x = lp.x,
            y = lp.y,
            viewWidthPx = view.width.coerceAtLeast(180),
            viewHeightPx = view.height.coerceAtLeast(80),
            screenWidthPx = sw,
            screenHeightPx = sh,
            safeInsetTopPx = safeTop,
        )
        lp.x = cx
        lp.y = cy
        runCatching { wm.updateViewLayout(view, lp) }
    }

    private fun ensureOverlayAttached() {
        if (composeView != null) return
        val wm = windowManager ?: return

        val mode = settingsState.overlayMode
        val (sw, sh) = getScreenSizePx()
        val safeTop = computeCutoutSafeTopPx()
        val savedX = if (mode == OverlayMode.ISLAND) {
            settingsState.overlayIslandX
        } else if (settingsState.overlayBubbleX != Int.MIN_VALUE) {
            settingsState.overlayBubbleX
        } else {
            sw / 2 - 110
        }
        val savedY = if (mode == OverlayMode.ISLAND) {
            if (settingsState.overlayIslandY >= 0) settingsState.overlayIslandY else safeTop
        } else {
            if (settingsState.overlayBubbleY >= 0) settingsState.overlayBubbleY else (safeTop + 180)
        }
        val (initX, initY) = FloatingOverlayLogic.clampPosition(
            x = savedX,
            y = savedY,
            viewWidthPx = 240,
            viewHeightPx = 100,
            screenWidthPx = sw,
            screenHeightPx = sh,
            safeInsetTopPx = safeTop,
        )

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.CENTER_HORIZONTAL
            x = initX
            y = initY
        }
        layoutParams = params

        val owner = OverlayComposeLifecycleOwner().also { it.onCreate() }
        lifecycleOwner = owner

        val view = ComposeView(serviceContext).apply {
            setViewTreeLifecycleOwner(owner)
            setViewTreeSavedStateRegistryOwner(owner)
            setViewTreeViewModelStoreOwner(owner)
            setContent {
                WalkingTrackerTheme(
                    darkTheme = true,
                    useSystemColors = false,
                    glowEffects = settingsState.glowEffects,
                ) {
                    FloatingOverlayContent(
                        live = liveSnapshotState,
                        settings = settingsState,
                        displayState = displayState,
                        walkStartMs = walkStartRealtimeMs,
                        onToggleExpand = {
                            controller.onToggleExpand()
                            displayState = controller.displayState
                            if (displayState == OverlayDisplayState.EXPANDED) {
                                onExpandedCardOpened()
                                // Center expanded card under cutout so it never clips off-screen
                                val lp = this@FloatingWalkOverlay.layoutParams
                                if (lp != null && settingsState.overlayMode == OverlayMode.ISLAND) {
                                    lp.x = 0
                                    runCatching { wm.updateViewLayout(this@apply, lp) }
                                }
                            }
                        },
                        onAutoCollapse = {
                            controller.onAutoCollapse()
                            displayState = controller.displayState
                        },
                        onLongPressTuck = {
                            // NEVER stops, pauses, or tears down the walk!
                            controller.onLongPress()
                            displayState = controller.displayState
                            onTuckedStateChanged(true)
                            val lp = this@FloatingWalkOverlay.layoutParams
                            if (lp != null) {
                                val (curW, _) = getScreenSizePx()
                                if (settingsState.overlayMode == OverlayMode.ISLAND) {
                                    lp.x = 0
                                    lp.y = computeCutoutSafeTopPx()
                                } else {
                                    lp.x = FloatingOverlayLogic.snapBubbleX(lp.x, 48, curW)
                                }
                                runCatching { wm.updateViewLayout(this@apply, lp) }
                            }
                        },
                        onTapTucked = {
                            controller.onTapTucked()
                            displayState = controller.displayState
                            onTuckedStateChanged(false)
                        },
                        onDrag = { dx, dy ->
                            val lp = this@FloatingWalkOverlay.layoutParams ?: return@FloatingOverlayContent
                            val (curW, curH) = getScreenSizePx()
                            val safeTopPx = computeCutoutSafeTopPx()
                            val (nx, ny) = FloatingOverlayLogic.clampPosition(
                                x = lp.x + dx.roundToInt(),
                                y = lp.y + dy.roundToInt(),
                                viewWidthPx = this@apply.width.coerceAtLeast(160),
                                viewHeightPx = this@apply.height.coerceAtLeast(64),
                                screenWidthPx = curW,
                                screenHeightPx = curH,
                                safeInsetTopPx = safeTopPx,
                                safeInsetBottomPx = 24,
                            )
                            lp.x = nx
                            lp.y = ny
                            runCatching { wm.updateViewLayout(this@apply, lp) }
                        },
                        onDragEnd = {
                            val lp = this@FloatingWalkOverlay.layoutParams ?: return@FloatingOverlayContent
                            val (curW, curH) = getScreenSizePx()
                            // Drag near bottom edge hides overlay for current walk ONLY (never stops walk!)
                            if (lp.y >= curH - 220) {
                                controller.onDragToHide()
                                displayState = controller.displayState
                                postRemoveOverlayView()
                                mainHandler.post {
                                    Toast.makeText(serviceContext, "Walk keeps recording", Toast.LENGTH_SHORT).show()
                                }
                                return@FloatingOverlayContent
                            }
                            if (settingsState.overlayMode == OverlayMode.BUBBLE) {
                                lp.x = FloatingOverlayLogic.snapBubbleX(lp.x, this@apply.width.coerceAtLeast(120), curW)
                                runCatching { wm.updateViewLayout(this@apply, lp) }
                            }
                            onSavePosition(settingsState.overlayMode, lp.x, lp.y)
                        },
                        onTogglePace = onTogglePaceDisplay,
                        onPause = onPauseWalk,
                        onResume = onResumeWalk,
                        onStopConfirmed = onStopWalk,
                        onCycleActivity = onCycleActivityOverride,
                        onOpenApp = {
                            val intent = Intent(serviceContext, MainActivity::class.java).apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                            }
                            runCatching { serviceContext.startActivity(intent) }
                        },
                    )
                }
            }
        }

        runCatching {
            wm.addView(view, params)
            composeView = view
        }.onFailure {
            owner.onDestroy()
            lifecycleOwner = null
        }
    }

    /**
     * Posts detachment onto the main Looper so it NEVER runs synchronously inside Compose's
     * pointerInput / gesture dispatch frame (fixing the crash that previously killed TrackingService).
     */
    private fun postRemoveOverlayView() {
        mainHandler.post { removeOverlayViewNow() }
    }

    private fun removeOverlayViewNow() {
        val view = composeView ?: return
        composeView = null
        runCatching { windowManager?.removeView(view) }
        lifecycleOwner?.onDestroy()
        lifecycleOwner = null
    }

    fun destroy() {
        controller.onOverlayTeardown()
        removeOverlayViewNow()
        if (receiverRegistered) {
            runCatching { serviceContext.unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        if (configCallbackRegistered) {
            runCatching { serviceContext.unregisterComponentCallbacks(configCallbacks) }
            configCallbackRegistered = false
        }
    }
}

@Composable
private fun FloatingOverlayContent(
    live: LiveSnapshot,
    settings: Settings,
    displayState: OverlayDisplayState,
    walkStartMs: Long,
    onToggleExpand: () -> Unit,
    onAutoCollapse: () -> Unit,
    onLongPressTuck: () -> Unit,
    onTapTucked: () -> Unit,
    onDrag: (Float, Float) -> Unit,
    onDragEnd: () -> Unit,
    onTogglePace: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onStopConfirmed: () -> Unit,
    onCycleActivity: () -> Unit,
    onOpenApp: () -> Unit,
) {
    val animationsOn = LocalAnimationsEnabled.current
    val configuration = LocalConfiguration.current
    val maxCompactWidthDp = (configuration.screenWidthDp * 0.58f).dp.coerceIn(176.dp, 224.dp)

    var showStartBanner by remember(walkStartMs) {
        mutableStateOf(System.currentTimeMillis() - walkStartMs < 2_500L)
    }
    LaunchedEffect(walkStartMs) {
        if (showStartBanner) {
            delay(2_000L)
            showStartBanner = false
        }
    }

    // Auto-collapse expanded card after 5 s
    LaunchedEffect(displayState) {
        if (displayState == OverlayDisplayState.EXPANDED) {
            delay(5_000L)
            onAutoCollapse()
        }
    }

    val units: Units = settings.units
    val scale = settings.overlaySizeScale.coerceIn(0.85f, 1.25f)
    val compactOpacity = settings.overlayOpacity.coerceIn(0.85f, 0.95f)
    val isPaused = live.state == TrackingState.PAUSED
    val showPaceWarning = FloatingOverlayLogic.shouldShowPaceTargetWarning(live)

    // Unified speed / pace readout shared by BOTH compact pill and expanded card (Addendum #8 + Part 5: pace default in RUN)
    val effectiveShowPace = settings.showLivePace || live.isRunning
    val speedOrPaceText = FloatingOverlayLogic.formatSpeedOrPace(
        speedMps = live.speedMps,
        units = units,
        speedOpt = settings.speedUnitOption,
        showLivePace = effectiveShowPace,
        isTreadmill = live.isTreadmill,
    )
    val durationText = Formatters.duration(live.movingTimeS)
    val tabularStyle = WtType.Label.copy(fontFeatureSettings = "tnum")

    // TUCKED STATE: tiny dim dot (Island) or small edge tab (Bubble) — tap restores!
    if (displayState == OverlayDisplayState.TUCKED) {
        Box(
            modifier = Modifier
                .size(if (settings.overlayMode == OverlayMode.ISLAND) 36.dp else 44.dp)
                .clickable(role = Role.Button, onClick = onTapTucked)
                .semantics { contentDescription = "Restore WalkingTracker overlay" },
            contentAlignment = Alignment.Center,
        ) {
            if (settings.overlayMode == OverlayMode.ISLAND) {
                Box(
                    modifier = Modifier
                        .size(11.dp)
                        .clip(CircleShape)
                        .background(
                            when {
                                isPaused -> Color(0xFFF59E0B).copy(alpha = 0.65f)
                                live.isWaiting -> Color(0xFFF59E0B).copy(alpha = 0.65f)
                                else -> Color(0xFF5BD19A).copy(alpha = 0.65f)
                            },
                            CircleShape,
                        )
                        .border(1.dp, Color.White.copy(alpha = 0.30f), CircleShape),
                )
            } else {
                Box(
                    modifier = Modifier
                        .width(12.dp)
                        .height(42.dp)
                        .clip(WtShapes.Pill)
                        .background(Color(0xFF14181C).copy(alpha = 0.80f), WtShapes.Pill)
                        .border(1.dp, Color(0xFF5BD19A).copy(alpha = 0.55f), WtShapes.Pill),
                )
            }
        }
        return
    }

    // Soft pulse for pace-target alert (only when showPaceWarning is true AND animations enabled)
    val pulseAlpha = if (showPaceWarning && animationsOn) {
        val pulseTransition = rememberInfiniteTransition(label = "overlay_pulse")
        val a by pulseTransition.animateFloat(
            initialValue = 0.45f,
            targetValue = 0.95f,
            animationSpec = infiniteRepeatable(tween(700), RepeatMode.Reverse),
            label = "amber_pulse",
        )
        a
    } else if (showPaceWarning) {
        0.85f
    } else {
        1f
    }

    val isExpanded = displayState == OverlayDisplayState.EXPANDED
    val shape = when {
        isExpanded -> RoundedCornerShape(24.dp)
        settings.overlayMode == OverlayMode.BUBBLE -> CircleShape
        else -> WtShapes.Pill
    }

    // Addendum #3: Complete, even 1 dp outline (soft full-outline glow on alerts — never clipped corners!)
    val borderColor = when {
        live.activeFlashIsGold -> Color(0xFFFFD700)
        live.activeFlashIsArrival -> Color(0xFF5BD19A)
        showPaceWarning -> Color(0xFFF59E0B).copy(alpha = pulseAlpha)
        live.isWaiting || isPaused -> Color(0xFFF59E0B).copy(alpha = 0.85f)
        else -> Color.White.copy(alpha = 0.24f)
    }

    // Addendum #1: Expanded card is nearly opaque (94% alpha); only compact pill stays translucent
    val surfaceAlpha = if (isExpanded) 0.94f else compactOpacity
    val bgColor = when {
        live.activeFlashIsGold -> Color(0xFF2E2507).copy(alpha = surfaceAlpha)
        live.activeFlashIsArrival -> Color(0xFF0D2E1D).copy(alpha = surfaceAlpha)
        else -> Color(0xFF12161B).copy(alpha = surfaceAlpha)
    }

    val statusDotColor = when {
        live.activeFlashIsGold -> Color(0xFFFFD700)
        live.isWaiting || isPaused || showPaceWarning -> Color(0xFFF59E0B)
        else -> Color(0xFF22C55E)
    }

    // Outer 4 dp padding prevents WindowManager WRAP_CONTENT from ever clipping borders/glows!
    // No animateContentSize on WindowManager WRAP_CONTENT root: avoids 60fps SurfaceFlinger relayout stutter!
    Box(
        modifier = Modifier
            .padding(4.dp)
            .graphicsLayer {
                if (!isExpanded) {
                    scaleX = scale
                    scaleY = scale
                }
            }
            .clip(shape)
            .background(bgColor, shape)
            .border(BorderStroke(1.dp, borderColor), shape)
            .pointerInput(displayState) {
                detectTapGestures(
                    onTap = { onToggleExpand() },
                    onLongPress = { onLongPressTuck() },
                )
            }
            .pointerInput(displayState) {
                detectDragGestures(
                    onDragEnd = { onDragEnd() },
                    onDrag = { change, dragAmount ->
                        change.consume()
                        onDrag(dragAmount.x, dragAmount.y)
                    },
                )
            }
            .padding(
                horizontal = if (isExpanded) 16.dp else 14.dp,
                vertical = if (isExpanded) 14.dp else 8.dp,
            ),
    ) {
        if (!isExpanded) {
            // COMPACT PILL / BUBBLE (Addendum #8 & #9: fixed width so digits never jump, tabular figures)
            val compactModifier = if (settings.overlayMode == OverlayMode.ISLAND) {
                Modifier.widthIn(min = 176.dp, max = maxCompactWidthDp)
            } else {
                Modifier
            }
            Row(
                modifier = compactModifier.semantics { contentDescription = "WalkingTracker live pill, tap to expand, long-press to tuck" },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (live.isRunning) {
                    RunMiniIcon(
                        color = if (live.activeFlashIsGold) Color(0xFFFFD700) else Color(0xFF38BDF8),
                        modifier = Modifier.size(16.dp),
                    )
                } else if (live.isTreadmill) {
                    TreadmillMiniIcon(
                        color = if (live.activeFlashIsGold) Color(0xFFFFD700) else Color(0xFFF59E0B),
                        modifier = Modifier.size(16.dp),
                    )
                } else {
                    Icon(
                        imageVector = WtIcons.Walk,
                        contentDescription = null,
                        tint = statusDotColor,
                        modifier = Modifier.size(16.dp),
                    )
                }

                val compactText = when {
                    showStartBanner -> if (live.isTreadmill) "Treadmill started" else "Walk started"
                    live.activeFlashBanner != null -> live.activeFlashBanner
                    live.isWaiting -> "Waiting ${Formatters.duration(live.currentWaitS)}"
                    isPaused -> "Paused · $durationText"
                    live.isTreadmill && live.speedMps < 0.1 -> "$durationText · ${String.format(Locale.getDefault(), "%,d", live.steps)} st"
                    settings.overlayMode == OverlayMode.BUBBLE -> speedOrPaceText
                    else -> "$speedOrPaceText · $durationText"
                }

                val textColor = when {
                    live.isWaiting || isPaused -> Color(0xFFF59E0B)
                    live.activeFlashIsGold -> Color(0xFFFFD700)
                    else -> Color.White
                }

                Text(
                    text = compactText,
                    style = tabularStyle.copy(fontSize = 13.sp),
                    color = textColor,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        } else {
            // EXPANDED CARD (Addendum #1–#7: max 316 dp, nearly opaque, 3 compact rows, solid buttons, 600 ms hold Stop)
            Column(
                modifier = Modifier
                    .widthIn(min = 276.dp, max = 316.dp)
                    .fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                // Row (a): status dot + tappable Speed/Pace (toggles speed <-> pace) + Elapsed time
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(10.dp))
                            .clickable(role = Role.Button, onClick = onTogglePace)
                            .semantics { contentDescription = "Current speed or pace $speedOrPaceText, tap to toggle speed and pace" }
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .size(10.dp)
                                .clip(CircleShape)
                                .background(statusDotColor, CircleShape),
                        )
                        Text(
                            text = speedOrPaceText,
                            style = WtType.Headline.copy(
                                fontFeatureSettings = "tnum",
                                shadow = Shadow(Color(0xFF5BD19A).copy(alpha = 0.40f), Offset.Zero, 10f),
                            ),
                            color = Color.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Box(
                            modifier = Modifier
                                .clip(WtShapes.Pill)
                                .background(
                                    if (live.isRunning) Color(0xFF0284C7).copy(alpha = 0.35f) else Color.White.copy(alpha = 0.12f),
                                    WtShapes.Pill,
                                )
                                .clickable(role = Role.Button, onClick = onCycleActivity)
                                .semantics { contentDescription = "Activity mode ${live.activityOverride.label}, tap to cycle Walk, Run, or Auto" }
                                .padding(horizontal = 8.dp, vertical = 4.dp),
                        ) {
                            val chipTxt = when (live.activityOverride) {
                                ActivityOverride.AUTO -> if (live.isRunning) "Run·Auto" else "Walk·Auto"
                                ActivityOverride.FORCE_RUN -> "Run"
                                ActivityOverride.FORCE_WALK -> "Walk"
                            }
                            Text(
                                text = chipTxt,
                                style = WtType.Label.copy(fontSize = 11.sp),
                                color = if (live.isRunning) Color(0xFF38BDF8) else Color(0xFFE2E8F0),
                                fontWeight = FontWeight.Bold,
                                maxLines = 1,
                            )
                        }
                        Text(
                            text = if (live.isWaiting) "Wait ${Formatters.duration(live.currentWaitS)}" else durationText,
                            style = WtType.Title.copy(fontFeatureSettings = "tnum"),
                            color = if (live.isWaiting || isPaused) Color(0xFFF59E0B) else Color.White,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                        )
                    }
                }

                // Row (b): Distance + Steps + Active kcal
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color.White.copy(alpha = 0.07f), RoundedCornerShape(12.dp))
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    val distPrefix = if (live.isTreadmill) "~" else ""
                    Text(
                        text = "$distPrefix${Formatters.distance(live.distanceM, units)}",
                        style = WtType.BodyBold.copy(fontFeatureSettings = "tnum"),
                        color = Color.White,
                        maxLines = 1,
                    )
                    Text(
                        text = "${String.format(Locale.getDefault(), "%,d", live.steps)} steps",
                        style = WtType.BodyBold.copy(fontFeatureSettings = "tnum"),
                        color = Color(0xFFE2E8F0),
                        maxLines = 1,
                    )
                    Text(
                        text = "${live.caloriesActive.toInt()} kcal",
                        style = WtType.BodyBold.copy(fontFeatureSettings = "tnum"),
                        color = Color(0xFFF59E0B),
                        maxLines = 1,
                    )
                }

                // Pace-target alert ONLY when moving >= 20 s, speed > 0, and below target (Addendum #4)
                if (showPaceWarning) {
                    val targetStr = Formatters.speed(live.paceTargetMps.toDouble(), units, settings.speedUnitOption)
                    Text(
                        text = "Below target ($targetStr)",
                        style = WtType.Label,
                        color = Color(0xFFF59E0B),
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                    )
                }

                // Row (c): 3 solid high-contrast pill buttons (min 48 dp height, 600 ms hold on Stop)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    SolidOverlayPillButton(
                        label = if (isPaused) "Resume" else "Pause",
                        bg = Color(0xFFD97706),
                        fg = Color.White,
                        contentDesc = if (isPaused) "Resume walk" else "Pause walk",
                        onClick = {
                            onAutoCollapse()
                            if (isPaused) onResume() else onPause()
                        },
                        modifier = Modifier.weight(1f),
                    )
                    HoldStopOverlayButton(
                        onStopConfirmed = {
                            onAutoCollapse()
                            onStopConfirmed()
                        },
                        modifier = Modifier.weight(1.1f),
                    )
                    SolidOverlayPillButton(
                        label = "Open app",
                        bg = Color(0xFF16A34A),
                        fg = Color.White,
                        contentDesc = "Open WalkingTracker app",
                        onClick = {
                            onAutoCollapse()
                            onOpenApp()
                        },
                        modifier = Modifier.weight(1f),
                    )
                }

                // Addendum #5: Show one-line hint ONLY for the first 3 expansions, then never again
                if (settings.overlayExpandHintCount <= FloatingOverlayLogic.MAX_EXPAND_HINT_SHOWS) {
                    Text(
                        text = "Long-press to tuck",
                        style = WtType.Label.copy(fontSize = 11.sp),
                        color = Color(0xFF94A3B8),
                        maxLines = 1,
                    )
                }
            }
        }
    }
}

@Composable
private fun SolidOverlayPillButton(
    label: String,
    bg: Color,
    fg: Color,
    contentDesc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(WtShapes.Pill)
            .background(bg, WtShapes.Pill)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { contentDescription = contentDesc }
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = WtType.Label.copy(fontSize = 13.sp),
            color = fg,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * Solid red Stop button requiring a 600 ms hold-to-confirm with a visible circular progress ring.
 */
@Composable
private fun HoldStopOverlayButton(
    onStopConfirmed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    var progress by remember { mutableFloatStateOf(0f) }

    LaunchedEffect(isPressed) {
        if (isPressed) {
            val steps = 15
            val delayMs = 600L / steps
            for (i in 1..steps) {
                delay(delayMs)
                progress = i.toFloat() / steps
            }
            onStopConfirmed()
            progress = 0f
        } else {
            progress = 0f
        }
    }

    val animProgress by animateFloatAsState(
        targetValue = progress,
        animationSpec = tween(40),
        label = "overlay_stop_hold",
    )

    Row(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(WtShapes.Pill)
            .background(Color(0xFFDC2626), WtShapes.Pill)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = {},
            )
            .semantics { contentDescription = "Hold for 600 milliseconds to stop walk" }
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (isPressed || animProgress > 0.01f) {
            CircularProgressIndicator(
                progress = { animProgress },
                color = Color.White,
                trackColor = Color.White.copy(alpha = 0.28f),
                strokeWidth = 2.dp,
                modifier = Modifier.size(16.dp),
            )
            Spacer(Modifier.width(6.dp))
        }
        Text(
            text = if (isPressed) "Hold…" else "Stop",
            style = WtType.Label.copy(fontSize = 13.sp),
            color = Color.White,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
    }
}

@Composable
private fun RunMiniIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        // Head
        drawCircle(color = color, radius = w * 0.14f, center = Offset(w * 0.68f, h * 0.22f))
        // Forward-leaning torso + arms + stride legs
        drawLine(color = color, start = Offset(w * 0.60f, h * 0.38f), end = Offset(w * 0.44f, h * 0.62f), strokeWidth = 2.2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color = color, start = Offset(w * 0.44f, h * 0.62f), end = Offset(w * 0.72f, h * 0.88f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color = color, start = Offset(w * 0.44f, h * 0.62f), end = Offset(w * 0.18f, h * 0.84f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color = color, start = Offset(w * 0.56f, h * 0.45f), end = Offset(w * 0.82f, h * 0.50f), strokeWidth = 1.8.dp.toPx(), cap = StrokeCap.Round)
    }
}

@Composable
private fun TreadmillMiniIcon(
    color: Color,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        drawLine(color = color, start = Offset(w * 0.1f, h * 0.8f), end = Offset(w * 0.9f, h * 0.65f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color = color, start = Offset(w * 0.78f, h * 0.68f), end = Offset(w * 0.85f, h * 0.2f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
        drawLine(color = color, start = Offset(w * 0.85f, h * 0.2f), end = Offset(w * 0.62f, h * 0.28f), strokeWidth = 2.dp.toPx(), cap = StrokeCap.Round)
    }
}
