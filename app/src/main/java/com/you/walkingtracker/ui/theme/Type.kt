package com.you.walkingtracker.ui.theme

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private const val TABULAR_NUMS = "tnum"

/**
 * Stage 1 Typography scale:
 * - Display XL (speed): 72 sp bold with tabular numbers ("tnum")
 * - Display: 40 sp bold ("tnum")
 * - Headline: 24 sp semi-bold ("tnum")
 * - Title: 18 sp semi-bold ("tnum")
 * - Body: 15 sp regular ("tnum")
 * - Label: 12 sp medium ("tnum")
 */
object WtType {
    val DisplayXL = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 72.sp,
        lineHeight = 76.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
    val Display = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 40.sp,
        lineHeight = 46.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
    val Headline = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 24.sp,
        lineHeight = 30.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
    val Title = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
    val Body = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
    val BodyBold = Body.copy(fontWeight = FontWeight.SemiBold)
    val Label = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Medium,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
    val Mono = TextStyle(
        fontFamily = FontFamily.Monospace,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 17.sp,
        fontFeatureSettings = TABULAR_NUMS,
    )
}

val WalkingTrackerTypography = Typography(
    displayLarge = WtType.DisplayXL,
    displayMedium = WtType.Display,
    displaySmall = WtType.Display.copy(fontSize = 32.sp, lineHeight = 38.sp),
    headlineLarge = WtType.Headline.copy(fontSize = 28.sp, lineHeight = 34.sp),
    headlineMedium = WtType.Headline,
    headlineSmall = WtType.Headline.copy(fontSize = 20.sp, lineHeight = 26.sp),
    titleLarge = WtType.Title.copy(fontSize = 20.sp),
    titleMedium = WtType.Title,
    titleSmall = WtType.Title.copy(fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = WtType.Body.copy(fontSize = 16.sp),
    bodyMedium = WtType.Body,
    bodySmall = WtType.Body.copy(fontSize = 13.sp, lineHeight = 18.sp),
    labelLarge = WtType.Label.copy(fontSize = 13.sp, fontWeight = FontWeight.SemiBold),
    labelMedium = WtType.Label,
    labelSmall = WtType.Label.copy(fontSize = 11.sp),
)
