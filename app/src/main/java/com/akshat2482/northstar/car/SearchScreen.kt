package com.akshat2482.northstar.car

import androidx.car.app.CarContext
import androidx.car.app.CarToast
import androidx.car.app.Screen
import androidx.car.app.model.Action
import androidx.car.app.model.ItemList
import androidx.car.app.model.Row
import androidx.car.app.model.SearchTemplate
import androidx.car.app.model.Template
import com.akshat2482.northstar.NavEngine
import com.akshat2482.northstar.core.Place

class SearchScreen(context: CarContext, private val initial: String = "") : Screen(context) {
    private var places: List<Place> = emptyList()
    private var loading = false
    private var empty = "Type or say a place, then search"
    private var request = 0

    init {
        if (initial.isNotBlank()) search(initial)
    }

    // Searches only on submit: Nominatim does not allow type-ahead.
    private fun search(query: String) {
        if (query.isBlank()) return
        val id = ++request
        loading = true
        NavEngine.search(query) { result ->
            if (id != request) return@search
            loading = false
            places = result.getOrDefault(emptyList())
            empty = result.exceptionOrNull()?.message ?: "No matching places found"
            invalidate()
        }
    }

    private fun choose(place: Place) {
        if (NavEngine.location == null) {
            CarToast.makeText(carContext, "Routing from map center until GPS is ready", CarToast.LENGTH_LONG).show()
        }
        NavEngine.setDestination(place)
        screenManager.push(RouteScreen(carContext))
    }

    override fun onGetTemplate(): Template {
        val builder = SearchTemplate.Builder(object : SearchTemplate.SearchCallback {
            override fun onSearchSubmitted(searchText: String) {
                search(searchText)
                invalidate()
            }
        })
            .setHeaderAction(Action.BACK)
            .setSearchHint("Search a place or address")
            .setInitialSearchText(initial)
            .setShowKeyboardByDefault(false)

        if (loading) return builder.setLoading(true).build()
        val list = ItemList.Builder().setNoItemsMessage(empty)
        places.take(6).forEach { place ->
            list.addItem(Row.Builder().setTitle(place.name).addText(place.label).setOnClickListener { choose(place) }.build())
        }
        return builder.setItemList(list.build()).build()
    }
}
