package com.you.walkingtracker.ui.today

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.you.walkingtracker.AppContainer
import com.you.walkingtracker.data.Settings
import com.you.walkingtracker.data.db.StepDay
import com.you.walkingtracker.data.db.TrackPoint
import com.you.walkingtracker.data.db.Walk
import com.you.walkingtracker.map.ImportState
import com.you.walkingtracker.map.MapInfo
import com.you.walkingtracker.tracking.GraceDayStreakCalculator
import com.you.walkingtracker.tracking.LiveSnapshot
import com.you.walkingtracker.tracking.StepCounterMonitor
import com.you.walkingtracker.tracking.TrackingService
import com.you.walkingtracker.tracking.TrackingState
import com.you.walkingtracker.tracking.TrackingStateHolder
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.LocalDate

data class TodayUiState(
    val settings: Settings = Settings(),
    val steps: Long = 0,
    val distanceM: Double = 0.0,
    val movingTimeS: Long = 0,
    val avgSpeed: Double = 0.0,
    val caloriesActive: Double = 0.0,
    val floors: Int = 0,
    val walksCount: Int = 0,
    val lastWalk: Walk? = null,
    val streakResult: GraceDayStreakCalculator.StreakResult = GraceDayStreakCalculator.StreakResult(0, 0, false, emptyList()),
    val tracking: TrackingState = TrackingState.IDLE,
    val mapInfo: MapInfo? = null,
    val importState: ImportState = ImportState.Idle,
)

@OptIn(ExperimentalCoroutinesApi::class)
class TodayViewModel(private val container: AppContainer) : ViewModel() {
    private val today = MutableStateFlow(LocalDate.now())
    private val stepMonitor = StepCounterMonitor(container.applicationContext, container.stepRepository, viewModelScope)

    private val stepDay = today.flatMapLatest { container.stepRepository.observe(it) }
    private val allStepDays = container.stepRepository.observeAll()
    private val todayWalks = today.flatMapLatest { container.walkRepository.observeWalksOn(it) }
    private val allWalks = container.walkRepository.observeAllWalks()

    val state: StateFlow<TodayUiState> = combine(
        combine(stepDay, allStepDays, todayWalks, ::Triple),
        allWalks,
        TrackingStateHolder.snapshot,
        container.settings.settings,
        combine(container.mapFileManager.mapInfo, container.mapFileManager.importState, ::Pair),
    ) { (day, stepDayList, walkList), allList, live, settings, (mapInfo, importState) ->
        build(day, stepDayList, walkList, allList, live, settings, mapInfo, importState)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), TodayUiState())

    private fun build(
        day: StepDay?,
        stepDayList: List<StepDay>,
        walkList: List<Walk>,
        allList: List<Walk>,
        live: LiveSnapshot,
        settings: Settings,
        mapInfo: MapInfo?,
        importState: ImportState,
    ): TodayUiState {
        val finished = walkList.filter { it.id != live.walkId }
        var distance = finished.sumOf { it.distanceM }
        var moving = finished.sumOf { it.movingTimeS }
        var calories = finished.sumOf { it.caloriesActive }
        var floors = finished.sumOf { it.floors }
        var count = finished.count { it.distanceM >= 30.0 }
        if (live.isActive && live.walkId != null) {
            distance += live.distanceM
            moving += live.movingTimeS
            calories += live.caloriesActive
            floors += live.floors
            count += 1
        }
        val latestFinished = allList.firstOrNull { it.endTime != null && it.distanceM >= 30.0 }
        val streak = GraceDayStreakCalculator.evaluate(
            today = today.value,
            stepDays = stepDayList,
            walks = allList,
            stepGoal = settings.stepGoal,
            minGoalPct = settings.streakMinGoalPct,
            minWalkDistanceM = settings.streakMinWalkDistanceM.toDouble(),
        )
        return TodayUiState(
            settings = settings,
            steps = day?.steps ?: 0,
            distanceM = distance,
            movingTimeS = moving,
            avgSpeed = if (moving > 0) distance / moving else 0.0,
            caloriesActive = calories,
            floors = floors,
            walksCount = count,
            lastWalk = latestFinished,
            streakResult = streak,
            tracking = live.state,
            mapInfo = mapInfo,
            importState = importState,
        )
    }

    suspend fun loadPointsForWalk(walkId: Long): List<TrackPoint> = container.walkRepository.points(walkId)

    fun onStart() {
        today.value = LocalDate.now()
        stepMonitor.start()
    }

    fun onStop() = stepMonitor.stop()

    fun importMap(uri: Uri) {
        container.appScope.launch { container.mapFileManager.import(uri) }
    }

    fun dismissImportMessage() = container.mapFileManager.clearImportState()

    fun startWalk(context: Context) = TrackingService.start(context)

    fun startTreadmill(context: Context) = TrackingService.startTreadmillManual(context)

    fun stopWalk(context: Context) = TrackingService.send(context, TrackingService.ACTION_STOP)

    override fun onCleared() {
        stepMonitor.stop()
    }
}
