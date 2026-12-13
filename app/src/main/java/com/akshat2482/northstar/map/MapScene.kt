package com.akshat2482.northstar.map

import android.os.SystemClock
import com.akshat2482.northstar.Mode
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.core.LaneArrow
import com.akshat2482.northstar.core.LaneLine
import com.akshat2482.northstar.core.LaneGeometry
import com.akshat2482.northstar.core.LngLat
import com.akshat2482.northstar.core.distanceBetween
import com.akshat2482.northstar.core.TurnCamera
import com.akshat2482.northstar.core.normalizeBearing
import com.akshat2482.northstar.core.offsetPoint
import com.mapbox.geojson.Feature
import com.mapbox.geojson.FeatureCollection
import com.mapbox.geojson.LineString
import com.mapbox.geojson.Point
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.EdgeInsets
import com.mapbox.maps.MapboxMap
import com.mapbox.maps.ScreenCoordinate
import com.mapbox.maps.Style
import com.mapbox.maps.extension.style.expressions.generated.Expression
import com.mapbox.maps.extension.style.layers.addLayer
import com.mapbox.maps.extension.style.layers.generated.SymbolLayer
import com.mapbox.maps.extension.style.layers.generated.fillExtrusionLayer
import com.mapbox.maps.extension.style.layers.generated.hillshadeLayer
import com.mapbox.maps.extension.style.layers.generated.LineLayer
import com.mapbox.maps.extension.style.layers.generated.fillLayer
import com.mapbox.maps.extension.style.layers.generated.lineLayer
import com.mapbox.maps.extension.style.layers.generated.symbolLayer
import com.mapbox.maps.extension.style.layers.getLayerAs
import com.mapbox.maps.extension.style.layers.properties.generated.IconAnchor
import com.mapbox.maps.extension.style.layers.properties.generated.IconPitchAlignment
import com.mapbox.maps.extension.style.layers.properties.generated.IconRotationAlignment
import com.mapbox.maps.extension.style.layers.properties.generated.LineCap
import com.mapbox.maps.extension.style.layers.properties.generated.LineJoin
import com.mapbox.maps.extension.style.layers.properties.generated.ProjectionName
import com.mapbox.maps.extension.style.projection.generated.projection
import com.mapbox.maps.extension.style.projection.generated.setProjection
import com.mapbox.maps.extension.style.sources.addSource
import com.mapbox.maps.extension.style.sources.generated.GeoJsonSource
import com.mapbox.maps.extension.style.sources.generated.geoJsonSource
import com.mapbox.maps.extension.style.sources.generated.rasterDemSource
import com.mapbox.maps.extension.style.sources.generated.vectorSource
import com.mapbox.maps.extension.style.terrain.generated.setTerrain
import com.mapbox.maps.extension.style.terrain.generated.terrain
import com.mapbox.maps.plugin.animation.MapAnimationOptions.Companion.mapAnimationOptions
import com.mapbox.maps.plugin.animation.easeTo

const val STYLE_URL = "mapbox://styles/mapbox/standard"
private const val DEM_URL = "mapbox://mapbox.mapbox-terrain-dem-v1"
private const val JUNCTION_ZOOM = 19.2
private const val USE_OVERLAY_ARROW = true

fun LngLat.toPoint(): Point = Point.fromLngLat(lng, lat)
fun Point.toLngLat() = LngLat(longitude(), latitude())

