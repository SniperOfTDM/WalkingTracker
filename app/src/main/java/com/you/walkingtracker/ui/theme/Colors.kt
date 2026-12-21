package com.you.walkingtracker.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Brand & Semantic Accents (Stage 1 specification)
val PrimaryGreenLight = Color(0xFF2E9E6B)
val PrimaryGreenDark = Color(0xFF5BD19A)

val SurfaceWarmLight = Color(0xFFF6F4EF)
val SurfaceCharcoalDark = Color(0xFF14171A)

val ClayCardFillTopLight = Color(0xFFFFFFFF)
val ClayCardFillBottomLight = Color(0xFFFAF8F3)
val ClayCardEdgeTopLight = Color(0xFFFFFFFF)
val ClayCardEdgeBottomLight = Color(0xFFECE8DF)
val ClayShadowTintLight = Color(0xFF8C8474)

val ClayCardFillTopDark = Color(0xFF23292E)
val ClayCardFillBottomDark = Color(0xFF1F2428)
val ClayCardEdgeTopDark = Color(0xFF47535D)
val ClayCardEdgeBottomDark = Color(0xFF0F1214)
val ClayShadowTintDark = Color(0xFF050708)

// Glass Tint @ 82% opacity + 1px light border @ 24% alpha
val GlassTintTopLight = Color(0xD6FFFFFF)
val GlassTintBottomLight = Color(0xCCF6F4EF)
val GlassBorderLight = Color(0x45FFFFFF)

val GlassTintTopDark = Color(0xD6161B1F)
val GlassTintBottomDark = Color(0xD1101417)
val GlassBorderDark = Color(0x3DFFFFFF)

// Accents
val AccentSpeedBlue = Color(0xFF3B82F6)
val AccentCaloriesOrange = Color(0xFFF59E0B)
val AccentElevationViolet = Color(0xFF8B5CF6)
val AccentDangerRed = Color(0xFFE5484D)

// GPS Accuracy Indicators
val AccuracyGood = Color(0xFF2E9E6B)
val AccuracyFair = Color(0xFFF59E0B)
val AccuracyPoor = Color(0xFFE5484D)

// High-contrast text (v5 Part 3 (10): #FFFFFF numbers/primary in dark mode, #C9D1D9 secondary)
val TextPrimaryLight = Color(0xFF121619)
val TextSecondaryLight = Color(0xFF4A525A)
val TextPrimaryDark = Color(0xFFFFFFFF)
val TextSecondaryDark = Color(0xFFC9D1D9)

@Immutable
data class WtColorTokens(
    val isDark: Boolean,
    val primary: Color,
    val onPrimary: Color,
    val primarySoft: Color,
    val background: Color,
    val onBackground: Color,
    val onSurfaceMuted: Color,
    val clayTop: Color,
    val clayBottom: Color,
    val clayHighlightTop: Color,
    val clayEdgeBottom: Color,
    val clayShadow: Color,
    val glassTop: Color,
    val glassBottom: Color,
    val glassBorder: Color,
    val speedBlue: Color = AccentSpeedBlue,
    val caloriesOrange: Color = AccentCaloriesOrange,
    val elevationViolet: Color = AccentElevationViolet,
    val dangerRed: Color = AccentDangerRed,
)

val LightWtColorTokens = WtColorTokens(
    isDark = false,
    primary = PrimaryGreenLight,
    onPrimary = Color.White,
    primarySoft = Color(0xFFD9F3E6),
    background = SurfaceWarmLight,
    onBackground = TextPrimaryLight,
    onSurfaceMuted = TextSecondaryLight,
    clayTop = ClayCardFillTopLight,
    clayBottom = ClayCardFillBottomLight,
    clayHighlightTop = ClayCardEdgeTopLight,
    clayEdgeBottom = ClayCardEdgeBottomLight,
    clayShadow = ClayShadowTintLight,
    glassTop = GlassTintTopLight,
    glassBottom = GlassTintBottomLight,
    glassBorder = GlassBorderLight,
)

val DarkWtColorTokens = WtColorTokens(
    isDark = true,
    primary = PrimaryGreenDark,
    onPrimary = Color(0xFF062918),
    primarySoft = Color(0xFF173D2B),
    background = SurfaceCharcoalDark,
    onBackground = TextPrimaryDark,
    onSurfaceMuted = TextSecondaryDark,
    clayTop = ClayCardFillTopDark,
    clayBottom = ClayCardFillBottomDark,
    clayHighlightTop = ClayCardEdgeTopDark,
    clayEdgeBottom = ClayCardEdgeBottomDark,
    clayShadow = ClayShadowTintDark,
    glassTop = GlassTintTopDark,
    glassBottom = GlassTintBottomDark,
    glassBorder = GlassBorderDark,
)

val LocalWtColors = staticCompositionLocalOf { LightWtColorTokens }
