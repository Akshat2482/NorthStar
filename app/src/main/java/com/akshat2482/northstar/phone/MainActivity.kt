package com.akshat2482.northstar.phone

import com.akshat2482.northstar.assistant.Assistant
import com.akshat2482.northstar.assistant.AssistantOverlay

import android.graphics.Color
import android.Manifest
import androidx.activity.ComponentActivity
import androidx.car.app.connection.CarConnection
import androidx.activity.OnBackPressedCallback
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.os.Handler
import android.os.Looper
import android.text.InputType
import android.view.Gravity
import android.view.MotionEvent
import android.view.ViewConfiguration
import kotlin.math.hypot
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.*
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.akshat2482.northstar.Api
import com.akshat2482.northstar.Mode
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.core.*
import com.akshat2482.northstar.map.MapScene
import com.akshat2482.northstar.map.STYLE_URL
import com.akshat2482.northstar.map.toLngLat
import com.akshat2482.northstar.map.toPoint
import com.akshat2482.northstar.BuildConfig
import com.mapbox.common.MapboxOptions
import com.mapbox.maps.CameraOptions
import com.mapbox.maps.MapInitOptions
import com.mapbox.maps.MapView
import com.mapbox.maps.RenderedQueryGeometry
import com.mapbox.maps.RenderedQueryOptions
import com.mapbox.maps.plugin.attribution.attribution
import com.mapbox.maps.plugin.compass.compass
import com.mapbox.maps.plugin.gestures.gestures
import com.mapbox.maps.plugin.logo.logo
import com.mapbox.maps.plugin.scalebar.scalebar
import java.text.DateFormat
import java.util.Date

// ComponentActivity, not Activity: the Mapbox MapView crashes without a lifecycle owner.
class MainActivity : ComponentActivity(), NavEngine.Listener {
    private lateinit var mapView: MapView
    private var scene: MapScene? = null

    private lateinit var root: LinearLayout
    private lateinit var shell: FrameLayout
    private lateinit var chrome: List<View>
    private lateinit var search: EditText
    private lateinit var results: LinearLayout
    private lateinit var resultsScroll: ScrollView
    private lateinit var status: TextView
    private lateinit var panel: LinearLayout
    private lateinit var panelBody: LinearLayout
    private lateinit var panelTitle: TextView
    private lateinit var originLabel: TextView
    private lateinit var destinationLabel: TextView
    private lateinit var clearButton: TextView
    private lateinit var planButton: LinearLayout
    private lateinit var guidanceCard: LinearLayout
    private lateinit var laneStrip: LaneStrip
    private lateinit var turnIcon: TextView
    private lateinit var turnDistance: TextView
    private lateinit var turnName: TextView
    private lateinit var voiceIcon: IconView
    private lateinit var tiltButton: FrameLayout
    private lateinit var micButton: FrameLayout
    private var assistantOverlay: AssistantOverlay? = null
    private var garage: com.akshat2482.northstar.car.CarGarage? = null
    private var garageLayer: FrameLayout? = null
    private var micAnswer: ((Boolean) -> Unit)? = null
    private lateinit var toast: TextView
    private lateinit var recenterButton: TextView
    private lateinit var speedCard: View
    private lateinit var hazardCard: TextView
    private lateinit var speedText: TextView
    private lateinit var limitCard: View
    private lateinit var carOverlay: LinearLayout
    private lateinit var carIcon: TextView
    private lateinit var carDistance: TextView
    private lateinit var carName: TextView
    private lateinit var carEta: TextView
    private lateinit var carSteps: LinearLayout
    private var carConnected = false
    private var footerNote: TextView? = null
    private var splash: SplashView? = null
    private var carStepShown = -1
    private lateinit var limitText: TextView
    private var overLimit = false

    private val wide: Boolean get() = resources.configuration.screenWidthDp >= 760
    private var collapsed = false
    private var fullscreen = false
    private var shownKey = ""
    private var lastMode = Mode.IDLE

