package com.you.walkingtracker.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * Custom crisp vector icons (filled + outlined pairs for bottom nav and badges)
 * so we stay 100% offline with zero heavy icon dependency bloat.
 */
object WtIcons {

    private fun buildIcon(name: String, block: androidx.compose.ui.graphics.vector.ImageVector.Builder.() -> Unit): ImageVector =
        ImageVector.Builder(
            name = name,
            defaultWidth = 24.dp,
            defaultHeight = 24.dp,
            viewportWidth = 24f,
            viewportHeight = 24f,
        ).apply(block).build()

    // 1. Today / Home (Filled & Outlined)
    val HomeFilled: ImageVector = buildIcon("HomeFilled") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 3.2f)
            lineTo(3f, 10.5f)
            verticalLineTo(20.5f)
            horizontalLineTo(9.5f)
            verticalLineTo(14.5f)
            horizontalLineTo(14.5f)
            verticalLineTo(20.5f)
            horizontalLineTo(21f)
            verticalLineTo(10.5f)
            close()
        }
    }

    val HomeOutlined: ImageVector = buildIcon("HomeOutlined") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 3.5f)
            lineTo(3.5f, 10.5f)
            verticalLineTo(20f)
            horizontalLineTo(9.5f)
            verticalLineTo(14.5f)
            horizontalLineTo(14.5f)
            verticalLineTo(20f)
            horizontalLineTo(20.5f)
            verticalLineTo(10.5f)
            close()
        }
    }

    // 2. History (Filled & Outlined)
    val HistoryFilled: ImageVector = buildIcon("HistoryFilled") {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            moveTo(12f, 2.5f)
            curveTo(6.75f, 2.5f, 2.5f, 6.75f, 2.5f, 12f)
            curveTo(2.5f, 17.25f, 6.75f, 21.5f, 12f, 21.5f)
            curveTo(17.25f, 21.5f, 21.5f, 17.25f, 21.5f, 12f)
            curveTo(21.5f, 6.75f, 17.25f, 2.5f, 12f, 2.5f)
            close()
            moveTo(11f, 7f)
            verticalLineTo(12.6f)
            lineTo(15.2f, 15.1f)
            lineTo(16.2f, 13.4f)
            lineTo(13f, 11.5f)
            verticalLineTo(7f)
            close()
        }
    }

    val HistoryOutlined: ImageVector = buildIcon("HistoryOutlined") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 3.5f)
            curveTo(7.3f, 3.5f, 3.5f, 7.3f, 3.5f, 12f)
            curveTo(3.5f, 16.7f, 7.3f, 20.5f, 12f, 20.5f)
            curveTo(16.7f, 20.5f, 20.5f, 16.7f, 20.5f, 12f)
            curveTo(20.5f, 7.3f, 16.7f, 3.5f, 12f, 3.5f)
            close()
            moveTo(12f, 7.5f)
            verticalLineTo(12.2f)
            lineTo(15.5f, 14.2f)
        }
    }

    // 3. Map (Filled & Outlined)
    val MapFilled: ImageVector = buildIcon("MapFilled") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(15f, 5.1f)
            lineTo(9f, 3f)
            lineTo(3f, 5.02f)
            verticalLineTo(21.2f)
            lineTo(9f, 18.9f)
            lineTo(15f, 21f)
            lineTo(21f, 18.98f)
            verticalLineTo(2.8f)
            close()
            moveTo(15f, 18.5f)
            lineTo(9f, 16.4f)
            verticalLineTo(5.5f)
            lineTo(15f, 7.6f)
            close()
        }
    }

    val MapOutlined: ImageVector = buildIcon("MapOutlined") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(3.5f, 5.5f)
            lineTo(9f, 3.5f)
            lineTo(15f, 5.5f)
            lineTo(20.5f, 3.5f)
            verticalLineTo(18.5f)
            lineTo(15f, 20.5f)
            lineTo(9f, 18.5f)
            lineTo(3.5f, 20.5f)
            close()
            moveTo(9f, 3.5f)
            verticalLineTo(18.5f)
            moveTo(15f, 5.5f)
            verticalLineTo(20.5f)
        }
    }

    // 4. Stats / Bar Chart (Filled & Outlined)
    val StatsFilled: ImageVector = buildIcon("StatsFilled") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(4f, 10f)
            horizontalLineTo(8.2f)
            verticalLineTo(20f)
            horizontalLineTo(4f)
            close()
            moveTo(9.9f, 4f)
            horizontalLineTo(14.1f)
            verticalLineTo(20f)
            horizontalLineTo(9.9f)
            close()
            moveTo(15.8f, 13f)
            horizontalLineTo(20f)
            verticalLineTo(20f)
            horizontalLineTo(15.8f)
            close()
        }
    }

    val StatsOutlined: ImageVector = buildIcon("StatsOutlined") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4.5f, 20f)
            verticalLineTo(11f)
            horizontalLineTo(8f)
            verticalLineTo(20f)
            moveTo(10.25f, 20f)
            verticalLineTo(5f)
            horizontalLineTo(13.75f)
            verticalLineTo(20f)
            moveTo(16f, 20f)
            verticalLineTo(13.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(20f)
        }
    }

    // 5. More / Menu (Filled & Outlined)
    val MoreFilled: ImageVector = buildIcon("MoreFilled") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(4f, 4f)
            horizontalLineTo(10.5f)
            verticalLineTo(10.5f)
            horizontalLineTo(4f)
            close()
            moveTo(13.5f, 4f)
            horizontalLineTo(20f)
            verticalLineTo(10.5f)
            horizontalLineTo(13.5f)
            close()
            moveTo(4f, 13.5f)
            horizontalLineTo(10.5f)
            verticalLineTo(20f)
            horizontalLineTo(4f)
            close()
            moveTo(13.5f, 13.5f)
            horizontalLineTo(20f)
            verticalLineTo(20f)
            horizontalLineTo(13.5f)
            close()
        }
    }

    val MoreOutlined: ImageVector = buildIcon("MoreOutlined") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4.5f, 4.5f)
            horizontalLineTo(10f)
            verticalLineTo(10f)
            horizontalLineTo(4.5f)
            close()
            moveTo(14f, 4.5f)
            horizontalLineTo(19.5f)
            verticalLineTo(10f)
            horizontalLineTo(14f)
            close()
            moveTo(4.5f, 14f)
            horizontalLineTo(10f)
            verticalLineTo(19.5f)
            horizontalLineTo(4.5f)
            close()
            moveTo(14f, 14f)
            horizontalLineTo(19.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(14f)
            close()
        }
    }

    // Action & Stat Icons
    val Walk: ImageVector = buildIcon("Walk") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(13.5f, 5.5f)
            curveTo(14.6f, 5.5f, 15.5f, 4.6f, 15.5f, 3.5f)
            curveTo(15.5f, 2.4f, 14.6f, 1.5f, 13.5f, 1.5f)
            curveTo(12.4f, 1.5f, 11.5f, 2.4f, 11.5f, 3.5f)
            curveTo(11.5f, 4.6f, 12.4f, 5.5f, 13.5f, 5.5f)
            close()
            moveTo(9.8f, 8.9f)
            lineTo(7f, 23f)
            horizontalLineTo(9.1f)
            lineTo(10.9f, 15f)
            lineTo(13f, 17f)
            verticalLineTo(23f)
            horizontalLineTo(15f)
            verticalLineTo(15.5f)
            lineTo(12.9f, 13.5f)
            lineTo(13.5f, 10.5f)
            curveTo(14.8f, 12f, 16.8f, 13f, 19f, 13f)
            verticalLineTo(11f)
            curveTo(17.1f, 11f, 15.5f, 10f, 14.7f, 8.6f)
            lineTo(13.7f, 7f)
            curveTo(13.3f, 6.4f, 12.7f, 6f, 12f, 6f)
            curveTo(11.7f, 6f, 11.5f, 6.1f, 11.2f, 6.1f)
            lineTo(6f, 8.3f)
            verticalLineTo(13f)
            horizontalLineTo(8f)
            verticalLineTo(9.6f)
            close()
        }
    }

    val Speed: ImageVector = buildIcon("Speed") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4f, 17.5f)
            curveTo(4f, 11f, 7.6f, 6.5f, 12f, 6.5f)
            curveTo(16.4f, 6.5f, 20f, 11f, 20f, 17.5f)
            moveTo(12f, 15.5f)
            lineTo(16.2f, 10.8f)
        }
    }

    val Flame: ImageVector = buildIcon("Flame") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(13.5f, 2.2f)
            curveTo(13.5f, 2.2f, 18.8f, 6.5f, 18.8f, 12.6f)
            curveTo(18.8f, 17.1f, 15.6f, 20.8f, 12f, 20.8f)
            curveTo(8.4f, 20.8f, 5.2f, 17.1f, 5.2f, 12.6f)
            curveTo(5.2f, 9.8f, 6.8f, 7.2f, 8.4f, 5.6f)
            curveTo(8.4f, 7.8f, 9.8f, 9.2f, 10.6f, 9.6f)
            curveTo(10.1f, 6.2f, 11.6f, 3.6f, 13.5f, 2.2f)
            close()
        }
    }

    val Elevation: ImageVector = buildIcon("Elevation") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(14f, 6f)
            lineTo(10.25f, 11f)
            lineTo(13.1f, 14.8f)
            lineTo(11.5f, 16f)
            lineTo(7.5f, 10.7f)
            lineTo(1.5f, 18.7f)
            horizontalLineTo(22.5f)
            close()
        }
    }

    val PlacePin: ImageVector = buildIcon("PlacePin") {
        path(fill = SolidColor(Color.Black), pathFillType = PathFillType.EvenOdd) {
            moveTo(12f, 2f)
            curveTo(8.13f, 2f, 5f, 5.13f, 5f, 9f)
            curveTo(5f, 14.25f, 12f, 22f, 12f, 22f)
            curveTo(12f, 22f, 19f, 14.25f, 19f, 9f)
            curveTo(19f, 5.13f, 15.87f, 2f, 12f, 2f)
            close()
            moveTo(12f, 11.5f)
            curveTo(10.62f, 11.5f, 9.5f, 10.38f, 9.5f, 9f)
            curveTo(9.5f, 7.62f, 10.62f, 6.5f, 12f, 6.5f)
            curveTo(13.38f, 6.5f, 14.5f, 7.62f, 14.5f, 9f)
            curveTo(14.5f, 10.38f, 13.38f, 11.5f, 12f, 11.5f)
            close()
        }
    }

    val Back: ImageVector = buildIcon("Back") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.4f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(15.5f, 5f)
            lineTo(8.5f, 12f)
            lineTo(15.5f, 19f)
        }
    }

    val Hud: ImageVector = buildIcon("Hud") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.2f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(4f, 8.5f)
            verticalLineTo(4.5f)
            horizontalLineTo(8.5f)
            moveTo(15.5f, 4.5f)
            horizontalLineTo(20f)
            verticalLineTo(8.5f)
            moveTo(20f, 15.5f)
            verticalLineTo(19.5f)
            horizontalLineTo(15.5f)
            moveTo(8.5f, 19.5f)
            horizontalLineTo(4f)
            verticalLineTo(15.5f)
        }
    }

    val ThemeToggle: ImageVector = buildIcon("ThemeToggle") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12.2f, 3f)
            curveTo(7.2f, 3f, 3.2f, 7.1f, 3.2f, 12f)
            curveTo(3.2f, 17f, 7.2f, 21f, 12.2f, 21f)
            curveTo(16.4f, 21f, 19.9f, 18.1f, 20.9f, 14.2f)
            curveTo(16.2f, 15.2f, 11.8f, 11.7f, 12.2f, 6.8f)
            curveTo(12.3f, 5.4f, 12.8f, 4.1f, 13.6f, 3.1f)
            curveTo(13.1f, 3f, 12.7f, 3f, 12.2f, 3f)
            close()
        }
    }

    val Recenter: ImageVector = buildIcon("Recenter") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round,
        ) {
            moveTo(12f, 2.5f)
            verticalLineTo(5.5f)
            moveTo(12f, 18.5f)
            verticalLineTo(21.5f)
            moveTo(2.5f, 12f)
            horizontalLineTo(5.5f)
            moveTo(18.5f, 12f)
            horizontalLineTo(21.5f)
            moveTo(12f, 6f)
            curveTo(15.3f, 6f, 18f, 8.7f, 18f, 12f)
            curveTo(18f, 15.3f, 15.3f, 18f, 12f, 18f)
            curveTo(8.7f, 18f, 6f, 15.3f, 6f, 12f)
            curveTo(6f, 8.7f, 8.7f, 6f, 12f, 6f)
            close()
        }
    }

    val Options: ImageVector = buildIcon("Options") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(12f, 7f)
            curveTo(13.1f, 7f, 14f, 6.1f, 14f, 5f)
            curveTo(14f, 3.9f, 13.1f, 3f, 12f, 3f)
            curveTo(10.9f, 3f, 10f, 3.9f, 10f, 5f)
            curveTo(10f, 6.1f, 10.9f, 7f, 12f, 7f)
            close()
            moveTo(12f, 14f)
            curveTo(13.1f, 14f, 14f, 13.1f, 14f, 12f)
            curveTo(14f, 10.9f, 13.1f, 10f, 12f, 10f)
            curveTo(10.9f, 10f, 10f, 10.9f, 10f, 12f)
            curveTo(10f, 13.1f, 10.9f, 14f, 12f, 14f)
            close()
            moveTo(12f, 21f)
            curveTo(13.1f, 21f, 14f, 20.1f, 14f, 19f)
            curveTo(14f, 17.9f, 13.1f, 17f, 12f, 17f)
            curveTo(10.9f, 17f, 10f, 17.9f, 10f, 19f)
            curveTo(10f, 20.1f, 10.9f, 21f, 12f, 21f)
            close()
        }
    }

    val Pause: ImageVector = buildIcon("Pause") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 5f)
            horizontalLineTo(10f)
            verticalLineTo(19f)
            horizontalLineTo(6f)
            close()
            moveTo(14f, 5f)
            horizontalLineTo(18f)
            verticalLineTo(19f)
            horizontalLineTo(14f)
            close()
        }
    }

    val Play: ImageVector = buildIcon("Play") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(8f, 5f)
            verticalLineTo(19f)
            lineTo(19f, 12f)
            close()
        }
    }

    val Stop: ImageVector = buildIcon("Stop") {
        path(fill = SolidColor(Color.Black)) {
            moveTo(6f, 6f)
            horizontalLineTo(18f)
            verticalLineTo(18f)
            horizontalLineTo(6f)
            close()
        }
    }

    val SettingsGear: ImageVector = buildIcon("SettingsGear") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 8.5f)
            curveTo(13.9f, 8.5f, 15.5f, 10.1f, 15.5f, 12f)
            curveTo(15.5f, 13.9f, 13.9f, 15.5f, 12f, 15.5f)
            curveTo(10.1f, 15.5f, 8.5f, 13.9f, 8.5f, 12f)
            curveTo(8.5f, 10.1f, 10.1f, 8.5f, 12f, 8.5f)
            close()
            moveTo(12f, 3f)
            verticalLineTo(5.5f)
            moveTo(12f, 18.5f)
            verticalLineTo(21f)
            moveTo(3f, 12f)
            horizontalLineTo(5.5f)
            moveTo(18.5f, 12f)
            horizontalLineTo(21f)
            moveTo(5.6f, 5.6f)
            lineTo(7.4f, 7.4f)
            moveTo(16.6f, 16.6f)
            lineTo(18.4f, 18.4f)
            moveTo(18.4f, 5.6f)
            lineTo(16.6f, 7.4f)
            moveTo(7.4f, 16.6f)
            lineTo(5.6f, 18.4f)
        }
    }

    val Privacy: ImageVector = buildIcon("Privacy") {
        path(
            stroke = SolidColor(Color.Black),
            strokeLineWidth = 2.1f,
            strokeLineCap = StrokeCap.Round,
            strokeLineJoin = StrokeJoin.Round,
        ) {
            moveTo(12f, 2.8f)
            lineTo(5f, 5.8f)
            verticalLineTo(11.5f)
            curveTo(5f, 16.2f, 8f, 20.1f, 12f, 21.4f)
            curveTo(16f, 20.1f, 19f, 16.2f, 19f, 11.5f)
            verticalLineTo(5.8f)
            close()
            moveTo(9.5f, 12f)
            lineTo(11.3f, 13.8f)
            lineTo(14.8f, 10.2f)
        }
    }
}
