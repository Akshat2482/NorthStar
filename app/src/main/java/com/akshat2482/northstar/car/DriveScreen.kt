package com.akshat2482.northstar.car

import android.Manifest
import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ActionStrip
import androidx.car.app.model.CarColor
import androidx.car.app.model.Template
import androidx.car.app.navigation.NavigationManager
import androidx.car.app.navigation.NavigationManagerCallback
import androidx.car.app.navigation.model.Destination
import androidx.car.app.navigation.model.NavigationTemplate
import androidx.car.app.navigation.model.RoutingInfo
import androidx.car.app.navigation.model.Trip
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.akshat2482.northstar.Mode
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.assistant.Assistant
import com.akshat2482.northstar.R

/** The car's main screen: map, turn card and map buttons. */
class DriveScreen(context: CarContext, private val carMap: CarMap) : Screen(context), NavEngine.Listener {
    private val navigation = context.getCarService(NavigationManager::class.java)
    private var started = false
    private var lastRefresh = 0L
    private var lastTrip = 0L
    private var lastMode = NavEngine.mode

    init {
        carMap.onGarageChange = { invalidate() }
        navigation.setNavigationManagerCallback(object : NavigationManagerCallback {
            override fun onStopNavigation() = NavEngine.stop()
            override fun onAutoDriveEnabled() = NavEngine.startSimulation()
        })
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                Assistant.init(carContext)
                Assistant.carHost = object : Assistant.Host {
                    override fun requestMic(done: (Boolean) -> Unit) {
                        carContext.requestPermissions(listOf(Manifest.permission.RECORD_AUDIO)) { granted, _ ->
                            done(granted.contains(Manifest.permission.RECORD_AUDIO))
                        }
                    }
                    override fun scene() = carMap.scene
                    override fun needKey() {
                        CarToast.makeText(carContext, "Set up the assistant on your phone first: tap its mic button", CarToast.LENGTH_LONG).show()
                    }
                }
                NavEngine.addListener(this@DriveScreen)
                if (!NavEngine.hasLocationPermission) {
                    CarToast.makeText(carContext, "Allow location on your phone", CarToast.LENGTH_LONG).show()
                    carContext.requestPermissions(listOf(Manifest.permission.ACCESS_FINE_LOCATION)) { _, _ ->
                        NavEngine.startLocation()
                    }
                }
                sync()
            }

            override fun onDestroy(owner: LifecycleOwner) {
                Assistant.carHost = null
                NavEngine.removeListener(this@DriveScreen)
                if (started) NavEngine.stop()
                endTrip()
                navigation.clearNavigationManagerCallback()
            }
        })
    }

    override fun onDriveChanged() {
        sync()
        val now = System.currentTimeMillis()
        // The host throttles templates; once a second is plenty.
        if (NavEngine.mode != lastMode || now - lastRefresh >= 1000) {
            lastMode = NavEngine.mode
            lastRefresh = now
            invalidate()
        }
    }

    override fun onMessage(message: String) {
        CarToast.makeText(carContext, message, CarToast.LENGTH_LONG).show()
    }

    /** Keeps Android Auto informed so it can show turns elsewhere on the dash. */
    private fun sync() {
        if (!NavEngine.driving) return endTrip()
        if (!started) {
            navigation.navigationStarted()
            started = true
            lastTrip = 0L
        }
        val now = System.currentTimeMillis()
        if (now - lastTrip < 1000) return
        lastTrip = now
        val guidance = NavEngine.guidance ?: return
        val step = guidance.nextStep ?: return
        val toStep = guidance.distanceToNext
        navigation.updateTrip(
            Trip.Builder()
                .addDestination(
                    Destination.Builder().setName(NavEngine.destination?.name ?: "Destination").build(),
                    estimate(guidance.remainingMeters, guidance.remainingSeconds),
                )
                .addStep(carStep(carContext, step), estimate(toStep, toStep / 12.0))
                .build(),
        )
    }

    private fun endTrip() {
        if (!started) return
        started = false
        navigation.navigationEnded()
    }

    private fun mapButton(icon: Int, onClick: () -> Unit) =
        Action.Builder().setIcon(carContext.icon(icon)).setOnClickListener { onClick() }.build()

    override fun onGetTemplate(): Template {
        val primary = when {
            NavEngine.driving -> Action.Builder().setTitle(if (NavEngine.mode == Mode.SIMULATING) "Stop" else "End")
                .setOnClickListener { NavEngine.stop() }.build()
            NavEngine.destination != null -> Action.Builder().setTitle("Route")
                .setOnClickListener { screenManager.push(RouteScreen(carContext)) }.build()
            else -> Action.Builder().setTitle("Where to?")
                .setOnClickListener { screenManager.push(SearchScreen(carContext)) }.build()
        }
        val actions = ActionStrip.Builder().addAction(primary)
        if (!NavEngine.driving) actions.addAction(mapButton(R.drawable.ic_search) { screenManager.push(SearchScreen(carContext)) })
        actions.addAction(mapButton(R.drawable.ic_sound) {
            NavEngine.toggleVoice()
            onMessage(if (NavEngine.voiceEnabled) "Voice on" else "Voice muted")
        })

        // Two round buttons: back to the driving view, and 2D / 3D (it shows the view you would switch to).
        val flat = carMap.scene?.flat == true
        val mapActions = ActionStrip.Builder()
        if (carMap.garageWanted) {
            // In the garage the only way on is the map button at the top right.
            mapActions.addAction(mapButton(R.drawable.ic_map) { carMap.dismissGarage() })
                .addAction(mapButton(R.drawable.ic_mic) { Assistant.activate() })
        } else mapActions
            .addAction(mapButton(R.drawable.ic_mic) { Assistant.activate() })
            .addAction(mapButton(R.drawable.ic_locate) { carMap.scene?.recenter() })
            .addAction(
                Action.Builder().setIcon(carContext.textIcon(if (flat) "3D" else "2D")).setOnClickListener {
                    carMap.scene?.let {
                        it.setFlat(!it.flat)
                    }
                    invalidate()
                }.build(),
            )

        val builder = NavigationTemplate.Builder()
            .setBackgroundColor(CarColor.createCustom(0xFF15181C.toInt(), 0xFF101317.toInt()))
            .setActionStrip(actions.build())
            .setMapActionStrip(mapActions.build())

        val guidance = NavEngine.guidance
        val step = guidance?.nextStep
        if (NavEngine.driving && guidance != null && step != null) {
            builder.setNavigationInfo(
                RoutingInfo.Builder().setCurrentStep(carStep(carContext, step), distance(guidance.distanceToNext)).build(),
            )
            builder.setDestinationTravelEstimate(estimate(guidance.remainingMeters, guidance.remainingSeconds))
        }
        return builder.build()
    }
}
