package com.motonav.app

import org.json.JSONArray
import org.json.JSONObject
import java.io.OutputStreamWriter
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.*

/**
 * Tinh tuyen duong uu tien che do XE MAY (Valhalla motorcycle, mien phi 100%, di duoc hem,
 * tranh cao toc/tram thu phi, ho tro 3 tuyen thay the + tieng Viet).
 * Tu dong du phong sang OSRM neu may chu Valhalla ban.
 */
object Router {

    fun fetchRoute(from: LatLon, to: LatLon): RouteData? = fetchRoutes(from, to).firstOrNull()

    fun fetchRoutes(from: LatLon, to: LatLon): List<RouteData> {
        val valhalla = fetchValhallaMotorcycleRoutes(from, to)
        if (valhalla.isNotEmpty()) return valhalla
        return fetchOsrmRoutes(from, to)
    }

    private fun fetchValhallaMotorcycleRoutes(from: LatLon, to: LatLon): List<RouteData> {
        val payload = JSONObject().apply {
            put("locations", JSONArray().apply {
                put(JSONObject().put("lat", from.lat).put("lon", from.lon))
                put(JSONObject().put("lat", to.lat).put("lon", to.lon))
            })
            put("costing", "motorcycle")
            put("costing_options", JSONObject().apply {
                put("motorcycle", JSONObject().apply {
                    put("use_highways", 0.3)
                    put("use_tolls", 0.2)
                })
            })
            put("alternates", 2)
            put("directions_options", JSONObject().apply {
                put("units", "kilometers")
                put("language", "vi-VN")
            })
        }

        val conn = (URL("https://valhalla1.openstreetmap.de/route").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 10000
            readTimeout = 10000
            setRequestProperty("Content-Type", "application/json; charset=UTF-8")
            setRequestProperty("User-Agent", "MotoNavESP32/1.0")
        }

        return try {
            OutputStreamWriter(conn.outputStream, Charsets.UTF_8).use { it.write(payload.toString()) }
            if (conn.responseCode != 200) return emptyList()
            val json = JSONObject(conn.inputStream.bufferedReader().readText())
            val out = ArrayList<RouteData>()
            val destLabel = to.label.ifEmpty { "Điểm đến" }

            json.optJSONObject("trip")?.let { trip ->
                parseValhallaTrip(trip, destLabel)?.let { out.add(it) }
            }
            val alts = json.optJSONArray("alternates")
            if (alts != null) {
                for (i in 0 until alts.length()) {
                    val altTrip = alts.optJSONObject(i)?.optJSONObject("trip") ?: continue
                    parseValhallaTrip(altTrip, destLabel)?.let { out.add(it) }
                }
            }
            out
        } catch (_: Exception) {
            emptyList()
        } finally {
            conn.disconnect()
        }
    }

    private fun parseValhallaTrip(trip: JSONObject, destLabel: String): RouteData? {
        val legs = trip.optJSONArray("legs") ?: return null
        if (legs.length() == 0) return null
        val leg = legs.getJSONObject(0)
        val shape = leg.optString("shape", "")
        if (shape.isEmpty()) return null

        val coords = decodePolyline6(shape)
        if (coords.size < 2) return null

        val steps = ArrayList<RouteStep>()
        val maneuvers = leg.optJSONArray("maneuvers")
        if (maneuvers != null) {
            for (i in 0 until maneuvers.length()) {
                val m = maneuvers.getJSONObject(i)
                val idx = m.optInt("begin_shape_index", 0).coerceIn(0, coords.lastIndex)
                val pt = coords[idx]
                val mType = m.optInt("type", 0)
                val (typeStr, modStr) = mapValhallaManeuver(mType)
                val streets = m.optJSONArray("street_names")
                val streetName = if (streets != null && streets.length() > 0) {
                    streets.optString(0, "")
                } else {
                    m.optString("instruction", "").trimEnd('.')
                }
                steps.add(RouteStep(pt.lat, pt.lon, typeStr, modStr, streetName))
            }
        }

        val summary = trip.optJSONObject("summary")
        val distMeters = (summary?.optDouble("length", 0.0) ?: 0.0) * 1000.0
        val durationSec = summary?.optDouble("time", 0.0) ?: 0.0
        return RouteData(coords, steps, distMeters, durationSec, destLabel)
    }

    private fun mapValhallaManeuver(t: Int): Pair<String, String> = when (t) {
        4, 5, 6 -> Pair("arrive", "")
        9 -> Pair("turn", "slight right")
        10, 11 -> Pair("turn", "right")
        12, 13 -> Pair("turn", "uturn")
        14, 15 -> Pair("turn", "left")
        16 -> Pair("turn", "slight left")
        18, 20, 23 -> Pair("turn", "slight right")
        19, 21, 24 -> Pair("turn", "slight left")
        else -> Pair("continue", "straight")
    }

    /**
     * Giai ma chuoi Encoded Polyline do chinh xac 6 (1e6) cua Valhalla.
     */
    private fun decodePolyline6(encoded: String): List<LatLon> {
        val poly = ArrayList<LatLon>()
        var index = 0
        val len = encoded.length
        var lat = 0
        var lon = 0

        while (index < len) {
            var b: Int
            var shift = 0
            var result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            val dLat = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lat += dLat

            shift = 0
            result = 0
            do {
                b = encoded[index++].code - 63
                result = result or ((b and 0x1f) shl shift)
                shift += 5
            } while (b >= 0x20 && index < len)
            val dLon = if ((result and 1) != 0) (result shr 1).inv() else (result shr 1)
            lon += dLon

            poly.add(LatLon(lat / 1e6, lon / 1e6))
        }
        return poly
    }

    private fun fetchOsrmRoutes(from: LatLon, to: LatLon): List<RouteData> {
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

    fun distanceToRouteMeters(pos: LatLon, route: RouteData): Double {
        if (route.coords.isEmpty()) return 0.0
        var minD = Double.MAX_VALUE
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
