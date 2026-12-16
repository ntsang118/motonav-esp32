package com.motonav.app

import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

object Router {

    fun fetchRoute(from: LatLon, to: LatLon): RouteData? = fetchRoutes(from, to).firstOrNull()

    /**
     * Lay danh sach toi da 3 tuyen duong thay the (VD: nhanh QL20, nhanh AH17...) tu OSRM.
     */
    fun fetchRoutes(from: LatLon, to: LatLon): List<RouteData> {
        val url = "https://router.project-osrm.org/route/v1/driving/" +
                "${from.lon},${from.lat};${to.lon},${to.lat}" +
                "?alternatives=3&overview=full&geometries=geojson&steps=true"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("User-Agent", "MotoNavAndroid/1.0")
        }
        return try {
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val routes = json.optJSONArray("routes") ?: return emptyList()
            val result = ArrayList<RouteData>(routes.length())

            for (rIdx in 0 until routes.length()) {
                val route = routes.getJSONObject(rIdx)
                val coordsJson = route.getJSONObject("geometry").getJSONArray("coordinates")
                val coords = ArrayList<LatLon>(coordsJson.length())
                for (i in 0 until coordsJson.length()) {
                    val c = coordsJson.getJSONArray(i)
                    coords.add(LatLon(c.getDouble(1), c.getDouble(0)))
                }

                val steps = ArrayList<RouteStep>()
                val legs = route.optJSONArray("legs")
                if (legs != null && legs.length() > 0) {
                    val stepsJson = legs.getJSONObject(0).optJSONArray("steps")
                    if (stepsJson != null) {
                        for (i in 0 until stepsJson.length()) {
                            val s = stepsJson.getJSONObject(i)
                            val m = s.getJSONObject("maneuver")
                            val loc = m.getJSONArray("location")
                            steps.add(
                                RouteStep(
                                    lat = loc.getDouble(1),
                                    lon = loc.getDouble(0),
                                    type = m.optString("type", ""),
                                    modifier = m.optString("modifier", ""),
                                    name = s.optString("name", "")
                                )
                            )
                        }
                    }
                }

                result.add(
                    RouteData(
                        coords = coords,
                        steps = steps,
                        distanceMeters = route.optDouble("distance", 0.0),
                        durationSeconds = route.optDouble("duration", 0.0),
                        destinationLabel = to.label.ifEmpty { "Điểm đến" }
                    )
                )
            }
            result
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    fun haversineM(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val r = 6371000.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
                cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        return r * 2.0 * atan2(sqrt(a), sqrt(1.0 - a))
    }

    fun bearingDeg(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Float {
        val p1 = Math.toRadians(lat1)
        val p2 = Math.toRadians(lat2)
        val dl = Math.toRadians(lon2 - lon1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return ((Math.toDegrees(atan2(y, x)) + 360.0) % 360.0).toFloat()
    }

    /**
     * Khoang cach ngan nhat tu vi tri xe den tuyen duong (de phat hien di lac -> Auto Re-route).
     */
    fun distanceToRouteMeters(pos: LatLon, route: RouteData): Double {
        if (route.coords.isEmpty()) return 0.0
        var minD = Double.MAX_VALUE
        // Lay mau moi 2 diem cho nhanh
        var i = 0
        while (i < route.coords.size) {
            val c = route.coords[i]
            val d = haversineM(pos.lat, pos.lon, c.lat, c.lon)
            if (d < minD) minD = d
            i += 2
        }
        return minD
    }

    fun nextManeuver(pos: LatLon, route: RouteData?): NextManeuver {
        if (route == null || route.steps.isEmpty()) {
            return NextManeuver(0, "MotoNav Sẵn sàng", TurnArrow.STRAIGHT)
        }
        // Tim step gan nhat phia truoc (> 12m)
        var best = route.steps.last()
        var minD = Double.MAX_VALUE
        for (s in route.steps) {
            val d = haversineM(pos.lat, pos.lon, s.lat, s.lon)
            if (d > 12.0 && d < minD) {
                minD = d
                best = s
            }
        }
        if (minD == Double.MAX_VALUE) {
            minD = haversineM(pos.lat, pos.lon, best.lat, best.lon)
        }
        val arrow = when {
            best.type == "arrive" -> TurnArrow.ARRIVE
            best.modifier.contains("uturn", true) -> TurnArrow.UTURN
            best.modifier.contains("slight right", true) -> TurnArrow.SLIGHT_RIGHT
            best.modifier.contains("slight left", true) -> TurnArrow.SLIGHT_LEFT
            best.modifier.contains("right", true) -> TurnArrow.RIGHT
            best.modifier.contains("left", true) -> TurnArrow.LEFT
            else -> TurnArrow.STRAIGHT
        }
        val street = best.name.ifBlank { route.destinationLabel }
        return NextManeuver(minD.roundToInt(), street, arrow)
    }
}
