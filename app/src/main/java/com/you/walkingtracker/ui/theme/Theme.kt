package com.you.walkingtracker.ui.theme

import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val BrandLightScheme = lightColorScheme(
    primary = PrimaryGreenLight,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFD9F3E6),
    onPrimaryContainer = Color(0xFF082E1C),
    secondary = AccentSpeedBlue,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDBEAFE),
    onSecondaryContainer = Color(0xFF1E3A8A),
    tertiary = AccentElevationViolet,
    tertiaryContainer = Color(0xFFEDE9FE),
    background = SurfaceWarmLight,
    onBackground = TextPrimaryLight,
    surface = ClayCardFillTopLight,
    onSurface = TextPrimaryLight,
    surfaceVariant = Color(0xFFEBE7DD),
    onSurfaceVariant = TextSecondaryLight,
    error = AccentDangerRed,
    onError = Color.White,
)

private val BrandDarkScheme = darkColorScheme(
    primary = PrimaryGreenDark,
    onPrimary = Color(0xFF062918),
    primaryContainer = Color(0xFF173D2B),
    onPrimaryContainer = Color(0xFFB8F5D4),
    secondary = AccentSpeedBlue,
    onSecondary = Color(0xFF061B3A),
    secondaryContainer = Color(0xFF1E3A5F),
    onSecondaryContainer = Color(0xFFDBEAFE),
    tertiary = AccentElevationViolet,
    tertiaryContainer = Color(0xFF2E1F5E),
    background = SurfaceCharcoalDark,
    onBackground = TextPrimaryDark,
    surface = ClayCardFillBottomDark,
    onSurface = TextPrimaryDark,
    surfaceVariant = Color(0xFF282F35),
    onSurfaceVariant = TextSecondaryDark,
    error = AccentDangerRed,
    onError = Color.White,
)

/** True if the user has NOT enabled Android's "Remove animations" accessibility setting. */
val LocalAnimationsEnabled = staticCompositionLocalOf { true }

/** v5 Part 3 (10): Whether Dark-First Glow effects (GlowText, rim highlight, nav glow) are enabled. */
val LocalGlowEnabled = staticCompositionLocalOf { true }

@Composable
fun WalkingTrackerTheme(
    darkTheme: Boolean = true,
    useSystemColors: Boolean = false,
    glowEffects: Boolean = true,
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val animationsEnabled = remember(context) {
        runCatching {
            Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f
        }.getOrDefault(true)
    }

    val colorScheme = when {
        useSystemColors && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }
        darkTheme -> BrandDarkScheme
        else -> BrandLightScheme
    }

    val baseTokens = if (darkTheme) DarkWtColorTokens else LightWtColorTokens
    val wtTokens = if (useSystemColors) {
        baseTokens.copy(
            primary = colorScheme.primary,
            onPrimary = colorScheme.onPrimary,
            primarySoft = colorScheme.primaryContainer,
        )
    } else {
        baseTokens
    }

    CompositionLocalProvider(
        LocalWtColors provides wtTokens,
        LocalAnimationsEnabled provides animationsEnabled,
        LocalGlowEnabled provides glowEffects,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = WalkingTrackerShapes,
            typography = WalkingTrackerTypography,
            content = content,
        )
    }
}
