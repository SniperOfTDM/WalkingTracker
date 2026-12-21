package com.you.walkingtracker

import android.content.Intent
import android.os.Bundle
import android.os.SystemClock
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.ThemeMode
import com.you.walkingtracker.tracking.TrackingNotifications
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.ui.AppNavigation
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.IconBadge
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.WalkingTrackerTheme
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtType
import com.you.walkingtracker.util.Permissions
import kotlinx.coroutines.launch

/**
 * v5 Part 3 (9 & 10):
 * - Extends [FragmentActivity] to host [BiometricPrompt] (`BIOMETRIC_WEAK or DEVICE_CREDENTIAL`).
 * - Tracks background duration across `onStop()` -> `onStart()` and locks when `biometricLockEnabled`
 *   and elapsed background time >= `biometricTimeout.seconds`.
 * - Applies/clears `WindowManager.LayoutParams.FLAG_SECURE` when `hideInRecents` is toggled.
 * - Foreground [TrackingService] and notification remain completely unaffected when locked.
 */
class MainActivity : FragmentActivity() {
    companion object {
        const val ACTION_SHORTCUT_START_WALK = "com.you.walkingtracker.action.SHORTCUT_START_WALK"
    }

    private var isLocked by mutableStateOf(false)
    private var lastBackgroundRealtimeMs: Long = 0L
    private var hasUnlockedInitialSession: Boolean = false
    private var openWeeklyReportRequest by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val container = (application as WalkingTrackerApp).container
        val startShortcut = handleShortcutIntent(intent)
        if (intent?.action == TrackingNotifications.ACTION_OPEN_WEEKLY_REPORT) {
            openWeeklyReportRequest = true
        }

        setContent {
            val settings by container.settings.settings.collectAsStateWithLifecycle(initialValue = Settings())

            LaunchedEffect(settings.hideInRecents) {
                if (settings.hideInRecents) {
                    window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
                } else {
                    window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
                }
            }

            LaunchedEffect(settings.biometricLockEnabled) {
                if (settings.biometricLockEnabled && !hasUnlockedInitialSession) {
                    isLocked = true
                    triggerBiometricPrompt()
                } else if (!settings.biometricLockEnabled) {
                    isLocked = false
                }
            }

            val isDark = when (settings.themeMode) {
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
                ThemeMode.AUTO -> isSystemInDarkTheme()
            }

            WalkingTrackerTheme(
                darkTheme = isDark,
                useSystemColors = settings.useSystemColors,
                glowEffects = settings.glowEffects,
            ) {
                val tokens = LocalWtColors.current
                Box(Modifier.fillMaxSize().background(tokens.background)) {
                    AppNavigation(
                        container = container,
                        openLiveFromShortcut = startShortcut,
                        openWeeklyReport = openWeeklyReportRequest,
                        onConsumedWeeklyReport = { openWeeklyReportRequest = false },
                    )
                    if (isLocked && settings.biometricLockEnabled) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(tokens.background)
                                .padding(WtSpacing.s24),
                            contentAlignment = Alignment.Center,
                        ) {
                            ClayCard(modifier = Modifier.fillMaxWidth()) {
                                Column(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
                                ) {
                                    IconBadge(icon = WtIcons.Privacy, accent = tokens.primary)
                                    Text(
                                        text = "WalkingTracker Locked",
                                        style = WtType.Headline,
                                        color = tokens.onBackground,
                                        fontWeight = FontWeight.Bold,
                                    )
                                    Text(
                                        text = "Background walk tracking continues normally. Unlock with biometrics or device PIN to view your walks.",
                                        style = WtType.Body,
                                        color = tokens.onSurfaceMuted,
                                        textAlign = TextAlign.Center,
                                    )
                                    Spacer(Modifier.height(WtSpacing.s8))
                                    ClayButton(
                                        text = "Unlock",
                                        icon = WtIcons.Privacy,
                                        onClick = { triggerBiometricPrompt() },
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    override fun onStop() {
        super.onStop()
        com.you.walkingtracker.tracking.TrackingStateHolder.setAppInForeground(false)
        if (!isChangingConfigurations) {
            lastBackgroundRealtimeMs = SystemClock.elapsedRealtime()
        }
    }

    override fun onStart() {
        super.onStart()
        com.you.walkingtracker.tracking.TrackingStateHolder.setAppInForeground(true)
        val container = (application as WalkingTrackerApp).container
        if (lastBackgroundRealtimeMs > 0L) {
            val bgStart = lastBackgroundRealtimeMs
            container.appScope.launch {
                val currentSettings = container.settings.current()
                if (currentSettings.biometricLockEnabled) {
                    val elapsedSec = (SystemClock.elapsedRealtime() - bgStart) / 1000L
                    if (elapsedSec >= currentSettings.biometricTimeout.seconds) {
                        runOnUiThread {
                            isLocked = true
                            triggerBiometricPrompt()
                        }
                    }
                }
            }
        }
    }

    private fun triggerBiometricPrompt() {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_WEAK or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            // Device has no biometric or credential enrolled; fail-safe unlock so user isn't locked out
            isLocked = false
            hasUnlockedInitialSession = true
            return
        }

        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    isLocked = false
                    hasUnlockedInitialSession = true
                    lastBackgroundRealtimeMs = 0L
                }
            },
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle("Unlock WalkingTracker")
            .setSubtitle("Authenticate with fingerprint, face, or device PIN")
            .setAllowedAuthenticators(authenticators)
            .build()
        runCatching { prompt.authenticate(info) }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShortcutIntent(intent)
        if (intent.action == TrackingNotifications.ACTION_OPEN_WEEKLY_REPORT) {
            openWeeklyReportRequest = true
        }
    }

    private fun handleShortcutIntent(intent: Intent?): Boolean {
        if (intent?.action == ACTION_SHORTCUT_START_WALK) {
            if (Permissions.hasFineLocation(this)) {
                TrackingService.start(this)
                return true
            }
        }
        return false
    }
}
