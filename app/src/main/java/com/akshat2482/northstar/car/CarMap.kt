package com.akshat2482.northstar.car

import android.app.Presentation
import android.graphics.Rect
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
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
    var scene: MapScene? = null; private set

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
        view.setViewTreeLifecycleOwner(owner) // a Presentation has none of its own
        screen.setContentView(view)
        screen.show()
        view.onStart()
        val map = view.mapboxMap
        map.setCamera(CameraOptions.Builder().center(NavEngine.origin.toPoint()).zoom(15.0).pitch(45.0).build())
        map.loadStyle(STYLE_URL) { style ->
            scene = MapScene(screen.context.resources.displayMetrics.density, map, style, driveZoom = 17.5).also {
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

    private fun applyPadding(target: MapScene) {
        if (visible.isEmpty) return
        target.padding = intArrayOf(
            visible.left, visible.top,
            (width - visible.right).coerceAtLeast(0), (height - visible.bottom).coerceAtLeast(0),
        )
    }

    override fun onSurfaceDestroyed(surfaceContainer: SurfaceContainer) = release()

    override fun onScroll(distanceX: Float, distanceY: Float) {
        scene?.scrollBy(distanceX, distanceY)
    }

    override fun onScale(focusX: Float, focusY: Float, scaleFactor: Float) {
        if (scaleFactor <= 0f) return
        scene?.pinch(ln(scaleFactor.toDouble()) / ln(2.0))
    }

    override fun onDriveChanged() { scene?.render() }

    private fun release() {
        scene = null
        mapView?.let {
            it.onStop()
            it.onDestroy()
        }
        mapView = null
        presentation?.dismiss()
        presentation = null
        virtualDisplay?.release()
        virtualDisplay = null
    }
}
