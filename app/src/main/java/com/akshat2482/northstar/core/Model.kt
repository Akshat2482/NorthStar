package com.akshat2482.northstar.core

import kotlin.math.max
import kotlin.math.roundToInt
import java.util.Locale

data class LngLat(val lng: Double, val lat: Double)
/** [id] is set on search suggestions, which have no coordinates until they are picked. */
data class Place(val name: String, val label: String, val point: LngLat, val id: String? = null)
data class Maneuver(val type: String, val modifier: String?, val location: LngLat)
/** One lane on the approach to a maneuver. [use] is the arrow of this lane the route takes. */
data class Lane(val indications: List<String>, val valid: Boolean, val use: String?)

data class Step(
    val name: String,
    val distance: Double,
    val maneuver: Maneuver,
    val lanes: List<Lane> = emptyList(),
)
/** Something to watch for ahead on the route: an incident or a speed camera, [at] metres along it. */
data class Hazard(val kind: String, val title: String, val point: LngLat, val at: Double)

data class Route(
    val points: List<LngLat>,
    val distance: Double,
    val duration: Double,
    val steps: List<Step>,
    val trafficAware: Boolean = false,
    val signals: List<LngLat> = emptyList(),
    /** Posted limit in mph for each stretch between two route points; null where unknown. */
    val speedLimits: List<Int?> = emptyList(),
    /** Traffic on each stretch of the route: low, moderate, heavy or severe; empty without live traffic. */
    val congestion: List<String> = emptyList(),
    /** Live incidents on the route from Mapbox traffic. */
    val hazards: List<Hazard> = emptyList(),
)

fun formatDistance(meters: Double): String {
    val miles = meters / 1609.344
    return if (miles < 10) String.format(Locale.US, "%.1f mi", miles) else "${miles.roundToInt()} mi"
}

fun formatDuration(seconds: Double): String {
    val minutes = max(1, (seconds / 60).roundToInt())
    val hours = minutes / 60
    val rest = minutes % 60
    return when {
        hours == 0 -> "$minutes min"
        rest == 0 -> "$hours hr"
        else -> "$hours hr $rest min"
    }
}

fun maneuverLabel(maneuver: Maneuver, road: String): String {
    val raw = if (maneuver.type == "turn" && maneuver.modifier != null) {
        "Turn ${maneuver.modifier}"
    } else {
        maneuver.type.replace('_', ' ')
    }
    val text = raw.replaceFirstChar { it.uppercase() }
    return if (road.isNotBlank()) "$text onto $road" else text
}

fun maneuverGlyph(maneuver: Maneuver): String = when {
    maneuver.type == "arrive" -> "◎"
    maneuver.type.contains("roundabout") || maneuver.type == "rotary" -> "⟳"
    maneuver.type != "depart" && maneuver.modifier?.contains("left") == true -> "↰"
    maneuver.type != "depart" && maneuver.modifier?.contains("right") == true -> "↱"
    else -> "↑"
}
