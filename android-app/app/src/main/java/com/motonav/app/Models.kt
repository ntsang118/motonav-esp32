package com.motonav.app

import android.graphics.Bitmap

data class LatLon(
    val lat: Double,
    val lon: Double,
    val label: String = ""
)

data class RouteStep(
    val lat: Double,
    val lon: Double,
    val type: String,
    val modifier: String,
    val name: String
)

data class RouteData(
    val coords: List<LatLon>,
    val steps: List<RouteStep>,
    val distanceMeters: Double,
    val durationSeconds: Double = 0.0,
    val destinationLabel: String
)

enum class TurnArrow {
    STRAIGHT, LEFT, RIGHT, SLIGHT_LEFT, SLIGHT_RIGHT, UTURN, ARRIVE
}

data class NextManeuver(
    val distanceMeters: Int,
    val streetName: String,
    val arrow: TurnArrow,
    val customIcon: Bitmap? = null,
    val distanceTextOverride: String? = null,
    val etaText: String? = null,
    val fromGoogleMaps: Boolean = false
)
