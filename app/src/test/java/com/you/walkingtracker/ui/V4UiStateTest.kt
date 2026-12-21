package com.you.walkingtracker.ui

import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.ui.history.formatSmartWalkLabel
import com.you.walkingtracker.ui.live.LiveSheetState
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * STAGE 5 & GOLDEN RULE 2: Cheap UI-state unit tests verifying v4 smart walk labels
 * (no "Home -> Walk" on short/tiny walks) and Live Walk 3-state sheet transitions.
 */
class V4UiStateTest {

    @Test
    fun formatSmartWalkLabel_neverShowsOriginToWalkOnShortOrTinyWalks() {
        // 1. Walk with distance < 30 m (tiny threshold) must show "Short walk", NEVER "Home -> Walk"
        val tinyWithAutoLabel = Walk(
            id = 1L,
            startTime = 1_700_000_000_000L,
            distanceM = 12.0,
            label = "Home -> Walk",
            originPlaceId = 1L,
            destinationPlaceId = null,
        )
        assertEquals("Short walk", formatSmartWalkLabel(tinyWithAutoLabel))

        // 2. Walk of 65 m (< 100 m) with partial auto-label "Home -> Walk" shows "Short walk"
        val shortPartial = tinyWithAutoLabel.copy(distanceM = 65.0)
        assertEquals("Short walk", formatSmartWalkLabel(shortPartial))

        // 3. Walk of 450 m (>= 100 m) with partial auto-label "Home -> Walk" hides the partial "-> Walk" and shows "Walk"
        val normalPartial = tinyWithAutoLabel.copy(distanceM = 450.0)
        assertEquals("Walk", formatSmartWalkLabel(normalPartial))

        // 4. Walk >= 100 m with both origin and destination places ("Home -> Uni") keeps the full route label
        val fullRoute = Walk(
            id = 2L,
            startTime = 1_700_000_000_000L,
            distanceM = 850.0,
            label = "Home -> Uni",
            originPlaceId = 1L,
            destinationPlaceId = 2L,
        )
        assertEquals("Home -> Uni", formatSmartWalkLabel(fullRoute))

        // 5. Custom user label (e.g. "Evening Park Loop") is preserved when distance >= 30 m
        val customNamed = Walk(
            id = 3L,
            startTime = 1_700_000_000_000L,
            distanceM = 500.0,
            label = "Evening Park Loop",
        )
        assertEquals("Evening Park Loop", formatSmartWalkLabel(customNamed))
    }

    @Test
    fun liveSheetState_hasThreeOrderedStates() {
        val states = LiveSheetState.entries
        assertEquals(listOf(LiveSheetState.COLLAPSED, LiveSheetState.HALF, LiveSheetState.EXPANDED), states)
    }
}
