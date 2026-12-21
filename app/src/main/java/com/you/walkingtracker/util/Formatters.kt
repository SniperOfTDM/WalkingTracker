package com.you.walkingtracker.util

import com.you.walkingtracker.data.SpeedUnitOption
import com.you.walkingtracker.data.Units
import java.util.Locale
import kotlin.math.roundToLong

object Formatters {
    private const val M_PER_MILE = 1609.344
    private const val FT_PER_M = 3.28084

    fun distance(m: Double, units: Units): String = when (units) {
        Units.METRIC -> if (m < 1000) "${m.roundToLong()} m" else String.format(Locale.US, "%.2f km", m / 1000)
        Units.IMPERIAL -> {
            val mi = m / M_PER_MILE
            if (mi < 0.1) "${(m * FT_PER_M).roundToLong()} ft" else String.format(Locale.US, "%.2f mi", mi)
        }
    }

    fun speedValue(mps: Double, units: Units, opt: SpeedUnitOption = SpeedUnitOption.FOLLOW_UNITS): String = String.format(
        Locale.US,
        "%.1f",
        when (opt) {
            SpeedUnitOption.KMH -> mps * 3.6
            SpeedUnitOption.MPH -> mps * 3600 / M_PER_MILE
            SpeedUnitOption.MPS -> mps
            SpeedUnitOption.FOLLOW_UNITS -> when (units) {
                Units.METRIC -> mps * 3.6
                Units.IMPERIAL -> mps * 3600 / M_PER_MILE
            }
        },
    )

    fun speedUnit(units: Units, opt: SpeedUnitOption = SpeedUnitOption.FOLLOW_UNITS): String = when (opt) {
        SpeedUnitOption.KMH -> "km/h"
        SpeedUnitOption.MPH -> "mph"
        SpeedUnitOption.MPS -> "m/s"
        SpeedUnitOption.FOLLOW_UNITS -> if (units == Units.METRIC) "km/h" else "mph"
    }

    fun speed(mps: Double, units: Units, opt: SpeedUnitOption = SpeedUnitOption.FOLLOW_UNITS): String =
        "${speedValue(mps, units, opt)} ${speedUnit(units, opt)}"

    fun duration(seconds: Long): String {
        val s = seconds.coerceAtLeast(0)
        val h = s / 3600
        val m = (s % 3600) / 60
        val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec) else String.format(Locale.US, "%d:%02d", m, sec)
    }

    /** Pace as min per km (or mile). */
    fun pace(mps: Double, units: Units): String {
        val unitM = if (units == Units.METRIC) 1000.0 else M_PER_MILE
        val suffix = if (units == Units.METRIC) "/km" else "/mi"
        if (mps < 0.2) return "--:-- $suffix"
        val secPerUnit = (unitM / mps).roundToLong()
        if (secPerUnit >= 100 * 60) return "--:-- $suffix"
        return String.format(Locale.US, "%d:%02d %s", secPerUnit / 60, secPerUnit % 60, suffix)
    }
}
