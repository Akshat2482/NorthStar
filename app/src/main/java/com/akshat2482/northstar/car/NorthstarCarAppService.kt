package com.akshat2482.northstar.car

import android.content.Intent
import android.content.pm.ApplicationInfo
import androidx.car.app.CarAppService
import androidx.car.app.Screen
import androidx.car.app.ScreenManager
import androidx.car.app.Session
import androidx.car.app.validation.HostValidator
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.akshat2482.northstar.NavEngine

class NorthstarCarAppService : CarAppService() {
    override fun createHostValidator(): HostValidator =
        if (applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE != 0) {
            HostValidator.ALLOW_ALL_HOSTS_VALIDATOR
        } else {
            HostValidator.Builder(applicationContext)
                .addAllowedHosts(androidx.car.app.R.array.hosts_allowlist_sample)
                .build()
        }

    override fun onCreateSession(): Session = NorthstarSession()
}

class NorthstarSession : Session() {
    private lateinit var carMap: CarMap

    override fun onCreateScreen(intent: Intent): Screen {
        NavEngine.init(carContext)
        carMap = CarMap(carContext, lifecycle)
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = NavEngine.attach()
            override fun onStop(owner: LifecycleOwner) = NavEngine.detach()
        })
        val drive = DriveScreen(carContext, carMap)
        val query = geoQuery(intent) ?: return drive
        // The returned screen goes on top, so the map screen is pushed underneath first.
        carContext.getCarService(ScreenManager::class.java).push(drive)
        return SearchScreen(carContext, query)
    }

    override fun onNewIntent(intent: Intent) {
        val query = geoQuery(intent) ?: return
        val screens = carContext.getCarService(ScreenManager::class.java)
        screens.popToRoot()
        screens.push(SearchScreen(carContext, query))
    }

    /** "Navigate to ..." requests arrive as geo: intents. */
    private fun geoQuery(intent: Intent): String? {
        val data = intent.data ?: return null
        if (data.scheme != "geo") return null
        return android.net.Uri.decode(data.schemeSpecificPart.substringAfter("q=", "").substringBefore('&'))
            .replace('+', ' ')
            .ifBlank { null }
    }
}
