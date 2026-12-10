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
    fun routes(origin: LngLat, destination: LngLat, course: Double? = null): List<Route> {
        val traffic = trafficAvailable
        val base = if (traffic) "https://api.mapbox.com/directions/v5/mapbox/driving-traffic"
        else "https://router.project-osrm.org/route/v1/driving"
        var url = "$base/${origin.lng},${origin.lat};${destination.lng},${destination.lat}" +
            "?overview=full&geometries=geojson&steps=true&alternatives=true"
        if (course != null) url += "&bearings=${course.toInt().coerceIn(0, 359)},60;"
        if (traffic) url += "&access_token=" + BuildConfig.MAPBOX_TOKEN
        val body = JSONObject(get(url, "Route service"))
        val list = body.optJSONArray("routes")
        if (body.optString("code") != "Ok" || list == null || list.length() == 0) {
            throw IOException("No drivable route was found between these locations.")
        }
        return (0 until list.length()).map { parseRoute(list.getJSONObject(it), traffic) }
    }

    private fun point(array: JSONArray) = LngLat(array.getDouble(0), array.getDouble(1))

    private fun parseRoute(json: JSONObject, traffic: Boolean): Route {
        val line = json.getJSONObject("geometry").getJSONArray("coordinates")
        val steps = json.getJSONArray("legs").getJSONObject(0).getJSONArray("steps")
        return Route(
            (0 until line.length()).map { point(line.getJSONArray(it)) },
            json.getDouble("distance"),
            json.getDouble("duration"),
            (0 until steps.length()).map { i ->
                val step = steps.getJSONObject(i)
                val maneuver = step.getJSONObject("maneuver")
                Step(
                    step.optString("name"),
                    step.getDouble("distance"),
                    Maneuver(
                        maneuver.getString("type"),
                        maneuver.optString("modifier").ifBlank { null },
                        point(maneuver.getJSONArray("location")),
                    ),
                )
            },
            traffic,
            signals(steps),
        )
    }

    /** Traffic lights the route passes through (reported by Mapbox, not by OSRM). */
    private fun signals(steps: JSONArray): List<LngLat> =
        (0 until steps.length()).flatMap { i ->
            val intersections = steps.getJSONObject(i).optJSONArray("intersections") ?: JSONArray()
            (0 until intersections.length()).map { intersections.getJSONObject(it) }
                .filter { it.optBoolean("traffic_signal") }
                .map { point(it.getJSONArray("location")) }
        }.distinct()

    private fun get(url: String, service: String): String {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 12000
        connection.readTimeout = 15000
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
