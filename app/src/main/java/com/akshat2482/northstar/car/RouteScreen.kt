package com.akshat2482.northstar.car

import android.text.SpannableString
import android.text.Spanned
import androidx.car.app.CarContext
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.DurationSpan
import androidx.car.app.model.ItemList
import androidx.car.app.model.MessageTemplate
import androidx.car.app.model.Row
import androidx.car.app.model.Template
import androidx.car.app.navigation.model.RoutePreviewNavigationTemplate
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.core.formatDistance

/** Route choices with a Start button, drawn over the car map. */
class RouteScreen(context: CarContext) : Screen(context), NavEngine.Listener {
    private var shown = ""

    init {
        lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onCreate(owner: LifecycleOwner) = NavEngine.addListener(this@RouteScreen)
            override fun onDestroy(owner: LifecycleOwner) = NavEngine.removeListener(this@RouteScreen)
        })
    }

    private fun key() = "${NavEngine.routeVersion}/${NavEngine.routing}/${NavEngine.routeError}"

    override fun onDriveChanged() {
        if (key() != shown) invalidate()
    }

    override fun onGetTemplate(): Template {
        shown = key()
        val routes = NavEngine.routes
        val name = NavEngine.destination?.name ?: "Route"
        if (routes.isEmpty()) {
            val error = NavEngine.routeError
            return MessageTemplate.Builder(error ?: "Finding a route to $name…")
                .setTitle(name)
                .setHeaderAction(Action.BACK)
                .build()
        }
        val list = ItemList.Builder()
            .setSelectedIndex(NavEngine.selected)
            .setOnSelectedListener { NavEngine.select(it) }
        routes.take(3).forEachIndexed { index, route ->
            val title = SpannableString("  · " + if (index == 0) "Fastest" else "Alternate")
            title.setSpan(DurationSpan.create(route.duration.toLong()), 0, 1, Spanned.SPAN_INCLUSIVE_INCLUSIVE)
            list.addItem(Row.Builder().setTitle(title).addText(formatDistance(route.distance)).build())
        }
        return RoutePreviewNavigationTemplate.Builder()
            .setTitle(name)
            .setHeaderAction(Action.BACK)
            .setItemList(list.build())
            .setNavigateAction(
                Action.Builder().setTitle("Start").setOnClickListener {
                    NavEngine.startNavigation()
                    if (NavEngine.driving) screenManager.popToRoot()
                }.build(),
            )
            .build()
    }
}
