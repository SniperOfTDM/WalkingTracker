package com.you.walkingtracker.ui.map

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.ui.coverage.CoverageScreen
import com.you.walkingtracker.ui.heatmap.HeatmapScreen
import com.you.walkingtracker.ui.theme.Chip
import com.you.walkingtracker.ui.theme.WtSpacing
import com.you.walkingtracker.ui.theme.WtTopBar

private enum class MapSubTab(val title: String) {
    COVERAGE("Coverage"),
    HEATMAP("Heatmap"),
}

/**
 * STAGE 2: Tab 3 (Map) with a segmented control at the top switching between Coverage | Heatmap.
 */
@Composable
fun MapHubScreen(
    container: AppContainer,
    onStartSuggestedWalk: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableStateOf(MapSubTab.COVERAGE) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = WtSpacing.s16),
    ) {
        WtTopBar(
            title = "Explore Map",
            trailing = {
                Row(horizontalArrangement = Arrangement.spacedBy(WtSpacing.s8)) {
                    MapSubTab.entries.forEach { tab ->
                        Chip(
                            label = tab.title,
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                        )
                    }
                }
            },
        )

        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (selectedTab) {
                MapSubTab.COVERAGE -> CoverageScreen(
                    container = container,
                    onStartSuggestedWalk = onStartSuggestedWalk,
                    embeddedInHub = true,
                )
                MapSubTab.HEATMAP -> HeatmapScreen(
                    container = container,
                    embeddedInHub = true,
                )
            }
        }
    }
}
