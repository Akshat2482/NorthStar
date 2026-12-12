package com.akshat2482.northstar

import android.net.Uri
import com.akshat2482.northstar.core.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/** Nominatim search and OSRM (or Mapbox traffic) routing. Call off the main thread. */
object Api {
    private var nextSearchAt = 0L
    val trafficAvailable: Boolean get() = BuildConfig.MAPBOX_TOKEN.isNotBlank()

    @Volatile
    private var sessionToken = java.util.UUID.randomUUID().toString()

    /**
     * Search as you type: places matching [query], nearest to [near] first. Needs the Mapbox
     * token. Suggestions have no coordinates yet; [retrieve] fills them in when one is picked.
     */
    fun suggest(query: String, near: LngLat?): List<Place> {
        if (!trafficAvailable) throw IOException("Place search needs a Mapbox token.")
        var url = "https://api.mapbox.com/search/searchbox/v1/suggest?q=${Uri.encode(query)}&limit=8&language=en" +
            "&session_token=$sessionToken&access_token=${BuildConfig.MAPBOX_TOKEN}"
        if (near != null) url += "&proximity=${near.lng},${near.lat}"
        val items = JSONObject(get(url, "Place search", 6000)).optJSONArray("suggestions") ?: return emptyList()
        return (0 until items.length()).map { items.getJSONObject(it) }
            .filter { it.has("mapbox_id") && it.optString("feature_type") !in setOf("category", "brand") }
            .map { item ->
                val area = item.optString("full_address").ifBlank {
                    listOf(item.optString("address"), item.optString("place_formatted")).filter { it.isNotBlank() }.joinToString(", ")
                }
                val away = if (item.has("distance")) formatDistance(item.getDouble("distance")) + " · " else ""
                Place(item.getString("name"), away + area, LngLat(0.0, 0.0), item.getString("mapbox_id"))
            }
    }

    /** Looks up the coordinates of a picked suggestion. */
    fun retrieve(place: Place): Place {
        val id = place.id ?: return place
        val url = "https://api.mapbox.com/search/searchbox/v1/retrieve/${Uri.encode(id)}" +
            "?session_token=$sessionToken&access_token=${BuildConfig.MAPBOX_TOKEN}"
        val features = JSONObject(get(url, "Place details", 8000)).getJSONArray("features")
        val coordinates = features.getJSONObject(0).getJSONObject("geometry").getJSONArray("coordinates")
        sessionToken = java.util.UUID.randomUUID().toString() // a pick ends the search session
        return place.copy(id = null, point = LngLat(coordinates.getDouble(0), coordinates.getDouble(1)))
    }

    @Synchronized
    fun search(query: String): List<Place> {
        val wait = nextSearchAt - System.currentTimeMillis()
        if (wait > 0) Thread.sleep(wait)
        nextSearchAt = System.currentTimeMillis() + 1100 // Nominatim allows one request per second
        val url = "https://nominatim.openstreetmap.org/search?format=jsonv2&limit=6&q=" + Uri.encode(query)
        val results = JSONArray(get(url, "Place search"))
        return (0 until results.length()).map { i ->
            val item = results.getJSONObject(i)
            val label = item.getString("display_name")
            Place(
                item.optString("name").ifBlank { label.substringBefore(',') },
                label,
                LngLat(item.getString("lon").toDouble(), item.getString("lat").toDouble()),
            )
        }
    }

    /** [course] makes a reroute start the way the car is already heading, not with a U-turn. */
    fun routes(origin: LngLat, destination: LngLat, course: Double? = null, via: List<LngLat> = emptyList()): List<Route> {
        val traffic = trafficAvailable
        val base = if (traffic) "https://api.mapbox.com/directions/v5/mapbox/driving-traffic"
        else "https://router.project-osrm.org/route/v1/driving"
        val coords = (listOf(origin) + via + destination).joinToString(";") { "${it.lng},${it.lat}" }
        var url = "$base/$coords" +
            "?overview=full&geometries=geojson&steps=true&alternatives=${via.isEmpty()}"
        if (course != null) url += "&bearings=${course.toInt().coerceIn(0, 359)},60" + ";".repeat(via.size + 1)
        if (traffic) url += "&annotations=maxspeed,congestion&access_token=" + BuildConfig.MAPBOX_TOKEN
        val body = JSONObject(get(url, "Route service"))
        val list = body.optJSONArray("routes")
        if (body.optString("code") != "Ok" || list == null || list.length() == 0) {
            throw IOException("No drivable route was found between these locations.")
        }
        return (0 until list.length()).map { parseRoute(list.getJSONObject(it), traffic) }
    }

