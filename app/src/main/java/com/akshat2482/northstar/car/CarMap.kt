package com.akshat2482.northstar.car

import android.app.Presentation
import android.graphics.Color
import android.graphics.Rect
import android.graphics.Typeface
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.view.Gravity
import android.widget.FrameLayout
import androidx.car.app.AppManager
import androidx.car.app.CarContext
import androidx.car.app.SurfaceCallback
import androidx.car.app.SurfaceContainer
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.setViewTreeLifecycleOwner
import com.akshat2482.northstar.BuildConfig
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.map.MapScene
import com.akshat2482.northstar.map.STYLE_URL
import com.akshat2482.northstar.map.toPoint
import com.mapbox.common.MapboxOptions
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.logo.logo
import com.mapbox.maps.plugin.scalebar.scalebar
import com.mapbox.maps.MapView
import kotlin.math.ln

/** Renders a MapView onto the car's surface through a virtual display. */
class CarMap(
    private val context: CarContext,
    private val owner: LifecycleOwner,
) : SurfaceCallback, NavEngine.Listener {
    private var virtualDisplay: VirtualDisplay? = null
    private var presentation: Presentation? = null
    private var mapView: MapView? = null
    private var speed: CarSpeed? = null
    private var lanes: CarLanes? = null
    private var hazard: android.widget.TextView? = null
    var scene: MapScene? = null; private set
    private var garage: CarGarage? = null
    /** Called when the garage appears or goes away, so the car's buttons can change. */
    var onGarageChange: (() -> Unit)? = null
    private var dismissed = false
    private var showAfterTrip = false
    private var wasDriving = false
    private var lastMode = com.akshat2482.northstar.Mode.IDLE
    private var lastDestination: Any? = null

    private var width = 0
    private var height = 0
    private var visible = Rect()

    init {
        owner.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) {
                context.getCarService(AppManager::class.java).setSurfaceCallback(this@CarMap)
                NavEngine.addListener(this@CarMap)
            }

            override fun onDestroy(owner: LifecycleOwner) {
                NavEngine.removeListener(this@CarMap)
                release()
            }
        })
    }

    override fun onSurfaceAvailable(surfaceContainer: SurfaceContainer) {
        release()
        val surface = surfaceContainer.surface ?: return
        width = surfaceContainer.width
        height = surfaceContainer.height
        val display = context.getSystemService(DisplayManager::class.java).createVirtualDisplay(
            "northstar-car", width, height, surfaceContainer.dpi, surface,
            DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY,
        ) ?: return
        virtualDisplay = display

        val screen = Presentation(context, display.display)
        MapboxOptions.accessToken = BuildConfig.MAPBOX_TOKEN
        val view = MapView(screen.context, MapInitOptions(screen.context, textureView = true, styleUri = null))
        view.compass.updateSettings { enabled = false }
        view.scalebar.updateSettings { enabled = false }
        // Mapbox's logo and info button must stay visible, so move them to the middle, clear of the cards.
        view.logo.updateSettings { position = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; marginRight = 140f }
        view.attribution.updateSettings { position = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL; marginLeft = 110f }
        view.setViewTreeLifecycleOwner(owner) // a Presentation has none of its own
        val speedCard = CarSpeed(screen.context)
        val laneCard = CarLanes(screen.context)
        val hazardPill = android.widget.TextView(screen.context).apply {
            setTextColor(Color.BLACK)
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setPadding(28, 14, 28, 14)
            background = android.graphics.drawable.GradientDrawable().apply {
                setColor(Color.parseColor("#f5c518")); cornerRadius = 28f
            }
            visibility = android.view.View.GONE
        }
        val garageView = CarGarage(screen.context)
        garage = garageView
        garageView.arrowTarget = {
            if (visible.isEmpty || width <= 0 || height <= 0) null else {
                val top = visible.top.toFloat()
                val bottom = (height - visible.bottom).coerceAtLeast(0).toFloat()
                val insTop = top + 0.4f * (height - top - bottom)
                val cx = visible.left + (width - visible.left - (width - visible.right).coerceAtLeast(0)) / 2f
                val cy = insTop + (height - insTop - bottom) / 2f
                floatArrayOf(2f * cx / width - 1f, 1f - 2f * cy / height)
            }
        }
        val layout = FrameLayout(screen.context).apply {
            addView(view, FrameLayout.LayoutParams(-1, -1))
            addView(speedCard, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END))
            addView(laneCard, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.START))
            addView(hazardPill, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.CENTER_HORIZONTAL))
            addView(garageView, FrameLayout.LayoutParams(-1, -1))
            addView(com.akshat2482.northstar.assistant.AssistantOverlay(screen.context), FrameLayout.LayoutParams(-1, -1))
        }
        screen.setContentView(layout)
        speed = speedCard
        lanes = laneCard
        hazard = hazardPill
        screen.show()
        view.onStart()
        val map = view.mapboxMap
        map.setCamera(CameraOptions.Builder().center(NavEngine.origin.toPoint()).zoom(15.0).pitch(45.0).build())
        map.loadStyle(STYLE_URL) { style ->
            scene = MapScene(screen.context.resources.displayMetrics.density, map, style, driveZoom = 18.0, host = view).also {
                it.screenHeight = height
                applyPadding(it)
                it.render()
            }
        }
        mapView = view
        presentation = screen
    }

    override fun onVisibleAreaChanged(visibleArea: Rect) {
        visible = visibleArea
        scene?.let { applyPadding(it); it.render() }
    }

    /** Keeps the speed in the top right and the lanes in the top left of the free part of the screen. */
    private fun placeSpeed() {
        val speedCard = speed ?: return
        val laneCard = lanes ?: return
        // The map buttons appear at the right edge; the speed boxes stay out of their way.
        val buttonsShown = !visible.isEmpty && visible.right < width - (40 * speedCard.resources.displayMetrics.density)
        speedCard.alpha = if (buttonsShown) 0f else 1f
        val margin = (12 * speedCard.resources.displayMetrics.density).toInt()
        val right = if (visible.isEmpty) margin else (width - visible.right).coerceAtLeast(0) + margin
        (speedCard.layoutParams as? FrameLayout.LayoutParams)?.let {
            if (it.rightMargin != right || it.topMargin != visible.top + margin) {
                it.rightMargin = right
                it.topMargin = visible.top + margin
                speedCard.layoutParams = it
            }
        }
        (laneCard.layoutParams as? FrameLayout.LayoutParams)?.let {
            if (it.leftMargin != visible.left + margin || it.topMargin != visible.top + margin) {
                it.leftMargin = visible.left + margin
                it.topMargin = visible.top + margin
                laneCard.layoutParams = it
            }
        }
    }

    private fun applyPadding(target: MapScene) {
        placeSpeed()
        if (visible.isEmpty) return
        target.padding = intArrayOf(
            visible.left, visible.top,
            (width - visible.right).coerceAtLeast(0), (height - visible.bottom).coerceAtLeast(0),
        )
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = release()

    override fun onScroll(distanceX: Float, distanceY: Float) {
        if (garageWanted) garage?.drag(distanceX, distanceY) else scene?.scrollBy(distanceX, distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (scaleFactor <= 0f) return
        scene?.pinch(ln(scaleFactor.toDouble()) / ln(2.0))
    }

    val garageWanted: Boolean get() = garage?.wanted == true

    /** The map button in the garage: go to the map to choose where to drive. */
    fun dismissGarage() {
        dismissed = true
        showAfterTrip = false
        garage?.hide()
        onGarageChange?.invoke()
    }

    /** Parked or trip over: show the car. Trip starting: swing the camera round and switch to the map. */
    private fun updateGarage() {
        val g = garage ?: return
        val driving = NavEngine.driving
        if (NavEngine.destination !== lastDestination) {
            lastDestination = NavEngine.destination
            if (lastDestination != null) showAfterTrip = false
        }
        val modeChanged = NavEngine.mode != lastMode
        lastMode = NavEngine.mode
        if (driving && (!wasDriving || modeChanged)) {
            wasDriving = true
            dismissed = false
            showAfterTrip = false
            g.launch { onGarageChange?.invoke() }
            onGarageChange?.invoke()
            return
        }
        if (!driving && wasDriving) {
            wasDriving = false
            dismissed = false
            showAfterTrip = true
        }
        if (driving) return
        val mph = NavEngine.currentSpeed * 2.23694
        val parked = mph < 1.0 && (NavEngine.destination == null || showAfterTrip)
        if (parked && !dismissed && !g.wanted) {
            g.show()
            onGarageChange?.invoke()
        } else if (g.wanted && (mph > 4.0 || (NavEngine.destination != null && !showAfterTrip))) {
            g.hide()
            onGarageChange?.invoke()
        }
    }

    override fun onDriveChanged() {
        updateGarage()
        scene?.render()
        placeSpeed()
        speed?.show(
            if (NavEngine.driving) Math.round(NavEngine.currentSpeed * 2.23694).toInt() else null,
            NavEngine.speedLimit,
        )
        hazard?.let { pill ->
            val warning = if (NavEngine.driving) NavEngine.upcomingHazard() else null
            pill.visibility = if (warning != null) android.view.View.VISIBLE else android.view.View.GONE
            if (warning != null) {
                pill.text = "⚠ ${warning.first.title.uppercase()} · ${com.akshat2482.northstar.core.formatDistance(warning.second).uppercase()}"
                (pill.layoutParams as? FrameLayout.LayoutParams)?.let {
                    val top = visible.top + 12
                    if (it.topMargin != top) { it.topMargin = top; pill.layoutParams = it }
                }
            }
        }
        // The lane card is the backup for when the map can't draw the lanes itself.
        val guidance = NavEngine.guidance
        val onMap = true // lane guidance is switched off for now
        lanes?.show(
            if (NavEngine.driving && guidance != null && guidance.distanceToNext <= 600 && !onMap)
                guidance.nextStep?.lanes.orEmpty() else emptyList(),
        )
    }

    private fun release() {
        scene = null
        mapView?.let {
            it.onStop()
            it.onDestroy()
        }
        mapView = null
        speed = null
        lanes = null
        garage = null
        hazard = null
        presentation?.dismiss()
        presentation = null
        virtualDisplay?.release()
        virtualDisplay = null
    }
}
