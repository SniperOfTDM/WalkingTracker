package com.you.walkingtracker.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.unit.dp

object WtShapes {
    val Small = RoundedCornerShape(12.dp)
    val Medium = RoundedCornerShape(20.dp)
    val Large = RoundedCornerShape(28.dp)
    val Glass = RoundedCornerShape(24.dp)
    val GlassTopSheet = RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp)
    val Pill = RoundedCornerShape(999.dp)
}

val WalkingTrackerShapes = Shapes(
    extraSmall = WtShapes.Small,
    small = WtShapes.Small,
    medium = WtShapes.Medium,
    large = WtShapes.Large,
    extraLarge = WtShapes.Pill,
)