    /**
     * Roads around [center] from OpenStreetMap, with their lane counts. Lane tags exist almost
     * everywhere on highways and major roads, but are patchy on small streets.
     */
    fun roadsNear(center: LngLat, radius: Double): List<RoadWay> {
        val key = "%.4f,%.4f".format(center.lat, center.lng)
        synchronized(roadCache) { roadCache[key] }?.let { return it }
        var failure: Exception? = null
        // Several independent servers run the same free service; try each until one answers.
        val order = synchronized(OVERPASS_SERVERS) { OVERPASS_SERVERS.toList() }
        for (server in order) {
            try {
                val roads = fetchRoads(server, center, radius)
                synchronized(roadCache) { roadCache[key] = roads }
                // Remember the server that worked and ask it first next time.
                synchronized(OVERPASS_SERVERS) { OVERPASS_SERVERS.remove(server); OVERPASS_SERVERS.add(0, server) }
                return roads
            } catch (e: Exception) {
                failure = e
            }
        }
        throw failure ?: IOException("Road data is unavailable.")
    }

    private val roadCache = object : LinkedHashMap<String, List<RoadWay>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<RoadWay>>) = size > 40
    }

    private val OVERPASS_SERVERS = mutableListOf(
        "https://overpass-api.de/api/interpreter",
        "https://overpass.private.coffee/api/interpreter",
        "https://overpass.kumi.systems/api/interpreter",
        "https://overpass.openstreetmap.fr/api/interpreter",
        "https://maps.mail.ru/osm/tools/overpass/api/interpreter",
        "https://overpass.osm.jp/api/interpreter",
    )

    private fun fetchRoads(server: String, center: LngLat, radius: Double): List<RoadWay> {
        val query = "[out:json][timeout:10];way(around:${radius.toInt()},${center.lat},${center.lng})" +
            "[lanes][highway~\"^(motorway|trunk|primary|secondary|tertiary|unclassified|residential|" +
            "motorway_link|trunk_link|primary_link|secondary_link|tertiary_link)\$\"];out geom;"
        val text = get("$server?data=" + Uri.encode(query), "Road data", 7000).trim()
        // A busy server answers with an XML error page instead of JSON; treat that as a failure so the next server is tried.
        if (!text.startsWith("{")) throw IOException("Road server busy")
        val body = JSONObject(text)
        val elements = body.optJSONArray("elements") ?: return emptyList()
        return (0 until elements.length()).mapNotNull { i ->
            val way = elements.getJSONObject(i)
            val tags = way.optJSONObject("tags") ?: return@mapNotNull null
            val geometry = way.optJSONArray("geometry") ?: return@mapNotNull null
            var points = (0 until geometry.length()).mapNotNull { j ->
                geometry.optJSONObject(j)?.let { LngLat(it.getDouble("lon"), it.getDouble("lat")) }
            }
            if (points.size < 2) return@mapNotNull null
            val highway = tags.optString("highway")
            val direction = tags.optString("oneway")
            val oneway = direction == "yes" || direction == "-1" || direction == "true" || direction == "1" ||
                highway == "motorway" || highway == "motorway_link" || tags.optString("junction") == "roundabout"
            if (direction == "-1") points = points.reversed()
            val (forward, backward, counted) = LaneGeometry.counts(
                highway, oneway,
                tags.optString("lanes").toIntOrNull(),
                tags.optString("lanes:forward").toIntOrNull(),
                tags.optString("lanes:backward").toIntOrNull(),
            )
            RoadWay(points, highway, oneway, forward, backward, counted)
        }
    }

    private fun point(array: JSONArray) = LngLat(array.getDouble(0), array.getDouble(1))

    private fun parseStep(step: JSONObject): Step {
        val maneuver = step.getJSONObject("maneuver")
        return Step(
            step.optString("name"),
            step.getDouble("distance"),
            Maneuver(
                maneuver.getString("type"),
                maneuver.optString("modifier").ifBlank { null },
                point(maneuver.getJSONArray("location")),
            ),
            lanes(step),
        )
    }

    /** One route, with every leg (the stops on the way) joined end to end. */
    private fun parseRoute(json: JSONObject, traffic: Boolean): Route {
        val line = json.getJSONObject("geometry").getJSONArray("coordinates")
        val points = (0 until line.length()).map { point(line.getJSONArray(it)) }
        val legs = json.getJSONArray("legs")
        val allSteps = ArrayList<Step>()
        val allSignals = ArrayList<LngLat>()
        val allLimits = ArrayList<Int?>()
        val allCongestion = ArrayList<String>()
        val allHazards = ArrayList<Hazard>()
        var offset = 0
        for (l in 0 until legs.length()) {
            val leg = legs.getJSONObject(l)
            val raw = leg.getJSONArray("steps")
            for (i in 0 until raw.length()) allSteps.add(parseStep(raw.getJSONObject(i)))
            allSignals.addAll(signals(raw))
            allLimits.addAll(speedLimits(leg))
            val cong = congestion(leg)
            allCongestion.addAll(cong)
            allHazards.addAll(hazards(leg, points, offset))
            offset += cong.size
        }
        // Round off the hard corners road data has at junctions so the line and arrow glide round them.
        val smooth = smoothCorners(points)
        fun <T> remap(list: List<T>): List<T> =
            if (list.isEmpty()) list else smooth.segmentSource.map { list[it.coerceIn(0, list.size - 1)] }
        val rounded = smooth.points
        val metrics = RouteMetrics(rounded)
        val hazards = allHazards.map { h ->
            var best = 0
            var bestDistance = Double.MAX_VALUE
            for (i in rounded.indices) {
                val d = distanceBetween(rounded[i], h.point)
                if (d < bestDistance) { bestDistance = d; best = i }
            }
            h.copy(at = metrics.cumulative[best])
        }
        return Route(
            rounded, json.getDouble("distance"), json.getDouble("duration"),
            allSteps, traffic, allSignals.distinct(), remap(allLimits), remap(allCongestion), hazards,
        )
    }

    /** A street address for [at], or null when it can't be found; best effort. */
    fun addressAt(at: LngLat): String? = runCatching {
        val url = "https://api.mapbox.com/search/geocode/v6/reverse?longitude=${at.lng}&latitude=${at.lat}&limit=1" +
            "&access_token=${BuildConfig.MAPBOX_TOKEN}"
        val feature = JSONObject(get(url, "Address lookup", 6000)).optJSONArray("features")?.optJSONObject(0)
        feature?.optJSONObject("properties")?.optString("full_address")?.ifBlank { null }
    }.getOrNull()

    /** Places matching [query] with coordinates, nearest [near] first; for the assistant. */
    fun places(query: String, near: LngLat?, limit: Int = 10): List<Place> {
        if (!trafficAvailable) throw IOException("Place search needs a Mapbox token.")
        var url = "https://api.mapbox.com/search/searchbox/v1/forward?q=${Uri.encode(query)}&limit=$limit&language=en" +
            "&access_token=${BuildConfig.MAPBOX_TOKEN}"
        if (near != null) url += "&proximity=${near.lng},${near.lat}"
        val features = JSONObject(get(url, "Place search", 8000)).optJSONArray("features") ?: return emptyList()
        return (0 until features.length()).mapNotNull { i ->
            val feature = features.getJSONObject(i)
            val c = feature.optJSONObject("geometry")?.optJSONArray("coordinates") ?: return@mapNotNull null
            val props = feature.optJSONObject("properties") ?: return@mapNotNull null
            val area = props.optString("full_address").ifBlank { props.optString("place_formatted") }
            Place(props.optString("name"), area, LngLat(c.getDouble(0), c.getDouble(1)))
        }
    }

    /** Incidents Mapbox reports along the route (traffic profile only), as warnings worth showing. */
    private fun hazards(leg: JSONObject, points: List<LngLat>, offset: Int = 0): List<Hazard> {
        val list = leg.optJSONArray("incidents") ?: return emptyList()
        val metrics = RouteMetrics(points)
        return (0 until list.length()).mapNotNull { i ->
            val item = list.optJSONObject(i) ?: return@mapNotNull null
            val title = when (item.optString("type")) {
                "accident" -> "Accident"
                "construction" -> "Construction"
                "road_closure" -> "Road closed"
                "disabled_vehicle" -> "Stopped vehicle"
                "road_hazard" -> "Road hazard"
                "lane_restriction" -> "Lane restriction"
                "weather" -> "Weather"
                else -> return@mapNotNull null
            }
            if (item.optString("impact") == "low" && item.optString("type") != "road_closure") return@mapNotNull null
            val raw = item.optInt("geometry_index_start", -1)
            val index = raw + offset
            if (raw < 0 || index >= points.size) return@mapNotNull null
            Hazard(item.optString("type"), title, points[index], metrics.cumulative[index])
        }
    }

    /** Speed cameras mapped in OpenStreetMap inside [box] (south, west, north, east); best effort. */
    fun cameras(box: DoubleArray): List<LngLat> {
        val query = "[out:json][timeout:10];node[\"highway\"=\"speed_camera\"](" +
            "${box[0]},${box[1]},${box[2]},${box[3]});out;"
        var failure: Exception? = null
        for (server in OVERPASS_SERVERS.toList()) {
            try {
                val text = get("$server?data=" + Uri.encode(query), "Camera data", 7000).trim()
                if (!text.startsWith("{")) throw IOException("Camera server busy")
                val elements = JSONObject(text).optJSONArray("elements") ?: return emptyList()
                return (0 until elements.length()).mapNotNull { i ->
                    val node = elements.getJSONObject(i)
                    if (node.has("lat") && node.has("lon")) LngLat(node.getDouble("lon"), node.getDouble("lat")) else null
                }
            } catch (e: Exception) {
                failure = e
            }
        }
        throw failure ?: IOException("Camera data is unavailable.")
    }

    private fun congestion(leg: JSONObject): List<String> {
        val list = leg.optJSONObject("annotation")?.optJSONArray("congestion") ?: return emptyList()
        return (0 until list.length()).map { list.optString(it) }
    }

    /** Mapbox reports a limit per stretch of the route, in km/h or mph. */
    private fun speedLimits(leg: JSONObject): List<Int?> {
        val list = leg.optJSONObject("annotation")?.optJSONArray("maxspeed") ?: return emptyList()
        return (0 until list.length()).map { i ->
            val item = list.optJSONObject(i)
            if (item == null || !item.has("speed")) null
            else {
                val speed = item.getDouble("speed")
                Math.round(if (item.optString("unit") == "km/h") speed * 0.621371 else speed).toInt()
            }
        }
    }

    /** Traffic lights the route passes through (reported by Mapbox, not by OSRM). */
    private fun signals(steps: JSONArray): List<LngLat> =
        (0 until steps.length()).flatMap { i ->
            val intersections = steps.getJSONObject(i).optJSONArray("intersections") ?: JSONArray()
            (0 until intersections.length()).map { intersections.getJSONObject(it) }
                .filter { it.optBoolean("traffic_signal") }
                .map { point(it.getJSONArray("location")) }
        }.distinct()

    /** The lanes of the road you approach this maneuver on, left to right (where mapped). */
    private fun lanes(step: JSONObject): List<Lane> {
        val list = step.optJSONArray("intersections")?.optJSONObject(0)?.optJSONArray("lanes") ?: return emptyList()
        return (0 until list.length()).map { i ->
            val lane = list.getJSONObject(i)
            val marks = lane.optJSONArray("indications")
            Lane(
                (0 until (marks?.length() ?: 0)).map { marks!!.getString(it) },
                lane.optBoolean("valid") || lane.optBoolean("active"),
                lane.optString("valid_indication").ifBlank { null },
            )
        }
    }

    private fun get(url: String, service: String, timeout: Int = 15000): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = minOf(timeout, 12000)
        connection.readTimeout = timeout
        connection.setRequestProperty("Accept", "application/json")
        connection.setRequestProperty("User-Agent", "Northstar/1.0 (${BuildConfig.APPLICATION_ID})")
        try {
            val code = connection.responseCode
            if (code == 429) throw IOException("$service is busy. Wait a moment and try again.")
            if (code != 200) throw IOException("$service failed ($code).")
            return connection.inputStream.bufferedReader().use { it.readText() }
        } finally {
            connection.disconnect()
        }
    }
}
