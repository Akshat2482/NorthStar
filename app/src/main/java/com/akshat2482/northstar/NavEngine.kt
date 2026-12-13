package com.akshat2482.northstar

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import java.io.IOException
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import com.akshat2482.northstar.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

private const val MOVING_SPEED = 2.5 // m/s; above this the arrow follows the road
private const val STEP_SPEED = 0.7 // m/s; above this GPS says which way you are going
private const val COMPASS_HOLD = 3000L // ms the compass waits after GPS gave a direction

enum class Mode { IDLE, NAVIGATING, SIMULATING }

/** One drive shared by the phone screen and the car screen. Main thread only. */
@SuppressLint("StaticFieldLeak") // holds the application context only
object NavEngine {
    fun interface Listener {
        fun onDriveChanged()
        fun onMessage(message: String) {}
    }

    private val SAN_FRANCISCO = LngLat(-122.4194, 37.7749)

    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())
    private val network = Executors.newFixedThreadPool(2)
    private val listeners = CopyOnWriteArrayList<Listener>()
    private var tts: TextToSpeech? = null
    private var ttsReady = false

    var location: LngLat? = null; private set
    var heading = 0.0; private set
    var mapCenter = SAN_FRANCISCO
    var destination: Place? = null; private set
    /** Stops to make on the way to [destination], in order. */
    var stops: List<Place> = emptyList(); private set
    var routes: List<Route> = emptyList(); private set
    var selected = 0; private set
    var guidance: Guidance? = null; private set
    var mode = Mode.IDLE; private set
    var routing = false; private set
    var routeError: String? = null; private set
    var voiceEnabled = true; private set

    /** Bumped whenever the set of routes or the selection changes, so maps redraw lines. */
    var routeVersion = 0; private set

    val route: Route? get() = routes.getOrNull(selected)
    val driving: Boolean get() = mode != Mode.IDLE
    val origin: LngLat get() = location ?: mapCenter

    /** Where the vehicle arrow goes: the real fix, or the point reached in a preview. */
    val vehicle: LngLat?
        get() = when (mode) {
            Mode.SIMULATING -> guidance?.let { it.metrics.poseAt(it.progress).point }
            Mode.NAVIGATING -> glidePoint ?: guidance?.takeIf { it.onRoute }?.pose?.point ?: location
            Mode.IDLE -> null
        }

    private var requestId = 0
    private var accuracy = 0.0
    private var course: Double? = null // direction of travel, null when nearly still
    private var lastReroute = 0L
    private var speed = 0.0 // metres per second from the last fix

    /** The posted limit (mph) where you are driving, or null when unknown. */
    val speedLimit: Int? get() = if (driving) guidance?.speedLimit else null

    /** Speed in metres per second: from GPS when driving, from the pace of a preview drive. */
    val currentSpeed: Double
        get() = when (mode) {
            Mode.NAVIGATING -> speed
            Mode.SIMULATING -> route?.let { it.distance / (simulationLength / 1000.0) } ?: 0.0
            Mode.IDLE -> 0.0
        }
    private var fixTime = 0L

    // Lane-level detail for the next junction or exit, loaded from OpenStreetMap ahead of time.
    var junctionRoads: List<RoadWay> = emptyList(); private set
    var junctionVersion = 0; private set

    /** What the lane-level view is doing, shown in the footer while driving. */
    var laneStatus = ""; private set
    /** One line along each lane the route can use for the next turn, when lane data allows. */
    var junctionUse: List<List<LngLat>> = emptyList(); private set
    /** The lanes of the coming turn and where along the route it is, for highlighting the ones to use. */
    var junctionLanes: List<Lane> = emptyList(); private set
    var junctionEnd = 0.0; private set
    var junctionModifier: String? = null; private set
    /** Speed cameras along the route from OpenStreetMap. */
    private var cameraHazards: List<Hazard> = emptyList()
    private val spokenHazards = HashSet<String>()

    /** The next warning ahead and how far away it is, when close enough to matter. */
    fun upcomingHazard(): Pair<Hazard, Double>? {
        val current = guidance ?: return null
        val all = (current.route.hazards + cameraHazards).sortedBy { it.at }
        val found = all.firstOrNull {
            val ahead = it.at - current.progress
            ahead >= -5 && ahead <= (if (it.kind == "speed_camera") 800.0 else 3000.0)
        } ?: return null
        return found to (found.at - current.progress).coerceAtLeast(0.0)
    }

    private fun loadCameras() {
        val chosen = route ?: return
        cameraHazards = emptyList()
        spokenHazards.clear()
        val south = chosen.points.minOf { it.lat } - 0.005
        val north = chosen.points.maxOf { it.lat } + 0.005
        val west = chosen.points.minOf { it.lng } - 0.005
        val east = chosen.points.maxOf { it.lng } + 0.005
        if ((north - south) * (east - west) > 4.0) return
        network.execute {
            val found = runCatching { Api.cameras(doubleArrayOf(south, west, north, east)) }.getOrDefault(emptyList())
            val metrics = RouteMetrics(chosen.points)
            val onRoute = found.mapNotNull { p ->
                val m = metrics.match(p) ?: return@mapNotNull null
                if (m.distance > 30) null else Hazard("speed_camera", "Speed camera", p, m.alongRoute)
            }
            main.post { if (route === chosen) { cameraHazards = onRoute; changed() } }
        }
    }

    private fun announceHazard() {
        if (!voiceEnabled || !ttsReady) return
        val (hazard, distance) = upcomingHazard() ?: return
        if (distance > (if (hazard.kind == "speed_camera") 600.0 else 1600.0)) return
        if (!spokenHazards.add("${hazard.kind}@${hazard.at.toInt()}")) return
        tts?.speak(
            "${hazard.title} ahead in ${formatDistance(distance).replace(" mi", " miles")}",
            TextToSpeech.QUEUE_ADD, null, "hazard",
        )
    }

    /** Where along the route the light-blue turn path starts and ends, in metres. */
    var junctionFrom = 0.0; private set
    var junctionTo = 0.0; private set
    /** Lane lines along the road you arrive on and the road you turn onto, and nothing else. */
    var junctionLines: List<LaneLine> = emptyList(); private set
    /** The turn arrows painted in each lane before the junction. */
    var junctionArrows: List<LaneArrow> = emptyList(); private set
    /** Paved road surface (closed rings) under the lane lines, so the junction looks like a real road. */
    var junctionSurface: List<List<LngLat>> = emptyList(); private set
    val hasLaneUse: Boolean get() = junctionUse.isNotEmpty()
    /** How far right of the road's centre line the lane to use sits, in metres. */
    private var junctionShift = 0.0

    /** Sideways nudge for the arrow so it sits in the lane to use on the way to the turn. */
    val laneShiftNow: Double
        get() {
            if (!hasLaneUse) return 0.0
            val d = guidance?.distanceToNext ?: return 0.0
            val rampIn = ((150.0 - d) / 40.0).coerceIn(0.0, 1.0) // slide over between 150 and 110 m out
            val rampOut = (d / 60.0).coerceIn(0.0, 1.0)          // slide back toward the turn
            return junctionShift * minOf(rampIn, rampOut)
        }
    private var junctionStep = -1

    /** Close to a junction that has lane data: the map zooms in for a lane-level view. */
    val nearJunction: Boolean
        get() = driving && junctionUse.isNotEmpty() && (guidance?.distanceToNext ?: Double.MAX_VALUE) < maxOf(170.0, currentSpeed * 8)

    /** The lane lines are drawn from here until the junction is passed. */
    val showLanes: Boolean
        get() = driving && junctionUse.isNotEmpty() && (guidance?.distanceToNext ?: Double.MAX_VALUE) < 450

    /** At a turn with lane data, marks the path through it in light blue; the map style draws the lanes themselves. */
    private fun updateJunction() {
        val current = guidance ?: return
        if (current.stepIndex != junctionStep && junctionUse.isNotEmpty()) {
            junctionUse = emptyList()
            junctionLanes = emptyList()
            junctionVersion++
        }
        val step = current.nextStep ?: return
        if (current.stepIndex == junctionStep || current.distanceToNext > 1500 || step.maneuver.type == "arrive") return
        junctionStep = current.stepIndex
        junctionShift = 0.0
        if (step.lanes.isEmpty()) { laneStatus = "LANES: NONE FOR THIS TURN"; return }
        val end = current.progress + current.distanceToNext
        junctionLanes = step.lanes
        junctionEnd = end
        junctionModifier = step.maneuver.modifier
        junctionFrom = maxOf(0.0, end - 150)
        junctionTo = end + 60
        junctionUse = listOf(current.metrics.slice(junctionFrom, junctionTo))
        laneStatus = "LANES: ${step.lanes.size} (MAPBOX HD ROADS)"
        junctionVersion++
        changed()
    }

    /** Lines along the lanes to use for [step], matched to the road they are on. */
    /** One OpenStreetMap road turned to run the way the route does, with where the junction sits along it. */
    private class Axis(val road: RoadWay, val metrics: RouteMetrics, val at: Double)

    private fun axisOf(road: RoadWay, heading: Double, junction: LngLat): Axis? {
        val first = RouteMetrics(road.points)
        val match = first.match(junction) ?: return null
        val along = first.poseAt(match.alongRoute).heading
        val oriented = if (!road.oneway && kotlin.math.abs(bearingDifference(heading, along)) > 90)
            road.copy(points = road.points.reversed(), forward = road.backward, backward = road.forward) else road
        val metrics = RouteMetrics(oriented.points)
        val at = metrics.match(junction)?.alongRoute ?: return null
        return Axis(oriented, metrics, at)
    }

    /** Lane markings built on OpenStreetMap's own road lines, so they sit exactly on the roads of the map. */
    private fun laneOverlay(current: Guidance, step: Step, roads: List<RoadWay>) {
        junctionUse = emptyList()
        junctionArrows = emptyList()
        junctionLines = emptyList()
        junctionSurface = emptyList()
        junctionShift = 0.0
        val metrics = current.metrics
        val end = current.progress + current.distanceToNext
        val before = metrics.poseAt(end - 40)
        val after = metrics.poseAt(end + 30)
        val junction = step.maneuver.location
        val roadWay = LaneGeometry.roadAt(before.point, before.heading, roads)
        val exitWay = LaneGeometry.roadAt(after.point, after.heading, roads)
        val approach = roadWay?.takeIf { it.counted }?.let { axisOf(it, before.heading, junction) }
        val exit = exitWay?.takeIf { it.counted }?.let { axisOf(it, after.heading, junction) }
        val lines = ArrayList<LaneLine>()
        if (approach != null) {
            val a = approach.at
            val m = approach.metrics
            // Dashed lane dividers far from the turn, solid once the turn is close.
            val far = m.slice(maxOf(0.0, a - 150), a - 70)
            val near = m.slice(maxOf(0.0, a - 70), a - 9)
            lines += LaneGeometry.lines(approach.road.copy(points = far)).map { if (it.kind == "divider") it.copy(kind = "dash") else it }
            lines += LaneGeometry.lines(approach.road.copy(points = near))
            if (step.lanes.isNotEmpty()) {
                val approachPart = m.slice(maxOf(0.0, a - 130), a - 2)
                val exitPart = exit?.let { it.metrics.slice(it.at + 2, it.at + 70) }.orEmpty()
                val right = step.maneuver.modifier?.contains("right") == true
                val exitShift = if (exit != null && !exit.road.oneway) {
                    if (right) (exit.road.forward - 0.5) * LANE_WIDTH else 0.5 * LANE_WIDTH
                } else 0.0
                val valid = step.lanes.withIndex().filter { it.value.valid }.map { it.index }
                val oneway = approach.road.oneway
                junctionUse = valid.map { i ->
                    LaneGeometry.carpet(approachPart, exitPart, LaneGeometry.laneShift(i, step.lanes.size, oneway), exitShift)
                }
                junctionShift = valid.map { LaneGeometry.laneShift(it, step.lanes.size, oneway) }.average()
                junctionArrows = LaneGeometry.arrows(m, maxOf(1.0, a - 22), step.lanes, oneway)
            }
        }
        if (exit != null) {
            lines += LaneGeometry.lines(exit.road.copy(points = exit.metrics.slice(exit.at + 9, exit.at + 90)))
        }
        junctionLines = lines.filter { it.points.size > 1 }
        val surfaces = ArrayList<List<LngLat>>()
        val corners = ArrayList<LngLat>()
        if (approach != null) {
            val ring = LaneGeometry.surface(approach.road.copy(points = approach.metrics.slice(maxOf(0.0, approach.at - 150), approach.at - 2)))
            if (ring.isNotEmpty()) { surfaces += ring; corners += ring[ring.size / 2 - 1]; corners += ring[ring.size / 2] }
        }
        if (exit != null) {
            val ring = LaneGeometry.surface(exit.road.copy(points = exit.metrics.slice(exit.at + 2, exit.at + 90)))
            if (ring.isNotEmpty()) { surfaces += ring; corners += ring[0]; corners += ring[ring.size - 2] }
        }
        if (corners.size == 4) LaneGeometry.hull(corners).takeIf { it.isNotEmpty() }?.let { surfaces += it }
        junctionSurface = surfaces
    }

    private fun clearJunction() {
        junctionStep = -1
        junctionShift = 0.0
        laneStatus = ""
        junctionLanes = emptyList()
        if (junctionRoads.isNotEmpty() || junctionUse.isNotEmpty()) { junctionRoads = emptyList(); junctionUse = emptyList(); junctionArrows = emptyList(); junctionLines = emptyList(); junctionSurface = emptyList(); junctionVersion++ }
    }
    private var gpsHeadingAt = 0L
    var glideProgress = 0.0
        private set
    private var glidePoint: LngLat? = null

    /** The heading the map draws: eased between sensor readings so the arrow turns smoothly. */
    var displayHeading = 0.0; private set
    private var compassOn = false
    private val moving: Boolean get() = speed > MOVING_SPEED
    private var clients = 0
    private var listening = false
    private var announced = -1
    private var simulationStart = 0L
    private var simulationLength = 0L

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        tts = TextToSpeech(app) { status -> ttsReady = status == TextToSpeech.SUCCESS }
        tts?.setOnUtteranceProgressListener(object : android.speech.tts.UtteranceProgressListener() {
            override fun onStart(utteranceId: String?) {}
            override fun onDone(utteranceId: String?) { finishSpeech(utteranceId) }
            @Deprecated("Deprecated in Java")
            override fun onError(utteranceId: String?) { finishSpeech(utteranceId) }
            override fun onStop(utteranceId: String?, interrupted: Boolean) { finishSpeech(utteranceId) }
        })
    }

    private fun finishSpeech(id: String?) {
        val callback = id?.let { speechDone.remove(it) } ?: return
        main.post(callback)
    }

    fun addListener(listener: Listener) { listeners.addIfAbsent(listener) }
    fun removeListener(listener: Listener) { listeners.remove(listener) }
    private fun changed() {
        if (stops.isNotEmpty() && driving) checkStops()
        listeners.forEach { it.onDriveChanged() }
    }
    fun message(text: String) = listeners.forEach { it.onMessage(text) }

    /** Places matching [query], nearest to you first; falls back to a slower free search. */
    fun search(query: String, done: (Result<List<Place>>) -> Unit) {
        val near = origin
        network.execute {
            val result = runCatching { Api.suggest(query, near).ifEmpty { throw IOException("none") } }
                .recoverCatching { Api.search(query) }
            main.post { done(result) }
        }
    }

    /** Fills in the coordinates of a search suggestion, then hands back the place. */
    fun resolve(place: Place, done: (Result<Place>) -> Unit) {
        if (place.id == null) return done(Result.success(place))
        network.execute {
            val result = runCatching { Api.retrieve(place) }
            main.post { done(result) }
        }
    }

    fun setDestination(place: Place) {
        stop()
        stops = emptyList()
        destination = place
        calculate(rerouting = false)
    }

    private fun calculate(rerouting: Boolean) {
        val target = destination ?: return
        val id = ++requestId
        val from = if (driving) (vehicle ?: origin) else origin
        val via = stops.map { it.point }
        val direction = if (rerouting && mode == Mode.NAVIGATING) course else null
        routing = true
        routeError = null
        if (!rerouting) {
            routes = emptyList()
            guidance = null
            routeVersion++
        }
        changed()
        network.execute {
            val result = runCatching {
                // Some roads have no route in the given direction, so fall back to any direction.
                runCatching { Api.routes(from, target.point, direction, via) }
                    .getOrElse { if (direction == null) throw it else Api.routes(from, target.point, null, via) }
            }
            main.post {
                if (id != requestId) return@post
                routing = false
                result.onSuccess {
                    routes = it
                    selected = 0
                    guidance = Guidance(it[0])
                    announced = -1
                    clearJunction()
                    if (mode == Mode.NAVIGATING) snapToRoad()
                    if (mode == Mode.SIMULATING) { stopSimulation(); startSimulation() }
                    routeVersion++
                }.onFailure {
                    val text = it.message ?: "Unable to calculate this route."
                    if (rerouting) {
                        message("Could not find a new route. Keeping the current one.")
                    } else {
                        routeError = text
                        message(text)
                    }
                }
                changed()
            }
        }
    }

    /** Puts a new route's arrow on the road straight away, without waiting for the next fix. */
    private fun snapToRoad() {
        val current = guidance ?: return
        val point = location ?: return
        current.update(point, accuracy)
        if (current.onRoute && moving) heading = current.pose.heading
    }

    fun select(index: Int) {
        if (index !in routes.indices || index == selected) return
        stop()
        selected = index
        guidance = Guidance(routes[index])
        routeVersion++
        changed()
    }

    private var pendingStart = false

    fun startNavigation() {
        val chosen = route ?: return
        if (location == null) {
            // No fix yet: begin as soon as one arrives instead of silently doing nothing.
            message("Waiting for your location. Navigation starts as soon as it is found.")
            pendingStart = true
            startLocation()
            main.postDelayed({
                if (pendingStart) {
                    pendingStart = false
                    message("No location yet. Check location is on, or use Preview.")
                }
            }, 20_000)
            return
        }
        pendingStart = false
        stopSimulation()
        guidance = Guidance(chosen)
        announced = -1
        loadCameras()
        mode = Mode.NAVIGATING
        routeVersion++
        if (!moving) heading = guidance!!.pose.heading
        snapToRoad()
        displayHeading = heading
        glideProgress = guidance!!.progress
        glidePoint = null
        main.post(glide)
        startLocation()
        runCatching { ContextCompat.startForegroundService(app, Intent(app, DriveService::class.java)) }
        announce()
        changed()
    }

    /** Simulated drive along the route; needs no GPS. */
    fun startSimulation() {
        val chosen = route ?: return
        if (chosen.points.size < 2 || mode == Mode.NAVIGATING) return
        stopSimulation()
        guidance = Guidance(chosen)
        loadCameras()
        mode = Mode.SIMULATING
        routeVersion++
        heading = guidance!!.metrics.poseAt(0.0).heading
        displayHeading = heading
        simulationStart = System.currentTimeMillis() + 700
        simulationLength = (chosen.duration * 500).toLong().coerceIn(90_000, 900_000)
        main.post(tick)
        changed()
    }

    /** Test shortcut: jump a preview drive to about 260 m before the next turn. */
    fun skipToNextTurn() {
        val current = guidance ?: return
        if (mode != Mode.SIMULATING) return
        val target = (current.progress + current.distanceToNext - 260.0)
            .coerceIn(current.progress, current.metrics.total - 1.0)
        val fraction = target / current.metrics.total
        simulationStart = System.currentTimeMillis() - (fraction * simulationLength).toLong()
    }

    private val tick = object : Runnable {
        override fun run() {
            val current = guidance ?: return
            if (mode != Mode.SIMULATING) return
            val fraction = ((System.currentTimeMillis() - simulationStart).toDouble() / simulationLength).coerceIn(0.0, 1.0)
            current.advanceTo(current.metrics.total * fraction)
            updateJunction()
            // Ease the heading so the arrow and camera swing round corners gently.
            val aim = current.metrics.poseAt(current.progress + 5).heading
            heading = normalizeBearing(heading + bearingDifference(aim, heading) * 0.12)
            if (fraction >= 1.0) {
                stop()
                message("Preview complete.")
                return
            }
            changed()
            main.postDelayed(this, 33)
        }
    }

    private fun stopSimulation() = main.removeCallbacks(tick)

    /**
     * GPS arrives about once a second. Between fixes this carries the arrow forward at the
     * current speed and eases it toward each new fix, so it glides instead of jumping.
     */
    private val glide = object : Runnable {
        override fun run() {
            if (mode != Mode.NAVIGATING) { glidePoint = null; return }
            val current = guidance
            val here = location
            if (current != null && here != null) {
                val age = ((SystemClock.elapsedRealtime() - fixTime) / 1000.0).coerceIn(0.0, 1.5)
                val ahead = if (moving) speed * age else 0.0
                if (current.onRoute) {
                    val target = (current.progress + ahead).coerceAtMost(current.metrics.total)
                    glideProgress = if (Math.abs(target - glideProgress) > 60) target
                    else maxOf(glideProgress - 1.0, glideProgress + (target - glideProgress) * 0.18)
                    glidePoint = current.metrics.poseAt(glideProgress).point
                } else {
                    val target = if (moving && course != null) offsetPoint(here, course!!, ahead) else here
                    val from = glidePoint ?: target
                    glidePoint = if (distanceBetween(from, target) > 60) target else LngLat(
                        from.lng + (target.lng - from.lng) * 0.18,
                        from.lat + (target.lat - from.lat) * 0.18,
                    )
                }
                displayHeading = smoothBearing(displayHeading, heading, 0.25)
                changed()
            }
            main.postDelayed(this, 33)
        }
    }

    fun stop() {
        if (mode == Mode.IDLE) return
        val wasNavigating = mode == Mode.NAVIGATING
        mode = Mode.IDLE
        stopSimulation()
        clearJunction()
        main.removeCallbacks(glide)
        glidePoint = null
        tts?.stop()
        if (wasNavigating) app.stopService(Intent(app, DriveService::class.java))
        guidance = route?.let { Guidance(it) }
        routeVersion++
        stopLocationIfUnused()
        changed()
    }

    fun clear() {
        stop()
        requestId++
        destination = null
        stops = emptyList()
        routes = emptyList()
        guidance = null
        routing = false
        routeError = null
        routeVersion++
        changed()
    }

    /** Adds a stop before the destination and rebuilds the route through it. */
    fun addStop(place: Place) {
        if (destination == null) return
        stops = stops + place
        calculate(rerouting = driving)
    }

    /** Drops the stop you added last, if any, and rebuilds the route. */
    fun removeLastStop(): Place? {
        val gone = stops.lastOrNull() ?: return null
        stops = stops.dropLast(1)
        calculate(rerouting = driving)
        return gone
    }

    /** Forgets a stop once you have reached it, so a reroute does not go back for it. */
    private fun checkStops() {
        val next = stops.firstOrNull() ?: return
        val here = vehicle ?: return
        if (distanceBetween(here, next.point) < 60) {
            stops = stops.drop(1)
            message("Stop reached: ${next.name}")
        }
    }

    private val speechDone = java.util.concurrent.ConcurrentHashMap<String, () -> Unit>()

    /** Says [text] aloud even when turn voice is muted; [done] runs when it finishes or is stopped. */
    fun speak(text: String, done: (() -> Unit)? = null) {
        if (!ttsReady || tts == null) { done?.let { main.post(it) }; return }
        val id = "say" + System.nanoTime()
        if (done != null) speechDone[id] = done
        tts?.speak(text, TextToSpeech.QUEUE_FLUSH, null, id)
    }

    fun stopSpeaking() = tts?.stop()

    fun setVoice(on: Boolean) { if (on != voiceEnabled) toggleVoice() }

    fun toggleVoice() {
        voiceEnabled = !voiceEnabled
        if (!voiceEnabled) tts?.stop()
        changed()
    }

    private fun announce() {
        announceHazard()
        val current = guidance ?: return
        val step = current.nextStep ?: return
        val distance = current.distanceToNext
        if (!voiceEnabled || !ttsReady || distance > 800 || announced == current.stepIndex) return
        announced = current.stepIndex
        val prefix = if (distance > 80) "In ${formatDistance(distance).replace(" mi", " miles")}, " else ""
        tts?.speak(prefix + maneuverLabel(step.maneuver, step.name), TextToSpeech.QUEUE_ADD, null, "turn")
    }

    // Location

    fun attach() { clients++; startLocation() }
    fun detach() { clients = (clients - 1).coerceAtLeast(0); stopLocationIfUnused() }

    val hasLocationPermission: Boolean
        get() = ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) ==
            PackageManager.PERMISSION_GRANTED

    private val locationListener = object : LocationListener {
        override fun onLocationChanged(fix: Location) = onFix(fix)
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
        @Deprecated("Required before Android 10")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
    }

    @SuppressLint("MissingPermission")
    fun startLocation() {
        if (listening || !hasLocationPermission) return
        val manager = app.getSystemService(LocationManager::class.java)
        val provider = when {
            Build.VERSION.SDK_INT >= 31 && manager.allProviders.contains(LocationManager.FUSED_PROVIDER) ->
                LocationManager.FUSED_PROVIDER
            manager.allProviders.contains(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            else -> return
        }
        manager.getLastKnownLocation(provider)?.let { onFix(it) }
        manager.requestLocationUpdates(provider, 1000L, 0f, locationListener, Looper.getMainLooper())
        listening = true
        startCompass()
    }

    /** The phone's compass (rotation vector sensor): says which way you face when too slow for GPS. */
    private fun startCompass() {
        if (compassOn) return
        val sensors = app.getSystemService(SensorManager::class.java)
        val sensor = sensors.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR) ?: return
        compassOn = sensors.registerListener(compassListener, sensor, SensorManager.SENSOR_DELAY_UI)
    }

    private fun stopCompass() {
        if (!compassOn) return
        app.getSystemService(SensorManager::class.java).unregisterListener(compassListener)
        compassOn = false
    }

    private val rotation = FloatArray(9)
    private val remapped = FloatArray(9)
    private val angles = FloatArray(3)

    private val compassListener = object : SensorEventListener {
        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        override fun onSensorChanged(event: SensorEvent) {
            if (mode == Mode.SIMULATING || moving) return
            if (SystemClock.elapsedRealtime() - gpsHeadingAt < COMPASS_HOLD) return
            SensorManager.getRotationMatrixFromVector(rotation, event.values)
            // Lying flat, the top edge is the front. Held upright (in a mount), the back camera is.
            val upright = Math.abs(rotation[8]) < 0.7f
            if (upright) {
                SensorManager.remapCoordinateSystem(rotation, SensorManager.AXIS_X, SensorManager.AXIS_Z, remapped)
            } else {
                System.arraycopy(rotation, 0, remapped, 0, 9)
            }
            SensorManager.getOrientation(remapped, angles)
            var azimuth = Math.toDegrees(angles[0].toDouble())
            val here = location
            if (here != null) {
                // The compass points to magnetic north; maps use true north.
                azimuth += GeomagneticField(here.lat.toFloat(), here.lng.toFloat(), 0f, System.currentTimeMillis()).declination
            }
            val next = smoothBearing(heading, normalizeBearing(azimuth), 0.15)
            if (Math.abs(bearingDifference(next, heading)) >= 1.0) {
                heading = next
                changed()
            }
        }
    }

    private fun stopLocationIfUnused() {
        if (!listening || clients > 0 || mode == Mode.NAVIGATING) return
        app.getSystemService(LocationManager::class.java).removeUpdates(locationListener)
        listening = false
        stopCompass()
    }

    private fun onFix(fix: Location) {
        val point = LngLat(fix.longitude, fix.latitude)
        val previous = location
        location = point
        accuracy = fix.accuracy.toDouble()
        fixTime = SystemClock.elapsedRealtime()
        if (pendingStart && mode == Mode.IDLE && route != null) { pendingStart = false; main.post { startNavigation() } }
        speed = if (fix.hasSpeed()) fix.speed.toDouble() else 0.0
        course = if (fix.hasBearing() && fix.hasSpeed() && fix.speed > 3f) fix.bearing.toDouble() else null
        if (mode != Mode.SIMULATING) {
            // Any real movement, even slow or slight, turns the arrow the way you are going.
            val travelled = if (previous != null) distanceBetween(previous, point) else 0.0
            val direction = when {
                fix.hasBearing() && speed > STEP_SPEED -> fix.bearing.toDouble()
                previous != null && travelled > maxOf(3.0, accuracy * 0.5) -> bearingBetween(previous, point)
                else -> null
            }
            if (direction != null) {
                heading = smoothBearing(heading, direction, 0.5)
                gpsHeadingAt = SystemClock.elapsedRealtime()
            }
        }
        val current = guidance
        if (mode == Mode.NAVIGATING && current != null && !routing) {
            val offRoute = current.update(point, fix.accuracy.toDouble(), course)
            // Pause between attempts so a poor signal doesn't flood the route service.
            if (offRoute && SystemClock.elapsedRealtime() - lastReroute > 6000) {
                lastReroute = SystemClock.elapsedRealtime()
                message("You are off route. Finding a new route.")
                calculate(rerouting = true)
                return
            }
            // On the road, point along the road: GPS bearings wander when slow or indoors.
            if (current.onRoute && moving) heading = current.pose.heading
            if (current.arrived) {
                stop()
                message("You have arrived.")
                return
            }
            updateJunction()
            announce()
        }
        changed()
    }
}
