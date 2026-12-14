package com.akshat2482.northstar.car

import com.akshat2482.northstar.core.LngLat
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/** Current weather at the car's location, for the garage backdrop. Free Open-Meteo service, no key. */
object Weather {
    const val CLEAR = 0
    const val RAIN = 1
    const val SNOW = 2

    @Volatile var current = CLEAR; private set
    /** Set by the phone's test button to force a look; null means use the real weather. */
    @Volatile var override: Int? = null
    val shown: Int get() = override ?: current

    private var fetchedAt = 0L
    private var busy = false

    fun refresh(at: LngLat) {
        val now = System.currentTimeMillis()
        if (busy || now - fetchedAt < 10 * 60_000) return
        busy = true
        Thread {
            try {
                val url = "https://api.open-meteo.com/v1/forecast?latitude=${at.lat}&longitude=${at.lng}&current=weather_code"
                val c = URL(url).openConnection() as HttpURLConnection
                c.connectTimeout = 8000; c.readTimeout = 8000
                try {
                    if (c.responseCode == 200) {
                        val code = JSONObject(c.inputStream.bufferedReader().readText()).getJSONObject("current").getInt("weather_code")
                        current = when (code) {
                            in 51..67, in 80..82, in 95..99 -> RAIN
                            in 71..77, 85, 86 -> SNOW
                            else -> CLEAR
                        }
                        fetchedAt = now
                    }
                } finally { c.disconnect() }
            } catch (_: Exception) {
            } finally { busy = false }
        }.start()
    }

    fun name(w: Int) = when (w) { RAIN -> "RAIN"; SNOW -> "SNOW"; else -> "CLEAR" }
}
