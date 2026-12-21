package com.you.walkingtracker.tracking

import com.you.walkingtracker.data.db.Place

private const val NS_PER_S = 1_000_000_000L

/**
 * Pure Kotlin state machine for Places, Geofence & Activity Recognition triggers,
 * de-duplication, anti-jitter, auto-end, Dormant Zones, Probe Mode, Pre-roll backfill,
 * 60s Arrival auto-finish, and Diagnostics logging.
 *
 * Every decision invokes [decisionLogger] with (source, decision, reason):
 * - source: GEOFENCE_EXIT / GEOFENCE_ENTER / AR_WALKING / SIG_MOTION / BOOT / MANUAL / SERVICE
 * - decision: STARTED / ARMED / PROBE / DORMANT / PROMPT / IGNORED / ENDED / DISCARDED
 */
class TriggerStateMachine(
    private val cooldownNs: Long = 120 * NS_PER_S,
    private val exitDebounceNs: Long = 20 * NS_PER_S,
    private val insidePlaceDisplacementM: Double = 60.0,
    private val autoEndNoMovementNs: Long = 15 * 60 * NS_PER_S,
    private val probeMaxDurationNs: Long = 60 * NS_PER_S,
    private val probeRequiredDisplacementOutsideM: Double = 60.0,
    private val probeRequiredSteps: Int = 40,
    private val arrivalDormantStillNs: Long = 60 * NS_PER_S,
    private val stillAtKnownPlacePromptNs: Long = 90 * NS_PER_S,
    private val stillElsewherePromptNs: Long = 10 * 60 * NS_PER_S,
    private val walkEndedPromptTimeoutNs: Long = 3 * 60 * NS_PER_S,
    var decisionLogger: ((source: String, decision: String, reason: String) -> Unit)? = null,
) {
    companion object {
        const val SRC_GEOFENCE_EXIT = "GEOFENCE_EXIT"
        const val SRC_GEOFENCE_ENTER = "GEOFENCE_ENTER"
        const val SRC_AR_WALKING = "AR_WALKING"
        const val SRC_SIG_MOTION = "SIG_MOTION"
        const val SRC_BOOT = "BOOT"
        const val SRC_MANUAL = "MANUAL"
        const val SRC_SERVICE = "SERVICE"

        const val DEC_STARTED = "STARTED"
        const val DEC_ARMED = "ARMED"
        const val DEC_PROBE = "PROBE"
        const val DEC_DORMANT = "DORMANT"
        const val DEC_PROMPT = "PROMPT"
        const val DEC_IGNORED = "IGNORED"
        const val DEC_ENDED = "ENDED"
        const val DEC_DISCARDED = "DISCARDED"

        fun findContaining(lat: Double, lon: Double, places: List<Place>): Place? =
            places
                .map { it to Geo.distanceM(it.lat, it.lon, lat, lon) }
                .filter { (p, d) -> d <= p.radiusM }
                .minByOrNull { it.second }
                ?.first

        fun findContainingDormantZone(lat: Double, lon: Double, places: List<Place>, useExitHysteresis: Boolean = false): Place? =
            places
                .filter { it.dormant }
                .map { p ->
                    val r = if (useExitHysteresis) p.exitHysteresisRadiusM.toDouble() else p.dormantRadiusM.toDouble()
                    Triple(p, Geo.distanceM(p.lat, p.lon, lat, lon), r)
                }
                .filter { (_, d, r) -> d <= r }
                .minByOrNull { it.second }
                ?.first

        fun formatPlaceLabel(
            origin: Place?,
            destination: Place?,
            netDisplacementM: Double? = null,
        ): String? = when {
            origin != null && destination != null -> {
                // v5 Part 1 item 9: If origin == destination and net displacement < 100 m, never label "X -> X". Use "Around <place>".
                if ((origin.id == destination.id || origin.name.equals(destination.name, ignoreCase = true)) &&
                    (netDisplacementM == null || netDisplacementM < 100.0)
                ) {
                    "Around ${origin.name}"
                } else {
                    "${origin.name} -> ${destination.name}"
                }
            }
            origin == null && destination != null -> "Walk -> ${destination.name}"
            origin != null && destination == null -> "${origin.name} -> Walk"
            else -> null
        }
    }

    sealed interface Action {
        data object Ignored : Action
        data class EnterArmed(val originPlace: Place?) : Action
        data class EnterProbe(val zone: Place, val source: String) : Action
        data class ReturnToDormant(val zone: Place?, val reason: String) : Action
        data class PromoteToRecording(val originPlace: Place?) : Action
        data class PromoteFromProbe(
            val originPlace: Place,
            val preRollDistanceM: Double,
            val preRollSteps: Int,
            val startCenter: RoutePoint,
        ) : Action
        data class SetOriginPlace(val originPlace: Place) : Action
        data class PromptWalkEnded(val place: Place?, val reason: String) : Action
        data class AutoEndWalk(val destinationPlace: Place?, val label: String?) : Action
    }

    private enum class ArmedReason {
        MANUAL,
        BOOT,
        GEOFENCE_EXIT,
        ACTIVITY_WALKING,
    }

    var state: TrackingState = TrackingState.IDLE
        private set

    var originPlace: Place? = null
        private set

    var isProbing: Boolean = false
        private set
    var probeZone: Place? = null
        private set
    var probeSteps: Int = 0
        private set
    private var probeStartedNs: Long = 0L

    private var arrivalZone: Place? = null
    private var arrivalEnteredNs: Long = 0L
    private var walkEndedPromptedAtNs: Long? = null

    private var armedReason: ArmedReason? = null
    private var armedAtNs: Long = 0L
    private var armedAnchorLat: Double? = null
    private var armedAnchorLon: Double? = null
    private var armedInsidePlace: Place? = null
    private var exitFixesOutsideCount: Int = 0
    private var lastFinishedAtNs: Long? = null
    private var lastMovementNs: Long = 0L

    private fun emitLog(source: String, decision: String, reason: String) {
        decisionLogger?.invoke(source, decision, reason)
    }

    fun inCooldown(nowNs: Long): Boolean {
        val fin = lastFinishedAtNs ?: return false
        return nowNs - fin < cooldownNs
    }

    /** Manual Start from UI bypasses automatic trigger cooldowns and goes straight to ARMED/RECORDING. */
    fun onManualStart(nowNs: Long, currentPlace: Place? = null): Action {
        if (state != TrackingState.IDLE) {
            emitLog(SRC_MANUAL, DEC_IGNORED, "Manual start ignored because state is already $state")
            return Action.Ignored
        }
        state = TrackingState.ARMED
        originPlace = currentPlace
        armedReason = ArmedReason.MANUAL
        armedAtNs = nowNs
        armedInsidePlace = null
        armedAnchorLat = null
        armedAnchorLon = null
        exitFixesOutsideCount = 0
        lastMovementNs = nowNs
        emitLog(SRC_MANUAL, DEC_ARMED, "Armed from manual start" + (currentPlace?.let { " at ${it.name}" } ?: ""))
        return Action.EnterArmed(currentPlace)
    }

    /** BootReceiver starts service into ARMED; service promotes to RECORDING if outside Home. */
    fun onBootArmed(nowNs: Long): Action {
        if (state != TrackingState.IDLE) {
            emitLog(SRC_BOOT, DEC_IGNORED, "Boot arm ignored because state is already $state")
            return Action.Ignored
        }
        state = TrackingState.ARMED
        originPlace = null
        armedReason = ArmedReason.BOOT
        armedAtNs = nowNs
        armedInsidePlace = null
        armedAnchorLat = null
        armedAnchorLon = null
        exitFixesOutsideCount = 0
        lastMovementNs = nowNs
        emitLog(SRC_BOOT, DEC_ARMED, "Armed after device boot; checking if outside Home")
        return Action.EnterArmed(null)
    }

    /** Geofence EXIT event for [place]. */
    fun onGeofenceExit(place: Place, nowNs: Long): Action {
        when (state) {
            TrackingState.IDLE -> {
                if (inCooldown(nowNs)) {
                    emitLog(SRC_GEOFENCE_EXIT, DEC_IGNORED, "Exit from ${place.name} ignored during 2-min post-walk cooldown")
                    return Action.Ignored
                }
                state = TrackingState.ARMED
                originPlace = place
                armedReason = ArmedReason.GEOFENCE_EXIT
                armedAtNs = nowNs
                armedInsidePlace = place
                armedAnchorLat = null
                armedAnchorLon = null
                exitFixesOutsideCount = 0
                lastMovementNs = nowNs
                emitLog(SRC_GEOFENCE_EXIT, DEC_ARMED, "Armed on geofence EXIT from ${place.name}; waiting 20s + 2 fixes outside radius")
                return Action.EnterArmed(place)
            }
            TrackingState.ARMED, TrackingState.RECORDING, TrackingState.PAUSED -> {
                // Rule (c): do not restart; just set originPlace if unset.
                if (originPlace == null) {
                    originPlace = place
                    emitLog(SRC_GEOFENCE_EXIT, DEC_IGNORED, "Already $state; attached originPlace=${place.name} without restarting")
                    return Action.SetOriginPlace(place)
                }
                emitLog(SRC_GEOFENCE_EXIT, DEC_IGNORED, "Duplicate geofence EXIT from ${place.name} while $state")
                return Action.Ignored
            }
            TrackingState.FINISHING -> {
                emitLog(SRC_GEOFENCE_EXIT, DEC_IGNORED, "Geofence EXIT from ${place.name} ignored while FINISHING")
                return Action.Ignored
            }
        }
    }

    /** Activity Recognition WALKING transition event. */
    fun onWalkingTransition(
        nowNs: Long,
        currentLat: Double?,
        currentLon: Double?,
        places: List<Place>,
    ): Action {
        // Rule (a): If already ARMED, RECORDING, or PAUSED, ignore second start trigger.
        if (state != TrackingState.IDLE) {
            emitLog(SRC_AR_WALKING, DEC_IGNORED, "WALKING transition ignored because state is already $state")
            return Action.Ignored
        }
        // Rule (d): 2-minute cooldown after FINISHING.
        if (inCooldown(nowNs)) {
            emitLog(SRC_AR_WALKING, DEC_IGNORED, "WALKING transition ignored during 2-min post-walk cooldown")
            return Action.Ignored
        }

        val containing = if (currentLat != null && currentLon != null) {
            findContaining(currentLat, currentLon, places)
        } else {
            null
        }
        state = TrackingState.ARMED
        originPlace = containing
        armedReason = ArmedReason.ACTIVITY_WALKING
        armedAtNs = nowNs
        armedInsidePlace = containing
        armedAnchorLat = currentLat
        armedAnchorLon = currentLon
        exitFixesOutsideCount = 0
        lastMovementNs = nowNs
        val msg = if (containing != null) {
            "Armed on WALKING inside ${containing.name}; waiting for radius exit or 60m displacement"
        } else {
            "Armed on WALKING transition outside saved places"
        }
        emitLog(SRC_AR_WALKING, DEC_ARMED, msg)
        return Action.EnterArmed(containing)
    }

    /** Geofence ENTER event at [place]. Ends an active walk and labels it "Origin -> Destination". */
    fun onGeofenceEnter(place: Place, nowNs: Long): Action {
        if (state != TrackingState.RECORDING && state != TrackingState.PAUSED) {
            emitLog(SRC_GEOFENCE_ENTER, DEC_IGNORED, "Geofence ENTER at ${place.name} ignored while $state")
            return Action.Ignored
        }
        if (originPlace?.id == place.id && nowNs - armedAtNs < 60 * NS_PER_S) {
            emitLog(SRC_GEOFENCE_ENTER, DEC_IGNORED, "Geofence ENTER at origin ${place.name} ignored (<60s after start)")
            return Action.Ignored
        }
        val label = formatPlaceLabel(originPlace, place)
        emitLog(SRC_GEOFENCE_ENTER, DEC_ENDED, "Auto-ending walk on ENTER at ${place.name} ($label)")
        return Action.AutoEndWalk(destinationPlace = place, label = label)
    }

    /**
     * Evaluates a location fix while ARMED, RECORDING, or PAUSED.
     * Handles ARMED -> RECORDING promotion according to rules (b), (e), and boot check.
     */
    fun onLocationFix(
        nowNs: Long,
        lat: Double,
        lon: Double,
        accuracyM: Float,
        places: List<Place>,
    ): Action {
        if (accuracyM > 25f) return Action.Ignored
        if (state != TrackingState.ARMED) return Action.Ignored

        val anchorLat = armedAnchorLat
        val anchorLon = armedAnchorLon
        if (anchorLat == null || anchorLon == null) {
            armedAnchorLat = lat
            armedAnchorLon = lon
            if (armedInsidePlace == null && armedReason == ArmedReason.ACTIVITY_WALKING) {
                val p = findContaining(lat, lon, places)
                if (p != null) {
                    armedInsidePlace = p
                    if (originPlace == null) originPlace = p
                }
            }
        }

        when (armedReason) {
            ArmedReason.MANUAL -> {
                if (originPlace == null) originPlace = findContaining(lat, lon, places)
                return promote(nowNs, SRC_MANUAL, "Promoted manual start to RECORDING")
            }
            ArmedReason.BOOT -> {
                val home = places.firstOrNull { it.placeType == com.you.walkingtracker.data.db.PlaceType.Home }
                    ?: places.firstOrNull()
                val insidePlace = findContaining(lat, lon, places)
                if (home != null && insidePlace == null) {
                    originPlace = home
                    return promote(nowNs, SRC_BOOT, "Post-boot fix is outside ${home.name}; promoted to RECORDING")
                }
                return Action.Ignored
            }
            ArmedReason.GEOFENCE_EXIT -> {
                val place = armedInsidePlace ?: originPlace
                val isOutside = place == null || Geo.distanceM(place.lat, place.lon, lat, lon) > place.radiusM
                if (isOutside) {
                    exitFixesOutsideCount++
                    if (nowNs - armedAtNs >= exitDebounceNs && exitFixesOutsideCount >= 2) {
                        return promote(
                            nowNs,
                            SRC_GEOFENCE_EXIT,
                            "Confirmed 2 fixes outside ${place?.name ?: "place"} after >=20s; promoted to RECORDING",
                        )
                    }
                } else {
                    exitFixesOutsideCount = 0
                }
                return Action.Ignored
            }
            ArmedReason.ACTIVITY_WALKING, null -> {
                val place = armedInsidePlace
                if (place == null) {
                    return promote(nowNs, SRC_AR_WALKING, "WALKING fix outside saved places; promoted to RECORDING")
                }
                val distFromPlaceCenter = Geo.distanceM(place.lat, place.lon, lat, lon)
                val distFromAnchor = if (armedAnchorLat != null && armedAnchorLon != null) {
                    Geo.distanceM(armedAnchorLat!!, armedAnchorLon!!, lat, lon)
                } else {
                    0.0
                }
                if (distFromPlaceCenter > place.radiusM || distFromAnchor >= insidePlaceDisplacementM) {
                    return promote(
                        nowNs,
                        SRC_AR_WALKING,
                        "Displaced ${distFromAnchor.toInt()}m / exited ${place.name}; promoted to RECORDING",
                    )
                }
                return Action.Ignored
            }
        }
    }

    /** Called once per second during RECORDING/PAUSED to check the 15-minute no-movement auto-end. */
    fun onTick(nowNs: Long, isMoving: Boolean, currentLat: Double?, currentLon: Double?, places: List<Place>): Action {
        if (state != TrackingState.RECORDING && state != TrackingState.PAUSED) return Action.Ignored
        if (isMoving) {
            lastMovementNs = nowNs
            return Action.Ignored
        }
        if (nowNs - lastMovementNs >= autoEndNoMovementNs) {
            val dest = if (currentLat != null && currentLon != null) findContaining(currentLat, currentLon, places) else null
            val label = formatPlaceLabel(originPlace, dest)
            emitLog(SRC_SERVICE, DEC_ENDED, "Auto-ending walk after 15 minutes with no movement")
            return Action.AutoEndWalk(destinationPlace = dest, label = label)
        }
        return Action.Ignored
    }

    fun onPaused() {
        if (state == TrackingState.RECORDING) state = TrackingState.PAUSED
    }

    fun onResumed(nowNs: Long) {
        if (state == TrackingState.PAUSED) {
            state = TrackingState.RECORDING
            lastMovementNs = nowNs
        }
    }

    fun onFinishing(nowNs: Long) {
        state = TrackingState.FINISHING
        lastFinishedAtNs = nowNs
    }

    fun onIdle(nowNs: Long? = null) {
        if (state == TrackingState.FINISHING && nowNs != null) {
            lastFinishedAtNs = nowNs
        }
        state = TrackingState.IDLE
        originPlace = null
        isProbing = false
        probeZone = null
        probeSteps = 0
        probeStartedNs = 0L
        arrivalZone = null
        arrivalEnteredNs = 0L
        walkEndedPromptedAtNs = null
        armedReason = null
        armedInsidePlace = null
        armedAnchorLat = null
        armedAnchorLon = null
        exitFixesOutsideCount = 0
    }

    /**
     * v5 Part 1 item 1 & 2:
     * Steps taken inside a dormant zone count toward daily total (in PassiveStepCounter)
     * but never create a walk when IDLE. While in PROBE mode, steps count toward the
     * >= 40 step probe gate and pre-roll backfill.
     */
    fun onStepInZoneOrProbe(): Action {
        if (isProbing && state == TrackingState.ARMED) {
            probeSteps++
        }
        return Action.Ignored
    }

    /**
     * v5 Part 1 item 2:
     * Waking inside a dormant zone (from GEOFENCE_EXIT, AR_WALKING, or SIG_MOTION)
     * starts PROBE mode: balanced-power GPS for at most 60 s.
     */
    fun onWakeInDormantZone(source: String, zone: Place, nowNs: Long): Action {
        if (state != TrackingState.IDLE) {
            if (originPlace == null) {
                originPlace = zone
                emitLog(source, DEC_IGNORED, "Already $state; attached originPlace=${zone.name}")
                return Action.SetOriginPlace(zone)
            }
            emitLog(source, DEC_IGNORED, "Wake in ${zone.name} ($source) ignored because state is $state")
            return Action.Ignored
        }
        if (inCooldown(nowNs)) {
            emitLog(source, DEC_IGNORED, "Wake in ${zone.name} ($source) ignored during 2-min post-walk cooldown")
            return Action.Ignored
        }
        state = TrackingState.ARMED
        isProbing = true
        probeZone = zone
        probeSteps = 0
        probeStartedNs = nowNs
        originPlace = zone
        armedAtNs = nowNs
        lastMovementNs = nowNs
        emitLog(
            source,
            DEC_PROBE,
            "Entered 60s PROBE mode for dormant zone ${zone.name} (r=${zone.dormantRadiusM.toInt()}m, need >=60m outside & >=40 steps)",
        )
        return Action.EnterProbe(zone, source)
    }

    /**
     * v5 Part 1 item 2:
     * Evaluates a balanced-power GPS fix during PROBE mode (at most 60 s).
     * Starts RECORDING only if displacement is >= 60 m outside the dormant radius
     * (using exit hysteresis radius + 30 m or dormantRadiusM + 60 m) AND probeSteps >= 40.
     * Pre-roll distance from door to zone edge is filled in as probeSteps * strideM ("~"),
     * and the walk start point is the place centre.
     */
    fun onProbeFix(
        nowNs: Long,
        lat: Double,
        lon: Double,
        accuracyM: Float,
        strideM: Double = 0.72,
    ): Action {
        if (!isProbing || state != TrackingState.ARMED) return Action.Ignored
        val zone = probeZone ?: return Action.Ignored
        if (nowNs - probeStartedNs > probeMaxDurationNs) {
            emitLog(
                SRC_SERVICE,
                DEC_DORMANT,
                "PROBE timed out after 60s at ${zone.name} (steps=$probeSteps); returning to dormant",
            )
            onIdle(nowNs)
            return Action.ReturnToDormant(zone, "Probe timeout (60s)")
        }
        if (accuracyM > 25f) return Action.Ignored

        val distFromCenterM = Geo.distanceM(zone.lat, zone.lon, lat, lon)
        val baseRadiusM = maxOf(zone.radiusM, zone.dormantRadiusM).toDouble()
        val outsideRadiusM = distFromCenterM - baseRadiusM

        if (outsideRadiusM >= probeRequiredDisplacementOutsideM && probeSteps >= probeRequiredSteps) {
            val safeStride = strideM.coerceIn(0.3, 1.6)
            val preRollDist = probeSteps * safeStride
            val center = RoutePoint(zone.lat, zone.lon)
            isProbing = false
            state = TrackingState.RECORDING
            lastMovementNs = nowNs
            emitLog(
                SRC_SERVICE,
                DEC_STARTED,
                "PROBE succeeded at ${zone.name}: ${outsideRadiusM.toInt()}m outside radius, $probeSteps steps -> pre-roll ~${preRollDist.toInt()}m",
            )
            return Action.PromoteFromProbe(
                originPlace = zone,
                preRollDistanceM = preRollDist,
                preRollSteps = probeSteps,
                startCenter = center,
            )
        }
        return Action.Ignored
    }

    /**
     * Explicitly checks if PROBE mode has exceeded 60 s on a 1 Hz timer tick even when no GPS fix arrived.
     */
    fun checkProbeTimeout(nowNs: Long): Action {
        if (!isProbing || state != TrackingState.ARMED) return Action.Ignored
        if (nowNs - probeStartedNs > probeMaxDurationNs) {
            val zone = probeZone
            emitLog(
                SRC_SERVICE,
                DEC_DORMANT,
                "PROBE timed out after 60s at ${zone?.name ?: "zone"} (steps=$probeSteps); returning to dormant",
            )
            onIdle(nowNs)
            return Action.ReturnToDormant(zone, "Probe timeout (60s)")
        }
        return Action.Ignored
    }

    /**
     * v5 Part 1 item 2:
     * - Arrival: entering a dormant zone and staying 60 s with ~0 steps (<= 2 steps in last 60 s)
     *   auto-finishes the walk and stops the service, saving originPlaceId and destinationPlaceId.
     * - Elsewhere: still for 90 s at a known place, or 10 min still elsewhere, posts a "Walk ended?"
     *   notification with Finish / Keep going / Not a walk (auto-finishes if no answer in 3 min).
     */
    fun onV5ArrivalAndStillnessTick(
        nowNs: Long,
        isMoving: Boolean,
        stepsInLast60s: Int,
        currentLat: Double?,
        currentLon: Double?,
        places: List<Place>,
    ): Action {
        if (state != TrackingState.RECORDING && state != TrackingState.PAUSED) return Action.Ignored

        if (isMoving) {
            lastMovementNs = nowNs
            walkEndedPromptedAtNs = null
        }

        // Check if user was prompted "Walk ended?" and hasn't answered in 3 minutes
        val promptedAt = walkEndedPromptedAtNs
        if (promptedAt != null && nowNs - promptedAt >= walkEndedPromptTimeoutNs) {
            val dest = if (currentLat != null && currentLon != null) {
                findContainingDormantZone(currentLat, currentLon, places) ?: findContaining(currentLat, currentLon, places)
            } else {
                null
            }
            val netDisp = if (originPlace != null && currentLat != null && currentLon != null) {
                Geo.distanceM(originPlace!!.lat, originPlace!!.lon, currentLat, currentLon)
            } else {
                null
            }
            val label = formatPlaceLabel(originPlace, dest, netDisp)
            walkEndedPromptedAtNs = null
            emitLog(SRC_SERVICE, DEC_ENDED, "Auto-finishing walk 3 min after unanswered 'Walk ended?' prompt")
            return Action.AutoEndWalk(destinationPlace = dest, label = label)
        }

        // 1. Arrival in a dormant zone: stay 60 s with ~0 steps
        val dormantDest = if (currentLat != null && currentLon != null) {
            findContainingDormantZone(currentLat, currentLon, places)
        } else {
            null
        }
        if (dormantDest != null && !(originPlace?.id == dormantDest.id && nowNs - armedAtNs < 60 * NS_PER_S)) {
            if (arrivalZone?.id != dormantDest.id) {
                arrivalZone = dormantDest
                arrivalEnteredNs = nowNs
            }
            if (stepsInLast60s <= 2 && !isMoving) {
                if (nowNs - arrivalEnteredNs >= arrivalDormantStillNs) {
                    val netDisp = if (originPlace != null && currentLat != null && currentLon != null) {
                        Geo.distanceM(originPlace!!.lat, originPlace!!.lon, currentLat, currentLon)
                    } else {
                        null
                    }
                    val label = formatPlaceLabel(originPlace, dormantDest, netDisp)
                    emitLog(
                        SRC_GEOFENCE_ENTER,
                        DEC_ENDED,
                        "Arrived at dormant zone ${dormantDest.name} and stayed 60s with ~0 steps ($label)",
                    )
                    return Action.AutoEndWalk(destinationPlace = dormantDest, label = label)
                }
                return Action.Ignored
            } else {
                // Reset the 60s stillness timer inside the zone while the user is still walking
                arrivalEnteredNs = nowNs
            }
        } else {
            arrivalZone = null
            arrivalEnteredNs = 0L
        }

        // 2. Elsewhere stillness: 90 s at a known place, or 10 min elsewhere -> "Walk ended?" prompt
        if (!isMoving && walkEndedPromptedAtNs == null) {
            val stillDurationNs = nowNs - lastMovementNs
            val knownPlace = if (currentLat != null && currentLon != null) {
                findContaining(currentLat, currentLon, places) ?: dormantDest
            } else {
                null
            }
            if (knownPlace != null && stillDurationNs >= stillAtKnownPlacePromptNs) {
                walkEndedPromptedAtNs = nowNs
                val reason = "Still for 90s at ${knownPlace.name}"
                emitLog(SRC_SERVICE, DEC_PROMPT, "Posting 'Walk ended?' notification: $reason")
                return Action.PromptWalkEnded(knownPlace, reason)
            }
            if (knownPlace == null && stillDurationNs >= stillElsewherePromptNs) {
                walkEndedPromptedAtNs = nowNs
                val reason = "Still for 10 min"
                emitLog(SRC_SERVICE, DEC_PROMPT, "Posting 'Walk ended?' notification: $reason")
                return Action.PromptWalkEnded(null, reason)
            }
        }

        return Action.Ignored
    }

    /** Called when user taps "Keep going" on the "Walk ended?" notification. */
    fun onKeepGoing(nowNs: Long) {
        walkEndedPromptedAtNs = null
        lastMovementNs = nowNs
        arrivalEnteredNs = nowNs
        emitLog(SRC_MANUAL, DEC_STARTED, "User tapped 'Keep going' on Walk ended prompt")
    }

    private fun promote(nowNs: Long, source: String, reason: String): Action {
        state = TrackingState.RECORDING
        lastMovementNs = nowNs
        emitLog(source, DEC_STARTED, reason)
        return Action.PromoteToRecording(originPlace)
    }
}
