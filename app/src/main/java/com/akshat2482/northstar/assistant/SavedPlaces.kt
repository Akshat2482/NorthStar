package com.akshat2482.northstar.assistant

import android.content.Context
import com.akshat2482.northstar.core.LngLat
import com.akshat2482.northstar.core.Place
import org.json.JSONObject

/** Places you named by voice, such as Home or School, kept on this device. */
object SavedPlaces {
    private lateinit var app: Context

    fun init(context: Context) { if (!::app.isInitialized) app = context.applicationContext }

    private fun prefs() = app.getSharedPreferences("northstar", Context.MODE_PRIVATE)

    private fun clean(name: String) = name.lowercase().replace("'", "").replace("’", "").replace(Regex("^(my|the)\\s+"), "").trim()

    private fun load(): JSONObject = runCatching { JSONObject(prefs().getString("places", "{}") ?: "{}") }.getOrDefault(JSONObject())

    fun names(): List<String> = load().keys().asSequence().map { load().getJSONObject(it).optString("name", it) }.toList()

    fun find(name: String): Place? {
        val item = load().optJSONObject(clean(name)) ?: return null
        return Place(item.optString("name"), item.optString("label"), LngLat(item.getDouble("lng"), item.getDouble("lat")))
    }

    fun save(name: String, point: LngLat, label: String): Place {
        val shown = name.trim().replaceFirstChar { it.uppercase() }
        val all = load()
        all.put(clean(name), JSONObject().put("name", shown).put("label", label).put("lng", point.lng).put("lat", point.lat))
        prefs().edit().putString("places", all.toString()).apply()
        return Place(shown, label, point)
    }

    fun remove(name: String): Boolean {
        val all = load()
        if (!all.has(clean(name))) return false
        all.remove(clean(name))
        prefs().edit().putString("places", all.toString()).apply()
        return true
    }
}
