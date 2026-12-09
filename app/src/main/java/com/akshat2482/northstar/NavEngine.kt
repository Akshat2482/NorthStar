package com.akshat2482.northstar

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.core.content.ContextCompat
import com.akshat2482.northstar.core.*
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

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
            Mode.NAVIGATING -> guidance?.takeIf { it.onRoute }?.pose?.point ?: location
            Mode.IDLE -> null
        }

    private var requestId = 0
    private var accuracy = 0.0
    private var clients = 0
    private var listening = false
    private var announced = -1
    private var simulationStart = 0L
    private var simulationLength = 0L

    fun init(context: Context) {
        if (::app.isInitialized) return
        app = context.applicationContext
        tts = TextToSpeech(app) { status -> ttsReady = status == TextToSpeech.SUCCESS }
    }

    fun addListener(listener: Listener) { listeners.addIfAbsent(listener) }
    fun removeListener(listener: Listener) { listeners.remove(listener) }
    private fun changed() = listeners.forEach { it.onDriveChanged() }
    fun message(text: String) = listeners.forEach { it.onMessage(text) }

    fun search(query: String, done: (Result<List<Place>>) -> Unit) {
        network.execute {
            val result = runCatching { Api.search(query) }
            main.post { done(result) }
        }
    }

    fun setDestination(place: Place) {
        stop()
        destination = place
        calculate(rerouting = false)
    }

    private fun calculate(rerouting: Boolean) {
        val target = destination ?: return
        val id = ++requestId
        val from = origin
        routing = true
        routeError = null
        if (!rerouting) {
            routes = emptyList()
            guidance = null
            routeVersion++
        }
        changed()
        network.execute {
            val result = runCatching { Api.routes(from, target.point) }
            main.post {
                if (id != requestId) return@post
                routing = false
                result.onSuccess {
                    routes = it
                    selected = 0
                    guidance = Guidance(it[0])
                    announced = -1
                    if (mode == Mode.NAVIGATING) snapToRoad()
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
        if (current.onRoute) heading = current.pose.heading
    }

    fun select(index: Int) {
        if (index !in routes.indices || index == selected) return
        stop()
        selected = index
        guidance = Guidance(routes[index])
        routeVersion++
        changed()
    }

    fun startNavigation() {
        val chosen = route ?: return
        if (location == null) {
            message("Waiting for your location. Allow location access to navigate.")
            startLocation()
            return
        }
        stopSimulation()
        guidance = Guidance(chosen)
        announced = -1
        mode = Mode.NAVIGATING
        routeVersion++
        heading = guidance!!.pose.heading
        snapToRoad()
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
        mode = Mode.SIMULATING
        routeVersion++
        heading = guidance!!.metrics.poseAt(0.0).heading
        simulationStart = System.currentTimeMillis() + 700
        simulationLength = (chosen.duration * 500).toLong().coerceIn(90_000, 900_000)
        main.post(tick)
        changed()
    }

    private val tick = object : Runnable {
        override fun run() {
            val current = guidance ?: return
            if (mode != Mode.SIMULATING) return
            val fraction = ((System.currentTimeMillis() - simulationStart).toDouble() / simulationLength).coerceIn(0.0, 1.0)
            current.advanceTo(current.metrics.total * fraction)
            heading = current.metrics.poseAt(current.progress).heading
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

    fun stop() {
        if (mode == Mode.IDLE) return
        val wasNavigating = mode == Mode.NAVIGATING
        mode = Mode.IDLE
        stopSimulation()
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
        routes = emptyList()
        guidance = null
        routing = false
        routeError = null
        routeVersion++
        changed()
    }

    fun toggleVoice() {
        voiceEnabled = !voiceEnabled
        if (!voiceEnabled) tts?.stop()
        changed()
    }

    private fun announce() {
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
    }

    private fun stopLocationIfUnused() {
        if (!listening || clients > 0 || mode == Mode.NAVIGATING) return
        app.getSystemService(LocationManager::class.java).removeUpdates(locationListener)
        listening = false
    }

    private fun onFix(fix: Location) {
        val point = LngLat(fix.longitude, fix.latitude)
        val previous = location
        location = point
        accuracy = fix.accuracy.toDouble()
        if (mode != Mode.SIMULATING) {
            if (fix.hasBearing() && fix.hasSpeed() && fix.speed > 1f) {
                heading = smoothBearing(heading, fix.bearing.toDouble(), 0.4)
            } else if (previous != null && distanceBetween(previous, point) > 5) {
                heading = smoothBearing(heading, bearingBetween(previous, point), 0.4)
            }
        }
        val current = guidance
        if (mode == Mode.NAVIGATING && current != null && !routing) {
            if (current.update(point, fix.accuracy.toDouble())) {
                message("You are off route. Finding a new route.")
                calculate(rerouting = true)
                return
            }
            // On the road, point along the road: GPS bearings wander when slow or indoors.
            if (current.onRoute) heading = current.pose.heading
            if (current.arrived) {
                stop()
                message("You have arrived.")
                return
            }
            announce()
        }
        changed()
    }
}
