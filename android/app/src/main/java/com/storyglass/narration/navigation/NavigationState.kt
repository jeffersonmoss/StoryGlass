package com.storyglass.narration.navigation

enum class DurableRoute { LIBRARY, READER }
enum class TransientOverlay { SETTINGS, INSTRUCTIONS }

data class NavigationState(
    val durableRoute: DurableRoute = DurableRoute.LIBRARY,
    val overlay: TransientOverlay? = null
) {
    fun openOverlay(value: TransientOverlay) = copy(overlay = value)
    fun closeOverlay() = copy(overlay = null)
    fun withDurableRoute(value: DurableRoute) = NavigationState(value, null)
}
