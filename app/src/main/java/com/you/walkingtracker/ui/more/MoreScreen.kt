package com.you.walkingtracker.ui.more

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.ui.theme.ClayButton
import com.you.walkingtracker.ui.theme.ClayCard
import com.you.walkingtracker.ui.theme.IconBadge
import com.you.walkingtracker.ui.theme.LocalWtColors
import com.you.walkingtracker.ui.theme.WtIcons
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar
import com.you.walkingtracker.ui.theme.WtType

/**
 * STAGE 2: Tab 5 (More) hub listing Places, Settings, Diagnostics, Data & Storage, and About,
 * plus the About screen.
 */
@Composable
fun MoreScreen(
    container: AppContainer,
    onOpenPlaces: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenDiagnostics: () -> Unit,
    onOpenDataStorage: () -> Unit,
    onOpenHyperOs: () -> Unit,
    onOpenAbout: () -> Unit,
    onOpenWeeklyReport: () -> Unit = {},
) {
    val tokens = LocalWtColors.current
    val places by container.placeRepository.observeAll().collectAsStateWithLifecycle(initialValue = emptyList())
    val mapInfo by container.mapFileManager.mapInfo.collectAsStateWithLifecycle()
    val waysInfo by container.waysFileManager.waysInfo.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.ScreenBottomWithNav),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s12),
    ) {
        WtTopBar(
            title = "More",
            subtitle = "Places, preferences, offline data & system diagnostics",
        )

        MoreMenuCard(
            icon = WtIcons.StatsFilled,
            accent = tokens.primary,
            title = "Weekly Report & Monthly Recap",
            subtitle = "7-day steps & distance report + saveable Monthly Recap poster",
            onClick = onOpenWeeklyReport,
        )

        MoreMenuCard(
            icon = WtIcons.PlacePin,
            accent = tokens.primary,
            title = "Places & Auto-Triggers",
            subtitle = "${places.size} saved places (Home, Uni, Gym geofences & pair names)",
            onClick = onOpenPlaces,
        )

        MoreMenuCard(
            icon = WtIcons.SettingsGear,
            accent = tokens.speedBlue,
            title = "Settings",
            subtitle = "Goals, pace target, units, theme, maps & backup",
            onClick = onOpenSettings,
        )

        MoreMenuCard(
            icon = WtIcons.Speed,
            accent = tokens.caloriesOrange,
            title = "Diagnostics & Trigger Log",
            subtitle = "Sensor health checks & last 200 trigger decisions",
            onClick = onOpenDiagnostics,
        )

        MoreMenuCard(
            icon = WtIcons.MapFilled,
            accent = tokens.elevationViolet,
            title = "Data & Storage",
            subtitle = "Map: ${if (mapInfo != null) "Imported" else "None"} · Ways: ${if (waysInfo != null) "Imported" else "None"}",
            onClick = onOpenDataStorage,
        )

        MoreMenuCard(
            icon = WtIcons.Walk,
            accent = tokens.primary,
            title = "Xiaomi / HyperOS Setup Guide",
            subtitle = "Autostart, No battery restrictions & Recents padlock",
            onClick = onOpenHyperOs,
        )

        MoreMenuCard(
            icon = WtIcons.HomeFilled,
            accent = tokens.speedBlue,
            title = "About WalkingTracker",
            subtitle = "100% offline, private, zero-network architecture",
            onClick = onOpenAbout,
        )
    }
}

@Composable
private fun MoreMenuCard(
    icon: ImageVector,
    accent: Color,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
) {
    val tokens = LocalWtColors.current
    ClayCard(
        modifier = Modifier.fillMaxWidth(),
        onClick = onClick,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconBadge(icon = icon, accent = accent, size = 44.dp)
            Spacer(Modifier.width(WtSpacing.s16))
            Column(Modifier.weight(1f)) {
                Text(
                    text = title,
                    style = WtType.Title,
                    color = tokens.onBackground,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.height(WtSpacing.s4))
                Text(
                    text = subtitle,
                    style = WtType.Body,
                    color = tokens.onSurfaceMuted,
                )
            }
            Text(
                text = "›",
                style = WtType.Headline,
                color = tokens.onSurfaceMuted,
            )
        }
    }
}

@Composable
fun AboutScreen(onBack: () -> Unit) {
    val tokens = LocalWtColors.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = WtSpacing.s16)
            .padding(bottom = WtSpacing.s32),
        verticalArrangement = Arrangement.spacedBy(WtSpacing.s16),
    ) {
        WtTopBar(title = "About WalkingTracker", onBack = onBack)

        ClayCard(Modifier.fillMaxWidth()) {
            Text("WalkingTracker v4", style = WtType.Headline, color = tokens.onBackground, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(WtSpacing.s8))
            Text(
                "100% offline & private Android walk tracker built with Kotlin, Jetpack Compose, Material 3, Room, DataStore, and MapLibre Native.",
                style = WtType.Body,
                color = tokens.onSurfaceMuted,
            )
            Spacer(Modifier.height(WtSpacing.s12))
            Text(
                "• Zero network permissions (INTERNET removed via manifest merger)\n" +
                    "• 1D Kalman speed fusion (GPS Doppler + step cadence × calibrated stride)\n" +
                    "• Local PMTiles vector maps & offline ways.sqlite street coverage\n" +
                    "• Ghost route comparison & automatic Home/Place triggers",
                style = WtType.Body,
                color = tokens.onBackground,
            )
            Spacer(Modifier.height(WtSpacing.s16))
            Text(
                "Map data attribution: © OpenMapTiles © OpenStreetMap contributors",
                style = WtType.Label,
                color = tokens.onSurfaceMuted,
            )
        }

        ClayButton(
            text = "Close",
            onClick = onBack,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
