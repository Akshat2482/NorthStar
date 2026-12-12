package com.akshat2482.northstar.car

import androidx.car.app.CarContext
import androidx.car.app.model.CarIcon
import androidx.car.app.model.DateTimeWithZone
import androidx.car.app.model.Distance
import androidx.car.app.navigation.model.Maneuver as CarManeuver
import androidx.car.app.navigation.model.Step as CarStep
import androidx.car.app.navigation.model.TravelEstimate
import androidx.core.graphics.drawable.IconCompat
import com.akshat2482.northstar.R
import com.akshat2482.northstar.core.Maneuver
import com.akshat2482.northstar.core.Step
import com.akshat2482.northstar.core.maneuverLabel
import java.util.TimeZone

/** A white text label as a map-button icon, such as "2D" or "3D". */
fun CarContext.textIcon(text: String): CarIcon {
    val size = 96
    val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.ARGB_8888)
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.WHITE
        textSize = 46f
        typeface = android.graphics.Typeface.DEFAULT_BOLD
        textAlign = android.graphics.Paint.Align.CENTER
    }
    android.graphics.Canvas(bitmap).drawText(text, size / 2f, size / 2f - (paint.descent() + paint.ascent()) / 2, paint)
    return CarIcon.Builder(IconCompat.createWithBitmap(bitmap)).build()
}

fun CarContext.icon(resource: Int): CarIcon = CarIcon.Builder(IconCompat.createWithResource(this, resource)).build()

fun distance(meters: Double): Distance =
    if (meters < 300) Distance.create(Math.round(meters * 3.28084 / 10) * 10.0, Distance.UNIT_FEET)
    else Distance.create(meters / 1609.344, Distance.UNIT_MILES_P1)

fun estimate(meters: Double, seconds: Double): TravelEstimate =
    TravelEstimate.Builder(
        distance(meters),
        DateTimeWithZone.create(System.currentTimeMillis() + (seconds * 1000).toLong(), TimeZone.getDefault()),
    ).setRemainingTimeSeconds(seconds.toLong()).build()

private fun maneuver(context: CarContext, source: Maneuver): CarManeuver {
    val left = source.modifier?.contains("left") == true
    val slight = source.modifier?.contains("slight") == true
    val sharp = source.modifier?.contains("sharp") == true
    val type = when {
        source.type == "arrive" -> CarManeuver.TYPE_DESTINATION
        source.type == "depart" -> CarManeuver.TYPE_DEPART
        source.type.contains("roundabout") || source.type == "rotary" -> CarManeuver.TYPE_ROUNDABOUT_ENTER_CCW
        source.modifier == "uturn" -> CarManeuver.TYPE_U_TURN_LEFT
        source.modifier == null || source.modifier == "straight" -> CarManeuver.TYPE_STRAIGHT
        source.type == "off ramp" -> if (left) CarManeuver.TYPE_OFF_RAMP_NORMAL_LEFT else CarManeuver.TYPE_OFF_RAMP_NORMAL_RIGHT
        source.type == "fork" -> if (left) CarManeuver.TYPE_FORK_LEFT else CarManeuver.TYPE_FORK_RIGHT
        slight -> if (left) CarManeuver.TYPE_TURN_SLIGHT_LEFT else CarManeuver.TYPE_TURN_SLIGHT_RIGHT
        sharp -> if (left) CarManeuver.TYPE_TURN_SHARP_LEFT else CarManeuver.TYPE_TURN_SHARP_RIGHT
        else -> if (left) CarManeuver.TYPE_TURN_NORMAL_LEFT else CarManeuver.TYPE_TURN_NORMAL_RIGHT
    }
    val drawable = when {
        source.type == "arrive" -> R.drawable.ic_arrive
        source.type.contains("roundabout") || source.type == "rotary" -> R.drawable.ic_roundabout
        source.type != "depart" && left -> R.drawable.ic_left
        source.type != "depart" && source.modifier?.contains("right") == true -> R.drawable.ic_right
        else -> R.drawable.ic_straight
    }
    return CarManeuver.Builder(type).setIcon(context.icon(drawable)).build()
}

fun carStep(context: CarContext, step: Step): CarStep {
    // Just the road name keeps the turn card small.
    val builder = CarStep.Builder(step.name.ifBlank { maneuverLabel(step.maneuver, step.name) }).setManeuver(maneuver(context, step.maneuver))
    if (step.name.isNotBlank()) builder.setRoad(step.name)
    return builder.build()
}