    // Views inside the route details that change while driving
    private var progressBar: ProgressBar? = null
    private var progressText: TextView? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NavEngine.init(this)
        MapboxOptions.accessToken = BuildConfig.MAPBOX_TOKEN
        WindowCompat.setDecorFitsSystemWindows(window, false)
        build()
        if (savedInstanceState == null && !NavEngine.driving) { // not on rotation or while navigating, only a fresh start
            splash = SplashView(this).also { addContentView(it, ViewGroup.LayoutParams(-1, -1)) }
        }
        setUpMap()
        buildCarOverlay()
        // With Android Auto connected the car shows the map; the phone only lists the steps.
        CarConnection(applicationContext).type.observe(this) { type ->
            carConnected = type == CarConnection.CONNECTION_TYPE_PROJECTION
            onDriveChanged()
        }
        onBackPressedDispatcher.addCallback(this, backHandler)
        requestPermissions()
        handleIntent(intent)
    }

    private fun setUpMap() {
        val map = mapView.mapboxMap
        mapView.compass.updateSettings { enabled = false }
        mapView.scalebar.updateSettings { enabled = false }
        // Mapbox requires its logo and attribution to stay visible, clear of the panel.
        val corner = if (wide) Gravity.BOTTOM or Gravity.END else Gravity.TOP or Gravity.START
        mapView.logo.updateSettings { position = corner }
        mapView.attribution.updateSettings {
            position = corner
            if (wide) marginRight = dp(92).toFloat() else marginLeft = dp(92).toFloat()
        }

        map.setCamera(CameraOptions.Builder().center(NavEngine.mapCenter.toPoint()).zoom(13.2).build())
        map.subscribeMapLoadingError {
            if (scene == null) status.text = "MAP UNAVAILABLE"
        }
        loadDefaultStyle()
        map.subscribeMapIdle {
            NavEngine.mapCenter = map.cameraState.center.toLngLat()
            tiltButton.background = clickable(if (map.cameraState.pitch > 15) Palette.RED else 0, 0, 3)
        }
        watchTouches()
        mapView.gestures.addOnMapClickListener { point ->
            hideSearch()
            if (!NavEngine.driving && NavEngine.routes.size > 1) {
                // Tapping next to another route picks it.
                val tapped = point.toLngLat()
                val metersPerPixel = 78271.5 * Math.cos(Math.toRadians(tapped.lat)) / Math.pow(2.0, map.cameraState.zoom)
                val limit = 28 * resources.displayMetrics.density * metersPerPixel
                val distances = NavEngine.routes.map { distanceToLine(tapped, it.points) }
                val nearest = distances.indices.minByOrNull { distances[it] }
                if (nearest != null && nearest != NavEngine.selected && distances[nearest] < limit &&
                    distances[nearest] < distances[NavEngine.selected] - 1) {
                    NavEngine.select(nearest)
                    return@addOnMapClickListener true
                }
            }
            if (!NavEngine.driving) {
                map.queryRenderedFeatures(
                    RenderedQueryGeometry(map.pixelForCoordinate(point)),
                    RenderedQueryOptions(null, null),
                ) { found ->
                    val name = found.value?.firstNotNullOfOrNull {
                        val feature = it.queriedFeature.feature
                        if (feature.hasProperty("name")) feature.getStringProperty("name") else null
                    }
                    choose(Place(name ?: "Pinned location", "", point.toLngLat()))
                }
            }
            true
        }
    }

    private fun watchTouches() {
        val slop = ViewConfiguration.get(this).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var lastDown = 0L
        mapView.setOnTouchListener { _, event ->
            var took = false
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    took = event.eventTime - lastDown < ViewConfiguration.getDoubleTapTimeout()
                    lastDown = event.eventTime
                    downX = event.x
                    downY = event.y
                }
                MotionEvent.ACTION_POINTER_DOWN -> took = true
                MotionEvent.ACTION_MOVE -> took = hypot(event.x - downX, event.y - downY) > slop
            }
            if (took && NavEngine.driving) {
                scene?.release()
                recenterButton.visibility = View.VISIBLE
            }
            false // the map still handles the gesture
        }
    }

    // Layout

    private fun build() {
        root = column().apply { setBackgroundColor(Palette.BAR) }
        root.addView(buildTopBar(), linear(height = if (wide) 68 else 58))
        root.addView(rule())
        shell = FrameLayout(this)
        root.addView(shell, linear(height = 0, weight = 1f))
        root.addView(buildBottomBar(), linear(height = if (wide) 34 else 27))
        chrome = listOf(root.getChildAt(0), root.getChildAt(1), root.getChildAt(3))

        mapView = MapView(this, MapInitOptions(this, textureView = true, styleUri = null))
        shell.addView(mapView, frame(height = -1))

        panel = buildPanel()
        shell.addView(
            panel,
            if (wide) frame(width = 358, height = -1, left = 20, top = 20, bottom = 20)
            else frame(height = -1, gravity = Gravity.BOTTOM, left = 10, right = 10, bottom = 12),
        )
        if (!wide) {
            // The page caps the sheet at 53% of the viewport.
            shell.addOnLayoutChangeListener { _, _, top, _, bottom, _, _, _, _ ->
                val height = minOf(((bottom - top) * 0.56f).toInt(), dp(500))
                val params = panel.layoutParams
                if (height > 0 && params.height != height) {
                    params.height = height
                    panel.post { panel.layoutParams = params; updatePadding() }
                }
            }
        }

        shell.addView(buildControls(), frame(width = -2, gravity = Gravity.END or Gravity.TOP, top = 13, right = 13))
        guidanceCard = buildGuidance()
        shell.addView(guidanceCard, frame(gravity = Gravity.TOP, left = if (wide) 400 else 13, top = 13, right = 67))

        speedText = label("0", 28f, mono = true, bold = true).apply { gravity = Gravity.CENTER }
        speedCard = column(
            speedText,
            label("MPH", 9f, Palette.MUTED, mono = true, spacing = 0.12f).apply {
                gravity = Gravity.CENTER
                layoutParams = linear(height = -2, top = 3)
            },
        ).apply {
            background = box(Palette.SURFACE, Palette.BORDER, 8)
            pad(this, 6, 8)
            gravity = Gravity.CENTER_HORIZONTAL
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
        // Top left, just under the turn card.
        shell.addView(speedCard, frame(78, -2, Gravity.TOP or Gravity.START, left = if (wide) 400 else 13, top = 88))

        hazardCard = label("", 11f, Color.BLACK, mono = true, bold = true, spacing = 0.06f).apply {
            background = box(Palette.color("#f5c518"), Palette.color("#f5c518"), 8)
            pad(this, 12, 8)
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
        shell.addView(hazardCard, frame(-2, -2, Gravity.TOP or Gravity.START, left = (if (wide) 400 else 13) + 170, top = 88))

        limitText = label("--", 26f, Color.BLACK, mono = true, bold = true).apply { gravity = Gravity.CENTER }
        limitCard = column(
            label("SPEED", 8f, Color.BLACK, mono = true, bold = true, spacing = 0.1f).apply { gravity = Gravity.CENTER },
            label("LIMIT", 8f, Color.BLACK, mono = true, bold = true, spacing = 0.1f).apply { gravity = Gravity.CENTER },
            limitText,
        ).apply {
            background = box(Color.WHITE, Color.BLACK, 6)
            pad(this, 6, 6)
            gravity = Gravity.CENTER_HORIZONTAL
            elevation = dp(6).toFloat()
            visibility = View.GONE
        }
        shell.addView(limitCard, frame(70, -2, Gravity.TOP or Gravity.START, left = (if (wide) 400 else 13) + 86, top = 88))

        planButton = row(
            IconView(this, Icons.PLAN, Palette.TEXT, 16).apply { layoutParams = linear(18, 18) },
            label("PLAN DRIVE", 10f, mono = true, spacing = 0.08f).apply { layoutParams = linear(-2, left = 8) },
        ).apply {
            background = clickable(Palette.SURFACE, Palette.BORDER)
            pad(this, 14, 0)
            visibility = View.GONE
            setOnClickListener { setCollapsed(false) }
        }
        shell.addView(planButton, frame(-2, 44, Gravity.END or Gravity.BOTTOM, right = 13, bottom = 18))

        recenterButton = label("◎  RECENTER", 12f, mono = true, spacing = 0.08f).apply {
            gravity = Gravity.CENTER
            background = clickable(Palette.RED, Palette.RED)
            pad(this, 18, 0)
            elevation = dp(10).toFloat()
            visibility = View.GONE
            setOnClickListener { locateMe() }
        }
        shell.addView(recenterButton, frame(-2, 46, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, bottom = 74))

        toast = label("", 12f).apply {
            background = box(Palette.color("#191d22"), Palette.BORDER, 4)
            pad(this, 17, 12)
            visibility = View.GONE
        }
        shell.addView(toast, frame(-2, gravity = Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL, left = 12, right = 12, bottom = 70))

        resultsScroll = ScrollView(this).apply {
            background = box(Palette.color("#15181c"), Palette.BORDER, 6)
            visibility = View.GONE
            elevation = dp(12).toFloat()
        }
        results = column().also { pad(it, 5, 5) }
        resultsScroll.addView(results)
        shell.addView(resultsScroll, frame(width = if (wide) 500 else -1, gravity = Gravity.CENTER_HORIZONTAL, left = 12, top = 6, right = 12))

        setContentView(root)
        assistantOverlay = AssistantOverlay(this)
        addContentView(assistantOverlay, android.view.ViewGroup.LayoutParams(-1, -1))
        Assistant.init(applicationContext)
        Assistant.phoneHost = object : Assistant.Host {
            override fun requestMic(done: (Boolean) -> Unit) {
                micAnswer = done
                requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            }
            override fun scene() = this@MainActivity.scene
            override fun needKey() = askAssistantKey()
        }
        ViewCompat.setOnApplyWindowInsetsListener(root) { view, insets ->
            val bars = insets.getInsets(WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }
        WindowInsetsControllerCompat(window, root).apply {
            isAppearanceLightStatusBars = false
            isAppearanceLightNavigationBars = false
        }
    }

    private fun buildTopBar(): View {
        val brand = row(BrandMark(this), label("NORTHSTAR", if (wide) 13f else 10f, bold = true, spacing = 0.16f).apply {
            layoutParams = linear(-2, left = 9)
        })
        if (wide) brand.addView(label("DRIVE", 9f, Palette.MUTED, spacing = 0.17f), linear(-2, left = 9))

        search = EditText(this).apply {
            hint = "Search a place or address"
            setHintTextColor(Palette.MUTED)
            setTextColor(Palette.TEXT)
            textSize = 13f
            background = null
            setPadding(0, 0, 0, 0)
            inputType = InputType.TYPE_CLASS_TEXT
            imeOptions = EditorInfo.IME_ACTION_SEARCH
            maxLines = 1
            setOnFocusChangeListener { _, focused -> if (focused) showLastResults() }
            setOnClickListener { showLastResults() }
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEARCH || action == EditorInfo.IME_NULL) {
                    runSearch(text.toString())
                    true
                } else false
            }
            // Search as you type: places near you appear after a short pause, no Enter needed.
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    typeAhead.removeCallbacksAndMessages(null)
                    val query = s?.toString()?.trim().orEmpty()
                    if (silent || query.length < 2) return
                    typeAhead.postDelayed({ runSearch(query, hideKeyboard = false, quiet = true) }, 200)
                }
            })
        }
        val field = row(
            IconView(this, Icons.SEARCH, Palette.SOFT).apply { layoutParams = linear(18, 18) },
            search.apply { layoutParams = linear(0, weight = 1f, left = 9) },
        ).apply {
            background = box(Palette.color("#191c20"), Palette.color("#292d32"))
            pad(this, 11, 0)
        }

        val full = FrameLayout(this).apply {
            background = clickable(Palette.color("#15181c"), Palette.BORDER, 4)
            contentDescription = "Full screen"
            addView(IconView(context, Icons.FULLSCREEN, Palette.SOFT, 17), frame(height = -1))
            setOnClickListener { toggleFullscreen() }
        }
        status = label("CONNECTING", 9f, Palette.MUTED, mono = true, spacing = 0.08f).apply { setOnLongClickListener { probeMapFeatures(); true } }

        val bar = row(brand.apply { layoutParams = linear(-2) })
        if (wide) {
            bar.addView(View(this), linear(0, 1, 1f))
            bar.addView(field, linear(460, 40))
            bar.addView(View(this), linear(0, 1, 1f))
            bar.addView(status, linear(-2, right = 20))
        } else {
            bar.addView(field, linear(0, 38, 1f, left = 12, right = 12))
        }
        bar.addView(full, linear(32, 32))
        pad(bar, if (wide) 30 else 13, 0)
        return bar
    }

    private fun buildBottomBar(): View {
        val credits = label("ROADS & PLACES © OPENSTREETMAP CONTRIBUTORS · MAP DESIGN © CARTO · TERRAIN © MAPBOX", if (wide) 8f else 7f,
            Palette.color("#757c83"), mono = true, spacing = 0.05f, singleLine = true)
        val bar = row()
        if (wide) {
            bar.addView(View(this).apply { background = box(Palette.GREEN, radius = 3) }, linear(5, 5, right = 8))
            footerNote = label("NORTHSTAR · ROUTE PREVIEW", 8f, Palette.color("#757c83"), mono = true, spacing = 0.07f)
            bar.addView(footerNote, linear(0, weight = 1f))
        }
        bar.addView(credits, linear(-2))
        bar.gravity = Gravity.CENTER
        pad(bar, if (wide) 22 else 10, 0)
        return bar
    }

    private fun buildPanel(): LinearLayout {
        panelTitle = label("Where to?", if (wide) 20f else 18f, bold = true, spacing = -0.02f)
        val close = label("×", 22f, Palette.MUTED).apply {
            gravity = Gravity.CENTER
            background = clickable(0, 0, 4)
            contentDescription = "Close route panel"
            setOnClickListener { setCollapsed(true) }
        }
        val head = row(
            column(
                label("YOUR DRIVE", 9f, Palette.SOFT, mono = true, spacing = 0.14f),
                panelTitle.apply { layoutParams = linear(-2, top = 7) },
            ).apply { layoutParams = linear(0, weight = 1f) },
        )
        if (!wide) head.addView(close, linear(30, 30))
        pad(head, 18, if (wide) 21 else 13)

        originLabel = label("Map center", 12f, singleLine = true)
        destinationLabel = label("Choose a place on the map", 12f, singleLine = true)
        fun endpoint(dot: Int, title: String, value: TextView): LinearLayout {
            val mark = View(this).apply { background = box(dot, if (dot == Palette.RED) 0 else Palette.TEXT, 6) }
            return row(
                mark.apply { layoutParams = linear(9, 9, left = 2, right = 12) },
                column(
                    label(title, 8f, Palette.MUTED, mono = true, spacing = 0.09f),
                    value.apply { layoutParams = linear(top = 4) },
                ).apply { layoutParams = linear(0, weight = 1f) },
            )
        }
        val locate = FrameLayout(this).apply {
            background = clickable(Palette.color("#1b1e22"), Palette.BORDER, 4)
            contentDescription = "Use current location"
            addView(IconView(context, Icons.LOCATE, Palette.SOFT, 16), frame(height = -1))
            setOnClickListener { locateMe() }
        }
        val from = endpoint(Palette.TEXT, "FROM", originLabel).apply { addView(locate, linear(30, 30)) }
        val endpoints = column(
            from.apply { layoutParams = linear(height = if (wide) 53 else 44) },
            endpoint(Palette.RED, "DESTINATION", destinationLabel).apply { layoutParams = linear(height = if (wide) 53 else 44) },
        )
        pad(endpoints, 17, 4)

        panelBody = column()
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(panelBody)
        }

        clearButton = label("Clear route", 11f, Palette.SOFT).apply {
            background = clickable(0, 0, 4)
            pad(this, 8, 8)
            setOnClickListener { NavEngine.clear(); search.setText("") }
        }
        val footer = row(
            View(this).apply { background = box(Palette.color("#73ad88"), radius = 3); layoutParams = linear(5, 5, right = 7) },
            label("MAP DATA · OPENSTREETMAP", 8f, Palette.color("#747b82"), mono = true).apply { layoutParams = linear(0, weight = 1f) },
            clearButton,
        )
        pad(footer, 16, 0)

        return column(head, rule(), endpoints, rule(), scroll.apply { layoutParams = linear(height = 0, weight = 1f) },
            rule(), footer.apply { layoutParams = linear(height = 36) }).apply {
            background = box(Palette.SURFACE, Palette.LINE, if (wide) 7 else 8)
            clipToOutline = true
            isClickable = true
            elevation = dp(8).toFloat()
        }
    }

    private fun buildControls(): View {
        fun button(view: View, name: String, action: () -> Unit) = FrameLayout(this).apply {
            background = clickable(0, 0, 3)
            contentDescription = name
            addView(view, frame(height = -1))
            setOnClickListener {
                action()
                if (NavEngine.driving && scene?.following == false) recenterButton.visibility = View.VISIBLE
            }
            layoutParams = linear(36, 36)
        }
        fun icon(data: String) = IconView(this, data, Palette.color("#d3d6d9"))
        val north = label("N", 9f, mono = true).apply { gravity = Gravity.CENTER }
        val northRing = FrameLayout(this).apply {
            addView(View(context).apply { background = box(0, Palette.color("#62686e"), 10) }, frame(20, 20, Gravity.CENTER))
            addView(north, frame(height = -1))
        }
        micButton = button(icon(Icons.MIC), "Assistant") { Assistant.activate() }
        micButton.setOnLongClickListener { askAssistantKey(); true }
        tiltButton = button(icon(Icons.TILT), "3D buildings and terrain") {
            scene?.let {
                // While driving, remember the choice so recentering keeps the same view.
                val to3d = if (NavEngine.driving) it.flat else !it.tilted
                it.setFlat(!to3d)
            }
        }
        return column(
            micButton,
            button(icon(Icons.PLUS), "Zoom in") { scene?.zoomBy(1.0) },
            button(icon(Icons.MINUS), "Zoom out") { scene?.zoomBy(-1.0) },
            View(this).apply { setBackgroundColor(Palette.LINE); layoutParams = linear(28, 1, left = 4, top = 2, bottom = 2) },
            button(northRing, "North up") { scene?.adjust(bearing = 0.0, tilt = 0.0) },
            button(icon(Icons.ROTATE_LEFT), "Rotate counterclockwise") { scene?.rotateBy(-15.0) },
            button(icon(Icons.ROTATE_RIGHT), "Rotate clockwise") { scene?.rotateBy(15.0) },
            tiltButton,
            button(icon(Icons.LOCATE), "My location") { locateMe() },
            button(icon(Icons.CAR), "Garage") { openGarage() },
        ).apply {
            background = box(Palette.color("#eb121519"), Palette.color("#20ffffff"), 6)
            pad(this, 4, 4)
        }
    }

    /** Test view of the 3D car on the phone: MAP closes it, SWEEP plays the trip-start camera move. */
    private val garageTools = ArrayList<View>()
    private var garageDismissed = false
    private var garageAfterTrip = false
    private var garageWasDriving = false
    private var garageDestination: Any? = null

    private fun openGarage(tools: Boolean = true) {
        garageLayer?.visibility = View.VISIBLE
        val view = garage ?: com.akshat2482.northstar.car.CarGarage(this, useSurface = true).also { g ->
            // In driving view the arrow sits 70% of the way down the screen, centred sideways.
            g.arrowTarget = { floatArrayOf(0f, -0.4f) }
            garage = g
            val layer = FrameLayout(this)
            garageLayer = layer
            layer.addView(g, FrameLayout.LayoutParams(-1, -1))
            fun pill(text: String, right: Int, onClick: () -> Unit): TextView = TextView(this).apply {
                this.text = text
                setTextColor(android.graphics.Color.WHITE)
                textSize = 13f
                typeface = android.graphics.Typeface.DEFAULT_BOLD
                setPadding(dp(16), dp(9), dp(16), dp(9))
                background = box(Palette.color("#cc1b1f24"), Palette.color("#40ffffff"), 20)
                setOnClickListener { onClick() }
                layer.addView(this, FrameLayout.LayoutParams(-2, -2, Gravity.TOP or Gravity.END).apply {
                    topMargin = dp(44); rightMargin = dp(right)
                })
            }
            val info = TextView(this).apply {
                setTextColor(android.graphics.Color.parseColor("#9aa3ad")); textSize = 11f
                typeface = android.graphics.Typeface.MONOSPACE
            }
            layer.addView(info, FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM).apply { setMargins(dp(14), 0, dp(14), dp(14)) })
            garageTools.add(info)
            g.onDebug = { text -> info.text = text }
            pill("MAP", 14) { garageDismissed = true; g.hide(); layer.visibility = View.GONE }
            lateinit var wpill: TextView
            wpill = pill("WEATHER", 176) {
                val next = when (com.akshat2482.northstar.car.Weather.override) { null -> 1; 1 -> 2; 2 -> 0; else -> null }
                com.akshat2482.northstar.car.Weather.override = next
                wpill.text = "WEATHER: " + (next?.let { com.akshat2482.northstar.car.Weather.name(it) } ?: "AUTO")
            }
            garageTools.add(wpill)
            garageTools.add(pill("SWEEP", 84) { g.launch { layer.visibility = View.GONE } })
            addContentView(layer, android.view.ViewGroup.LayoutParams(-1, -1))
            layer.isClickable = false
        }
        garageTools.forEach { it.visibility = if (tools) View.VISIBLE else View.GONE }
        view.show()
    }

    private fun buildGuidance(): LinearLayout {
        turnIcon = label("↑", 23f).apply { gravity = Gravity.CENTER; background = box(Palette.RED, radius = 4) }
        turnDistance = label("", 9f, Palette.SOFT, mono = true, spacing = 0.08f)
        turnName = label("", 13f, bold = true, singleLine = true)
        voiceIcon = IconView(this, Icons.SOUND, Palette.SOFT, 16)
        val voice = FrameLayout(this).apply {
            background = clickable(0, Palette.BORDER, 4)
            contentDescription = "Spoken directions"
            addView(voiceIcon, frame(height = -1))
            setOnClickListener { NavEngine.toggleVoice() }
        }
        laneStrip = LaneStrip(this)
        val turn = row(
            turnIcon.apply { layoutParams = linear(38, 38, right = 11) },
            column(turnDistance, turnName.apply { layoutParams = linear(top = 4) }).apply { layoutParams = linear(0, weight = 1f) },
            voice.apply { layoutParams = linear(30, 30, left = 8) },
        )
        return column(turn, laneStrip.apply { layoutParams = linear(height = -2, top = 8) }).apply {
            background = box(Palette.color("#f2101317"), Palette.color("#22ffffff"))
            pad(this, 11, 10)
            visibility = View.GONE
        }
    }

    // Panel contents

    private fun renderBody() {
        val engine = NavEngine
        val key = "${engine.routeVersion}/${engine.mode}/${engine.routing}/${engine.routeError}/$carConnected"
        if (key == shownKey) return
        shownKey = key
        panelBody.removeAllViews()
        progressBar = null
        progressText = null

        val route = engine.route
        panelTitle.text = if (engine.destination == null) "Where to?" else "Route preview"
        destinationLabel.text = engine.destination?.name ?: "Choose a place on the map"
        clearButton.visibility = if (engine.destination == null) View.GONE else View.VISIBLE

        when {
            engine.destination == null -> renderEmpty()
            route != null -> renderRoute(route)
            else -> panelBody.addView(
                label(engine.routeError ?: "Finding a route…", 12f, Palette.SOFT).apply {
                    gravity = Gravity.CENTER
                    pad(this, 24, 28)
                },
                linear(),
            )
        }
    }

    private fun renderEmpty() {
        val box = column().apply { gravity = Gravity.CENTER; pad(this, 24, 16) }
        box.addView(CompassArt(this), linear(if (wide) 70 else 54, if (wide) 70 else 54, bottom = 14))
        box.addView(
            label("Search for a place or tap anywhere on the map to plan your drive.", 12f, Palette.SOFT).apply {
                gravity = Gravity.CENTER
                setLineSpacing(0f, 1.4f)
            },
            linear(240, bottom = 18),
        )
        listOf("Golden Gate Bridge", "Ferry Building").forEachIndexed { index, name ->
            box.addView(rule())
            val item = row(
                label("0${index + 1}", 9f, Palette.MUTED, mono = true).apply { layoutParams = linear(-2, right = 12) },
                label(name, 12f, Palette.color("#d3d6d9")),
            ).apply {
                background = clickable(0, 0, 0)
                pad(this, 3, 13)
                setOnClickListener { quickSearch("$name, San Francisco") }
            }
            box.addView(item, linear())
        }
        panelBody.addView(box, linear(height = -1))
    }

    private fun renderRoute(route: Route) {
        val engine = NavEngine
        fun stat(value: String, caption: String) = column(
            label(value, if (wide) 17f else 16f, bold = true, singleLine = true),
            label(caption, 8f, Palette.MUTED, mono = true, spacing = 0.07f).apply { layoutParams = linear(top = 5) },
        ).apply { layoutParams = linear(0, weight = 1f) }
        val arrival = DateFormat.getTimeInstance(DateFormat.SHORT)
            .format(Date(System.currentTimeMillis() + (route.duration * 1000).toLong()))
        panelBody.addView(row(
            stat(formatDuration(route.duration), "TRAVEL TIME"),
            stat(formatDistance(route.distance), "DISTANCE"),
            stat(arrival, "ARRIVAL"),
        ).apply { pad(this, 18, 14) })

        if (engine.driving) {
            progressText = label("", 9f, mono = true)
            progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 1000
                progressTintList = android.content.res.ColorStateList.valueOf(Palette.RED)
                progressBackgroundTintList = android.content.res.ColorStateList.valueOf(Palette.color("#34383d"))
            }
            panelBody.addView(column(
                row(
                    label(if (engine.mode == Mode.SIMULATING) "SIMULATED DRIVE" else "ROUTE PROGRESS", 8f, Palette.MUTED, mono = true)
                        .apply { layoutParams = linear(0, weight = 1f) },
                    progressText!!,
                ),
                progressBar!!.apply { layoutParams = linear(height = 6, top = 6) },
            ).apply { pad(this, 18, 0, 18, 10) })
        }

        panelBody.addView(row(
            View(this).apply { background = box(Palette.RED, radius = 3); layoutParams = linear(6, 6, right = 8) },
            label(if (engine.selected == 0) "FASTEST ROUTE" else "ALTERNATE ROUTE", 8f, mono = true, spacing = 0.06f)
                .apply { layoutParams = linear(0, weight = 1f) },
            label(
                when {
                    engine.routing -> "REROUTING"
                    route.trafficAware -> "TRAFFIC-AWARE"
                    else -> "NO LIVE TRAFFIC"
                },
                8f, Palette.MUTED, mono = true,
            ),
        ).apply {
            background = box(Palette.color("#1b1f23"), Palette.BORDER, 4)
            pad(this, 10, 0)
        }, linear(height = 34, left = 18, right = 18, bottom = 8))

        if (engine.routes.size > 1 && !engine.driving) {
            val fastest = engine.routes[0].duration
            engine.routes.forEachIndexed { index, item ->
                val chosen = index == engine.selected
                val via = item.steps.filter { it.name.isNotBlank() }.maxByOrNull { it.distance }?.name
                val extra = Math.round((item.duration - fastest) / 60.0).toInt()
                val title = (if (index == 0) "Fastest" else "Alternate $index") + (if (via != null) " · via $via" else "")
                panelBody.addView(row(
                    column(
                        label(title, 11f, if (chosen) Palette.color("#f3dfe0") else Palette.color("#d3d6d9"), singleLine = true),
                        label(formatDistance(item.distance) + if (chosen) " · selected" else " · tap to use", 9f, Palette.MUTED, mono = true)
                            .apply { layoutParams = linear(top = 3) },
                    ).apply { layoutParams = linear(0, weight = 1f) },
                    column(
                        label(formatDuration(item.duration), 13f, Palette.TEXT, bold = true),
                        label(if (index == 0) "fastest" else if (extra <= 0) "same time" else "+$extra min", 9f, Palette.MUTED, mono = true)
                            .apply { layoutParams = linear(top = 3) },
                    ),
                ).apply {
                    background = clickable(
                        Palette.color(if (chosen) "#34191b" else "#171a1e"),
                        Palette.color(if (chosen) "#9c3438" else "#33383d"), 4,
                    )
                    pad(this, 12, 9)
                    setOnClickListener { engine.select(index) }
                }, linear(left = 18, right = 18, bottom = 6))
            }
        }

        // Buttons sit above the step list so they stay in reach on a short sheet.
        if (engine.mode == Mode.NAVIGATING) {
            panelBody.addView(action("End navigation", "#202429", "#41464c") { engine.stop() })
        } else {
            val previewing = engine.mode == Mode.SIMULATING
            panelBody.addView(action(if (previewing) "Stop preview" else "Preview drive", "#202429", "#474d53") {
                if (previewing) engine.stop() else { engine.startSimulation(); if (!wide) setCollapsed(true) }
            })
            if (!previewing) panelBody.addView(action(if (carConnected) "▶  Start in Auto" else "▶  Start navigation", "#e82127", "#e82127") {
                engine.startNavigation()
                if (!wide && engine.mode == Mode.NAVIGATING) setCollapsed(true)
            })
        }

        panelBody.addView(rule().apply { layoutParams = linear(height = 1, top = 8) })
        panelBody.addView(row(
            label("TURN-BY-TURN", 8f, Palette.MUTED, mono = true, spacing = 0.11f).apply { layoutParams = linear(0, weight = 1f) },
            label("${route.steps.size} STEPS", 8f, Palette.MUTED, mono = true),
        ).apply { pad(this, 19, 11) })
        route.steps.filter { it.distance > 0 || it.maneuver.type == "arrive" }.forEach { step ->
            panelBody.addView(row(
                label(maneuverGlyph(step.maneuver), 14f).apply {
                    gravity = Gravity.CENTER
                    background = box(0, Palette.color("#373c42"), 13)
                    layoutParams = linear(25, 25, right = 12)
                },
                column(
                    label(maneuverLabel(step.maneuver, step.name), 11f, Palette.color("#e3e5e7")),
                    label(if (step.maneuver.type == "arrive") "At destination" else formatDistance(step.distance), 10f, Palette.MUTED)
                        .apply { layoutParams = linear(top = 4) },
                ).apply { layoutParams = linear(0, weight = 1f) },
            ).apply { pad(this, 20, 10) })
        }
    }

    private fun action(text: String, fill: String, stroke: String, onClick: () -> Unit) =
        label(text, 12f, bold = true).apply {
            gravity = Gravity.CENTER
            background = clickable(Palette.color(fill), Palette.color(stroke), 4)
            setOnClickListener { onClick() }
            layoutParams = linear(height = 42, left = 17, top = 8, right = 17)
        }

    // Phone screen while the car shows the map

    private fun buildCarOverlay() {
        carIcon = label("↑", 30f).apply { gravity = Gravity.CENTER; background = box(Palette.RED, radius = 6) }
        carDistance = label("", 11f, Palette.SOFT, mono = true, spacing = 0.08f)
        carName = label("", 20f, bold = true)
        carEta = label("", 11f, Palette.MUTED, mono = true, spacing = 0.06f)
        carSteps = column()
        carOverlay = column(
            label("SHOWING ON ANDROID AUTO", 9f, Palette.MUTED, mono = true, spacing = 0.12f).apply {
                layoutParams = linear(top = 18, left = 18, right = 18)
            },
            row(
                carIcon.apply { layoutParams = linear(64, 64, right = 16) },
                column(carDistance, carName.apply { layoutParams = linear(top = 6) }).apply { layoutParams = linear(0, weight = 1f) },
            ).apply { layoutParams = linear(top = 14, left = 18, right = 18) },
            carEta.apply { layoutParams = linear(top = 14, left = 18, right = 18) },
            rule().apply { layoutParams = linear(height = 1, top = 14) },
            ScrollView(this).apply { addView(carSteps); layoutParams = linear(height = 0, weight = 1f) },
            action("End navigation", "#202429", "#41464c") { NavEngine.stop() },
        ).apply {
            setBackgroundColor(Palette.BAR)
            visibility = View.GONE
            isClickable = true // keeps touches off the hidden map
        }
        shell.addView(carOverlay, frame(height = -1))
    }

    private fun updateCarOverlay(guidance: Guidance) {
        val step = guidance.nextStep
        carIcon.text = step?.let { maneuverGlyph(it.maneuver) } ?: "↑"
        carDistance.text = "IN ${formatDistance(guidance.distanceToNext).uppercase()}"
        carName.text = step?.let { maneuverLabel(it.maneuver, it.name) } ?: "Continue to destination"
        carEta.text = "${formatDistance(guidance.remainingMeters)} left  ·  ${formatDuration(guidance.remainingSeconds)}"
        if (guidance.stepIndex == carStepShown) return
        carStepShown = guidance.stepIndex
        carSteps.removeAllViews()
        guidance.route.steps.drop(guidance.stepIndex + 1).forEach { next ->
            carSteps.addView(row(
                label(maneuverGlyph(next.maneuver), 20f, Palette.SOFT).apply { gravity = Gravity.CENTER; layoutParams = linear(40, 40) },
                column(
                    label(maneuverLabel(next.maneuver, next.name), 15f),
                    label(formatDistance(next.distance), 11f, Palette.MUTED, mono = true).apply { layoutParams = linear(top = 3) },
                ).apply { layoutParams = linear(0, weight = 1f, left = 10) },
            ).apply { pad(this, 18, 11) })
            carSteps.addView(rule())
        }
    }

    // Behaviour

    /** Same rule as the car screen: the 3D car shows while parked with no route, or after a trip ends. */
    private fun updateParkedGarage() {
        val engine = NavEngine
        val driving = engine.driving
        if (engine.destination !== garageDestination) {
            garageDestination = engine.destination
            if (garageDestination != null) garageAfterTrip = false
        }
        if (driving) { garageWasDriving = true; garageDismissed = false; garageAfterTrip = false; return }
        if (garageWasDriving) { garageWasDriving = false; garageDismissed = false; garageAfterTrip = true }
        val mph = engine.currentSpeed * 2.23694
        val parked = mph < 1.0 && (engine.destination == null || garageAfterTrip)
        val shown = garageLayer?.visibility == View.VISIBLE
        if (parked && !garageDismissed && !shown) {
            runCatching { openGarage(false) }
        } else if (shown && garage?.wanted == true && (mph > 4.0 || (engine.destination != null && !garageAfterTrip))) {
            garage?.hide(); garageLayer?.visibility = View.GONE
        }
    }

    override fun onDriveChanged() {
        val engine = NavEngine
        if (engine.mode != lastMode) {
            lastMode = engine.mode
            if (engine.driving) {
                // Trip starting: show the car, then swing out to the map.
                runCatching { openGarage(false); garage?.launch { garageLayer?.visibility = View.GONE } }
            }
            if (engine.driving) setCollapsed(true) else updatePadding()
            if (engine.driving) window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            else window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        }
        updateParkedGarage()
        originLabel.text = if (engine.location != null) "Current location" else "Map center"
        renderBody()

        val guidance = engine.guidance
        guidanceCard.visibility = if (engine.driving) View.VISIBLE else View.GONE
        if (engine.driving && guidance != null) {
            val step = guidance.nextStep
            turnIcon.text = step?.let { maneuverGlyph(it.maneuver) } ?: "↑"
            turnDistance.text = "IN ${formatDistance(guidance.distanceToNext).uppercase()}"
            turnName.text = step?.let { maneuverLabel(it.maneuver, it.name) } ?: "Continue to destination"
            voiceIcon.tint(if (engine.voiceEnabled) Palette.color("#bec3c8") else Palette.color("#555a60"))
            // Lane arrows appear when the turn is close and the map has lane data for it.
            // The card is only a fallback for when the lanes can't be shown on the map itself.
            val onMap = true // lane guidance off for now; the map style draws the lanes but not which one to take, so the card stays
            val lanes = if (guidance.distanceToNext <= 600 && !onMap) step?.lanes.orEmpty() else emptyList()
            laneStrip.set(lanes)
            val shift = if (lanes.isEmpty()) 0f else dp(50).toFloat()
            speedCard.translationY = shift
            limitCard.translationY = shift
            progressText?.text = "${formatDistance(guidance.remainingMeters)} remaining"
            progressBar?.progress = if (guidance.metrics.total > 0) (1000 * guidance.progress / guidance.metrics.total).toInt() else 0
        }
        speedCard.visibility = if (engine.driving && !carConnected) View.VISIBLE else View.GONE
        val warning = if (engine.driving) engine.upcomingHazard() else null
        hazardCard.visibility = if (warning != null) View.VISIBLE else View.GONE
        if (warning != null) {
            val text = "⚠ ${warning.first.title.uppercase()} · ${formatDistance(warning.second).uppercase()}"
            if (hazardCard.text != text) hazardCard.text = text
            hazardCard.translationY = speedCard.translationY
        }
        if (engine.driving) {
            val mph = Math.round(engine.currentSpeed * 2.23694).toString()
            if (speedText.text != mph) speedText.text = mph
            val limit = engine.speedLimit
            limitCard.visibility = if (limit != null && !carConnected) View.VISIBLE else View.GONE
            if (limit != null) {
                if (limitText.text != limit.toString()) limitText.text = limit.toString()
                val over = Math.round(engine.currentSpeed * 2.23694) > limit
                if (over != overLimit) {
                    overLimit = over
                    speedCard.background = box(if (over) Palette.RED else Palette.SURFACE, if (over) Palette.RED else Palette.BORDER, 8)
                }
            } else if (overLimit) {
                overLimit = false
                speedCard.background = box(Palette.SURFACE, Palette.BORDER, 8)
            }
        } else {
            limitCard.visibility = View.GONE
        }
        footerNote?.let {
            val note = if (engine.driving && engine.laneStatus.isNotEmpty()) "NORTHSTAR · ${engine.laneStatus}" else "NORTHSTAR · ROUTE PREVIEW"
            if (it.text != note) it.text = note
        }
        val carMode = carConnected && engine.driving
        carOverlay.visibility = if (carMode) View.VISIBLE else View.GONE
        mapView.visibility = if (carMode) View.INVISIBLE else View.VISIBLE
        // With the car connected the assistant shows on the car screen only; the phone keeps just the steps.
        assistantOverlay?.visibility = if (carMode) View.GONE else View.VISIBLE
        if (carMode) {
            if (guidance != null) updateCarOverlay(guidance)
        } else {
            carStepShown = -1
            scene?.render()
        }
        recenterButton.visibility =
            if (engine.driving && scene?.following == false) View.VISIBLE else View.GONE
    }

    override fun onMessage(message: String) {
        toast.text = message
        toast.visibility = View.VISIBLE
        toast.removeCallbacks(hideToast)
        toast.postDelayed(hideToast, 4200)
    }

    private val hideToast = Runnable { toast.visibility = View.GONE }

    private fun setCollapsed(value: Boolean) {
        val target = value && !wide
        if (target != collapsed) slidePanel(target)
        collapsed = target
        planButton.visibility = if (collapsed) View.VISIBLE else View.GONE
        updatePadding()
    }

    private fun slidePanel(away: Boolean) {
        panel.animate().cancel()
        val distance = (panel.height + dp(22)).toFloat()
        if (away) {
            panel.animate().translationY(distance).alpha(0f).setDuration(240)
                .withEndAction { panel.visibility = View.INVISIBLE }
        } else {
            panel.visibility = View.VISIBLE
            panel.animate().translationY(0f).alpha(1f).setDuration(240)
        }
    }

    /** Tells the map which part of the screen the panel covers. */
    private fun loadDefaultStyle() {
        mapView.mapboxMap.loadStyle(STYLE_URL) { style ->
            status.text = "MAP ONLINE"
            splash?.ready()
            scene = MapScene(resources.displayMetrics.density, mapView.mapboxMap, style, if (wide) 55.0 else 45.0, host = mapView)
            updatePadding()
            scene?.render()
        }
    }

    /** Test: long-press the status label to list what the map style lets the app read on screen (lane lines?). */
    private fun probeMapFeatures() {
        val map = mapView.mapboxMap
        val box = com.mapbox.maps.ScreenBox(
            com.mapbox.maps.ScreenCoordinate(0.0, 0.0),
            com.mapbox.maps.ScreenCoordinate(mapView.width.toDouble(), mapView.height.toDouble()),
        )
        map.queryRenderedFeatures(
            com.mapbox.maps.RenderedQueryGeometry(box),
            com.mapbox.maps.RenderedQueryOptions(null, null),
        ) { result ->
            val found = result.value.orEmpty()
            val byLayer = LinkedHashMap<String, MutableList<com.mapbox.geojson.Feature>>()
            for (item in found) for (layer in item.layers) {
                byLayer.getOrPut(layer) { ArrayList() }.add(item.queriedFeature.feature)
            }
            val text = StringBuilder("${found.size} features, ${byLayer.size} layers\n\n")
            byLayer.entries.sortedByDescending { it.value.size }.take(45).forEach { (layer, list) ->
                val sample = list.first()
                val keys = sample.properties()?.keySet()?.take(8)?.joinToString(",").orEmpty()
                text.append("$layer ×${list.size} ${sample.geometry()?.type()} [$keys]\n")
            }
            runOnUiThread {
                android.app.AlertDialog.Builder(this)
                    .setTitle("Map features on screen")
                    .setMessage(text.toString())
                    .setPositiveButton("OK", null)
                    .show()
            }
        }
    }

    private var hdTest = false

    /** Test: tap the status label to look at Mapbox's own lane-level roads where they exist. */
    private fun toggleHdTest() {
        hdTest = !hdTest
        scene?.dispose()
        scene = null
        if (!hdTest) { status.text = "CONNECTING"; loadDefaultStyle(); return }
        val spot = NavEngine.route?.steps
            ?.firstOrNull { it.maneuver.type != "depart" && it.maneuver.type != "arrive" }?.maneuver?.location
            ?: NavEngine.mapCenter
        mapView.mapboxMap.loadStyle("mapbox://styles/mapbox/standard") { style ->
            style.setStyleImportConfigProperty("basemap", "showHdRoads", com.mapbox.bindgen.Value.valueOf(true))
            style.setStyleImportConfigProperty("basemap", "lightPreset", com.mapbox.bindgen.Value.valueOf("night"))
            mapView.mapboxMap.setCamera(CameraOptions.Builder().center(spot.toPoint()).zoom(18.5).pitch(60.0).build())
            status.text = "HD ROADS TEST · TAP TO EXIT"
        }
    }

    private fun updatePadding() {
        val current = scene ?: return
        current.padding = when {
            NavEngine.driving -> intArrayOf(0, 0, 0, 0)
            wide -> intArrayOf(dp(378), 0, 0, 0)
            collapsed -> intArrayOf(0, dp(90), 0, 0)
            else -> intArrayOf(0, 0, dp(40), panel.height)
        }
    }

    private fun choose(place: Place) {
        hideSearch()
        setCollapsed(false)
        NavEngine.resolve(place) { result ->
            result.onSuccess { NavEngine.setDestination(it) }
                .onFailure { onMessage(it.message ?: "Couldn't open that place.") }
        }
    }

    private fun quickSearch(query: String) {
        silent = true
        search.setText(query)
        silent = false
        NavEngine.search(query) { result ->
            result.onSuccess { places -> places.firstOrNull()?.let { choose(it) } ?: onMessage("No matching places found.") }
                .onFailure { onMessage(it.message ?: "Place search is unavailable.") }
        }
    }

    private fun runSearch(query: String, hideKeyboard: Boolean = true, quiet: Boolean = false) {
        if (query.isBlank()) return
        if (hideKeyboard) getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(search.windowToken, 0)
        if (!quiet || results.childCount == 0) showMessageRow("Searching real places…")
        val id = ++searchId
        NavEngine.search(query.trim()) { result ->
            if (id != searchId) return@search // a newer search replaced this one
            result.onSuccess { places ->
                if (places.isEmpty()) return@onSuccess showMessageRow("No matching places found.")
                results.removeAllViews()
                places.forEach { place ->
                    results.addView(column(
                        label(place.name, 13f, bold = true, singleLine = true),
                        label(place.label, 11f, Palette.MUTED, singleLine = true).apply { layoutParams = linear(top = 4) },
                    ).apply {
                        background = clickable(0, 0, 4)
                        pad(this, 12, 11)
                        setOnClickListener { silent = true; search.setText(place.name); silent = false; choose(place) }
                    }, linear())
                }
            }.onFailure { showMessageRow(it.message ?: "Place search is unavailable.") }
        }
    }

    private val typeAhead = Handler(Looper.getMainLooper())
    private var searchId = 0
    private var silent = false

    private fun showMessageRow(text: String) {
        results.removeAllViews()
        results.addView(label(text, 12f, Palette.SOFT).apply { pad(this, 12, 14) })
        resultsScroll.visibility = View.VISIBLE
    }

    private fun showLastResults() {
        if (results.childCount > 0) resultsScroll.visibility = View.VISIBLE
    }

    private fun hideSearch() {
        resultsScroll.visibility = View.GONE
        search.clearFocus()
        getSystemService(android.view.inputmethod.InputMethodManager::class.java)
            .hideSoftInputFromWindow(search.windowToken, 0)
    }

    private fun locateMe() {
        if (NavEngine.driving) {
            scene?.recenter()
            recenterButton.visibility = View.GONE
            return
        }
        if (!NavEngine.hasLocationPermission) return requestPermissions()
        NavEngine.startLocation()
        if (scene?.recenter() != true) onMessage("Still waiting for your location.")
    }

    private fun toggleFullscreen() {
        fullscreen = !fullscreen
        chrome.forEach { it.visibility = if (fullscreen) View.GONE else View.VISIBLE }
        WindowInsetsControllerCompat(window, root).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (fullscreen) hide(WindowInsetsCompat.Type.systemBars()) else show(WindowInsetsCompat.Type.systemBars())
        }
    }

    private fun requestPermissions() {
        val wanted = mutableListOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION)
        if (Build.VERSION.SDK_INT >= 33) wanted += Manifest.permission.POST_NOTIFICATIONS
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 7) {
            micAnswer?.invoke(grantResults.firstOrNull() == PackageManager.PERMISSION_GRANTED)
            micAnswer = null
        }
    }

    private fun askAssistantKey() {
        val brain = EditText(this).apply { hint = "Groq key (gsk_...)"; setText(Assistant.key); setSingleLine() }
        val voice = EditText(this).apply { hint = "ElevenLabs key (optional, for a nicer voice)"; setText(Assistant.voiceKey); setSingleLine() }
        val box = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(8), dp(20), 0)
            addView(brain); addView(voice)
        }
        android.app.AlertDialog.Builder(this)
            .setTitle("Assistant keys")
            .setMessage("Groq (free, console.groq.com) powers the assistant. ElevenLabs (free tier, elevenlabs.io) gives it a natural voice; leave it empty to use the phone's voice. Keys stay on this device only.")
            .setView(box)
            .setPositiveButton("Save") { _, _ ->
                Assistant.saveKeys(brain.text.toString(), voice.text.toString())
                if (Assistant.hasKey) Assistant.activate()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    /** Opens geo: links shared from other apps. */
    private fun handleIntent(intent: Intent?) {
        val data = intent?.data ?: return
        if (data.scheme != "geo") return
        val query = data.schemeSpecificPart.substringAfter("q=", "").substringBefore('&')
        if (query.isNotBlank()) quickSearch(android.net.Uri.decode(query).replace('+', ' '))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private val backHandler = object : OnBackPressedCallback(true) {
        override fun handleOnBackPressed() {
            when {
                resultsScroll.visibility == View.VISIBLE -> hideSearch()
                fullscreen -> toggleFullscreen()
                // Never close the app mid-drive: send it to the background so navigation keeps running.
                NavEngine.driving || NavEngine.mode != Mode.IDLE -> moveTaskToBack(true)
                else -> finish()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        mapView.onStart()
        NavEngine.addListener(this)
        NavEngine.attach()
        shownKey = ""
        onDriveChanged()
    }

    override fun onResume() {
        super.onResume()
        NavEngine.startLocation() // also runs after the permission dialog closes
    }

    override fun onStop() {
        NavEngine.removeListener(this)
        NavEngine.detach()
        mapView.onStop()
        super.onStop()
    }

    override fun onLowMemory() { super.onLowMemory(); mapView.onLowMemory() }
    override fun onDestroy() { mapView.onDestroy(); super.onDestroy() }
}