/** Draws the shared drive onto one map (phone or car), with globe, 3D terrain and 3D buildings. */
class MapScene(
    private val density: Float,
    val map: MapboxMap,
    private val style: Style,
    private val drivePitch: Double = 55.0,
    private val driveZoom: Double = 18.0,
    host: android.view.View? = null,
) {
    /** The red arrow is drawn as a view over the map so nothing in the 3D scene can hide it. */
    private val arrowView: android.widget.ImageView? = if (!USE_OVERLAY_ARROW) null else host?.let { view ->
        val bitmap = Markers.vehicle(density)
        android.widget.ImageView(view.context).apply {
            setImageBitmap(bitmap)
            layoutParams = android.widget.FrameLayout.LayoutParams(bitmap.width, bitmap.height)
            visibility = android.view.View.GONE
            isClickable = false
            val parent = view.parent as android.view.ViewGroup
            parent.addView(this, parent.indexOfChild(view) + 1)
        }
    }
    private var arrowAt: LngLat? = null
    private var arrowTurn = 0.0
    private var hostLeft = host?.left ?: 0
    private var hostTop = host?.top ?: 0
    private val hostView = host

    /** Screen area covered by panels or car chrome: left, top, right, bottom in pixels. */
    var padding = intArrayOf(0, 0, 0, 0)
    var following = true

    /** Set on the car screen: its height in pixels, used to keep the arrow in view. */
    var screenHeight = 0

    private var drawnVersion = -1
    private var drawnProgress = -1.0
    private val turnCamera = TurnCamera()
    private var lastVehicle: LngLat? = null
    private var lastHeading = 0.0
    private var entering = false
    private var settleUntil = 0L
    private var wasDriving = false
    private var drawnLanes = -1
    private var drawnZone = 0
    private var drawnLaneProgress = -1.0
    private var junctionBlend = 0.0 // 0 normal driving view, 1 close lane-level view
    private var junctionOffset = 0.0 // zoom added by the junction view this frame
    private var savedCamera: CameraOptions? = null
    private var centeredOnFix = false

    private val sources: Map<String, GeoJsonSource> =
        listOf("ns-alternatives", "ns-route", "ns-origin", "ns-destination", "ns-stops", "ns-location", "ns-vehicle", "ns-route-signals", "ns-lanes", "ns-lane-use", "ns-lane-arrows", "ns-lane-surface", "ns-arrow", "ns-lane-band")
            .associateWith { geoJsonSource(it) }

    init {
        style.setProjection(projection(ProjectionName.GLOBE))
        // Mapbox Standard draws real lane lines, turn arrows and stop lines where it has HD road data.
        fun config(name: String, value: com.mapbox.bindgen.Value) = style.setStyleImportConfigProperty("basemap", name, value)
        config("showHdRoads", com.mapbox.bindgen.Value.valueOf(true))
        config("lightPreset", com.mapbox.bindgen.Value.valueOf("night"))
        config("showPointOfInterestLabels", com.mapbox.bindgen.Value.valueOf(false))
        config("showTransitLabels", com.mapbox.bindgen.Value.valueOf(false))
        style.addImage("ns-origin", Markers.origin(density))
        style.addImage("ns-destination", Markers.destination(density))
        style.addImage("ns-stops", Markers.stop(density))
        style.addImage("ns-location", Markers.location(density))
        style.addImage("ns-vehicle", Markers.vehicle(density))
        style.addImage("ns-signal", Markers.signal(density))
        sources.values.forEach { style.addSource(it) }
        addTerrain()
        style.addSource(vectorSource("ns-streets") { url("mapbox://mapbox.mapbox-streets-v8") })
        addLaneLines()
        // Other routes you could take, in light cyan; the chosen route is drawn over them.
        line("ns-alt-casing", "ns-alternatives", "#0b1626", 9.0, 0.85)
        line("ns-alternatives", "ns-alternatives", "#6fe3ff", 5.0, 0.95)
        line("ns-route-casing", "ns-route", "#0b1626", 10.0, 0.9)
        // Your route is coloured by traffic: blue is clear, yellow is slow, red is heavy.
        style.addLayer(lineLayer("ns-route-active", "ns-route") {
            lineColor(Expression.fromRaw("""["match", ["get", "congestion"],
                "moderate", "#f5c518", "heavy", "#e53935", "severe", "#e53935", "#2f8cff"]"""))
            lineWidth(5.0)
            lineOpacity(0.98)
            lineEmissiveStrength(1.0)
            lineCap(LineCap.ROUND)
            lineJoin(LineJoin.ROUND)
        })
        // The light-blue turn path goes over the route line.
        style.moveStyleLayer("ns-lane-use", com.mapbox.maps.LayerPosition(null, null, null))
        addTrafficLights()
        symbol("ns-origin")
        symbol("ns-location")
        symbol("ns-destination", IconAnchor.BOTTOM)
        symbol("ns-stops", IconAnchor.BOTTOM)
        symbol("ns-vehicle")
        style.getLayerAs<SymbolLayer>("ns-vehicle")?.apply {
            iconRotationAlignment(IconRotationAlignment.VIEWPORT)
            iconPitchAlignment(IconPitchAlignment.VIEWPORT)
            visibility(com.mapbox.maps.extension.style.layers.properties.generated.Visibility.NONE)
        }
        // The red arrow is a small 3D shape standing on the road, so it sits in the scene like a car.
        style.addLayer(fillExtrusionLayer("ns-arrow3d", "ns-arrow") {
            fillExtrusionColor("#e82127")
            fillExtrusionHeight(Expression.fromRaw("""["get", "h"]"""))
            fillExtrusionBase(0.0)
            fillExtrusionOpacity(1.0)
            fillExtrusionEmissiveStrength(1.0)
            fillExtrusionVerticalGradient(true)
        })
        if (arrowView != null) map.subscribeCameraChanged { placeArrow() }
    }

    private var arrowCentered = false
    private var arrowShift = 0.0
    private var arrowRoad = 0.0

    /** Draws the arrow as a flat chevron with a little height, on the ground at [at] pointing along [heading]. */
    private fun setArrowShape(at: LngLat, heading: Double) {
        val mpp = 78271.517 * kotlin.math.cos(Math.toRadians(at.lat)) / Math.pow(2.0, map.cameraState.zoom)
        val length = maxOf(5.5, 38.0 * density * mpp)
        val theta = Math.toRadians(heading)
        val fx = kotlin.math.sin(theta); val fy = kotlin.math.cos(theta)   // forward, east/north
        val rx = kotlin.math.cos(theta); val ry = -kotlin.math.sin(theta)  // right
        val lngScale = 111320.0 * maxOf(0.01, kotlin.math.cos(Math.toRadians(at.lat)))
        fun pt(across: Double, along: Double): Point {
            val east = (rx * across + fx * along) * length
            val north = (ry * across + fy * along) * length
            return Point.fromLngLat(at.lng + east / lngScale, at.lat + north / 111320.0)
        }
        val ring = listOf(pt(0.0, 0.5), pt(0.36, -0.5), pt(0.0, -0.22), pt(-0.36, -0.5), pt(0.0, 0.5))
        val feature = Feature.fromGeometry(com.mapbox.geojson.Polygon.fromLngLats(listOf(ring)))
        feature.addNumberProperty("h", minOf(length * 0.22, 4.0))
        sources.getValue("ns-arrow").featureCollection(FeatureCollection.fromFeatures(listOf(feature)))
    }

    /** Removes the arrow overlay when this scene is replaced. */
    fun dispose() {
        arrowView?.let { (it.parent as? android.view.ViewGroup)?.removeView(it) }
    }

    private fun placeArrow() {
        val view = arrowView ?: return
        val host = hostView ?: return
        val at = arrowAt
        if (at == null || host.width == 0) { view.visibility = android.view.View.GONE; return }
        var x: Double
        var y: Double
        if (arrowCentered) {
            // While following, the camera keeps the car at the middle of the free map area; no projection needed.
            val ins = if (screenHeight > 0) driveInsets() else insets()
            x = ins.left + (host.width - ins.left - ins.right) / 2.0
            y = ins.top + (host.height - ins.top - ins.bottom) / 2.0
            if (arrowShift != 0.0) {
                val camera = map.cameraState
                val metersPerPixel = 78271.517 * kotlin.math.cos(Math.toRadians(camera.center.latitude())) / Math.pow(2.0, camera.zoom)
                val rel = Math.toRadians(arrowRoad + 90.0 - camera.bearing)
                x += arrowShift * kotlin.math.sin(rel) / metersPerPixel
                y -= arrowShift * kotlin.math.cos(rel) / metersPerPixel * kotlin.math.cos(Math.toRadians(camera.pitch))
            }
        } else {
            val pixel = map.pixelForCoordinate(at.toPoint())
            x = pixel.x; y = pixel.y
            if (x == 0.0 && y == 0.0) { view.visibility = android.view.View.GONE; return }
        }
        view.translationX = host.left + x.toFloat() - view.width / 2f
        view.translationY = host.top + y.toFloat() - view.height / 2f
        view.rotation = arrowTurn.toFloat()
        view.visibility = android.view.View.VISIBLE
    }

    private fun addTerrain() {
        style.addSource(rasterDemSource("ns-dem") { url(DEM_URL); tileSize(512) })
        style.addSource(rasterDemSource("ns-hill-dem") { url(DEM_URL); tileSize(512) })
        style.setTerrain(terrain("ns-dem") { exaggeration(1.15) })
    }

    private fun addBuildings() {
        style.addSource(vectorSource("ns-streets") { url("mapbox://mapbox.mapbox-streets-v8") })
        style.addLayer(fillExtrusionLayer("ns-buildings", "ns-streets") {
            sourceLayer("building")
            filter(Expression.fromRaw("""["==", ["get", "extrude"], "true"]"""))
            minZoom(14.0)
            fillExtrusionColor("#464d59")
            fillExtrusionHeight(Expression.fromRaw("""["max", 8, ["to-number", ["get", "height"], 8]]"""))
            fillExtrusionBase(Expression.fromRaw("""["to-number", ["get", "min_height"], 0]"""))
            fillExtrusionOpacity(0.9)
            fillExtrusionVerticalGradient(true)
        })
    }

    /** Painted lanes at the next junction or exit, drawn from OpenStreetMap lane counts. */
    private fun addLaneLines() {
        fun kind(name: String) = Expression.fromRaw("""["==", ["get", "kind"], "$name"]""")
        fun width(base: Double) = Expression.fromRaw(
            """["interpolate", ["linear"], ["zoom"], 15, ${base * 0.4}, 18, ${base}, 21, ${base * 2.2}]""")
        // Paved road surface under every lane marking, like the road in a lane-guidance view.
        style.addLayer(fillLayer("ns-lane-surface", "ns-lane-surface") {
            minZoom(15.5)
            fillColor("#2a2f36")
            fillOpacity(0.97)
        })
        // The lanes you can use for the next turn, as wide as a real lane at every zoom.
        style.addLayer(lineLayer("ns-lane-band", "ns-lane-band") {
            minZoom(15.5)
            lineColor("#8fd0ff")
            lineOpacity(0.55)
            lineEmissiveStrength(1.0)
            lineWidth(Expression.fromRaw("""["interpolate", ["exponential", 2], ["zoom"], 14, 1, 22, 256]"""))
            lineCap(LineCap.BUTT)
            lineJoin(LineJoin.ROUND)
        })
        // The lanes to be in for the next turn, as wide as a real lane at every zoom.
        style.addLayer(lineLayer("ns-lane-use", "ns-lane-use") {
            minZoom(15.5)
            lineColor("#8fd0ff")
            lineOpacity(0.95)
            lineWidth(8.0)
            lineEmissiveStrength(1.0)
            lineCap(LineCap.ROUND)
            lineJoin(LineJoin.ROUND)
        })
        style.addLayer(lineLayer("ns-lane-edge", "ns-lanes") {
            filter(kind("edge")); minZoom(15.5)
            lineColor("#f1f3f5"); lineWidth(width(1.6)); lineOpacity(0.9)
        })
        // Far from the turn lanes are separated by dashes; close to it the lines go solid.
        style.addLayer(lineLayer("ns-lane-dash", "ns-lanes") {
            filter(kind("dash")); minZoom(15.5)
            lineColor("#f1f3f5"); lineWidth(width(1.4)); lineOpacity(0.8)
            lineDasharray(listOf(3.0, 4.0))
        })
        style.addLayer(lineLayer("ns-lane-divider", "ns-lanes") {
            filter(kind("divider")); minZoom(15.5)
            lineColor("#f1f3f5"); lineWidth(width(1.4)); lineOpacity(0.8)
        })
        // Turn arrows painted in each lane, sized to a real lane at every zoom.
        style.addLayer(symbolLayer("ns-lane-arrows", "ns-lane-arrows") {
            minZoom(15.5)
            iconImage(Expression.fromRaw("""["get", "image"]"""))
            iconRotate(Expression.fromRaw("""["get", "heading"]"""))
            iconRotationAlignment(IconRotationAlignment.MAP)
            iconPitchAlignment(IconPitchAlignment.MAP)
            iconAllowOverlap(true)
            iconIgnorePlacement(true)
            iconSize(Expression.fromRaw("""["interpolate", ["exponential", 2], ["zoom"], 16, 0.09, 22, 5.8]"""))
        })
        style.addLayer(lineLayer("ns-lane-center", "ns-lanes") {
            filter(kind("center")); minZoom(15.5)
            lineColor("#f5c518"); lineWidth(width(1.4)); lineOpacity(0.85)
        })
    }

    private val arrowImages = HashSet<String>()

    private fun setLaneArrows(arrows: List<LaneArrow>) {
        val features = arrows.map { arrow ->
            if (arrowImages.add(arrow.image)) {
                style.addImage(arrow.image, Markers.laneArrow(arrow.indications, arrow.on))
            }
            Feature.fromGeometry(arrow.point.toPoint()).also {
                it.addStringProperty("image", arrow.image)
                it.addNumberProperty("heading", arrow.heading)
            }
        }
        sources.getValue("ns-lane-arrows").featureCollection(FeatureCollection.fromFeatures(features))
    }

    private fun setLaneLines(lines: List<LaneLine>) {
        val features = lines.filter { it.points.size > 1 }.map { line ->
            Feature.fromGeometry(LineString.fromLngLats(line.points.map { Point.fromLngLat(it.lng, it.lat) }))
                .also { it.addStringProperty("kind", line.kind) }
        }
        sources.getValue("ns-lanes").featureCollection(FeatureCollection.fromFeatures(features))
    }

    private fun addTrafficLights() {
        style.addLayer(symbolLayer("ns-signals", "ns-streets") {
            sourceLayer("road")
            filter(Expression.fromRaw("""["==", ["get", "class"], "traffic_signals"]"""))
            minZoom(14.5)
            iconImage("ns-signal")
            iconOcclusionOpacity(1.0) // stay visible behind 3D buildings and hills
        })
        // Lights on the chosen route; placed above, so they hide a map icon at the same spot.
        style.addLayer(symbolLayer("ns-route-signals", "ns-route-signals") {
            minZoom(13.0)
            iconImage("ns-signal")
            iconAllowOverlap(true)
            iconOcclusionOpacity(1.0)
        })
    }

    private fun line(id: String, source: String, color: String, width: Double, opacity: Double) {
        style.addLayer(lineLayer(id, source) {
            lineColor(color)
            lineWidth(width)
            lineOpacity(opacity)
            lineEmissiveStrength(1.0)
            lineCap(LineCap.ROUND)
            lineJoin(LineJoin.ROUND)
        })
    }

    private fun symbol(id: String, anchor: IconAnchor = IconAnchor.CENTER) {
        style.addLayer(symbolLayer(id, id) {
            iconImage(id)
            iconEmissiveStrength(1.0)
            iconAnchor(anchor)
            iconAllowOverlap(true)
            iconIgnorePlacement(true)
        })
    }

    private var drawnStops: List<com.akshat2482.northstar.core.Place>? = null

    private fun setStops(stops: List<com.akshat2482.northstar.core.Place>) {
        drawnStops = stops
        sources.getValue("ns-stops").featureCollection(FeatureCollection.fromFeatures(
            stops.map { Feature.fromGeometry(Point.fromLngLat(it.point.lng, it.point.lat)) }))
    }

    private fun setPoint(source: String, point: LngLat?) {
        val features = if (point == null) emptyList() else
            listOf(Feature.fromGeometry(Point.fromLngLat(point.lng, point.lat)))
        sources.getValue(source).featureCollection(FeatureCollection.fromFeatures(features))
    }

    /** Draws the route in pieces, one per stretch of equal traffic, so each can take its colour. */
    private var laneOneway: Boolean? = null
    private var onewayAsked = -1

    /** Finds out from the map's road data whether the road is one-way (lanes centred on the route) or two-way. */
    private fun checkRoadDirection(guidance: com.akshat2482.northstar.core.Guidance) {
        val version = engine().junctionVersion
        if (onewayAsked == version) return
        onewayAsked = version
        laneOneway = null
        val probe = guidance.metrics.poseAt(maxOf(0.0, engine().junctionEnd - 30)).point
        map.querySourceFeatures(
            "ns-streets",
            com.mapbox.maps.SourceQueryOptions(listOf("road"), Expression.literal(true)),
        ) { result ->
            val found = result.value ?: return@querySourceFeatures
            var best: Feature? = null
            var bestDistance = 25.0
            for (item in found) {
                val feature = item.queriedFeature.feature
                val kind = feature.getStringProperty("class") ?: ""
                if (kind == "path" || kind == "pedestrian" || kind == "track") continue
                val geometry = feature.geometry()
                val lines: List<List<LngLat>> = when (geometry) {
                    is LineString -> listOf(geometry.coordinates().map { LngLat(it.longitude(), it.latitude()) })
                    is com.mapbox.geojson.MultiLineString -> geometry.coordinates().map { line ->
                        line.map { LngLat(it.longitude(), it.latitude()) }
                    }
                    else -> emptyList()
                }
                for (line in lines) {
                    if (line.size < 2) continue
                    val d = com.akshat2482.northstar.core.RouteMetrics(line).match(probe)?.distance ?: continue
                    if (d < bestDistance) { bestDistance = d; best = feature }
                }
            }
            laneOneway = best?.getStringProperty("oneway") == "true"
            drawnLaneProgress = -1.0 // redraw the lanes with the right layout
        }
    }

    private fun engine() = NavEngine

    /** One band along each lane you may use, carried round the turn onto the new road. */
    private fun laneBands(guidance: com.akshat2482.northstar.core.Guidance): List<List<LngLat>> {
        val lanes = engine().junctionLanes
        if (lanes.isEmpty()) return emptyList()
        val end = engine().junctionEnd
        val oneway = laneOneway ?: false
        val metrics = guidance.metrics
        val approach = metrics.slice(maxOf(guidance.progress, end - 130), end - 3)
        val exit = metrics.slice(end + 3, end + 55)
        return lanes.withIndex().filter { it.value.valid }.map { (i, _) ->
            com.akshat2482.northstar.core.LaneGeometry.carpet(
                approach, exit,
                com.akshat2482.northstar.core.LaneGeometry.laneShift(i, lanes.size, oneway), 1.8,
            )
        }
    }

    /** Draws the route in its traffic colours, leaving out the stretch [cutFrom]..[cutTo] (route metres) when given. */
    private fun setRoute(
        points: List<LngLat>, congestion: List<String>,
        startDistance: Double = 0.0, cutFrom: Double = -1.0, cutTo: Double = -1.0,
    ) {
        val features = ArrayList<Feature>()
        val at = DoubleArray(points.size)
        at[0] = startDistance
        for (i in 1 until points.size) at[i] = at[i - 1] + distanceBetween(points[i - 1], points[i])
        fun cut(i: Int) = cutFrom >= 0 && at[i + 1] > cutFrom && at[i] < cutTo
        var start = 0
        while (start < points.size - 1) {
            if (cut(start)) { start++; continue }
            val label = congestion.getOrNull(start) ?: "low"
            var end = start + 1
            while (end < points.size - 1 && !cut(end) && (congestion.getOrNull(end) ?: "low") == label) end++
            features += Feature.fromGeometry(
                LineString.fromLngLats(points.subList(start, end + 1).map { Point.fromLngLat(it.lng, it.lat) }),
            ).also { it.addStringProperty("congestion", label) }
            start = end
        }
        sources.getValue("ns-route").featureCollection(FeatureCollection.fromFeatures(features))
    }

    /**
     * The path through the next turn: the route itself, slid over into the lane to use, lit in light blue,
     * then eased back to the road once the turn is made.
     */
    private fun lanePath(guidance: com.akshat2482.northstar.core.Guidance): List<LngLat> {
        val end = engine().junctionEnd
        val from = maxOf(guidance.progress, end - 150)
        val raw = LaneGeometry.densify(guidance.metrics.slice(from, end + 60), 4.0)
        val lanes = engine().junctionLanes
        val valid = lanes.withIndex().filter { it.value.valid }.map { it.index }
        var full = 0.0
        if (valid.isNotEmpty()) {
            val modifier = engine().junctionModifier ?: ""
            val pick = when {
                modifier.contains("left") -> valid.first()
                modifier.contains("right") -> valid.last()
                else -> valid[valid.size / 2]
            }
            // The HD lane lines can't be read from the map, so the highlight stays on the road's own line.
            full = 0.0
        }
        var d = from
        val shifts = raw.indices.map { i ->
            if (i > 0) d += distanceBetween(raw[i - 1], raw[i])
            val rampIn = ((d - (end - 150)) / 40.0).coerceIn(0.0, 1.0)
            val rampOut = ((end + 15 - d) / 40.0).coerceIn(0.0, 1.0)
            full * minOf(rampIn, rampOut)
        }
        return LaneGeometry.offsetEach(raw, shifts)
    }

    private fun setLines(source: String, lines: List<List<LngLat>>) {
        val features = lines.filter { it.size > 1 }.map { points ->
            Feature.fromGeometry(LineString.fromLngLats(points.map { Point.fromLngLat(it.lng, it.lat) }))
        }
        sources.getValue(source).featureCollection(FeatureCollection.fromFeatures(features))
    }

    fun render() {
        val engine = NavEngine
        val driving = engine.driving
        if (engine.stops !== drawnStops) setStops(engine.stops)
        val newRoute = engine.routeVersion != drawnVersion
        if (newRoute) {
            drawnVersion = engine.routeVersion
            drawnProgress = -1.0
            setLines("ns-alternatives", if (driving) emptyList() else
                engine.routes.filterIndexed { i, _ -> i != engine.selected }.map { it.points })
            engine.route?.let { setRoute(it.points, it.congestion) } ?: setLines("ns-route", emptyList())
            drawnZone = -1
            setPoint("ns-destination", engine.destination?.point)
            sources.getValue("ns-route-signals").featureCollection(FeatureCollection.fromFeatures(
                engine.route?.signals.orEmpty().map { Feature.fromGeometry(it.toPoint()) }))
        }
        val guidance = engine.guidance
        // Close in, redraw every metre so no path is left behind the arrow; far out, every few metres.
        val step = if (map.cameraState.zoom > 17.0) 0.6 else 4.0
        // When the lane path takes over a stretch of the route, the route is left out there so there is one path only.
        val zoneOn = false // the light-blue lane path is switched off; the route stays one colour through turns
        val zoneKey = if (zoneOn) engine.junctionVersion + 1 else 0
        if (zoneKey != drawnZone) { drawnZone = zoneKey; drawnProgress = -1.0 }
        // The arrow glides ahead of the last GPS fix, so trim the line where the arrow is, not at the fix.
        val shownAt = if (guidance != null) maxOf(guidance.progress, minOf(engine.glideProgress, guidance.progress + 60.0)) else 0.0
        if (driving && guidance != null && shownAt - drawnProgress >= step) {
            drawnProgress = shownAt
            val ahead = if (map.cameraState.zoom > 17.0)
                guidance.metrics.slice(shownAt, minOf(guidance.metrics.total, shownAt + 2500.0))
            else guidance.metrics.remainingFrom(shownAt)
            val skipped = guidance.metrics.poseAt(shownAt).segmentEnd.minus(1).coerceAtLeast(0)
            setRoute(
                ahead, guidance.route.congestion.drop(skipped), shownAt,
                if (zoneOn) engine.junctionFrom else -1.0, if (zoneOn) engine.junctionTo else -1.0,
            )
        }

        // No lane highlight is drawn; make sure nothing from an earlier drive is left on the map.
        if (drawnLanes != -2) {
            drawnLanes = -2
            setLines("ns-lane-use", emptyList())
            setLines("ns-lane-band", emptyList())
        }

        if (screenHeight == 0) hostView?.height?.takeIf { it > 0 }?.let { screenHeight = it }
        val vehicle = engine.vehicle
        setPoint("ns-vehicle", vehicle)
        // In the lane view the route is drawn as the lane carpet instead of a line down the road's middle.
        val hideRoute = false
        listOf("ns-route-casing", "ns-route-active").forEach { id ->
            style.getLayerAs<LineLayer>(id)?.lineOpacity(if (hideRoute) 0.0 else if (id == "ns-route-casing") 0.9 else 0.98)
        }
        setPoint("ns-location", if (driving) null else engine.location)
        setPoint("ns-origin", if (driving || engine.route == null) null else engine.route?.points?.firstOrNull())

        if (driving != wasDriving) {
            wasDriving = driving
            // Hills are kept low while driving so roads read as flat; full height when browsing.
            style.setTerrain(terrain("ns-dem") { exaggeration(if (driving) 0.3 else 1.15) })
            if (driving) {
                savedCamera = currentCamera()
                following = true
                turnCamera.reset(engine.heading)
                lastVehicle = null
                entering = true
            } else {
                savedCamera?.let { ease(it, 900) }
                savedCamera = null
            }
        }

        if (vehicle == null) { arrowAt = null; placeArrow(); sources.getValue("ns-arrow").featureCollection(FeatureCollection.fromFeatures(emptyList<Feature>())) }
        if (vehicle != null) {
            val live = engine.mode == Mode.NAVIGATING
            val facing = if (live) engine.displayHeading else engine.heading
            val moved = vehicle != lastVehicle || facing != lastHeading
            lastVehicle = vehicle
            lastHeading = facing
            val simulated = !live && engine.mode == Mode.SIMULATING
            val bearing = if (moved) turnCamera.follow(facing, if (live) 0.07 else 0.1)
            else turnCamera.bearing
            val now = SystemClock.uptimeMillis()
            // The arrow stands facing the screen; turn it by how far the road is from straight up.
            val shownBearing = if (following && !entering && now >= settleUntil) bearing else map.cameraState.bearing
            style.getLayerAs<SymbolLayer>("ns-vehicle")?.iconRotate(normalizeBearing(facing - shownBearing))
            val shift = 0.0
            arrowAt = if (shift != 0.0) offsetPoint(vehicle, engine.heading + 90.0, shift) else vehicle
            arrowShift = shift
            arrowRoad = engine.heading
            arrowCentered = following && !entering && now >= settleUntil
            arrowTurn = normalizeBearing(facing - shownBearing)
            // Let the opening swoop into 3D finish before following frame by frame.
            if (following && (entering || now >= settleUntil)) {
                val camera = CameraOptions.Builder()
                    .center((if (screenHeight > 0) vehicle else offsetPoint(vehicle, bearing, 65.0)).toPoint())
                    .zoom(driveZoomNow(entering))
                    .bearing(bearing)
                    .pitch(pitchNow(entering))
                    .padding(driveInsets())
                    .build()
                // Preview jumps every frame; live GPS eases between fixes.
                if (entering) {
                    entering = false
                    settleUntil = now + 700
                    ease(camera, 700)
                } else if (simulated || live) {
                    map.setCamera(camera)
                } else {
                    ease(camera, 450)
                }
            }
        } else if (newRoute && engine.route != null) {
            fitRoute()
        } else if (!centeredOnFix && engine.location != null && engine.route == null) {
            centeredOnFix = true
            move(engine.location!!, 15.0, 0.0, 0.0, 900)
        }
        placeArrow()
    }

    /** True for the flat, top-down map; false for the tilted 3D drive view. */
    var flat = false
        private set
    private var shownPitch = -1.0

    /** Switches between the flat map and the tilted drive view and keeps the choice while following. */
    fun setFlat(value: Boolean) {
        flat = value
        val target = if (value) 0.0 else drivePitch
        shownPitch = map.cameraState.pitch
        if (following && NavEngine.driving) {
            shownPitch = target
            ease(CameraOptions.Builder().pitch(target).build(), 450)
        } else {
            adjust(tilt = if (value) 0.0 else 62.0)
        }
    }

    private fun pitchNow(entering: Boolean): Double {
        val target = if (flat) 0.0 else drivePitch
        shownPitch = if (entering || shownPitch < 0) target else shownPitch + (target - shownPitch).coerceIn(-4.0, 4.0)
        return shownPitch
    }

    /** Eases toward a close view near junctions, then back out, without fighting pinch-zoom. */
    private var driveBase = -1.0
    private var userZoom = 0.0
    private var zoomSet = -1.0

    private fun driveZoomNow(entering: Boolean): Double {
        if (entering) {
            junctionBlend = 0.0; junctionOffset = 0.0
            driveBase = driveZoom; userZoom = 0.0; zoomSet = driveZoom
            return driveZoom
        }
        // Zoom buttons move the camera away from what was last set; keep that as the driver's own change.
        if (zoomSet > 0) {
            val moved = map.cameraState.zoom - zoomSet
            if (kotlin.math.abs(moved) > 0.02) userZoom += moved
        }
        // Zoom out as speed rises: close on streets, wide on the highway.
        val mph = maxOf(NavEngine.currentSpeed * 2.237, (NavEngine.speedLimit ?: 0).toDouble())
        val target = driveZoom - 2.3 * ((mph - 35.0) / 35.0).coerceIn(0.0, 1.0)
        driveBase += (target - driveBase) * 0.05
        // Lane-level zoom only for the last stretch before a junction or exit.
        val step = if (NavEngine.nearJunction) 0.03 else -0.025
        junctionBlend = (junctionBlend + step).coerceIn(0.0, 1.0)
        val base = driveBase + userZoom
        junctionOffset = junctionBlend * (JUNCTION_ZOOM - base).coerceAtLeast(0.0)
        zoomSet = base + junctionOffset
        return zoomSet
    }

    private fun insets(extra: Double = 0.0) = EdgeInsets(
        padding[1] + extra, padding[0] + extra, padding[3] + extra, padding[2] + extra,
    )

    /** On the car, shifts the camera's centre to about 70% down the uncovered map. */
    private fun driveInsets(): EdgeInsets {
        if (screenHeight <= 0) return insets()
        val visible = (screenHeight - padding[1] - padding[3]).coerceAtLeast(0)
        return EdgeInsets(
            padding[1] + visible * 0.4, padding[0].toDouble(), padding[3].toDouble(), padding[2].toDouble(),
        )
    }

    private fun ease(camera: CameraOptions, millis: Long) =
        map.easeTo(camera, mapAnimationOptions { duration(millis) })

    private fun currentCamera(): CameraOptions = map.cameraState.let {
        CameraOptions.Builder().center(it.center).zoom(it.zoom).bearing(it.bearing).pitch(it.pitch).padding(it.padding).build()
    }

    private fun move(target: LngLat, zoom: Double, bearing: Double, tilt: Double, millis: Long) {
        ease(
            CameraOptions.Builder()
                .center(target.toPoint()).zoom(zoom).bearing(bearing).pitch(tilt).padding(insets())
                .build(),
            millis,
        )
    }

    fun fitRoute() {
        val route = NavEngine.route ?: return
        if (route.points.size < 2) return
        val camera = map.cameraForCoordinates(
            route.points.map { it.toPoint() },
            CameraOptions.Builder().bearing(0.0).pitch(0.0).build(),
            insets(36.0 * density),
            15.5,
            null,
        )
        ease(camera, 950)
    }

    /** The user has taken the camera; leave it alone until recenter. */
    fun release() {
        following = false
        entering = false
    }

    fun zoomBy(amount: Double) {
        release()
        zoomTo(map.cameraState.zoom + amount, 350)
    }

    private fun zoomTo(zoom: Double, millis: Long) {
        ease(CameraOptions.Builder().zoom(zoom).build(), millis)
    }

    fun pinch(amount: Double) {
        release()
        map.setCamera(CameraOptions.Builder().zoom(map.cameraState.zoom + amount).build())
    }

    fun scrollBy(distanceX: Float, distanceY: Float) {
        release()
        val center = map.pixelForCoordinate(map.cameraState.center)
        val moved = map.coordinateForPixel(ScreenCoordinate(center.x + distanceX, center.y + distanceY))
        map.setCamera(CameraOptions.Builder().center(moved).build())
    }

    fun rotateBy(degrees: Double) = adjust(bearing = map.cameraState.bearing + degrees)

    fun adjust(bearing: Double = map.cameraState.bearing, tilt: Double = map.cameraState.pitch) {
        release()
        ease(CameraOptions.Builder().bearing(bearing).pitch(tilt).build(), 500)
    }

    val tilted: Boolean get() = map.cameraState.pitch > 15

    fun recenter(): Boolean {
        following = true
        if (NavEngine.driving) {
            entering = true // swoop back to the driving view, even if the car is standing still
            render()
            return true
        }
        val point = NavEngine.location ?: return false
        move(point, 15.0, map.cameraState.bearing, map.cameraState.pitch, 900)
        return true
    }
}
